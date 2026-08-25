package io.campusflow.app.capture.accessibility

import android.app.NotificationManager
import com.google.common.truth.Truth.assertThat
import io.campusflow.app.capture.BindingState
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import java.io.File
import org.junit.Test

class ReadOnlyCaptureContractTest {
    @Test
    fun frozenWechatAdapterParsesActualAndroidNodeClassesAndViewIds() {
        val capture = WechatUiAdapter().parse(actualWechatGroupRoot())

        assertThat(capture).isNotNull()
        assertThat(capture!!.conversationLabel).isEqualTo("2023级通知群")
        assertThat(capture.messages).containsExactly(
            VisibleMessage("辅导员", "请于8月28日前登记"),
        )
    }

    @Test
    fun frozenDingTalkAdapterUsesSampled83ChatIdsAndRejectsDirectChats() {
        val adapter = DingTalkUiAdapter()
        val capture = adapter.parse(actualDingTalkGroupRoot())

        assertThat(capture).isNotNull()
        assertThat(capture!!.conversationLabel).isEqualTo("2023级通知群")
        assertThat(capture.messages).containsExactly(
            VisibleMessage(null, "请于8月28日前登记"),
        )
        assertThat(adapter.parse(actualDingTalkGroupRoot("联系人"))).isNull()
        assertThat(UiAdapterRegistry(listOf(adapter)).find(adapter.packageName, "8.3.0"))
            .isSameInstanceAs(adapter)
        assertThat(UiAdapterRegistry(listOf(adapter)).find(adapter.packageName, "8.3.1")).isNull()
        assertThat(adapter.adapterVersion).isEqualTo("dingtalk-ui-v2")
    }

    @Test
    fun explicitCoordinatorSessionStartsAndStopsWithoutInteractionApis() {
        var started = 0
        var stopped = 0
        val controller = AccessibilitySessionController(nowMs = { 0L })
        val coordinator = AccessibilityCaptureCoordinator(
            controller = controller,
            onStarted = { started += 1 },
            onStopped = { stopped += 1 },
        )

        coordinator.start("com.tencent.mm", "8.0.60", "2023级通知群")
        assertThat(controller.activeSession()).isNotNull()
        assertThat(started).isEqualTo(1)

        coordinator.stop()
        assertThat(controller.activeSession()).isNull()
        assertThat(stopped).isEqualTo(1)
    }

    @Test
    fun runtimeBridgeForwardsBoundMessagesOncePerSession() {
        val controller = AccessibilitySessionController(nowMs = { 0L })
        controller.start(
            AccessibilityCaptureTarget(
                candidateId = "candidate-1",
                packageName = "com.tencent.mm",
                appVersion = "8.0.60",
                adapterVersion = "wechat-ui-v1",
                conversationLabel = "2023级通知群",
                reliability = "HIGH",
                stableSignals = listOf("shortcut_id=group-1"),
            ),
        )
        val forwarded = mutableListOf<AccessibilityCapturedMessage>()
        val bridge = AccessibilityEventBridge(controller, forwarded::add)
        val capture = UiCapture(
            "GROUP_CHAT",
            "2023级通知群",
            listOf(VisibleMessage("辅导员", "请于8月28日前登记")),
            "HIGH",
        )

        bridge.accept(capture)
        bridge.accept(capture)

        assertThat(forwarded).hasSize(1)
        assertThat(forwarded.single().target.candidateId).isEqualTo("candidate-1")
        assertThat(forwarded.single().text).isEqualTo("请于8月28日前登记")
    }

    @Test
    fun productionTargetRequiresAnActiveMatchingBinding() {
        val candidate = captureCandidate()
        val activeBinding = captureBinding(state = BindingState.ACTIVE.name)

        val target = requireActiveAccessibilityTarget(candidate, activeBinding)

        assertThat(target.candidateId).isEqualTo(candidate.candidateId)
        assertThat(target.conversationLabel).isEqualTo(candidate.displayName)
        assertThat(target.stableSignals).containsExactly("shortcut_id=group-1")
        assertThat(
            runCatching {
                requireActiveAccessibilityTarget(
                    candidate,
                    activeBinding.copy(state = BindingState.STALE_AFTER_APP_UPGRADE.name),
                )
            }.isFailure,
        ).isTrue()
    }

