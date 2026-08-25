package io.campusflow.app.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.campusflow.app.AppContainer
import io.campusflow.app.core.agent.AgentConfigDraft
import io.campusflow.app.core.database.ChannelCandidateEntity
import io.campusflow.app.core.sync.CachedTaskPayload
import io.campusflow.app.feature.settings.AgentSettingsScreen
import io.campusflow.app.feature.sources.SourcesScreen
import io.campusflow.app.feature.today.TaskListItem
import io.campusflow.app.feature.today.TodayScreen
import io.campusflow.generated.infrastructure.Serializer
import kotlinx.serialization.decodeFromString

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CampusFlowHome(
    container: AppContainer,
    loading: Boolean,
    notice: String?,
    dismissNotice: () -> Unit,
    connectService: () -> Unit,
    openNotificationSettings: () -> Unit,
    openAccessibilitySettings: () -> Unit,
    bind: (ChannelCandidateEntity) -> Unit,
    startAccessibilityCapture: (ChannelCandidateEntity) -> Unit,
    stopAccessibilityCapture: () -> Unit,
    startProjectionCapture: (ChannelCandidateEntity) -> Unit,
    stopProjectionCapture: () -> Unit,
    openTask: (String) -> Unit,
    showNotice: (String) -> Unit,
) {
    var destination by remember { mutableStateOf(HomeDestination.TODAY) }
    val snackbar = remember { SnackbarHostState() }
    val tasks by container.database.taskDao().observeAllTasks().collectAsState(initial = emptyList())
    val candidates by container.database.channelDao().observeCandidates()
        .collectAsState(initial = emptyList())
    val bindings by container.database.channelDao().observeBindings()
        .collectAsState(initial = emptyList())
    val pendingCount by container.database.captureDao().observePendingLocalAnalysisCount()
        .collectAsState(initial = 0)
    val agentState by container.localAgentState.collectAsState()
    val conversationWhitelist by container.conversationWhitelist.collectAsState()

    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar(it)
            dismissNotice()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("CampusFlow", style = MaterialTheme.typography.titleLarge)
                        Text(
                            destinationTitle(destination),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                HomeDestination.entries.forEach { item ->
                    NavigationBarItem(
                        selected = destination == item,
                        onClick = { destination = item },
                        icon = {
                            Icon(
                                when (item) {
                                    HomeDestination.TODAY -> Icons.Outlined.CalendarToday
                                    HomeDestination.SOURCES -> Icons.Outlined.Forum
                                    HomeDestination.SETTINGS -> Icons.Outlined.Settings
                                },
                                contentDescription = destinationTitle(item),
                            )
                        },
                        label = { Text(destinationTitle(item)) },
                    )
                }
            }
        },
    ) { contentPadding ->
        Box(Modifier.fillMaxSize().padding(contentPadding)) {
            when (destination) {
                HomeDestination.TODAY -> TodayScreen(
                    tasks = tasks.map { task ->
                        val payload = task.payloadJson?.let { encoded ->
                            runCatching {
                                Serializer.kotlinxSerializationJson.decodeFromString<
                                    CachedTaskPayload
                                >(encoded)
                            }.getOrNull()
                        }
                        TaskListItem(
                            id = task.id,
                            title = task.title,
                            status = task.status,
                            deadline = task.deadline,
                            currentVersion = task.currentVersion,
                            action = payload?.action,
                            materialNames = payload?.requiredMaterials.orEmpty(),
                        )
                    },
                    agentState = agentState,
                    pendingCount = pendingCount,
                    onOpenTask = openTask,
                )
                HomeDestination.SOURCES -> SourcesScreen(
                    candidates = candidates.filter(conversationWhitelist::allows),
                    bindings = bindings,
                    whitelist = conversationWhitelist,
                    loading = loading,
                    remoteEnabled = container.savedBaseUrl != null,
                    saveWhitelist = { container.saveConversationWhitelist(it) },
                    notice = showNotice,
                    openNotificationSettings = openNotificationSettings,
                    openAccessibilitySettings = openAccessibilitySettings,
                    bind = bind,
                    startAccessibilityCapture = startAccessibilityCapture,
                    stopAccessibilityCapture = stopAccessibilityCapture,
                    startProjectionCapture = startProjectionCapture,
                    stopProjectionCapture = stopProjectionCapture,
                )
                HomeDestination.SETTINGS -> AgentSettingsScreen(
                    initialSummary = container.agentConfigSummary(),
                    pendingCount = pendingCount,
                    remoteEnabled = container.savedBaseUrl != null,
                    fetchModels = { baseUrl, typedKey ->
                        container.fetchAgentModels(baseUrl, typedKey)
                    },
                    save = { draft: AgentConfigDraft -> container.saveAgentConfig(draft) },
                    testConnection = { container.testAgentConnection() },
                    retryPending = { container.retryPendingAnalysis() },
                    connectService = connectService,
                    notice = showNotice,
                )
            }
        }
    }
}
