package io.campusflow.app.core.sync

import com.google.common.truth.Truth.assertThat
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Test

class EventSyncWorkerTest {
    @Test
    fun batchRequestKeyChangesWhenMembershipChangesAndIsStableForRetry() {
        val original = listOf(event("a"), event("b"))
        val expanded = listOf(event("a"), event("b"), event("c"))

        assertThat(eventBatchRequestKey(original)).isEqualTo(eventBatchRequestKey(original))
        assertThat(eventBatchRequestKey(expanded)).isNotEqualTo(eventBatchRequestKey(original))
        assertThat(UUID.fromString(eventBatchRequestKey(original)).version()).isEqualTo(7)
    }

    @Test
    fun partialBatchAcknowledgementDeletesOnlyAcceptedRows() = runTest {
        val dao = FakeOutboxStore(listOf(event("a"), event("b")))
        val api = FakeEventApi(acceptedIds = setOf("a"))

        val result = uploadOneBatch(dao, api, batchSize = 100)

        assertThat(result).isEqualTo(UploadResult.RETRY)
        assertThat(dao.remainingIds()).containsExactly("b")
    }
}

private fun event(id: String) = UploadEvent(
    idempotencyKey = id,
    sourceChannelKey = "source",
    captureMethod = "NOTIFICATION",
    occurredAt = "2026-08-24T12:00:00+08:00",
    adapterVersion = "wechat-notification-v1",
    senderLabel = "辅导员",
    normalizedText = "请完成登记",
)

private class FakeOutboxStore(events: List<UploadEvent>) : OutboxStore {
    private val rows = events.associateBy { it.idempotencyKey }.toMutableMap()

    override suspend fun ready(limit: Int): List<UploadEvent> = rows.values.take(limit)

    override suspend fun acknowledge(ids: List<String>) {
        ids.forEach(rows::remove)
    }

    fun remainingIds(): Set<String> = rows.keys
}

private class FakeEventApi(private val acceptedIds: Set<String>) : EventUploadApi {
    override suspend fun upload(events: List<UploadEvent>): Set<String> = acceptedIds
}
