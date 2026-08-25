package io.campusflow.app.capture

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.room.withTransaction
import com.github.f4b6a3.uuid.UuidCreator
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CaptureDao
import io.campusflow.app.core.database.CaptureEventEntity
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import io.campusflow.app.core.database.EventPayload
import io.campusflow.app.core.database.PayloadCipher
import io.campusflow.app.core.network.ApiService
import io.campusflow.generated.model.SourceChannelCreate
import java.security.KeyStore
import java.time.OffsetDateTime
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class BindingState { PENDING_REMOTE, ACTIVE, STALE_AFTER_APP_UPGRADE }

data class ChannelCandidate(
    val candidateId: String,
    val packageName: String,
    val appVersion: String,
    val adapterVersion: String,
    val conversationLabel: String?,
    val reliability: Reliability,
    val stableSignals: List<String>,
    val titleOnly: Boolean = false,
    val sameNameCount: Int = 1,
    val appVersionChanged: Boolean = false,
)

data class CapturedEventDraft(
    val idempotencyKey: String,
    val captureMethod: String,
    val occurredAt: String,
    val adapterVersion: String,
    val senderLabel: String?,
    val normalizedText: String,
)

data class SourceRegistrationRequest(
    val sourceChannelKey: String,
    val appPackage: String,
    val displayName: String,
    val reliability: Reliability,
    val adapterVersion: String,
    val sourceAppVersion: String,
)

data class SourceRegistrationResponse(
    val statusCode: Int,
    val sourceChannelKey: String?,
)

fun interface SourceRegistrationApi {
    suspend fun register(
        requestKey: String,
        request: SourceRegistrationRequest,
    ): SourceRegistrationResponse
}

fun interface CandidateFingerprintGenerator {
    fun generate(packageName: String, stableSignals: List<String>, adapterVersion: String): String
}

class AndroidKeystoreCandidateFingerprint : CandidateFingerprintGenerator {
    override fun generate(
        packageName: String,
        stableSignals: List<String>,
        adapterVersion: String,
    ): String {
        val canonical = buildString {
            append(packageName)
            append(FIELD_SEPARATOR)
            stableSignals.forEach {
                append(it.normalizeNotificationText())
                append(FIELD_SEPARATOR)
            }
            append(adapterVersion)
        }
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(getOrCreateKey())
        val digest = mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(
            digest,
            Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE,
        )
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(HMAC_ALGORITHM, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
                ).setDigests(KeyProperties.DIGEST_SHA256).build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val HMAC_ALGORITHM = "HmacSHA256"
        const val KEY_ALIAS = "campusflow_channel_candidate_hmac"
        const val FIELD_SEPARATOR = '\u001f'
    }
}

class RetrofitSourceRegistrationApi(private val api: ApiService) : SourceRegistrationApi {
    override suspend fun register(
        requestKey: String,
        request: SourceRegistrationRequest,
    ): SourceRegistrationResponse {
        val response = api.registerSource(
            requestKey,
            SourceChannelCreate(
                adapterVersion = request.adapterVersion,
                appPackage = request.appPackage,
                displayName = request.displayName,
                reliability = io.campusflow.generated.model.Reliability.valueOf(
                    request.reliability.name,
                ),
                sourceAppVersion = request.sourceAppVersion,
                sourceChannelKey = UUID.fromString(request.sourceChannelKey),
            ),
        )
        return SourceRegistrationResponse(
            statusCode = response.code(),
            sourceChannelKey = response.body()?.sourceChannelKey?.toString(),
        )
    }
}

class SourceRegistrationRejectedException(
    val statusCode: Int,
    message: String,
) : IllegalStateException(message)

