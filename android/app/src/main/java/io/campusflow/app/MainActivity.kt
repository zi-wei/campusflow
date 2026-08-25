package io.campusflow.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.campusflow.app.core.database.ChannelCandidateEntity
import io.campusflow.app.capture.BindingState
import io.campusflow.app.capture.accessibility.ACTION_STOP_ACCESSIBILITY_CAPTURE
import io.campusflow.app.capture.projection.EXTRA_CONSENT_TOKEN_ID
import io.campusflow.app.capture.projection.EXTRA_RESULT_CODE
import io.campusflow.app.capture.projection.EXTRA_RESULT_DATA
import io.campusflow.app.capture.projection.EXTRA_SOURCE_CHANNEL_KEY
import io.campusflow.app.capture.projection.ProjectionCaptureService
import io.campusflow.app.feature.auth.AuthRules
import io.campusflow.app.feature.auth.AuthUiState
import io.campusflow.app.feature.auth.AuthViewModel
import io.campusflow.app.feature.auth.RecoveryCodes
import io.campusflow.app.core.agent.LocalTaskVersionConflictException
import io.campusflow.app.feature.home.CampusFlowHome
import io.campusflow.app.feature.tasks.ReviewUiAction
import io.campusflow.app.feature.tasks.TaskDetailScreen
import io.campusflow.app.feature.tasks.TaskDetailUi
import io.campusflow.app.feature.today.TaskListItem
import io.campusflow.app.feature.today.TodayScreen
import io.campusflow.app.ui.CampusFlowTheme
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.util.UUID
import kotlinx.coroutines.CancellationException

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer
    private var pendingProjectionRequest: ProjectionCaptureRequest? = null
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
    private val projectionConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val request = pendingProjectionRequest
        pendingProjectionRequest = null
        val resultData = result.data
        if (request == null || result.resultCode != Activity.RESULT_OK || resultData == null) {
            container.cancelProjectionCapturePreparation()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            var serviceStarted = false
            try {
                container.ensureProjectionCapturePreparation(request)
                ContextCompat.startForegroundService(
                    this@MainActivity,
                    Intent(this@MainActivity, ProjectionCaptureService::class.java)
                        .putExtra(EXTRA_RESULT_CODE, result.resultCode)
                        .putExtra(EXTRA_RESULT_DATA, resultData)
                        .putExtra(EXTRA_SOURCE_CHANNEL_KEY, request.sourceChannelKey)
                        .putExtra(EXTRA_CONSENT_TOKEN_ID, UUID.randomUUID().toString()),
                )
                serviceStarted = true
                packageManager.getLaunchIntentForPackage(request.packageName)
                    ?.let(::startActivity)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (throwable: Throwable) {
                Toast.makeText(
                    this@MainActivity,
                    throwable.message ?: "OCR 补采启动失败",
                    Toast.LENGTH_LONG,
                ).show()
            } finally {
                if (!serviceStarted) container.cancelProjectionCapturePreparation()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as CampusFlowApp).container
        pendingProjectionRequest = restoreProjectionCaptureRequest(
            savedInstanceState?.getString(STATE_PROJECTION_SOURCE_KEY),
            savedInstanceState?.getString(STATE_PROJECTION_PACKAGE),
        )
        handleCaptureAction(intent)
        val authViewModel = ViewModelProvider(this)[AuthViewModel::class.java]
        setContent {
            CampusFlowTheme {
                CampusFlowRoot(
                    container = container,
                    openNotificationSettings = {
                        openNotificationSettings()
                    },
                    openAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    openPolicy = { url ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    },
                    requestProjectionConsent = ::requestProjectionConsent,
                    authViewModel = authViewModel,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCaptureAction(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingProjectionRequest?.let { request ->
            outState.putString(STATE_PROJECTION_SOURCE_KEY, request.sourceChannelKey)
            outState.putString(STATE_PROJECTION_PACKAGE, request.packageName)
        }
        super.onSaveInstanceState(outState)
    }

    private fun handleCaptureAction(intent: Intent?) {
        if (intent?.action == ACTION_STOP_ACCESSIBILITY_CAPTURE) {
            container.stopAccessibilityCapture()
        }
    }

    private fun openNotificationSettings() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    private fun requestProjectionConsent(request: ProjectionCaptureRequest) {
        pendingProjectionRequest = request
        val manager = getSystemService(MediaProjectionManager::class.java)
        projectionConsentLauncher.launch(manager.createScreenCaptureIntent())
    }
}

fun restoreProjectionCaptureRequest(
    sourceChannelKey: String?,
    packageName: String?,
): ProjectionCaptureRequest? {
    val source = sourceChannelKey?.takeIf(String::isNotBlank) ?: return null
    val appPackage = packageName?.takeIf(String::isNotBlank) ?: return null
    return ProjectionCaptureRequest(source, appPackage)
}

private const val STATE_PROJECTION_SOURCE_KEY = "projection_source_channel_key"
private const val STATE_PROJECTION_PACKAGE = "projection_package_name"

internal enum class AppScreen { SERVICE, AUTH, RECOVERY_CODES, PROFILE, HOME, DETAIL }
private enum class AuthMode { BOOTSTRAP, LOGIN, RECOVER }

internal fun initialAppScreen(savedBaseUrl: String?, authState: AuthUiState): AppScreen = when {
    authState is RecoveryCodes -> AppScreen.RECOVERY_CODES
    savedBaseUrl == null -> AppScreen.HOME
    else -> AppScreen.AUTH
}

internal fun serviceBackDestination(): AppScreen = AppScreen.HOME

@Composable
private fun CampusFlowRoot(
    container: AppContainer,
    openNotificationSettings: () -> Unit,
    openAccessibilitySettings: () -> Unit,
    openPolicy: (String) -> Unit,
    requestProjectionConsent: (ProjectionCaptureRequest) -> Unit,
    authViewModel: AuthViewModel,
) {
    val scope = rememberCoroutineScope()
    var screen by remember {
        mutableStateOf(initialAppScreen(container.savedBaseUrl, authViewModel.state))
    }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var selectedTask by remember { mutableStateOf<TaskDetailUi?>(null) }
    var versionConflict by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (
            container.savedBaseUrl != null &&
            shouldRestoreSession(authViewModel.state) &&
            container.restoreSession()
        ) {
            container.refreshTasks()
            screen = AppScreen.HOME
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (screen != AppScreen.HOME) {
            message?.let { Text(it, modifier = Modifier.padding(12.dp)) }
        }
        when (screen) {
            AppScreen.SERVICE -> ServiceSetupScreen(
                onBack = { screen = serviceBackDestination() },
                onContinue = { baseUrl ->
                    runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                        container.configureApi(baseUrl)
                        message = null
                        screen = AppScreen.AUTH
                    }
                },
            )
            AppScreen.AUTH -> AuthEntryScreen(loading) { mode, first, second ->
                runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                    when (mode) {
                        AuthMode.BOOTSTRAP -> {
                            authViewModel.showRecoveryCodes(container.bootstrap(first, second))
                            screen = AppScreen.RECOVERY_CODES
                        }
                        AuthMode.LOGIN -> {
                            container.login(second)
                            container.refreshTasks()
                            screen = AppScreen.HOME
                        }
                        AuthMode.RECOVER -> {
                            container.recover(first, second)
                            container.refreshTasks()
                            screen = AppScreen.HOME
                        }
                    }
                    message = null
                }
            }
            AppScreen.RECOVERY_CODES -> RecoveryCodesScreen(
                (authViewModel.state as? RecoveryCodes)?.codes.orEmpty(),
                loading,
            ) {
                runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                    container.confirmRecoveryCodes()
                    authViewModel.clearRecoveryCodesAfterConfirmation()
                    screen = AppScreen.PROFILE
                }
            }
            AppScreen.PROFILE -> ProfileAndConsentScreen(
                loading = loading,
                policyUrl = container.modelPolicyUrl,
                openPolicy = openPolicy,
            ) { college, grade, major, className ->
                runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                    container.saveProfileAndConsent(college, grade, major, className)
                    container.refreshTasks()
                    screen = AppScreen.HOME
                }
            }
            AppScreen.HOME -> CampusFlowHome(
                container = container,
                loading = loading,
                notice = message,
                dismissNotice = { message = null },
                connectService = { screen = AppScreen.SERVICE },
                openNotificationSettings = openNotificationSettings,
                openAccessibilitySettings = openAccessibilitySettings,
                bind = { candidate ->
                    runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                        container.confirmCandidate(candidate)
                        message = "群来源已绑定"
                    }
                },
                startAccessibilityCapture = { candidate ->
                    runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                        container.startAccessibilityCapture(candidate)
                        message = "只读补采已启动, 请切换到对应群聊"
                    }
                },
                stopAccessibilityCapture = {
                    container.stopAccessibilityCapture()
                    message = "只读补采已停止"
                },
                startProjectionCapture = { candidate ->
                    runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                        val request = container.prepareProjectionCapture(candidate)
                        requestProjectionConsent(request)
                        message = "请在系统弹窗确认屏幕补采"
                    }
                },
                stopProjectionCapture = {
                    container.stopProjectionCapture()
                    message = "OCR 补采已停止"
                },
                openTask = { taskId ->
                    runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                        selectedTask = container.localTaskDetail(taskId)
                        versionConflict = false
                        screen = AppScreen.DETAIL
                    }
                },
                showNotice = { message = it },
            )
            AppScreen.DETAIL -> selectedTask?.let { task ->
                TaskDetailScreen(
                    task = task,
                    versionConflict = versionConflict,
                    onReview = { action, expectedVersion, correctedTitle ->
                        runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                            try {
                                container.reviewTask(
                                    task.id,
                                    action,
                                    expectedVersion,
                                    correctedTitle,
                                )
                                selectedTask = container.localTaskDetail(task.id)
                                message = "任务已更新"
                            } catch (error: LocalTaskVersionConflictException) {
                                versionConflict = true
                            } catch (error: HttpException) {
                                if (error.code() == 409) {
                                    versionConflict = true
                                } else {
                                    throw error
                                }
                            }
                        }
                    },
                    onReload = {
                        runUi(scope = scope, loading = { loading = it }, error = { message = it }) {
                            container.refreshTasks()
                            selectedTask = container.localTaskDetail(task.id)
                            versionConflict = false
                        }
                    },
                    onBack = {
                        selectedTask = null
                        versionConflict = false
                        screen = AppScreen.HOME
                    },
                    onOpenSubmission = openPolicy,
                )
            }
        }
    }
}