    @Test
    fun capturedAccessibilityMessageKeepsTheBoundCandidateIdentity() {
        val message = AccessibilityCapturedMessage(
            target = requireActiveAccessibilityTarget(
                captureCandidate(),
                captureBinding(state = BindingState.ACTIVE.name),
            ),
            sender = "辅导员",
            text = "请于8月28日前登记",
        )

        val draft = message.toPendingCaptureDraft(
            eventId = "event-1",
            occurredAt = "2026-08-24T12:00:00+08:00",
        )

        assertThat(draft.candidate.candidateId).isEqualTo("candidate-1")
        assertThat(draft.candidate.adapterVersion).isEqualTo("wechat-notification-v1")
        assertThat(draft.event.captureMethod).isEqualTo("ACCESSIBILITY")
        assertThat(draft.event.normalizedText).isEqualTo("请于8月28日前登记")
    }

    @Test
    fun serviceContainsNoInteractionApi() {
        val source = File(
            "src/main/java/io/campusflow/app/capture/accessibility/ReadOnlyCaptureService.kt",
        ).readText()
        assertThat(source).doesNotContain("performAction(")
        assertThat(source).doesNotContain("dispatchGesture(")
        assertThat(source).doesNotContain("performGlobalAction(")
    }

    @Test
    fun unboundOrAmbiguousGroupProducesNoSinkCall() {
        val sink = RecordingVisibleMessageSink()
        val controller = AccessibilitySessionController(nowMs = { 0L })
        controller.start(
            packageName = "com.tencent.mm",
            appVersion = "8.0.60",
            boundConversationLabel = "另一个群",
        )
        val processor = VisibleCaptureProcessor(
            controller,
            UiAdapterRegistry(listOf(WechatUiAdapter())),
            sink,
        )

        processor.handle(
            packageName = "com.tencent.mm",
            root = groupRoot("2023级通知群", editable = false),
        )

        assertThat(sink.accepted).isEmpty()
    }

    @Test
    fun editableOrUnsupportedScreensAreRejected() {
        val adapter = WechatUiAdapter()
        assertThat(adapter.parse(groupRoot("2023级通知群", editable = true))).isNull()
        assertThat(UiAdapterRegistry(listOf(adapter)).find("com.tencent.mm", "99.0.0")).isNull()
    }

    @Test
    fun processorReadsNodesOnlyForTheExplicitSessionTarget() {
        val controller = AccessibilitySessionController(nowMs = { 0L })
        val processor = VisibleCaptureProcessor(
            controller,
            UiAdapterRegistry(listOf(WechatUiAdapter())),
            RecordingVisibleMessageSink(),
        )
        controller.start("com.tencent.mm", "8.0.60", "2023级通知群")

        assertThat(processor.acceptsPackage("com.tencent.mm")).isTrue()
        assertThat(processor.acceptsPackage("com.example.other")).isFalse()
        controller.stop()
        assertThat(processor.acceptsPackage("com.tencent.mm")).isFalse()
    }

    @Test
    fun accessibilityServiceAndVisibleNotificationAreCapturePreconditions() {
        val enabled = "com.example/.OtherService:io.campusflow.app/.capture.accessibility.ReadOnlyCaptureService"

        assertThat(
            containsEnabledAccessibilityService(
                enabled,
                "io.campusflow.app/.capture.accessibility.ReadOnlyCaptureService",
            ),
        ).isTrue()
        assertThat(
            containsEnabledAccessibilityService(enabled, "io.campusflow.app/.MissingService"),
        ).isFalse()
        assertThat(
            notificationCanStayVisible(
                appNotificationsEnabled = true,
                channelImportance = NotificationManager.IMPORTANCE_LOW,
            ),
        ).isTrue()
        assertThat(
            notificationCanStayVisible(
                appNotificationsEnabled = false,
                channelImportance = NotificationManager.IMPORTANCE_LOW,
            ),
        ).isFalse()
        assertThat(
            notificationCanStayVisible(
                appNotificationsEnabled = true,
                channelImportance = NotificationManager.IMPORTANCE_NONE,
            ),
        ).isFalse()
    }
}

