package io.campusflow.app.feature

import com.google.common.truth.Truth.assertThat
import io.campusflow.app.AppScreen
import io.campusflow.app.correctionsFor
import io.campusflow.app.initialAppScreen
import io.campusflow.app.serviceBackDestination
import io.campusflow.app.restoreProjectionCaptureRequest
import io.campusflow.app.projectionPreparationNeedsRestore
import io.campusflow.app.shouldRestoreSession
import io.campusflow.app.feature.auth.AuthRules
import io.campusflow.app.feature.auth.AuthViewModel
import io.campusflow.app.feature.auth.ProfileSetup
import io.campusflow.app.feature.auth.RecoveryCodes
import io.campusflow.app.feature.auth.ServiceSetup
import io.campusflow.app.core.agent.LocalAgentPhase
import io.campusflow.app.core.agent.LocalAgentRuntimeState
import io.campusflow.app.feature.home.HomeDestination
import io.campusflow.app.feature.home.agentStateLabel
import io.campusflow.app.feature.home.destinationTitle
import io.campusflow.app.feature.home.pendingAnalysisLabel
import io.campusflow.app.feature.home.taskStatusLabel
import io.campusflow.app.feature.settings.validAgentSettings
import io.campusflow.app.feature.settings.validModelFetch
import io.campusflow.app.feature.sources.validConversationIdentifier
import io.campusflow.app.feature.tasks.applicabilityLabel
import io.campusflow.app.feature.tasks.confidenceLabel
import io.campusflow.app.feature.tasks.relationLabel
import io.campusflow.app.feature.today.TaskListItem
import io.campusflow.app.feature.today.groupTasks
import java.time.OffsetDateTime
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class UiRulesTest {
    @Test
    fun localWorkSurfaceUsesStableDestinationsAndLabels() {
        assertThat(destinationTitle(HomeDestination.TODAY)).isEqualTo("今日")
        assertThat(destinationTitle(HomeDestination.SOURCES)).isEqualTo("来源")
        assertThat(destinationTitle(HomeDestination.SETTINGS)).isEqualTo("设置")
        assertThat(agentStateLabel(LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED)))
            .isEqualTo("待配置")
        assertThat(agentStateLabel(LocalAgentRuntimeState(LocalAgentPhase.ANALYZING)))
            .isEqualTo("解析中")
        assertThat(agentStateLabel(LocalAgentRuntimeState(LocalAgentPhase.READY)))
            .isEqualTo("运行中")
        assertThat(agentStateLabel(LocalAgentRuntimeState(LocalAgentPhase.ERROR, "失败")))
            .isEqualTo("需处理")
        assertThat(taskStatusLabel("WAITING_CONTEXT")).isEqualTo("待补信息")
        assertThat(taskStatusLabel("NEEDS_USER_REVIEW")).isEqualTo("待确认")
        assertThat(taskStatusLabel("APPLICABILITY_CHECKED")).isEqualTo("已整理")
        assertThat(pendingAnalysisLabel(0)).isEqualTo("已处理")
        assertThat(pendingAnalysisLabel(3)).isEqualTo("3 条待解析")
    }

    @Test
    fun agentSettingsRequireHttpsModelAndAnAvailableKey() {
        assertThat(
            validAgentSettings(
                baseUrl = "https://api.openai.com/v1/",
                model = "gpt-5-mini",
                typedApiKey = "key",
                hasStoredApiKey = false,
            ),
        ).isTrue()
        assertThat(
            validAgentSettings("http://api.example/v1/", "model", "key", false),
        ).isFalse()
        assertThat(validAgentSettings("https://api.example/v1/", "", "key", false))
            .isFalse()
        assertThat(validAgentSettings("https://api.example/v1/", "model", "", false))
            .isFalse()
        assertThat(validAgentSettings("https://api.example/v1/", "model", "", true))
            .isTrue()
    }

    @Test
    fun serviceBackReturnsToLocalHome() {
        assertThat(serviceBackDestination()).isEqualTo(AppScreen.HOME)
    }

    @Test
    fun modelFetchRequiresHttpsAndAnAvailableKey() {
        assertThat(validModelFetch("https://api.example/v1/", "typed-key", false)).isTrue()
        assertThat(validModelFetch("https://api.example/v1/", "", true)).isTrue()
        assertThat(validModelFetch("https://api.example/v1/", "", false)).isFalse()
        assertThat(validModelFetch("http://api.example/v1/", "typed-key", false)).isFalse()
    }

    @Test
    fun blankConversationIdentifierCannotBeAdded() {
        assertThat(validConversationIdentifier("班级通知群")).isTrue()
        assertThat(validConversationIdentifier(" \t\n ")).isFalse()
    }

    @Test
    fun taskDetailUsesReadableAnalysisLabels() {
        assertThat(applicabilityLabel("RELEVANT")).isEqualTo("与我有关")
        assertThat(applicabilityLabel("UNKNOWN")).isEqualTo("待确认")
        assertThat(relationLabel("CORRECTION")).isEqualTo("更正通知")
        assertThat(relationLabel(null)).isNull()
        assertThat(confidenceLabel(0.876)).isEqualTo("88%")
        assertThat(confidenceLabel(null)).isNull()
    }

    @Test
    fun localHomeIsFirstScreenUntilAServiceIsConfigured() {
        assertThat(initialAppScreen(null, ServiceSetup())).isEqualTo(AppScreen.HOME)
        assertThat(initialAppScreen("https://campus.example.edu/", ServiceSetup()))
            .isEqualTo(AppScreen.AUTH)
        assertThat(
            initialAppScreen(
                "https://campus.example.edu/",
                RecoveryCodes((1..8).map { "code-$it" }),
            ),
        ).isEqualTo(AppScreen.RECOVERY_CODES)
    }

    @Test
    fun correctActionCarriesARealTitleCorrection() {
        val corrections = correctionsFor(
            io.campusflow.app.feature.tasks.ReviewUiAction.CORRECT,
            "新的任务标题",
        )

        assertThat(corrections).hasSize(1)
        assertThat(corrections.single().path).isEqualTo("title")
        assertThat(corrections.single().value?.jsonPrimitive?.content)
            .isEqualTo("新的任务标题")
    }

    @Test
    fun recoveryCodesStayInViewModelUntilServerConfirmationThenAreCleared() {
        val viewModel = AuthViewModel()
        val codes = (1..8).map { "code-$it" }

        viewModel.showRecoveryCodes(codes)
        assertThat((viewModel.state as RecoveryCodes).codes).containsExactlyElementsIn(codes)

        viewModel.clearRecoveryCodesAfterConfirmation()
        assertThat(viewModel.state).isInstanceOf(ProfileSetup::class.java)
    }

    @Test
    fun recoveryCodeScreenIsNeverOverwrittenByAutomaticSessionRestore() {
        val viewModel = AuthViewModel()
        viewModel.showRecoveryCodes((1..8).map { "code-$it" })

        assertThat(shouldRestoreSession(viewModel.state)).isFalse()
    }

    @Test
    fun authAcceptsOnlyHttpsAndCompleteProfile() {
        assertThat(AuthRules.validBaseUrl("https://campus.example.edu/")).isTrue()
        assertThat(AuthRules.validBaseUrl("http://campus.example.edu/")).isFalse()
        assertThat(AuthRules.validPassword("123456789012")).isTrue()
        assertThat(AuthRules.validProfile("计算机学院", "2023级", "软件工程", "1班")).isTrue()
        assertThat(AuthRules.allowedModelFields)
            .containsExactly("message_text", "college", "grade", "major", "class_name")
    }

    @Test
    fun tasksAreGroupedForReview() {
        val now = OffsetDateTime.parse("2026-08-24T12:00:00+08:00")
        val groups = groupTasks(
            listOf(
                TaskListItem("1", "审核", "WAITING_REVIEW", null, 1),
                TaskListItem("2", "补充", "WAITING_CONTEXT", null, 1),
                TaskListItem("3", "临期", "WAITING_REVIEW", "2026-08-25T12:00:00+08:00", 1),
                TaskListItem("4", "完成", "APPLICABILITY_CHECKED", null, 2),
            ),
            now,
        )

        assertThat(groups.waitingReview.map { it.id }).containsExactly("1")
        assertThat(groups.waitingContext.map { it.id }).containsExactly("2")
        assertThat(groups.nearDeadline.map { it.id }).containsExactly("3")
        assertThat(groups.confirmed.map { it.id }).containsExactly("4")
    }

    @Test
    fun projectionRequestCanBeRestoredAfterActivityRecreation() {
        val request = restoreProjectionCaptureRequest("source-1", "com.tencent.mm")

        assertThat(request).isNotNull()
        assertThat(request!!.sourceChannelKey).isEqualTo("source-1")
        assertThat(request.packageName).isEqualTo("com.tencent.mm")
        assertThat(restoreProjectionCaptureRequest("source-1", null)).isNull()
        assertThat(projectionPreparationNeedsRestore(null, request)).isTrue()
        assertThat(projectionPreparationNeedsRestore("source-1", request)).isFalse()
        assertThat(
            runCatching { projectionPreparationNeedsRestore("source-2", request) }.isFailure,
        ).isTrue()
    }
}
