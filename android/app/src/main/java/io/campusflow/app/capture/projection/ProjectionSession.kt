package io.campusflow.app.capture.projection

import io.campusflow.app.capture.BindingState
import io.campusflow.app.capture.CapturedEventDraft
import io.campusflow.app.capture.ChannelCandidate
import io.campusflow.app.capture.PendingCaptureDraft
import io.campusflow.app.capture.Reliability
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

enum class SessionAction { KEEP_RUNNING, STOP_AND_DELETE_FRAMES }

class ProjectionSession(private val nowMs: () -> Long) {
    private val usedTokens = mutableSetOf<String>()
    private var active = false
    private var lastActivity = 0L

    fun start(consentTokenId: String) {
        check(usedTokens.add(consentTokenId)) { "MediaProjection consent token is one-shot" }
        active = true
        lastActivity = nowMs()
    }

    fun touch() {
        check(active)
        lastActivity = nowMs()
    }

    fun onIdle(nowMs: Long): SessionAction =
        if (active && nowMs - lastActivity > SESSION_TIMEOUT_MS) {
            stop()
            SessionAction.STOP_AND_DELETE_FRAMES
        } else {
            SessionAction.KEEP_RUNNING
        }

    fun onScreenLocked(): SessionAction {
        stop()
        return SessionAction.STOP_AND_DELETE_FRAMES
    }

    fun stop() {
        active = false
    }
}

enum class FrameSignal { USABLE, BLACK, STATIC }

class ProtectedContentGuard {
    private var consecutiveUnusable = 0

    fun observe(signal: FrameSignal): SessionAction {
        consecutiveUnusable = if (signal == FrameSignal.USABLE) 0 else consecutiveUnusable + 1
        return if (consecutiveUnusable >= MAX_UNUSABLE_FRAMES) {
            SessionAction.STOP_AND_DELETE_FRAMES
        } else {
            SessionAction.KEEP_RUNNING
        }
    }
}

class OcrDeduplicator {
    private val seen = mutableSetOf<String>()

    fun accept(text: String): Boolean = seen.add(text.normalizeOcrText())
}

data class VersionedProjectionRegionAdapter(
    val packageName: String,
    val supportedVersions: Set<String>,
    private val cropper: ProjectionRegionAdapter,
) : ProjectionRegionAdapter by cropper

class ProjectionRegionAdapterRegistry(
    private val adapters: List<VersionedProjectionRegionAdapter>,
) {
    fun find(packageName: String, appVersion: String): VersionedProjectionRegionAdapter? =
        adapters.singleOrNull {
            it.packageName == packageName && appVersion in it.supportedVersions
        }
}

class ProjectionDeliveryGate {
    private var generation = 0L
    private var activeGeneration: Long? = null

    @Synchronized
    fun start(): Long {
        generation += 1
        return generation.also { activeGeneration = it }
    }

    @Synchronized
    fun accepts(candidateGeneration: Long): Boolean = activeGeneration == candidateGeneration

    @Synchronized
    fun stop() {
        activeGeneration = null
        generation += 1
    }
}

class ProjectionTextDelivery(private val gate: ProjectionDeliveryGate) {
    suspend fun deliver(
        generation: Long,
        blocks: List<String>,
        sink: suspend (List<String>) -> Unit,
    ) {
        if (blocks.isNotEmpty() && gate.accepts(generation)) sink(blocks)
    }
}

class ProjectionVisibilityGate(
    private val nowMs: () -> Long,
    private val transitionWindowMs: Long = VISIBILITY_TRANSITION_MS,
) {
    private var startedAt = 0L

    fun start() {
        startedAt = nowMs()
    }

    fun shouldStop(targetVisible: Boolean): Boolean =
        !targetVisible && nowMs() - startedAt > transitionWindowMs
}

data class ProjectionCaptureTarget(
    val candidateId: String,
    val sourceChannelKey: String,
    val packageName: String,
    val appVersion: String,
    val adapterVersion: String,
    val conversationLabel: String,
    val reliability: String,
    val stableSignals: List<String>,
)

data class ProjectionCapturedText(
    val target: ProjectionCaptureTarget,
    val text: String,
)

fun requireActiveProjectionTarget(
    candidate: ChannelCandidateEntity,
    binding: ChannelBindingEntity?,
): ProjectionCaptureTarget {
    val active = requireNotNull(binding) { "群来源尚未绑定" }
    check(active.state == BindingState.ACTIVE.name) { "群来源绑定不是 ACTIVE 状态" }
    check(
        active.candidateId == candidate.candidateId &&
            active.appPackage == candidate.appPackage &&
            active.displayName == candidate.displayName &&
            active.sourceAppVersion == candidate.appVersion &&
            active.adapterVersion == candidate.adapterVersion,
    ) { "群来源绑定与当前候选不一致" }
    return ProjectionCaptureTarget(
        candidateId = candidate.candidateId,
        sourceChannelKey = active.sourceChannelKey,
        packageName = candidate.appPackage,
        appVersion = candidate.appVersion,
        adapterVersion = candidate.adapterVersion,
        conversationLabel = candidate.displayName,
        reliability = candidate.reliability,
        stableSignals = Json.decodeFromString(candidate.stableSignalsJson),
    )
}

fun ProjectionCapturedText.toPendingCaptureDraft(
    eventId: String,
    occurredAt: String,
): PendingCaptureDraft = PendingCaptureDraft(
    candidate = ChannelCandidate(
        candidateId = target.candidateId,
        packageName = target.packageName,
        appVersion = target.appVersion,
        adapterVersion = target.adapterVersion,
        conversationLabel = target.conversationLabel,
        reliability = Reliability.valueOf(target.reliability),
        stableSignals = target.stableSignals,
    ),
    event = CapturedEventDraft(
        idempotencyKey = eventId,
        captureMethod = "SCREEN_OCR",
        occurredAt = occurredAt,
        adapterVersion = target.adapterVersion,
        senderLabel = null,
        normalizedText = text.normalizeOcrText(),
    ),
)

private const val SESSION_TIMEOUT_MS = 300_000L
private const val MAX_UNUSABLE_FRAMES = 3
private const val VISIBILITY_TRANSITION_MS = 2_000L