internal fun shouldRestoreSession(authState: AuthUiState): Boolean = authState !is RecoveryCodes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceSetupScreen(
    onBack: () -> Unit,
    onContinue: (String) -> Unit,
) {
    var baseUrl by remember { mutableStateOf("https://") }
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("连接 CampusFlow 服务") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
            )
        },
    ) { contentPadding ->
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("HTTPS API 地址") },
                singleLine = true,
            )
            Button(
                onClick = { onContinue(baseUrl) },
                enabled = AuthRules.validBaseUrl(baseUrl),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("继续")
            }
        }
    }
}

@Composable
private fun AuthEntryScreen(loading: Boolean, submit: (AuthMode, String, String) -> Unit) {
    var mode by remember { mutableStateOf(AuthMode.BOOTSTRAP) }
    var first by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    FormColumn {
        Text("账号")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { mode = AuthMode.BOOTSTRAP; first = "" }) { Text("首次注册") }
            Button(onClick = { mode = AuthMode.LOGIN; first = "" }) { Text("登录") }
            Button(onClick = { mode = AuthMode.RECOVER; first = "" }) { Text("恢复") }
        }
        if (mode != AuthMode.LOGIN) {
            OutlinedTextField(
                first,
                { first = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (mode == AuthMode.BOOTSTRAP) "Bootstrap Token" else "恢复码") },
            )
        }
        OutlinedTextField(
            password,
            { password = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (mode == AuthMode.RECOVER) "新密码, 至少 12 位" else "密码, 至少 12 位") },
            visualTransformation = PasswordVisualTransformation(),
        )
        Button(
            onClick = { submit(mode, first, password) },
            enabled = !loading && AuthRules.validPassword(password) &&
                (mode == AuthMode.LOGIN || first.isNotBlank()),
        ) { Text(if (loading) "处理中" else "继续") }
    }
}

