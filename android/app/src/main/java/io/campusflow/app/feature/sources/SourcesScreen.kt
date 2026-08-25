package io.campusflow.app.feature.sources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.campusflow.app.capture.BindingState
import io.campusflow.app.capture.ConversationPlatform
import io.campusflow.app.capture.ConversationWhitelist
import io.campusflow.app.capture.normalizeConversationIdentifier
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SourcesScreen(
    candidates: List<ChannelCandidateEntity>,
    bindings: List<ChannelBindingEntity>,
    whitelist: ConversationWhitelist,
    loading: Boolean,
    remoteEnabled: Boolean,
    saveWhitelist: suspend (ConversationWhitelist) -> Unit,
    notice: (String) -> Unit,
    openNotificationSettings: () -> Unit,
    openAccessibilitySettings: () -> Unit,
    bind: (ChannelCandidateEntity) -> Unit,
    startAccessibilityCapture: (ChannelCandidateEntity) -> Unit,
    stopAccessibilityCapture: () -> Unit,
    startProjectionCapture: (ChannelCandidateEntity) -> Unit,
    stopProjectionCapture: () -> Unit,
) {
    var selectedPlatform by remember { mutableStateOf(ConversationPlatform.DINGTALK) }
    var identifier by rememberSaveable { mutableStateOf("") }
    var whitelistBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val activeCandidateIds = bindings
        .filter { it.state == BindingState.ACTIVE.name }
        .mapTo(mutableSetOf()) { it.candidateId }
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("消息白名单", style = MaterialTheme.typography.titleLarge)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ConversationPlatform.entries.forEachIndexed { index, platform ->
                        SegmentedButton(
                            selected = selectedPlatform == platform,
                            onClick = { selectedPlatform = platform },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = ConversationPlatform.entries.size,
                            ),
                            enabled = !whitelistBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(platform.displayName)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = identifier,
                        onValueChange = { identifier = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("群聊, 私聊名称或公开 ID") },
                        singleLine = true,
                    )
                    FilledIconButton(
                        onClick = {
                            val next = whitelist.add(selectedPlatform, identifier)
                            scope.launch {
                                whitelistBusy = true
                                try {
                                    saveWhitelist(next)
                                    identifier = ""
                                    notice("白名单已更新")
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    notice(error.message ?: "白名单保存失败")
                                } finally {
                                    whitelistBusy = false
                                }
                            }
                        },
                        enabled = !loading && !whitelistBusy &&
                            validConversationIdentifier(identifier),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "添加白名单")
                    }
                }
                val savedIdentifiers = ConversationPlatform.entries.flatMap { platform ->
                    whitelist.identifiers(platform)
                        .sortedWith(String.CASE_INSENSITIVE_ORDER)
                        .map { platform to it }
                }
                if (savedIdentifiers.isEmpty()) {
                    Text(
                        "尚未允许任何会话",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    savedIdentifiers.forEach { (platform, value) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${platform.displayName}: $value",
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            IconButton(
                                onClick = {
                                    val next = whitelist.remove(platform, value)
                                    scope.launch {
                                        whitelistBusy = true
                                        try {
                                            saveWhitelist(next)
                                            notice("白名单已更新")
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            notice(error.message ?: "白名单保存失败")
                                        } finally {
                                            whitelistBusy = false
                                        }
                                    }
                                },
                                enabled = !loading && !whitelistBusy,
                            ) {
                                Icon(Icons.Outlined.Delete, contentDescription = "删除白名单")
                            }
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text("采集权限", style = MaterialTheme.typography.titleLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = openNotificationSettings,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Notifications, contentDescription = null)
                        Text("通知", modifier = Modifier.padding(start = 7.dp))
                    }
                    FilledTonalButton(
                        onClick = openAccessibilitySettings,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.AccessibilityNew, contentDescription = null)
                        Text("只读补采", modifier = Modifier.padding(start = 7.dp))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = stopAccessibilityCapture,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.StopCircle, contentDescription = null)
                        Text("停止只读", modifier = Modifier.padding(start = 7.dp))
                    }
                    OutlinedButton(
                        onClick = stopProjectionCapture,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.StopCircle, contentDescription = null)
                        Text("停止 OCR", modifier = Modifier.padding(start = 7.dp))
                    }
                }
            }
        }
        item { HorizontalDivider() }
        item {
            Text(
                "发现的来源",
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        if (candidates.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 88.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        Icons.Outlined.Forum,
                        contentDescription = null,
                        modifier = Modifier.size(42.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text("暂无来源", style = MaterialTheme.typography.titleMedium)
                }
            }
        } else {
            items(candidates, key = { it.candidateId }) { candidate ->
                val active = candidate.candidateId in activeCandidateIds
                val bindable = !candidate.titleOnly && candidate.sameNameCount == 1 &&
                    !candidate.appVersionChanged
                SourceRow(
                    candidate = candidate,
                    active = active,
                    bindable = bindable,
                    loading = loading,
                    remoteEnabled = remoteEnabled,
                    bind = bind,
                    startAccessibilityCapture = startAccessibilityCapture,
                    startProjectionCapture = startProjectionCapture,
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 18.dp))
            }
        }
    }
}

@Composable
private fun SourceRow(
    candidate: ChannelCandidateEntity,
    active: Boolean,
    bindable: Boolean,
    loading: Boolean,
    remoteEnabled: Boolean,
    bind: (ChannelCandidateEntity) -> Unit,
    startAccessibilityCapture: (ChannelCandidateEntity) -> Unit,
    startProjectionCapture: (ChannelCandidateEntity) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Forum,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                candidate.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                sourceAppLabel(candidate.appPackage),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (active) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = { startAccessibilityCapture(candidate) },
                    enabled = !loading,
                ) {
                    Icon(Icons.Outlined.Visibility, contentDescription = null)
                    Text("只读", modifier = Modifier.padding(start = 5.dp))
                }
                FilledTonalButton(
                    onClick = { startProjectionCapture(candidate) },
                    enabled = !loading,
                ) {
                    Icon(Icons.Outlined.DocumentScanner, contentDescription = null)
                    Text("OCR", modifier = Modifier.padding(start = 5.dp))
                }
            }
        } else if (remoteEnabled) {
            Button(
                onClick = { bind(candidate) },
                enabled = !loading && bindable,
            ) {
                Icon(Icons.Outlined.Link, contentDescription = null)
                Text("绑定", modifier = Modifier.padding(start = 5.dp))
            }
        }
    }
}

private fun sourceAppLabel(packageName: String): String = when (packageName) {
    "com.alibaba.android.rimet" -> "钉钉"
    "com.tencent.mobileqq" -> "QQ"
    "com.tencent.mm" -> "微信"
    else -> packageName
}

fun validConversationIdentifier(value: String): Boolean =
    normalizeConversationIdentifier(value).isNotEmpty()
