package io.campusflow.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.campusflow.app.feature.tasks.ReviewUiAction
import io.campusflow.app.feature.tasks.TaskDetailScreen
import io.campusflow.app.feature.tasks.TaskDetailUi
import io.campusflow.app.feature.tasks.TaskEvidenceUi
import io.campusflow.app.feature.today.TaskListItem
import io.campusflow.app.feature.today.TodayScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskReviewFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun evidenceIsVisibleBeforeConfirm() {
        var selected by mutableStateOf(false)
        var confirmed by mutableStateOf(false)
        compose.activity.setContent {
            if (!selected) {
                TodayScreen(
                    tasks = listOf(TaskListItem("task-1", "学籍信息登记", "WAITING_REVIEW", null, 1)),
                    onOpenTask = { selected = true },
                )
            } else {
                TaskDetailScreen(
                    task = TaskDetailUi(
                        id = "task-1",
                        title = "学籍信息登记",
                        status = if (confirmed) "APPLICABILITY_CHECKED" else "WAITING_REVIEW",
                        applicability = "RELEVANT",
                        deadlineOriginal = "8月28日18:00前",
                        deadline = "2026-08-28T18:00:00+08:00",
                        missingFields = emptyList(),
                        versionHistory = listOf(1),
                        currentVersion = 1,
                        evidence = listOf(TaskEvidenceUi("请于8月28日18:00前填写", "2026-08-24")),
                    ),
                    onReview = { action, _, _ ->
                        if (action == ReviewUiAction.CONFIRM) confirmed = true
                    },
                )
            }
        }
        compose.onNodeWithText("学籍信息登记").performClick()
        compose.onNodeWithText("请于8月28日18:00前填写").assertIsDisplayed()
        compose.onNodeWithText("确认任务").assertIsDisplayed().performClick()
        compose.onNodeWithText("已确认").assertIsDisplayed()
    }
}