private fun captureCandidate() = ChannelCandidateEntity(
    candidateId = "candidate-1",
    candidateFingerprint = "fingerprint-1",
    appPackage = "com.tencent.mm",
    displayName = "2023级通知群",
    appVersion = "8.0.60",
    adapterVersion = "wechat-notification-v1",
    reliability = "MEDIUM",
    stableSignalsJson = "[\"shortcut_id=group-1\"]",
    titleOnly = false,
    sameNameCount = 1,
    appVersionChanged = false,
    firstSeenAt = "2026-08-24T10:00:00+08:00",
    lastSeenAt = "2026-08-24T11:00:00+08:00",
)

private fun captureBinding(state: String) = ChannelBindingEntity(
    candidateId = "candidate-1",
    sourceChannelKey = "source-1",
    registrationRequestKey = "request-1",
    state = state,
    appPackage = "com.tencent.mm",
    displayName = "2023级通知群",
    reliability = "MEDIUM",
    adapterVersion = "wechat-notification-v1",
    sourceAppVersion = "8.0.60",
    boundAt = "2026-08-24T11:30:00+08:00",
)

private class RecordingVisibleMessageSink : VisibleMessageSink {
    val accepted = mutableListOf<UiCapture>()
    override fun accept(capture: UiCapture) {
        accepted += capture
    }
}

private fun groupRoot(label: String, editable: Boolean) = ReadOnlyNode(
    className = "GROUP_CHAT",
    text = null,
    contentDescription = null,
    editable = false,
    children = listOf(
        ReadOnlyNode("conversation_label", label, null, false, emptyList()),
        ReadOnlyNode("sender", "辅导员", null, false, emptyList()),
        ReadOnlyNode("message", "请于8月28日前登记", null, editable, emptyList()),
    ),
)

private fun actualWechatGroupRoot() = ReadOnlyNode(
    className = "android.widget.FrameLayout",
    text = null,
    contentDescription = null,
    editable = false,
    viewIdResourceName = "com.tencent.mm:id/chatting_root",
    children = listOf(
        ReadOnlyNode(
            className = "android.widget.TextView",
            text = "2023级通知群 (38)",
            contentDescription = null,
            editable = false,
            viewIdResourceName = "com.tencent.mm:id/chatting_title",
            children = emptyList(),
        ),
        ReadOnlyNode(
            className = "android.widget.TextView",
            text = "辅导员: 请于8月28日前登记",
            contentDescription = null,
            editable = false,
            viewIdResourceName = "com.tencent.mm:id/chatting_content",
            children = emptyList(),
        ),
    ),
)

private fun actualDingTalkGroupRoot(title: String = "2023级通知群 (38)") = ReadOnlyNode(
    className = "android.widget.FrameLayout",
    text = null,
    contentDescription = null,
    editable = false,
    viewIdResourceName = "com.alibaba.android.rimet:id/all_view",
    children = listOf(
        ReadOnlyNode(
            className = "android.widget.TextView",
            text = title,
            contentDescription = null,
            editable = false,
            viewIdResourceName = "com.alibaba.android.rimet:id/tv_title",
            children = emptyList(),
        ),
        ReadOnlyNode(
            className = "android.widget.ListView",
            text = null,
            contentDescription = null,
            editable = false,
            viewIdResourceName = "com.alibaba.android.rimet:id/list_view",
            children = listOf(
                ReadOnlyNode(
                    className = "android.widget.TextView",
                    text = "请于8月28日前登记",
                    contentDescription = null,
                    editable = false,
                    viewIdResourceName = "com.alibaba.android.rimet:id/chatting_content_tv",
                    children = emptyList(),
                ),
            ),
        ),
    ),
)
