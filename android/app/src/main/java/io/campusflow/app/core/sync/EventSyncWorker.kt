package io.campusflow.app.core.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.campusflow.app.core.database.CaptureDao
import io.campusflow.app.core.database.PayloadCipher
import io.campusflow.app.core.network.ApiService
import io.campusflow.generated.model.CaptureMethod
import io.campusflow.generated.model.NotificationBatchIn
import io.campusflow.generated.model.NotificationBatchItem
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

data class UploadEvent(
    val idempotencyKey: String,
    val sourceChannelKey: String,
    val captureMethod: String,
    val occurredAt: String,
    val adapterVersion: String,
    val senderLabel: String?,
    val normalizedText: String,
)

interface OutboxStore {
    suspend fun ready(limit: Int): List<UploadEvent>

    suspend fun acknowledge(ids: List<String>)
}

interface EventUploadApi {
    suspend fun upload(events: List<UploadEvent>): Set<String>
}

enum class UploadResult { SUCCESS, RETRY }

suspend fun uploadOneBatch(
    outbox: OutboxStore,
    api: EventUploadApi,
    batchSize: Int = MAX_BATCH_SIZE,
): UploadResult {
    val selected = try {
        outbox.ready(batchSize.coerceIn(1, MAX_BATCH_SIZE))
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        return UploadResult.RETRY
    }
    if (selected.isEmpty()) return UploadResult.SUCCESS
    val accepted = try {
        api.upload(selected)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        return UploadResult.RETRY
    }
    val acknowledged = selected.map { it.idempotencyKey }.filter(accepted::contains)
    if (acknowledged.isNotEmpty()) outbox.acknowledge(acknowledged)
    return if (acknowledged.size == selected.size) UploadResult.SUCCESS else UploadResult.RETRY
}

class RoomOutboxStore(
    private val dao: CaptureDao,
    private val cipher: PayloadCipher,
) : OutboxStore {
    override suspend fun ready(limit: Int): List<UploadEvent> =
        dao.readyForUpload(limit).map { entity ->
            val payload = cipher.decrypt(entity)
            UploadEvent(
                idempotencyKey = entity.idempotencyKey,
                sourceChannelKey = requireNotNull(entity.sourceChannelKey) {
                    "READY event must have a source channel key"
                },
                captureMethod = entity.captureMethod,
                occurredAt = entity.occurredAt,
                adapterVersion = entity.adapterVersion,
                senderLabel = payload.senderLabel,
                normalizedText = payload.normalizedText,
            )
        }

    override suspend fun acknowledge(ids: List<String>) = dao.deleteAcknowledged(ids)
}

class RetrofitEventUploadApi(private val api: ApiService) : EventUploadApi {
    override suspend fun upload(events: List<UploadEvent>): Set<String> {
        if (events.isEmpty()) return emptySet()
        val response = api.uploadBatch(
            eventBatchRequestKey(events),
            NotificationBatchIn(
                events.map { event ->
                    NotificationBatchItem(
                        adapterVersion = event.adapterVersion,
                        captureMethod = CaptureMethod.valueOf(event.captureMethod),
                        clientEventKey = UUID.fromString(event.idempotencyKey),
                        normalizedText = event.normalizedText,
                        occurredAt = OffsetDateTime.parse(event.occurredAt),
                        sourceChannelKey = UUID.fromString(event.sourceChannelKey),
                        senderLabel = event.senderLabel,
                    )
                },
            ),
        )
        return response.results.indices.mapNotNull { events.getOrNull(it)?.idempotencyKey }.toSet()
    }
}

internal fun eventBatchRequestKey(events: List<UploadEvent>): String {
    require(events.isNotEmpty())
    val membership = events.joinToString("\u001f") { it.idempotencyKey }
    val bytes = MessageDigest.getInstance("SHA-256")
        .digest(membership.toByteArray(StandardCharsets.UTF_8))
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x70).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val buffer = ByteBuffer.wrap(bytes)
    return UUID(buffer.long, buffer.long).toString()
}

data class EventSyncDependencies(val outbox: OutboxStore, val api: EventUploadApi)

object EventSyncRuntime {
    @Volatile
    var dependencies: EventSyncDependencies? = null
}

class EventSyncWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val dependencies = EventSyncRuntime.dependencies ?: return Result.retry()
        return when (uploadOneBatch(dependencies.outbox, dependencies.api)) {
            UploadResult.SUCCESS -> Result.success()
            UploadResult.RETRY -> Result.retry()
        }
    }
}

fun enqueueEventUpload(context: Context) {
    val request = OneTimeWorkRequestBuilder<EventSyncWorker>()
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
        )
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
        EVENT_UPLOAD_WORK,
        ExistingWorkPolicy.KEEP,
        request,
    )
}

private const val EVENT_UPLOAD_WORK = "event-upload"
private const val MAX_BATCH_SIZE = 100
