package io.campusflow.app.capture.projection

import com.google.common.truth.Truth.assertThat
import io.campusflow.app.capture.BindingState
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ProjectionSessionTest {
    @Test
    fun lockOrFiveMinuteIdleStopsSession() {
        val session = ProjectionSession(nowMs = { 0L })
        session.start(consentTokenId = "one-shot")
        assertThat(session.onIdle(nowMs = 300_001L))
            .isEqualTo(SessionAction.STOP_AND_DELETE_FRAMES)
    }

    @Test
    fun consentTokenCannotBeReused() {
        val session = ProjectionSession(nowMs = { 0L })
        session.start("one-shot")
        session.stop()
        assertThat(runCatching { session.start("one-shot") }.isFailure).isTrue()
    }

    @Test
    fun threeBlackOrStaticFramesStopAndClear() {
        val guard = ProtectedContentGuard()
        assertThat(guard.observe(FrameSignal.BLACK)).isEqualTo(SessionAction.KEEP_RUNNING)
        assertThat(guard.observe(FrameSignal.STATIC)).isEqualTo(SessionAction.KEEP_RUNNING)
        assertThat(guard.observe(FrameSignal.BLACK)).isEqualTo(SessionAction.STOP_AND_DELETE_FRAMES)
    }

    @Test
    fun normalizedDuplicateOcrTextIsDropped() {
        val deduplicator = OcrDeduplicator()
        assertThat(deduplicator.accept(" 请于 8月28日 登记 ")).isTrue()
        assertThat(deduplicator.accept("请于 8月28日 登记")).isFalse()
    }

    @Test
    fun projectionRegionAdapterRequiresAnExactAppVersion() {
        val adapter = VersionedProjectionRegionAdapter(
            packageName = "com.tencent.mm",
            supportedVersions = setOf("8.0.60"),
            cropper = ProjectionRegionAdapter { it },
        )
        val registry = ProjectionRegionAdapterRegistry(listOf(adapter))

        assertThat(registry.find("com.tencent.mm", "8.0.60")).isSameInstanceAs(adapter)
        assertThat(registry.find("com.tencent.mm", "8.0.61")).isNull()
    }

    @Test
    fun productionDingTalk83RegionMatchesSampledMessageListBounds() {
        val registry = campusProjectionRegionAdapterRegistry()

        assertThat(registry.find("com.alibaba.android.rimet", "8.3.0")).isNotNull()
        assertThat(registry.find("com.alibaba.android.rimet", "8.3.1")).isNull()
        assertThat(dingTalk83CropBounds(width = 1220, height = 2712))
            .isEqualTo(ProjectionCropBounds(left = 0, top = 248, right = 1220, bottom = 2340))
    }

    @Test
    fun stoppedGenerationRejectsLateOcrDelivery() {
        val gate = ProjectionDeliveryGate()
        val generation = gate.start()
        assertThat(gate.accepts(generation)).isTrue()

        gate.stop()

        assertThat(gate.accepts(generation)).isFalse()
    }

    @Test
    fun stoppedGenerationNeverInvokesSuspendableTextDelivery() = runTest {
        val gate = ProjectionDeliveryGate()
        val delivery = ProjectionTextDelivery(gate)
        val generation = gate.start()
        gate.stop()
        var delivered = false

        delivery.deliver(generation, listOf("late")) { delivered = true }

        assertThat(delivered).isFalse()
    }

    @Test
    fun projectionCaptureKeepsTheActiveBindingIdentity() {
        val candidate = projectionCandidate()
        val target = requireActiveProjectionTarget(
            candidate,
            projectionBinding(BindingState.ACTIVE.name),
        )

        val draft = ProjectionCapturedText(target, "请于8月28日前登记")
            .toPendingCaptureDraft("event-1", "2026-08-24T12:00:00+08:00")

        assertThat(target.sourceChannelKey).isEqualTo("source-1")
        assertThat(draft.candidate.candidateId).isEqualTo("candidate-1")
        assertThat(draft.event.captureMethod).isEqualTo("SCREEN_OCR")
        assertThat(
            runCatching {
                requireActiveProjectionTarget(
                    candidate,
                    projectionBinding(BindingState.STALE_AFTER_APP_UPGRADE.name),
                )
            }.isFailure,
        ).isTrue()
    }

    @Test
    fun targetVisibilityAllowsOnlyAStartupTransitionWindow() {
        var now = 0L
        val gate = ProjectionVisibilityGate(nowMs = { now })
        gate.start()

        now = 1_500L
        assertThat(gate.shouldStop(targetVisible = false)).isFalse()
        now = 2_501L
        assertThat(gate.shouldStop(targetVisible = false)).isTrue()
        assertThat(gate.shouldStop(targetVisible = true)).isFalse()
    }
}

private fun projectionCandidate() = ChannelCandidateEntity(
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

private fun projectionBinding(state: String) = ChannelBindingEntity(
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
