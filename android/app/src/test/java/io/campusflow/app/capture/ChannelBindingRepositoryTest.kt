package io.campusflow.app.capture

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CaptureEventEntity
import io.campusflow.app.core.database.EncryptedPayload
import io.campusflow.app.core.database.EventPayload
import io.campusflow.app.core.database.PayloadCipher
import io.campusflow.app.core.sync.EventUploadApi
import io.campusflow.app.core.sync.RoomOutboxStore
import io.campusflow.app.core.sync.UploadEvent
import io.campusflow.app.core.sync.UploadResult
import io.campusflow.app.core.sync.uploadOneBatch
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChannelBindingRepositoryTest {
    @Test
    fun eventStoredCallbackRunsOnlyForTheFirstInsert() = runTest {
        val fixture = fixture()
        try {
            val stored = mutableListOf<String>()
            val repository = fixture.repository(FakeSourceApi(), stored::add)

            repository.hold(candidate(), event("same"))
            repository.hold(candidate(), event("same"))

            assertThat(stored).containsExactly(EVENT_ID)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun ambiguousCandidatesWithDifferentTitlesAreBothHeldLocally() = runTest {
        val fixture = fixture()
        try {
            val repository = fixture.repository(FakeSourceApi())
            repository.hold(
                candidate(
                    candidateId = "ambiguous-a",
                    conversationLabel = "学院通知群",
                    stableSignals = emptyList(),
                    sameNameCount = 2,
                ),
                event("first", id = "018f78c8-7517-7a0d-8ab4-3b7749f8c901"),
            )
            repository.hold(
                candidate(
                    candidateId = "ambiguous-b",
                    conversationLabel = "班级通知群",
                    stableSignals = emptyList(),
                    sameNameCount = 2,
                ),
                event("second", id = "018f78c8-7517-7a0d-8ab4-3b7749f8c902"),
            )

            assertThat(
                fixture.database.captureDao()
                    .byId("018f78c8-7517-7a0d-8ab4-3b7749f8c901"),
            ).isNotNull()
            assertThat(
                fixture.database.captureDao()
                    .byId("018f78c8-7517-7a0d-8ab4-3b7749f8c902"),
            ).isNotNull()
            assertThat(fixture.database.channelDao().observeCandidates().first()).hasSize(2)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun notificationCapturedAfterBindingIsImmediatelyReadyForUpload() = runTest {
        val fixture = fixture()
        try {
            val sourceApi = FakeSourceApi()
            val repository = fixture.repository(sourceApi)
            repository.hold(candidate(), event("first"))
            val key = repository.confirmBinding("candidate-1", null)

            repository.hold(
                candidate(),
                event("second", id = "018f78c8-7517-7a0d-8ab4-3b7749f8c999"),
            )

            val ready = fixture.database.captureDao().readyForUpload(100)
            assertThat(ready).hasSize(2)
            assertThat(ready.last().sourceChannelKey).isEqualTo(key)
            assertThat(sourceApi.registered).hasSize(1)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun confirmedBindingRegistersRemoteBeforeEventBecomesReady() = runTest {
        val fixture = fixture()
        try {
            val sourceApi = FakeSourceApi(
                onRegister = {
                    assertThat(fixture.database.captureDao().readyForUpload(100)).isEmpty()
                },
            )
            val repository = fixture.repository(sourceApi)
            repository.hold(candidate(reliability = Reliability.LOW), event("notice"))
            assertThat(fixture.database.captureDao().readyForUpload(100)).isEmpty()

            val key = repository.confirmBinding(candidateId = "candidate-1", existingKey = null)

            assertThat(key).isNotEqualTo("2023级通知群")
            assertThat(sourceApi.registered.single().request.sourceChannelKey).isEqualTo(key)
            assertThat(fixture.database.captureDao().readyForUpload(100)).hasSize(1)
            assertThat(fixture.database.channelDao().bindingForCandidate("candidate-1")?.state)
                .isEqualTo(BindingState.ACTIVE.name)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun failedRemoteRegistrationKeepsBodyLocal() = runTest {
        val fixture = fixture()
        try {
            val repository = fixture.repository(FakeSourceApi(failure = IOException("offline")))
            repository.hold(candidate(reliability = Reliability.MEDIUM), event("private body"))

            val failure = runCatching {
                repository.confirmBinding("candidate-1", null)
            }.exceptionOrNull()

            assertThat(failure).isInstanceOf(IOException::class.java)
            assertThat(fixture.database.captureDao().readyForUpload(100)).isEmpty()
            val stored = fixture.database.captureDao().byId(EVENT_ID)
            assertThat(stored).isNotNull()
            assertThat(stored!!.payloadCiphertext.toString(Charsets.UTF_8))
                .doesNotContain("private body")
            val uploadApi = RecordingUploadApi()
            assertThat(
                uploadOneBatch(RoomOutboxStore(fixture.database.captureDao(), fixture.cipher), uploadApi),
            ).isEqualTo(UploadResult.SUCCESS)
            assertThat(uploadApi.requests).isEmpty()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun offlineRetryReusesSourceAndRegistrationKeys() = runTest {
        val fixture = fixture()
        try {
            val sourceApi = FakeSourceApi(failuresRemaining = 1)
            val repository = fixture.repository(sourceApi)
            repository.hold(candidate(), event("notice"))

            assertThat(runCatching { repository.confirmBinding("candidate-1", null) }.isFailure)
                .isTrue()
            repository.confirmBinding("candidate-1", null)

            assertThat(sourceApi.registered).hasSize(2)
            assertThat(sourceApi.registered.map { it.requestKey }.distinct()).hasSize(1)
            assertThat(sourceApi.registered.map { it.request.sourceChannelKey }.distinct()).hasSize(1)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun ambiguousInputsNeverUploadBeforeExplicitBinding() = runTest {
        val fixture = fixture()
        try {
            val repository = fixture.repository(FakeSourceApi())
            listOf(
                candidate(candidateId = "title-only", titleOnly = true),
                candidate(candidateId = "same-name", sameNameCount = 2),
                candidate(candidateId = "unbound"),
                candidate(candidateId = "upgraded", appVersionChanged = true),
                candidate(candidateId = "unknown", reliability = Reliability.LOW),
            ).forEachIndexed { index, value ->
                repository.hold(value, event("body-$index", id = "018f78c8-7517-7a0d-8ab4-3b7749f8c${20 + index}"))
            }

            assertThat(fixture.database.captureDao().readyForUpload(100)).isEmpty()
            val uploadApi = RecordingUploadApi()
            uploadOneBatch(RoomOutboxStore(fixture.database.captureDao(), fixture.cipher), uploadApi)
            assertThat(uploadApi.requests).isEmpty()
        } finally {
            fixture.close()
        }
    }
}

private data class RepositoryFixture(
    val database: AppDatabase,
    val cipher: TestPayloadCipher,
) {
    fun repository(
        sourceApi: SourceRegistrationApi,
        onEventStored: (String) -> Unit = {},
    ) = ChannelBindingRepository(
        database = database,
        cipher = cipher,
        sourceApi = sourceApi,
        sourceKeyFactory = { SOURCE_KEY },
        requestKeyFactory = { REQUEST_KEY },
        now = { "2026-08-24T12:00:00+08:00" },
        fingerprintGenerator = CandidateFingerprintGenerator { packageName, signals, adapter ->
            "$packageName:${signals.joinToString()}:$adapter"
        },
        onEventStored = onEventStored,
    )

    fun close() = database.close()
}

private fun fixture(): RepositoryFixture {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    return RepositoryFixture(database, TestPayloadCipher())
}

private fun candidate(
    candidateId: String = "candidate-1",
    reliability: Reliability = Reliability.MEDIUM,
    titleOnly: Boolean = false,
    sameNameCount: Int = 1,
    appVersionChanged: Boolean = false,
    conversationLabel: String = "2023级通知群",
    stableSignals: List<String> = listOf(conversationLabel),
) = ChannelCandidate(
    candidateId = candidateId,
    packageName = "com.tencent.mm",
    appVersion = "8.0.60",
    adapterVersion = "wechat-notification-v1",
    conversationLabel = conversationLabel,
    reliability = reliability,
    stableSignals = stableSignals,
    titleOnly = titleOnly,
    sameNameCount = sameNameCount,
    appVersionChanged = appVersionChanged,
)

private fun event(text: String, id: String = EVENT_ID) = CapturedEventDraft(
    idempotencyKey = id,
    captureMethod = "NOTIFICATION",
    occurredAt = "2026-08-24T12:00:00+08:00",
    adapterVersion = "wechat-notification-v1",
    senderLabel = "辅导员",
    normalizedText = text,
)

private data class RegisteredCall(
    val requestKey: String,
    val request: SourceRegistrationRequest,
)

private class FakeSourceApi(
    private val failure: IOException? = null,
    private var failuresRemaining: Int = 0,
    private val onRegister: suspend () -> Unit = {},
) : SourceRegistrationApi {
    val registered = mutableListOf<RegisteredCall>()

    override suspend fun register(
        requestKey: String,
        request: SourceRegistrationRequest,
    ): SourceRegistrationResponse {
        registered += RegisteredCall(requestKey, request)
        onRegister()
        failure?.let { throw it }
        if (failuresRemaining > 0) {
            failuresRemaining -= 1
            throw IOException("offline")
        }
        return SourceRegistrationResponse(201, request.sourceChannelKey)
    }
}

private class RecordingUploadApi : EventUploadApi {
    val requests = mutableListOf<List<UploadEvent>>()

    override suspend fun upload(events: List<UploadEvent>): Set<String> {
        requests += events
        return events.map { it.idempotencyKey }.toSet()
    }
}

private class TestPayloadCipher : PayloadCipher {
    private val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
    private val random = SecureRandom()

    override fun encrypt(payload: EventPayload): EncryptedPayload {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val plaintext = Json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        return try {
            EncryptedPayload(iv, cipher.doFinal(plaintext))
        } finally {
            plaintext.fill(0)
        }
    }

    override fun decrypt(entity: CaptureEventEntity): EventPayload {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, entity.payloadIv))
        val plaintext = cipher.doFinal(entity.payloadCiphertext)
        return try {
            Json.decodeFromString<EventPayload>(plaintext.toString(Charsets.UTF_8))
        } finally {
            plaintext.fill(0)
        }
    }
}

private const val EVENT_ID = "018f78c8-7517-7a0d-8ab4-3b7749f8cc13"
private const val SOURCE_KEY = "018f78c8-7517-7a0d-8ab4-3b7749f8cc14"
private const val REQUEST_KEY = "018f78c8-7517-7a0d-8ab4-3b7749f8cc15"
