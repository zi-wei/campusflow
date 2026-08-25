package io.campusflow.app.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.campusflow.app.core.agent.AgentConfigDraft
import io.campusflow.app.core.agent.AgentConfigSummary
import io.campusflow.app.core.agent.AgentProfile
import io.campusflow.app.core.agent.normalizeAgentBaseUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AgentSettingsScreen(
    initialSummary: AgentConfigSummary?,
    pendingCount: Int,
    remoteEnabled: Boolean,
    fetchModels: suspend (String, String) -> List<String>,
    save: suspend (AgentConfigDraft) -> AgentConfigSummary,
    testConnection: suspend () -> Unit,
    retryPending: suspend () -> Int,
    connectService: () -> Unit,
    notice: (String) -> Unit,
) {
    var summary by remember { mutableStateOf(initialSummary) }
    var baseUrl by rememberSaveable {
        mutableStateOf(initialSummary?.baseUrl ?: "https://api.openai.com/v1/")
    }
    var model by rememberSaveable { mutableStateOf(initialSummary?.model.orEmpty()) }
    var apiKey by rememberSaveable { mutableStateOf("") }
    var college by rememberSaveable { mutableStateOf(initialSummary?.profile?.college.orEmpty()) }
    var grade by rememberSaveable { mutableStateOf(initialSummary?.profile?.grade.orEmpty()) }
    var major by rememberSaveable { mutableStateOf(initialSummary?.profile?.major.orEmpty()) }
    var className by rememberSaveable { mutableStateOf(initialSummary?.profile?.className.orEmpty()) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var discoveredModels by remember { mutableStateOf(emptyList<String>()) }
    var discoveredBaseUrl by remember { mutableStateOf<String?>(null) }
    var showModelDialog by remember { mutableStateOf(false) }
    var modelQuery by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val normalizedBaseUrl = runCatching { normalizeAgentBaseUrl(baseUrl) }.getOrNull()
    val hasReusableStoredKey = summary?.hasApiKey == true &&
        normalizedBaseUrl == runCatching { normalizeAgentBaseUrl(summary?.baseUrl.orEmpty()) }.getOrNull()
    val modelAllowed = model.isNotBlank() && (
        model == initialSummary?.model ||
            (normalizedBaseUrl == discoveredBaseUrl && model in discoveredModels)
        )

    fun launchAction(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice(error.message ?: "操作失败")
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("模型", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("HTTPS API 地址") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            value = model,
            onValueChange = {},
            modifier = Modifier.fillMaxWidth(),
            label = { Text("模型名称") },
            singleLine = true,
            readOnly = true,
            placeholder = { Text("请先拉取并选择模型") },
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (summary?.hasApiKey == true) "API Key, 留空则保持" else "API Key") },
            singleLine = true,
            visualTransformation = if (showKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (showKey) "隐藏 API Key" else "显示 API Key",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        FilledTonalButton(
            onClick = {
                launchAction {
                    val models = fetchModels(baseUrl, apiKey)
                    discoveredModels = models
                    discoveredBaseUrl = normalizeAgentBaseUrl(baseUrl)
                    if (model !in models && model != initialSummary?.model) model = ""
                    modelQuery = ""
                    showModelDialog = true
                }
            },
            enabled = !busy && validModelFetch(
                baseUrl = baseUrl,
                typedApiKey = apiKey,
                hasStoredApiKey = hasReusableStoredKey,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.Refresh, contentDescription = null)
            Text(if (busy) "正在拉取" else "拉取模型", modifier = Modifier.padding(start = 7.dp))
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Text("适用范围", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                college,
                { college = it },
                modifier = Modifier.weight(1f),
                label = { Text("学院") },
                singleLine = true,
            )
            OutlinedTextField(
                grade,
                { grade = it },
                modifier = Modifier.weight(1f),
                label = { Text("年级") },
                singleLine = true,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                major,
                { major = it },
                modifier = Modifier.weight(1f),
                label = { Text("专业") },
                singleLine = true,
            )
            OutlinedTextField(
                className,
                { className = it },
                modifier = Modifier.weight(1f),
                label = { Text("班级") },
                singleLine = true,
            )
        }

        Button(
            onClick = {
                launchAction {
                    summary = save(
                        AgentConfigDraft(
                            baseUrl = baseUrl,
                            model = model,
                            apiKey = apiKey,
                            profile = AgentProfile(college, grade, major, className),
                        ),
                    )
                    apiKey = ""
                    notice("模型配置已保存")
                }
            },
            enabled = !busy && validAgentSettings(
                baseUrl,
                model,
                apiKey,
                hasReusableStoredKey,
            ) && modelAllowed,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.Save, contentDescription = null)
            Text("保存配置", modifier = Modifier.padding(start = 7.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = {
                    launchAction {
                        testConnection()
                        notice("模型连接正常")
                    }
                },
                enabled = !busy && summary?.hasApiKey == true,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.NetworkCheck, contentDescription = null)
                Text("测试连接", modifier = Modifier.padding(start = 7.dp))
            }
            OutlinedButton(
                onClick = {
                    launchAction {
                        val completed = retryPending()
                        notice("已解析 $completed 条")
                    }
                },
                enabled = !busy && summary?.hasApiKey == true && pendingCount > 0,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null)
                Text("重试 $pendingCount", modifier = Modifier.padding(start = 7.dp))
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Text("CampusFlow 服务", style = MaterialTheme.typography.titleLarge)
        OutlinedButton(
            onClick = connectService,
            enabled = !remoteEnabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.Cloud, contentDescription = null)
            Text(
                if (remoteEnabled) "服务已连接" else "连接服务",
                modifier = Modifier.padding(start = 7.dp),
            )
        }
    }

    if (showModelDialog) {
        val filteredModels = discoveredModels.filter {
            it.contains(modelQuery.trim(), ignoreCase = true)
        }
        AlertDialog(
            onDismissRequest = { showModelDialog = false },
            title = { Text("选择模型") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = modelQuery,
                        onValueChange = { modelQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("搜索") },
                        singleLine = true,
                    )
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(filteredModels, key = { it }) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable {
                                        model = item
                                        showModelDialog = false
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = item == model,
                                    onClick = {
                                        model = item
                                        showModelDialog = false
                                    },
                                )
                                Text(item, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showModelDialog = false }) { Text("关闭") }
            },
        )
    }
}
