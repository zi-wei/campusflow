package io.campusflow.app.capture

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.campusflow.app.CampusFlowApp
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CaptureDao
import io.campusflow.app.core.database.CapturePayloadCipher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DingTalk83DeviceAcceptanceTest {
    @Test
    fun freshInstallCapturesLocallyBeforeServiceSetup() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as CampusFlowApp
        val container = app.container
        assertNull(container.savedBaseUrl)
        val originalWhitelist = container.conversationWhitelist.value

        val snapshot = NotificationSnapshot(
            packageName = DINGTALK_PACKAGE,
            appVersion = "8.3.0",
            title = "本机验收会话",
            text = "[1条]本机启动验收",
            publicMetadata = mapOf(
                "notification_id" to "local-first-1",
                "posted_at_ms" to "1787580060000",
            ),
        )
        val normalized = NotificationNormalizer(AdapterRegistry(listOf(DingTalkAdapter())))
            .normalize(snapshot)
        val draft = CaptureDraftFactory.create(
            snapshot = snapshot,
            normalized = normalized,
            eventId = notificationEventId(snapshot),
        )
        val candidateWasPresent = container.database.channelDao()
            .candidate(draft.candidate.candidateId) != null
        val eventWasPresent = container.database.captureDao()
            .byId(draft.event.idempotencyKey) != null

        try {
            container.saveConversationWhitelist(
                originalWhitelist.add(ConversationPlatform.DINGTALK, snapshot.title.orEmpty()),
            )
            val gate = requireNotNull(NotificationCaptureRuntime.gate)
            gate.handoff(DINGTALK_PACKAGE) { snapshot }

            withTimeout(5_000) {
                while (
                    container.database.channelDao().candidate(draft.candidate.candidateId) == null ||
                    container.database.captureDao().byId(draft.event.idempotencyKey) == null
                ) {
                    delay(50)
                }
            }
            val stored = requireNotNull(
                container.database.captureDao().byId(draft.event.idempotencyKey),
            )
            assertEquals("dingtalk-notification-v2", stored.adapterVersion)
            assertEquals(CaptureDao.STATE_HELD_UNBOUND, stored.state)
            assertFalse(stored.payloadCiphertext.containsSubsequence("本机启动验收".toByteArray()))
            assertEquals("本机启动验收", CapturePayloadCipher().decrypt(stored).normalizedText)
        } finally {
            if (!eventWasPresent) {
                container.database.captureDao().deleteAcknowledged(
                    listOf(draft.event.idempotencyKey),
                )
            }
            if (!candidateWasPresent) {
                container.database.openHelper.writableDatabase.delete(
                    "channel_candidates",
                    "candidateId = ?",
                    arrayOf(draft.candidate.candidateId),
                )
            }
            container.saveConversationWhitelist(originalWhitelist)
        }
    }

    @Test
    fun installedDingTalkShapePassesProductionAdapterAndEncryptedRoomWrite() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installedVersion = context.packageManager
            .getPackageInfo(DINGTALK_PACKAGE, 0)
            .versionName
        assertEquals("8.3.0", installedVersion)

        val snapshot = NotificationSnapshot(
            packageName = DINGTALK_PACKAGE,
            appVersion = requireNotNull(installedVersion),
            title = "验收会话",
            text = "[1条]验收消息",
            publicMetadata = mapOf(
                "notification_id" to "7",
                "posted_at_ms" to "1787580000000",
            ),
        )
        val normalized = NotificationNormalizer(AdapterRegistry(listOf(DingTalkAdapter())))
            .normalize(snapshot)
        assertEquals("验收消息", normalized.text)
        assertEquals("dingtalk-notification-v2", normalized.adapterVersion)

        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val cipher = CapturePayloadCipher()
        try {
            val draft = CaptureDraftFactory.create(
                snapshot = snapshot,
                normalized = normalized,
                eventId = notificationEventId(snapshot),
            )
            val repository = ChannelBindingRepository(
                database = database,
                cipher = cipher,
                sourceApi = SourceRegistrationApi { _, request ->
                    SourceRegistrationResponse(201, request.sourceChannelKey)
                },
            )

            repository.hold(draft.candidate, draft.event)
            repository.hold(draft.candidate, draft.event)

            val stored = database.captureDao().byId(draft.event.idempotencyKey)
            assertNotNull(stored)
            requireNotNull(stored)
            assertEquals("dingtalk-notification-v2", stored.adapterVersion)
            assertEquals(CaptureDao.STATE_HELD_UNBOUND, stored.state)
            assertFalse(stored.payloadCiphertext.containsSubsequence("验收消息".toByteArray()))
            assertEquals("验收消息", cipher.decrypt(stored).normalizedText)
        } finally {
            database.close()
        }
    }

    private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean =
        needle.isNotEmpty() && indices.any { start ->
            start + needle.size <= size && needle.indices.all { offset ->
                this[start + offset] == needle[offset]
            }
        }

    private companion object {
        const val DINGTALK_PACKAGE = "com.alibaba.android.rimet"
    }
}