@Composable
private fun RecoveryCodesScreen(codes: List<String>, loading: Boolean, confirm: () -> Unit) {
    var saved by remember { mutableStateOf(false) }
    FormColumn {
        Text("恢复码只显示一次, 请离线保存")
        codes.forEach { Text(it) }
        Row { Checkbox(saved, { saved = it }); Text("I saved these codes") }
        Button(onClick = confirm, enabled = saved && !loading) { Text("确认并继续") }
    }
}

@Composable
private fun ProfileAndConsentScreen(
    loading: Boolean,
    policyUrl: String,
    openPolicy: (String) -> Unit,
    submit: (String, String, String, String) -> Unit,
) {
    var college by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("") }
    var major by remember { mutableStateOf("") }
    var className by remember { mutableStateOf("") }
    var consented by remember { mutableStateOf(false) }
    FormColumn {
        Text("个人适用性资料")
        listOf("学院", "年级", "专业", "班级").forEachIndexed { index, label ->
            val value = listOf(college, grade, major, className)[index]
            OutlinedTextField(value, {
                when (index) {
                    0 -> college = it
                    1 -> grade = it
                    2 -> major = it
                    else -> className = it
                }
            }, modifier = Modifier.fillMaxWidth(), label = { Text(label) })
        }
        Text("模型仅接收: ${AuthRules.allowedModelFields.joinToString()}")
        Button(onClick = { openPolicy(policyUrl) }) { Text("查看官方数据政策") }
        Row { Checkbox(consented, { consented = it }); Text("我已阅读并同意模型处理") }
        Button(
            onClick = { submit(college, grade, major, className) },
            enabled = !loading && consented &&
                AuthRules.validProfile(college, grade, major, className),
        ) { Text("保存并同意模型处理") }
    }
}

@Composable
private fun FormColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

private fun runUi(
    scope: kotlinx.coroutines.CoroutineScope,
    loading: (Boolean) -> Unit,
    error: (String) -> Unit,
    block: suspend () -> Unit,
) {
    scope.launch {
        loading(true)
        try {
            block()
        } catch (throwable: Throwable) {
            error(throwable.message ?: "操作失败")
        } finally {
            loading(false)
        }
    }
}
