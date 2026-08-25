package io.campusflow.app.feature.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.campusflow.app.feature.home.taskStatusLabel

data class TaskEvidenceUi(val excerpt: String, val occurredAt: String)
data class TaskDetailUi(
    val id: String,
    val title: String,
    val status: String,
    val applicability: String?,
    val deadlineOriginal: String?,
    val deadline: String?,
    val missingFields: List<String>,
    val versionHistory: List<Int>,
    val currentVersion: Int,
    val evidence: List<TaskEvidenceUi>,
    val category: String? = null,
    val action: String? = null,
    val applicabilityReason: String? = null,
    val requiredMaterials: List<String> = emptyList(),
    val submissionUrl: String? = null,
    val relation: String? = null,
    val confidence: Double? = null,
)

enum class ReviewUiAction { CONFIRM, CORRECT, MARK_IRRELEVANT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailScreen(
    task: TaskDetailUi,
    versionConflict: Boolean = false,
    onReview: (ReviewUiAction, Int, String?) -> Unit,
    onReload: () -> Unit = {},
    onBack: () -> Unit = {},
    onOpenSubmission: (String) -> Unit = {},
) {
    var correctedTitle by remember(task.id, task.currentVersion) { mutableStateOf(task.title) }
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("任务详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(contentPadding)
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(task.title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        taskStatusLabel(task.status),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    task.action?.takeIf(String::isNotBlank)?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            DetailSection("任务信息") {
                task.category?.takeIf(String::isNotBlank)?.let { DetailLine("分类", it) }
                relationLabel(task.relation)?.let { DetailLine("通知类型", it) }
                applicabilityLabel(task.applicability)?.let { DetailLine("适用性", it) }
                task.applicabilityReason?.takeIf(String::isNotBlank)?.let {
                    DetailLine("判断依据", it)
                }
                confidenceLabel(task.confidence)?.let { DetailLine("可信度", it) }
                task.deadlineOriginal?.takeIf(String::isNotBlank)?.let {
                    DetailLine("截止原文", it)
                }
                task.deadline?.takeIf(String::isNotBlank)?.let { DetailLine("标准时间", it) }
            }

            if (task.requiredMaterials.isNotEmpty() || task.submissionUrl != null) {
                DetailSection("办理准备") {
                    task.requiredMaterials.forEach { material -> DetailLine("材料", material) }
                    task.submissionUrl?.takeIf(String::isNotBlank)?.let { url ->
                        FilledTonalButton(
                            onClick = { onOpenSubmission(url) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Outlined.Link, contentDescription = null)
                            Text("打开提交入口", modifier = Modifier.padding(start = 7.dp))
                        }
                    }
                }
            }

            if (task.missingFields.isNotEmpty()) {
                DetailSection("待补信息") {
                    task.missingFields.forEach { DetailLine("缺少", it) }
                }
            }

            DetailSection("原文证据") {
                if (task.evidence.isEmpty()) {
                    Text("暂无证据", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    task.evidence.forEach { evidence ->
                        Text(evidence.excerpt, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            evidence.occurredAt,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Text(
                "当前版本 ${task.currentVersion}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (versionConflict) {
                Text("任务版本已更新", color = MaterialTheme.colorScheme.error)
                Button(onClick = onReload, modifier = Modifier.fillMaxWidth()) {
                    Text("重新加载")
                }
            } else {
                OutlinedTextField(
                    value = correctedTitle,
                    onValueChange = { correctedTitle = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("纠正后的任务标题") },
                )
                Button(
                    onClick = { onReview(ReviewUiAction.CONFIRM, task.currentVersion, null) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null)
                    Text("确认任务", modifier = Modifier.padding(start = 7.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            onReview(ReviewUiAction.CORRECT, task.currentVersion, correctedTitle)
                        },
                        enabled = correctedTitle.isNotBlank() && correctedTitle.trim() != task.title,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Edit, contentDescription = null)
                        Text("纠正", modifier = Modifier.padding(start = 7.dp))
                    }
                    OutlinedButton(
                        onClick = {
                            onReview(ReviewUiAction.MARK_IRRELEVANT, task.currentVersion, null)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Block, contentDescription = null)
                        Text("与我无关", modifier = Modifier.padding(start = 7.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        HorizontalDivider()
        content()
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
}