class ChannelBindingRepository(
    private val database: AppDatabase,
    private val cipher: PayloadCipher,
    private val sourceApi: SourceRegistrationApi,
    private val sourceKeyFactory: () -> String = { UUID.randomUUID().toString() },
    private val requestKeyFactory: () -> String = { UuidCreator.getTimeOrderedEpoch().toString() },
    private val now: () -> String = { OffsetDateTime.now().toString() },
    private val fingerprintGenerator: CandidateFingerprintGenerator =
        AndroidKeystoreCandidateFingerprint(),
    private val onEventsReady: () -> Unit = {},
    private val onEventStored: (String) -> Unit = {},
) {
    suspend fun hold(candidate: ChannelCandidate, event: CapturedEventDraft) {
        require(candidate.sameNameCount > 0) { "sameNameCount must be positive" }
        val displayName = candidate.conversationLabel?.takeIf(String::isNotBlank) ?: "未确认群聊"
        val timestamp = now()
        val fingerprint = fingerprintGenerator.generate(
            candidate.packageName,
            listOf(candidate.candidateId) + candidate.stableSignals,
            candidate.adapterVersion,
        )
        val encrypted = cipher.encrypt(
            EventPayload(
                senderLabel = event.senderLabel,
                normalizedText = event.normalizedText,
            ),
        )
        var eventInserted = false
        var eventReady = false
        database.withTransaction {
            database.channelDao().markStaleAfterUpgrade(
                candidate.packageName,
                candidate.appVersion,
                candidate.adapterVersion,
            )
            database.channelDao().upsertCandidate(
                ChannelCandidateEntity(
                    candidateId = candidate.candidateId,
                    candidateFingerprint = fingerprint,
                    appPackage = candidate.packageName,
                    displayName = displayName,
                    appVersion = candidate.appVersion,
                    adapterVersion = candidate.adapterVersion,
                    reliability = candidate.reliability.name,
                    stableSignalsJson = Json.encodeToString(candidate.stableSignals),
                    titleOnly = candidate.titleOnly,
                    sameNameCount = candidate.sameNameCount,
                    appVersionChanged = candidate.appVersionChanged,
                    firstSeenAt = timestamp,
                    lastSeenAt = timestamp,
                ),
            )
            val activeBinding = database.channelDao().bindingForCandidate(candidate.candidateId)
                ?.takeIf { it.state == BindingState.ACTIVE.name }
            val inserted = database.captureDao().insert(
                CaptureEventEntity(
                    idempotencyKey = event.idempotencyKey,
                    sourceChannelKey = activeBinding?.sourceChannelKey,
                    captureMethod = event.captureMethod,
                    occurredAt = event.occurredAt,
                    adapterVersion = event.adapterVersion,
                    payloadIv = encrypted.iv,
                    payloadCiphertext = encrypted.ciphertext,
                    state = if (activeBinding == null) {
                        CaptureDao.STATE_HELD_UNBOUND
                    } else {
                        CaptureDao.STATE_READY
                    },
                    candidateId = candidate.candidateId,
                ),
            ) != -1L
            eventInserted = inserted
            eventReady = activeBinding != null && inserted
        }
        if (eventInserted) onEventStored(event.idempotencyKey)
        if (eventReady) onEventsReady()
    }

    suspend fun confirmBinding(candidateId: String, existingKey: String?): String {
        val candidate = requireNotNull(database.channelDao().candidate(candidateId)) {
            "Unknown channel candidate"
        }
        check(!candidate.titleOnly && candidate.sameNameCount == 1 && !candidate.appVersionChanged) {
            "Ambiguous or stale channel candidate requires foreground rebinding"
        }
        val current = database.channelDao().bindingForCandidate(candidateId)
        if (current?.state == BindingState.ACTIVE.name) return current.sourceChannelKey
        val pending = if (current?.state == BindingState.PENDING_REMOTE.name) {
            current
        } else {
            ChannelBindingEntity(
                candidateId = candidateId,
                sourceChannelKey = existingKey ?: sourceKeyFactory(),
                registrationRequestKey = requestKeyFactory(),
                state = BindingState.PENDING_REMOTE.name,
                appPackage = candidate.appPackage,
                displayName = candidate.displayName,
                reliability = candidate.reliability,
                adapterVersion = candidate.adapterVersion,
                sourceAppVersion = candidate.appVersion,
                boundAt = null,
            ).also { database.channelDao().upsertBinding(it) }
        }
        val response = sourceApi.register(
            pending.registrationRequestKey,
            pending.toRegistrationRequest(),
        )
        if (response.statusCode != HTTP_CREATED || response.sourceChannelKey != pending.sourceChannelKey) {
            throw SourceRegistrationRejectedException(
                response.statusCode,
                "Source registration was not confirmed by the server",
            )
        }
        database.withTransaction {
            database.channelDao().upsertBinding(
                pending.copy(state = BindingState.ACTIVE.name, boundAt = now()),
            )
            database.captureDao().activateHeld(candidateId, pending.sourceChannelKey)
        }
        onEventsReady()
        return pending.sourceChannelKey
    }
}

private fun ChannelBindingEntity.toRegistrationRequest() = SourceRegistrationRequest(
    sourceChannelKey = sourceChannelKey,
    appPackage = appPackage,
    displayName = displayName,
    reliability = Reliability.valueOf(reliability),
    adapterVersion = adapterVersion,
    sourceAppVersion = sourceAppVersion,
)

private const val HTTP_CREATED = 201
