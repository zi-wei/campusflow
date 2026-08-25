package io.campusflow.app.capture

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.UUID
import org.junit.Test

class NotificationNormalizerTest {
    @Test
    fun unsupportedVersionIsLowReliability() {
        val result = NotificationNormalizer(AdapterRegistry(emptyList())).normalize(
            NotificationSnapshot(
                packageName = "com.tencent.mm",
                appVersion = "99.0.0",
                title = "群",
                text = "辅导员:通知",
                publicMetadata = emptyMap(),
            ),
        )

        assertThat(result.reliability).isEqualTo(Reliability.LOW)
        assertThat(result.uploadAllowed).isFalse()
        assertThat(result.senderLabel).isNull()
    }

    @Test
    fun pendingIntentIsNeverPartOfSnapshot() {
        assertThat(NotificationSnapshot::class.java.declaredFields.map { it.name })
            .doesNotContain("pendingIntent")
    }

    @Test
    fun frozenWechatVersionUsesVersionedAdapter() {
        val result = NotificationNormalizer(AdapterRegistry(listOf(WechatAdapter()))).normalize(
            NotificationSnapshot(
                packageName = "com.tencent.mm",
                appVersion = "8.0.60",
                title = "2023级通知群",
                text = "辅导员: 请于8月28日18:00前完成学籍登记",
                publicMetadata = emptyMap(),
            ),
        )

        assertThat(result.conversationLabel).isEqualTo("2023级通知群")
        assertThat(result.senderLabel).isEqualTo("辅导员")
        assertThat(result.reliability).isEqualTo(Reliability.MEDIUM)
        assertThat(result.adapterVersion).isEqualTo("wechat-notification-v1")
        assertThat(result.uploadAllowed).isTrue()
    }

    @Test
    fun frozenDingTalkVersionRemovesUnreadPrefixAndParsesChineseSenderSeparator() {
        val result = NotificationNormalizer(AdapterRegistry(listOf(DingTalkAdapter()))).normalize(
            NotificationSnapshot(
                packageName = "com.alibaba.android.rimet",
                appVersion = "8.3.0",
                title = "2023级通知群",
                text = "[1条]辅导员：?",
                publicMetadata = emptyMap(),
            ),
        )

        assertThat(result.conversationLabel).isEqualTo("2023级通知群")
        assertThat(result.senderLabel).isEqualTo("辅导员")
        assertThat(result.text).isEqualTo("?")
        assertThat(result.reliability).isEqualTo(Reliability.MEDIUM)
        assertThat(result.adapterVersion).isEqualTo("dingtalk-notification-v2")
        assertThat(result.uploadAllowed).isTrue()
    }

    @Test
    fun frozenDingTalkDirectMessageRetainsBodyAndUnknownVersionStaysUnsupported() {
        val adapter = DingTalkAdapter()
        val result = NotificationNormalizer(AdapterRegistry(listOf(adapter))).normalize(
            NotificationSnapshot(
                packageName = "com.alibaba.android.rimet",
                appVersion = "8.3.0",
                title = "联系人",
                text = "[1条]?",
                publicMetadata = emptyMap(),
            ),
        )

        assertThat(result.senderLabel).isNull()
        assertThat(result.text).isEqualTo("?")
        assertThat(AdapterRegistry(listOf(adapter)).find(adapter.packageName, "8.3.1")).isNull()
    }

    @Test
    fun notificationReplayUsesAStableContentScopedEventId() {
        val first = NotificationSnapshot(
            packageName = "com.alibaba.android.rimet",
            appVersion = "8.3.0",
            title = "会话",
            text = "[1条]第一条",
            publicMetadata = mapOf(
                "notification_id" to "7",
                "posted_at_ms" to "1787580000000",
            ),
        )

        assertThat(notificationEventId(first)).isEqualTo(notificationEventId(first.copy()))
        assertThat(notificationEventId(first))
            .isNotEqualTo(notificationEventId(first.copy(text = "[2条]第二条")))
    }

    @Test
    fun listenerReconnectReplaysCurrentlyActiveNotifications() {
        val source = File(
            "src/main/java/io/campusflow/app/capture/NotificationCaptureService.kt",
        ).readText()

        assertThat(source).contains("override fun onListenerConnected()")
        assertThat(source).contains("activeNotifications")
    }

    @Test
    fun packageFilterRunsBeforeSnapshotExtraction() {
        var extractionCalls = 0
        var enqueueCalls = 0
        val gate = NotificationCaptureGate(
            whitelist = PackageWhitelist(setOf("com.tencent.mm")),
            ingestor = DeviceCaptureIngestor { enqueueCalls += 1 },
        )

        gate.handoff("com.example.private") {
            extractionCalls += 1
            NotificationSnapshot("com.example.private", "1", null, "private", emptyMap())
        }

        assertThat(extractionCalls).isEqualTo(0)
        assertThat(enqueueCalls).isEqualTo(0)
    }

    @Test
    fun captureDraftMappingIsStableAndNeverMarksEventReady() {
        val snapshot = NotificationSnapshot(
            "com.tencent.mm",
            "8.0.60",
            "2023级通知群",
            "辅导员: 请登记",
            mapOf(
                "posted_at_ms" to "1787558400000",
                "shortcut_id" to "conversation-2023",
            ),
        )
        val normalized = NotificationNormalizer(AdapterRegistry(listOf(WechatAdapter())))
            .normalize(snapshot)
        val first = CaptureDraftFactory.create(
            snapshot,
            normalized,
            eventId = UUID.fromString("018f78c8-7517-7a0d-8ab4-3b7749f8cc13").toString(),
        )
        val second = CaptureDraftFactory.create(snapshot, normalized, eventId = "another")

        assertThat(first.candidate.candidateId).isEqualTo(second.candidate.candidateId)
        assertThat(first.candidate.titleOnly).isFalse()
        assertThat(first.event.normalizedText).isEqualTo("请登记")
        assertThat(first.event.occurredAt).isEqualTo("2026-08-24T08:00Z")
    }

    @Test
    fun sameTitleNotificationsRequireConversationScopedSignalsToAvoidCrossGroupBinding() {
        fun draft(signalKey: String?, signalValue: String?) = CaptureDraftFactory.create(
            NotificationSnapshot(
                "com.tencent.mm",
                "8.0.60",
                "同名通知群",
                "辅导员: 请登记",
                if (signalKey != null && signalValue != null) {
                    mapOf(signalKey to signalValue)
                } else {
                    emptyMap()
                },
            ),
            NormalizedNotification(
                conversationLabel = "同名通知群",
                senderLabel = "辅导员",
                text = "请登记",
                reliability = Reliability.MEDIUM,
                adapterVersion = "wechat-notification-v1",
                candidateFingerprint = "",
                uploadAllowed = true,
            ),
            eventId = UUID.randomUUID().toString(),
        )

        val firstGroup = draft("shortcut_id", "group-a")
        val secondGroup = draft("shortcut_id", "group-b")
        val taggedGroup = draft("notification_tag", "talker-123")
        val ambiguous = draft(null, null)

        assertThat(firstGroup.candidate.candidateId)
            .isNotEqualTo(secondGroup.candidate.candidateId)
        assertThat(firstGroup.candidate.sameNameCount).isEqualTo(1)
        assertThat(taggedGroup.candidate.sameNameCount).isEqualTo(1)
        assertThat(ambiguous.candidate.sameNameCount).isEqualTo(2)
    }
}
