package io.campusflow.app.capture.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.campusflow.app.capture.BindingState
import io.campusflow.app.capture.CapturedEventDraft
import io.campusflow.app.capture.ChannelCandidate
import io.campusflow.app.capture.PendingCaptureDraft
import io.campusflow.app.capture.Reliability
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

fun containsEnabledAccessibilityService(rawServices: String?, expectedService: String): Boolean {
    fun canonical(component: String): String? {
        val packageName = component.substringBefore('/', missingDelimiterValue = "")
        val className = component.substringAfter('/', missingDelimiterValue = "")
        if (packageName.isBlank() || className.isBlank()) return null
        val expandedClass = if (className.startsWith('.')) packageName + className else className
        return "$packageName/$expandedClass".lowercase()
    }
    val expected = canonical(expectedService) ?: return false
    return rawServices.orEmpty().split(':').any { canonical(it) == expected }
}

data class AccessibilityCaptureSession(
    val target: AccessibilityCaptureTarget,
    val revision: Long,
    val lastActivityMs: Long,
) {
    val packageName: String get() = target.packageName
    val appVersion: String get() = target.appVersion
    val boundConversationLabel: String get() = target.conversationLabel
}

data class AccessibilityCaptureTarget(
    val candidateId: String?,
    val packageName: String,
    val appVersion: String,
    val adapterVersion: String,
    val conversationLabel: String,
    val reliability: String,
    val stableSignals: List<String>,
)

class AccessibilitySessionController(private val nowMs: () -> Long) {
    private var session: AccessibilityCaptureSession? = null
    private var revision = 0L

    @Synchronized
    fun start(packageName: String, appVersion: String, boundConversationLabel: String) {
        start(
            AccessibilityCaptureTarget(
                candidateId = null,
                packageName = packageName,
                appVersion = appVersion,
                adapterVersion = "test",
                conversationLabel = boundConversationLabel,
                reliability = "HIGH",
                stableSignals = emptyList(),
            ),
        )
    }

    @Synchronized
    fun start(target: AccessibilityCaptureTarget) {
        require(target.conversationLabel.isNotBlank())
        revision += 1
        session = AccessibilityCaptureSession(
            target,
            revision,
            nowMs(),
        )
    }

    @Synchronized
    fun activeSession(): AccessibilityCaptureSession? {
        val active = session ?: return null
        if (nowMs() - active.lastActivityMs > SESSION_TIMEOUT_MS) {
            session = null
            return null
        }
        return active
    }

    @Synchronized
    fun matchesBoundChannel(label: String?): Boolean =
        label != null && label == activeSession()?.boundConversationLabel

    @Synchronized
    fun touch() {
        session = activeSession()?.copy(lastActivityMs = nowMs())
    }

    @Synchronized
    fun stop() {
        session = null
    }
}

class AccessibilityCaptureCoordinator(
    private val controller: AccessibilitySessionController,
    private val onStarted: () -> Unit = {},
    private val onStopped: () -> Unit = {},
) {
    fun start(packageName: String, appVersion: String, boundConversationLabel: String) {
        controller.start(packageName, appVersion, boundConversationLabel)
        onStarted()
    }

    fun start(target: AccessibilityCaptureTarget) {
        controller.start(target)
        onStarted()
    }

    fun stop() {
        controller.stop()
        onStopped()
    }
}

fun interface VisibleMessageSink {
    fun accept(capture: UiCapture)
}

data class AccessibilityCapturedMessage(
    val target: AccessibilityCaptureTarget,
    val sender: String?,
    val text: String,
)

fun requireActiveAccessibilityTarget(
    candidate: ChannelCandidateEntity,
    binding: ChannelBindingEntity?,
): AccessibilityCaptureTarget {
    val active = requireNotNull(binding) { "群来源尚未绑定" }
    check(active.state == BindingState.ACTIVE.name) { "群来源绑定不是 ACTIVE 状态" }
    check(
        active.candidateId == candidate.candidateId &&
            active.appPackage == candidate.appPackage &&
            active.displayName == candidate.displayName &&
            active.sourceAppVersion == candidate.appVersion &&
            active.adapterVersion == candidate.adapterVersion,
    ) { "群来源绑定与当前候选不一致" }
    return AccessibilityCaptureTarget(
        candidateId = candidate.candidateId,
        packageName = candidate.appPackage,
        appVersion = candidate.appVersion,
        adapterVersion = candidate.adapterVersion,
        conversationLabel = candidate.displayName,
        reliability = candidate.reliability,
        stableSignals = Json.decodeFromString(candidate.stableSignalsJson),
    )
}

