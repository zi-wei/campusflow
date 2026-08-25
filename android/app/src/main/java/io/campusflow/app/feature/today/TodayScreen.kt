package io.campusflow.app.feature.today

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.campusflow.app.core.agent.LocalAgentPhase
import io.campusflow.app.core.agent.LocalAgentRuntimeState
import io.campusflow.app.feature.home.agentStateLabel
import io.campusflow.app.feature.home.pendingAnalysisLabel
import io.campusflow.app.feature.home.taskStatusLabel
import io.campusflow.app.ui.CampusAmber
import io.campusflow.app.ui.CampusGreen
import io.campusflow.app.ui.CampusRed
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

@Composable
fun TodayScreen(
    tasks: List<TaskListItem>,
    onOpenTask: (String) -> Unit,
    agentState: LocalAgentRuntimeState = LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED),
    pendingCount: Int = 0,
    now: OffsetDateTime = OffsetDateTime.now(),
) {
    val groups = groupTasks(tasks, now)
    val waitingContextColor = MaterialTheme.colorScheme.secondary
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { AgentSummary(agentState, pendingCount, tasks.size) }
        if (tasks.isEmpty()) {
            item { EmptyToday() }
        } else {
            section("临近截止", groups.nearDeadline, CampusRed, onOpenTask)
            section("待确认", groups.waitingReview, CampusAmber, onOpenTask)
            section("待补信息", groups.waitingContext, waitingContextColor, onOpenTask)
            section("已整理", groups.confirmed, CampusGreen, onOpenTask)
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun AgentSummary(
    state: LocalAgentRuntimeState,
    pendingCount: Int,
    taskCount: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("校园事务", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "$taskCount 项任务 · ${pendingAnalysisLabel(pendingCount)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                )
            }
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(8.dp),
                        color = agentStateColor(state.phase),
                        shape = RoundedCornerShape(4.dp),
                    ) {}
                    Text(agentStateLabel(state), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun EmptyToday() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 96.dp, bottom = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Outlined.EventAvailable,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text("暂无待办", style = MaterialTheme.typography.titleLarge)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.section(
    title: String,
    tasks: List<TaskListItem>,
    accent: Color,
    onOpenTask: (String) -> Unit,
) {
    if (tasks.isEmpty()) return
    item(key = "header-$title") {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                tasks.size.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    items(tasks, key = { it.id }) { task ->
        TaskRow(task, accent, onOpenTask)
    }
}

@Composable
private fun TaskRow(
    task: TaskListItem,
    accent: Color,
    onOpenTask: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .clickable { onOpenTask(task.id) },
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                modifier = Modifier.width(4.dp).height(54.dp),
                color = accent,
                shape = RoundedCornerShape(2.dp),
            ) {}
            Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        task.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusLabel(taskStatusLabel(task.status), accent)
                }
                task.action?.takeIf(String::isNotBlank)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    task.deadline?.let {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Outlined.Schedule,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = accent,
                            )
                            Text(formatDeadline(it), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (task.materialNames.isNotEmpty()) {
                        Text(
                            "材料 ${task.materialNames.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusLabel(label: String, accent: Color) {
    Surface(
        color = accent.copy(alpha = 0.12f),
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun agentStateColor(phase: LocalAgentPhase): Color = when (phase) {
    LocalAgentPhase.NOT_CONFIGURED -> CampusAmber
    LocalAgentPhase.READY -> CampusGreen
    LocalAgentPhase.ANALYZING -> MaterialTheme.colorScheme.secondary
    LocalAgentPhase.ERROR -> CampusRed
}

private fun formatDeadline(value: String): String = runCatching {
    OffsetDateTime.parse(value).format(DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))
}.getOrDefault(value)
