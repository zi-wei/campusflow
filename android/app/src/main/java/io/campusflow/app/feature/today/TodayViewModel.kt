package io.campusflow.app.feature.today

import java.time.Duration
import java.time.OffsetDateTime

data class TaskListItem(
    val id: String,
    val title: String,
    val status: String,
    val deadline: String?,
    val currentVersion: Int,
    val action: String? = null,
    val materialNames: List<String> = emptyList(),
)

data class TaskGroups(
    val waitingReview: List<TaskListItem>,
    val waitingContext: List<TaskListItem>,
    val nearDeadline: List<TaskListItem>,
    val confirmed: List<TaskListItem>,
    val archived: List<TaskListItem>,
)

fun groupTasks(tasks: List<TaskListItem>, now: OffsetDateTime): TaskGroups {
    val archived = tasks.filter { it.status in ARCHIVED_STATUSES }
    val confirmed = tasks.filter { it.status in CONFIRMED_STATUSES }
    val waitingContext = tasks.filter { it.status == "WAITING_CONTEXT" }
    val nearDeadline = tasks.filter { task ->
        task !in archived && task !in confirmed && task !in waitingContext && task.deadline?.let {
            runCatching {
                val remaining = Duration.between(now, OffsetDateTime.parse(it))
                !remaining.isNegative && remaining <= Duration.ofHours(48)
            }.getOrDefault(false)
        } == true
    }
    val waitingReview = tasks - archived.toSet() - confirmed.toSet() -
        waitingContext.toSet() - nearDeadline.toSet()
    return TaskGroups(waitingReview, waitingContext, nearDeadline, confirmed, archived)
}

private val CONFIRMED_STATUSES = setOf("CONFIRMED", "APPLICABILITY_CHECKED")
private val ARCHIVED_STATUSES = setOf("IRRELEVANT", "CANCELLED")