fun AccessibilityCapturedMessage.toPendingCaptureDraft(
    eventId: String,
    occurredAt: String,
): PendingCaptureDraft {
    val candidateId = requireNotNull(target.candidateId) { "只允许已绑定群进入补采事件" }
    return PendingCaptureDraft(
        candidate = ChannelCandidate(
            candidateId = candidateId,
            packageName = target.packageName,
            appVersion = target.appVersion,
            adapterVersion = target.adapterVersion,
            conversationLabel = target.conversationLabel,
            reliability = Reliability.valueOf(target.reliability),
            stableSignals = target.stableSignals,
        ),
        event = CapturedEventDraft(
            idempotencyKey = eventId,
            captureMethod = "ACCESSIBILITY",
            occurredAt = occurredAt,
            adapterVersion = target.adapterVersion,
            senderLabel = sender,
            normalizedText = text,
        ),
    )
}

class AccessibilityEventBridge(
    private val controller: AccessibilitySessionController,
    private val forward: (AccessibilityCapturedMessage) -> Unit,
) : VisibleMessageSink {
    private var activeRevision = -1L
    private val seen = mutableSetOf<String>()

    override fun accept(capture: UiCapture) {
        val active = controller.activeSession() ?: return
        if (capture.conversationLabel != active.boundConversationLabel) return
        if (active.revision != activeRevision) {
            activeRevision = active.revision
            seen.clear()
        }
        capture.messages.forEach { message ->
            val normalizedText = message.text.trim()
            if (normalizedText.isEmpty()) return@forEach
            val fingerprint = "${message.sender.orEmpty()}\u001f$normalizedText"
            if (seen.add(fingerprint)) {
                forward(AccessibilityCapturedMessage(active.target, message.sender, normalizedText))
            }
        }
    }
}

class VisibleCaptureProcessor(
    private val controller: AccessibilitySessionController,
    private val registry: UiAdapterRegistry,
    private val sink: VisibleMessageSink,
) {
    fun acceptsPackage(packageName: String): Boolean =
        controller.activeSession()?.packageName == packageName

    fun handle(packageName: String, root: ReadOnlyNode) {
        val active = controller.activeSession() ?: return
        if (packageName != active.packageName) return
        val adapter = registry.find(packageName, active.appVersion) ?: return
        val capture = adapter.parse(root) ?: return
        if (capture.screenKind != "GROUP_CHAT") return
        if (!controller.matchesBoundChannel(capture.conversationLabel)) return
        sink.accept(capture)
        controller.touch()
    }
}

object ReadOnlyNodeFactory {
    fun copyExcludingEditable(root: AccessibilityNodeInfo): ReadOnlyNode? {
        if (root.isEditable) return null
        val children = buildList {
            for (index in 0 until root.childCount) {
                val child = root.getChild(index) ?: continue
                copyExcludingEditable(child)?.let(::add)
            }
        }
        return ReadOnlyNode(
            className = root.className?.toString().orEmpty(),
            text = root.text?.toString(),
            contentDescription = root.contentDescription?.toString(),
            editable = false,
            children = children,
            viewIdResourceName = root.viewIdResourceName,
        )
    }
}

object ReadOnlyCaptureRuntime {
    @Volatile
    var processor: VisibleCaptureProcessor? = null

    @Volatile
    var foregroundPackageName: String? = null
}

class ReadOnlyCaptureService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        ReadOnlyCaptureRuntime.foregroundPackageName = packageName
        val processor = ReadOnlyCaptureRuntime.processor ?: return
        if (!processor.acceptsPackage(packageName)) return
        val root = rootInActiveWindow ?: return
        val snapshot = ReadOnlyNodeFactory.copyExcludingEditable(root) ?: return
        processor.handle(packageName, snapshot)
    }

    override fun onInterrupt() {
        ReadOnlyCaptureRuntime.foregroundPackageName = null
    }

    override fun onDestroy() {
        ReadOnlyCaptureRuntime.foregroundPackageName = null
        super.onDestroy()
    }
}

private const val SESSION_TIMEOUT_MS = 300_000L
