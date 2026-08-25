package io.campusflow.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import androidx.room.Room
import com.github.f4b6a3.uuid.UuidCreator
import io.campusflow.app.capture.AdapterRegistry
import io.campusflow.app.capture.CaptureDraftFactory
import io.campusflow.app.capture.ChannelBindingRepository
import io.campusflow.app.capture.CoroutineDeviceCaptureIngestor
import io.campusflow.app.capture.ConversationWhitelist
import io.campusflow.app.capture.ConversationWhitelistPruner
import io.campusflow.app.capture.ConversationWhitelistStore
import io.campusflow.app.capture.DeviceCaptureIngestor
import io.campusflow.app.capture.DingTalkAdapter
import io.campusflow.app.capture.NotificationCaptureGate
import io.campusflow.app.capture.NotificationCaptureRuntime
import io.campusflow.app.capture.NotificationCaptureService
import io.campusflow.app.capture.NotificationNormalizer
import io.campusflow.app.capture.NotificationSnapshot
import io.campusflow.app.capture.PackageWhitelist
import io.campusflow.app.capture.QqAdapter
import io.campusflow.app.capture.RetrofitSourceRegistrationApi
import io.campusflow.app.capture.SourceRegistrationApi
import io.campusflow.app.capture.SharedPreferencesConversationWhitelistStore
import io.campusflow.app.capture.WechatAdapter
import io.campusflow.app.capture.notificationEventId
import io.campusflow.app.capture.accessibility.AccessibilityCaptureCoordinator
import io.campusflow.app.capture.accessibility.AccessibilityCaptureNotifier
import io.campusflow.app.capture.accessibility.AccessibilityEventBridge
import io.campusflow.app.capture.accessibility.AccessibilitySessionController
import io.campusflow.app.capture.accessibility.DingTalkUiAdapter
import io.campusflow.app.capture.accessibility.QqUiAdapter
import io.campusflow.app.capture.accessibility.ReadOnlyCaptureRuntime
import io.campusflow.app.capture.accessibility.ReadOnlyCaptureService
import io.campusflow.app.capture.accessibility.UiAdapterRegistry
import io.campusflow.app.capture.accessibility.VisibleCaptureProcessor
import io.campusflow.app.capture.accessibility.WechatUiAdapter
import io.campusflow.app.capture.accessibility.requireActiveAccessibilityTarget
import io.campusflow.app.capture.accessibility.toPendingCaptureDraft
import io.campusflow.app.capture.accessibility.containsEnabledAccessibilityService
import io.campusflow.app.capture.projection.OcrDeduplicator
import io.campusflow.app.capture.projection.ProjectionCaptureDependencies
import io.campusflow.app.capture.projection.ProjectionCaptureRuntime
import io.campusflow.app.capture.projection.ProjectionCaptureService
import io.campusflow.app.capture.projection.ProjectionCapturedText
import io.campusflow.app.capture.projection.ScreenOcrEngine
import io.campusflow.app.capture.projection.campusProjectionRegionAdapterRegistry
import io.campusflow.app.capture.projection.requireActiveProjectionTarget
import io.campusflow.app.capture.projection.toPendingCaptureDraft
import io.campusflow.app.core.auth.AuthRepository
import io.campusflow.app.core.auth.SecureTokenStore
import io.campusflow.app.core.auth.TokenStore
import io.campusflow.app.core.agent.AgentConfigDraft
import io.campusflow.app.core.agent.AgentConfigSummary
import io.campusflow.app.core.agent.LocalAgentCoordinator
import io.campusflow.app.core.agent.LocalAgentRuntimeState
import io.campusflow.app.core.agent.LocalReviewAction
import io.campusflow.app.core.agent.NoticeAnalysisInput
import io.campusflow.app.core.agent.OpenAiCompatibleModelCatalog
import io.campusflow.app.core.agent.OpenAiCompatibleNoticeAnalyzer
import io.campusflow.app.core.agent.SecureAgentConfigStore
import io.campusflow.app.core.agent.normalizeAgentBaseUrl
import io.campusflow.app.core.agent.resolveModelCatalogApiKey
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CapturePayloadCipher
import io.campusflow.app.core.database.ChannelCandidateEntity
import io.campusflow.app.core.network.ApiService
import io.campusflow.app.core.network.AuthApi
import io.campusflow.app.core.network.AuthInterceptor
import io.campusflow.app.core.network.CampusFlowAuthenticator
import io.campusflow.app.core.sync.EventSyncDependencies
import io.campusflow.app.core.sync.EventSyncRuntime
import io.campusflow.app.core.sync.RetrofitEventUploadApi
import io.campusflow.app.core.sync.RetrofitTaskPullApi
import io.campusflow.app.core.sync.RoomOutboxStore
import io.campusflow.app.core.sync.TaskPullDependencies
import io.campusflow.app.core.sync.TaskPullRuntime
import io.campusflow.app.core.sync.enqueueEventUpload
import io.campusflow.app.core.sync.enqueueTaskPull
import io.campusflow.app.core.sync.pullTasksOnce
import io.campusflow.app.feature.auth.AuthRules
import io.campusflow.app.feature.tasks.ReviewUiAction
import io.campusflow.app.feature.tasks.TaskDetailUi
import io.campusflow.app.feature.tasks.TaskEvidenceUi
import io.campusflow.generated.infrastructure.Serializer
import io.campusflow.generated.model.BootstrapRequest
import io.campusflow.generated.model.FieldCorrection
import io.campusflow.generated.model.LoginRequest
import io.campusflow.generated.model.ModelConsentIn
import io.campusflow.generated.model.ProfileData
import io.campusflow.generated.model.RecoverRequest
import io.campusflow.generated.model.RecoveryCodesConfirmRequest
import io.campusflow.generated.model.ReviewAction
import io.campusflow.generated.model.TaskReviewRequest
import java.net.URI
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class AppContainer(private val context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokens: TokenStore = SecureTokenStore(context)
    private val payloadCipher = CapturePayloadCipher()
    private val agentConfigStore = SecureAgentConfigStore(context)
    private val localNoticeAnalyzer = OpenAiCompatibleNoticeAnalyzer()
    private val modelCatalog = OpenAiCompatibleModelCatalog()
    private val conversationWhitelistStore: ConversationWhitelistStore =
        SharedPreferencesConversationWhitelistStore(context)
    private val mutableConversationWhitelist = MutableStateFlow(conversationWhitelistStore.load())
    private val accessibilityController = AccessibilitySessionController {
        SystemClock.elapsedRealtime()
    }
    private val accessibilityCoordinator = AccessibilityCaptureCoordinator(accessibilityController)
    private val accessibilityNotifier = AccessibilityCaptureNotifier(context)
    private val accessibilityAdapters = UiAdapterRegistry(
        listOf(WechatUiAdapter(), QqUiAdapter(), DingTalkUiAdapter()),
    )
    private val projectionRegionAdapters = campusProjectionRegionAdapterRegistry()
    private var accessibilityTimeoutJob: Job? = null
    val database: AppDatabase = Room.databaseBuilder(
        context,
        AppDatabase::class.java,
        DATABASE_NAME,
    ).build()
    private val conversationWhitelistPruner = ConversationWhitelistPruner(database)
    private val localAgentCoordinator = LocalAgentCoordinator(
        database = database,
        cipher = payloadCipher,
        configStore = agentConfigStore,
        analyzer = localNoticeAnalyzer,
    )

    val localAgentState: StateFlow<LocalAgentRuntimeState>
        get() = localAgentCoordinator.state

    val conversationWhitelist: StateFlow<ConversationWhitelist>
        get() = mutableConversationWhitelist

    @Volatile
    private var api: ApiService? = null
    @Volatile
    private var authRepository: AuthRepository? = null
    @Volatile
    private var bindingRepository: ChannelBindingRepository? = null

    val savedBaseUrl: String?
        get() = preferences.getString(BASE_URL_KEY, null)

    val modelPolicyUrl: String
        get() = MODEL_POLICY_URL

    init {
        val localRepository = ChannelBindingRepository(
            database = database,
            cipher = payloadCipher,
            sourceApi = SourceRegistrationApi { _, _ ->
                error("连接 CampusFlow 服务后才能确认绑定")
            },
            onEventStored = ::scheduleLocalAnalysis,
        )
        bindingRepository = localRepository
        installCaptureRuntime(localRepository)
        savedBaseUrl?.let(::configureApi)
        scope.launch {
            conversationWhitelistPruner.prune(mutableConversationWhitelist.value)
            if (agentConfigStore.load() != null) {
                localAgentCoordinator.analyzePending()
            }
        }
    }

    fun configureApi(rawBaseUrl: String) {
        require(AuthRules.validBaseUrl(rawBaseUrl)) { "只允许 HTTPS 服务地址" }
        val baseUrl = rawBaseUrl.trimEnd('/') + "/"
        val authApi = retrofit(baseUrl, OkHttpClient()).create(AuthApi::class.java)
        val repository = AuthRepository(authApi, tokens) { uuid7() }
        val client = OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(tokens))
            .authenticator(CampusFlowAuthenticator(repository, tokens))
            .build()
        val service = retrofit(baseUrl, client).create(ApiService::class.java)
        val sourceRepository = ChannelBindingRepository(
            database = database,
            cipher = payloadCipher,
            sourceApi = RetrofitSourceRegistrationApi(service),
            onEventsReady = { enqueueEventUpload(context) },
            onEventStored = ::scheduleLocalAnalysis,
        )
        api = service
        authRepository = repository
        bindingRepository = sourceRepository
        installCaptureRuntime(sourceRepository)
        EventSyncRuntime.dependencies = EventSyncDependencies(
            RoomOutboxStore(database.captureDao(), payloadCipher),
            RetrofitEventUploadApi(service),
        )
        TaskPullRuntime.dependencies = TaskPullDependencies(
            database,
            RetrofitTaskPullApi(service),
        )
        enqueueEventUpload(context)
        enqueueTaskPull(context)
        preferences.edit().putString(BASE_URL_KEY, baseUrl).apply()
    }

    suspend fun restoreSession(): Boolean = withContext(Dispatchers.IO) {
        if (tokens.refreshToken() == null) return@withContext false
        authRepositoryOrThrow().refreshAccessToken() != null
    }

    suspend fun bootstrap(bootstrapToken: String, password: String): List<String> =
        withContext(Dispatchers.IO) {
            val result = apiOrThrow().bootstrap(
                uuid7(),
                BootstrapRequest(
                    bootstrapToken = bootstrapToken,
                    deviceId = deviceId(),
                    deviceName = deviceName(),
                    password = password,
                ),
            )
            tokens.setAccessToken(result.accessToken)
            tokens.setRefreshToken(result.refreshToken)
            result.recoveryCodes
        }

    suspend fun login(password: String) = withContext(Dispatchers.IO) {
        val result = apiOrThrow().login(
            uuid7(),
            LoginRequest(deviceId(), deviceName(), password),
        )
        tokens.setAccessToken(result.accessToken)
        tokens.setRefreshToken(result.refreshToken)
    }

    suspend fun recover(recoveryCode: String, newPassword: String) = withContext(Dispatchers.IO) {
        apiOrThrow().recover(uuid7(), RecoverRequest(newPassword, recoveryCode))
        login(newPassword)
    }

    suspend fun confirmRecoveryCodes() = withContext(Dispatchers.IO) {
        val response = apiOrThrow().confirmRecoveryCodes(
            uuid7(),
            RecoveryCodesConfirmRequest(true),
        )
        if (!response.isSuccessful) throw HttpException(response)
    }

    suspend fun saveProfileAndConsent(
        college: String,
        grade: String,
        major: String,
        className: String,
    ) = withContext(Dispatchers.IO) {
        apiOrThrow().updateProfile(
            uuid7(),
            ProfileData(className, college, grade, major),
        )
        apiOrThrow().consent(
            uuid7(),
            ModelConsentIn(
                allowedFields = AuthRules.allowedModelFields,
                policyUrl = URI(MODEL_POLICY_URL),
                policyVersion = MODEL_POLICY_VERSION,
                provider = "openai",
            ),
        )
    }

    suspend fun refreshTasks() = withContext(Dispatchers.IO) {
        pullTasksOnce(database, RetrofitTaskPullApi(apiOrThrow()))
        enqueueTaskPull(context)
    }

    fun agentConfigSummary(): AgentConfigSummary? = agentConfigStore.summary()

    suspend fun fetchAgentModels(baseUrl: String, typedApiKey: String): List<String> =
        withContext(Dispatchers.IO) {
            val normalizedBaseUrl = normalizeAgentBaseUrl(baseUrl)
            val apiKey = resolveModelCatalogApiKey(
                requestedBaseUrl = normalizedBaseUrl,
                typedApiKey = typedApiKey,
                storedConfig = agentConfigStore.load(),
            )
            modelCatalog.fetch(normalizedBaseUrl, apiKey)
        }

    suspend fun saveConversationWhitelist(whitelist: ConversationWhitelist) =
        withContext(Dispatchers.IO) {
            conversationWhitelistStore.save(whitelist)
            mutableConversationWhitelist.value = whitelist
            stopAccessibilityCapture()
            stopProjectionCapture()
            conversationWhitelistPruner.prune(whitelist)
            installCaptureRuntime(bindingRepositoryOrThrow())
            NotificationListenerService.requestRebind(
                ComponentName(context, NotificationCaptureService::class.java),
            )
        }

    suspend fun saveAgentConfig(draft: AgentConfigDraft): AgentConfigSummary =
        withContext(Dispatchers.IO) {
            val summary = agentConfigStore.save(draft)
            localAgentCoordinator.configurationChanged()
            scope.launch { localAgentCoordinator.analyzePending() }
            summary
        }

    suspend fun testAgentConnection() = withContext(Dispatchers.IO) {
        val config = requireNotNull(agentConfigStore.load()) { "请先保存模型配置" }
        localNoticeAnalyzer.analyze(
            config,
            NoticeAnalysisInput(
                eventId = uuid7(),
                occurredAt = OffsetDateTime.now().toString(),
                senderLabel = null,
                text = "连接测试消息, 请识别为无截止日期的测试任务",
                profile = config.profile,
            ),
        )
    }

    suspend fun retryPendingAnalysis(): Int = withContext(Dispatchers.IO) {
        localAgentCoordinator.analyzePending()
    }

    suspend fun confirmCandidate(candidate: ChannelCandidateEntity) = withContext(Dispatchers.IO) {
        bindingRepositoryOrThrow().confirmBinding(candidate.candidateId, null)
    }

    suspend fun startAccessibilityCapture(candidate: ChannelCandidateEntity) =
        withContext(Dispatchers.IO) {
            requireNotificationPermission()
            requireAccessibilityCaptureEnabled()
            val target = requireActiveAccessibilityTarget(
                candidate,
                database.channelDao().bindingForCandidate(candidate.candidateId),
            )
            check(accessibilityAdapters.find(target.packageName, target.appVersion) != null) {
                "当前应用版本没有可靠的只读补采适配器"
            }
            accessibilityNotifier.start(target)
            accessibilityCoordinator.start(target)
            scheduleAccessibilityTimeout()
        }

    @Synchronized
    fun stopAccessibilityCapture() {
        accessibilityTimeoutJob?.cancel()
        accessibilityTimeoutJob = null
        accessibilityCoordinator.stop()
        accessibilityNotifier.stop()
    }

    suspend fun prepareProjectionCapture(
        candidate: ChannelCandidateEntity,
    ): ProjectionCaptureRequest = withContext(Dispatchers.IO) {
        requireNotificationPermission()
        requireAccessibilityCaptureEnabled()
        val target = requireActiveProjectionTarget(
            candidate,
            database.channelDao().bindingForCandidate(candidate.candidateId),
        )
        val regionAdapter = requireNotNull(
            projectionRegionAdapters.find(target.packageName, target.appVersion),
        ) { "当前应用版本没有可靠的 OCR 区域适配器" }
        val deduplicator = OcrDeduplicator()
        val repository = bindingRepositoryOrThrow()
        val ocrEngine = ScreenOcrEngine()
        val dependencies = ProjectionCaptureDependencies(
            sourceChannelKey = target.sourceChannelKey,
            reliableRegionAdapter = regionAdapter,
            ocrEngine = ocrEngine,
            targetAppVisible = {
                ReadOnlyCaptureRuntime.foregroundPackageName == target.packageName
            },
            onTextBlocks = { blocks ->
                blocks.filter(deduplicator::accept).forEach { text ->
                    val draft = ProjectionCapturedText(target, text)
                        .toPendingCaptureDraft(
                            eventId = uuid7(),
                            occurredAt = OffsetDateTime.now().toString(),
                        )
                    repository.hold(draft.candidate, draft.event)
                }
            },
        )
        try {
            ProjectionCaptureRuntime.install(dependencies)
        } catch (throwable: Throwable) {
            ocrEngine.close()
            throw throwable
        }
        ProjectionCaptureRequest(target.sourceChannelKey, target.packageName)
    }

    suspend fun ensureProjectionCapturePreparation(request: ProjectionCaptureRequest) =
        withContext(Dispatchers.IO) {
            if (
                !projectionPreparationNeedsRestore(
                    ProjectionCaptureRuntime.current()?.sourceChannelKey,
                    request,
                )
            ) {
                return@withContext
            }
            val binding = requireNotNull(
                database.channelDao().binding(request.sourceChannelKey),
            ) { "投屏授权对应的群来源已不存在" }
            val candidate = requireNotNull(
                database.channelDao().candidate(binding.candidateId),
            ) { "投屏授权对应的群候选已不存在" }
            check(candidate.appPackage == request.packageName) { "投屏授权目标应用不一致" }
            val restored = prepareProjectionCapture(candidate)
            check(restored == request) { "投屏授权对应的 ACTIVE 绑定已变化" }
        }

    fun cancelProjectionCapturePreparation() {
        ProjectionCaptureRuntime.clear()?.ocrEngine?.close()
    }

    fun stopProjectionCapture() {
        val stopped = context.stopService(Intent(context, ProjectionCaptureService::class.java))
        if (!stopped) cancelProjectionCapturePreparation()
    }

    suspend fun localTaskDetail(taskId: String): TaskDetailUi = withContext(Dispatchers.IO) {
        val task = requireNotNull(database.taskDao().task(taskId))
        val payload = task.payloadJson?.let {
            Serializer.kotlinxSerializationJson.decodeFromString<
                io.campusflow.app.core.sync.CachedTaskPayload
            >(it)
        }
        TaskDetailUi(
            id = task.id,
            title = task.title,
            status = task.status,
            applicability = payload?.applicability,
            deadlineOriginal = payload?.deadlineOriginal,
            deadline = task.deadline,
            missingFields = payload?.missingFields.orEmpty(),
            versionHistory = payload?.versionHistory.orEmpty(),
            currentVersion = task.currentVersion,
            evidence = database.taskDao().evidenceForTask(task.id).map {
                TaskEvidenceUi(it.excerpt, it.occurredAt)
            },
            category = payload?.category,
            action = payload?.action,
            applicabilityReason = payload?.applicabilityReason,
            requiredMaterials = payload?.requiredMaterials.orEmpty(),
            submissionUrl = payload?.submissionUrl,
            relation = payload?.relation,
            confidence = payload?.confidence,
        )
    }

    suspend fun reviewTask(
        taskId: String,
        action: ReviewUiAction,
        expectedVersion: Int,
        correctedTitle: String?,
    ) =
        withContext(Dispatchers.IO) {
            if (database.captureDao().byId(taskId) != null) {
                localAgentCoordinator.review(
                    taskId = taskId,
                    action = LocalReviewAction.valueOf(action.name),
                    expectedVersion = expectedVersion,
                    correctedTitle = correctedTitle,
                )
                return@withContext
            }
            apiOrThrow().reviewTask(
                uuid7(),
                taskId,
                TaskReviewRequest(
                    action = ReviewAction.valueOf(action.name),
                    expectedVersion = expectedVersion,
                    corrections = correctionsFor(action, correctedTitle),
                    note = null,
                ),
            )
            refreshTasks()
        }

    private fun captureIngestor(repository: ChannelBindingRepository): DeviceCaptureIngestor {
        val normalizer = NotificationNormalizer(
            AdapterRegistry(listOf(WechatAdapter(), QqAdapter(), DingTalkAdapter())),
        )
        return CoroutineDeviceCaptureIngestor(
            scope = scope,
            shouldConsume = { mutableConversationWhitelist.value.allows(it) },
        ) { snapshot: NotificationSnapshot ->
            val normalized = normalizer.normalize(snapshot)
            if (normalized.text.isBlank()) return@CoroutineDeviceCaptureIngestor
            val draft = CaptureDraftFactory.create(snapshot, normalized, notificationEventId(snapshot))
            repository.hold(draft.candidate, draft.event)
        }
    }

    private fun scheduleLocalAnalysis(eventId: String) {
        scope.launch { localAgentCoordinator.analyze(eventId) }
    }

    private fun installCaptureRuntime(repository: ChannelBindingRepository) {
        NotificationCaptureRuntime.gate = NotificationCaptureGate(
            PackageWhitelist.campusMessagingApps(),
            captureIngestor(repository),
            snapshotAllowed = { mutableConversationWhitelist.value.allows(it) },
        )
        ReadOnlyCaptureRuntime.processor = VisibleCaptureProcessor(
            controller = accessibilityController,
            registry = accessibilityAdapters,
            sink = AccessibilityEventBridge(accessibilityController) { capture ->
                scope.launch {
                    val draft = capture.toPendingCaptureDraft(
                        eventId = uuid7(),
                        occurredAt = OffsetDateTime.now().toString(),
                    )
                    repository.hold(draft.candidate, draft.event)
                    scheduleAccessibilityTimeout()
                }
            },
        )
    }

    private fun retrofit(baseUrl: String, client: OkHttpClient): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(
            Serializer.kotlinxSerializationJson.asConverterFactory(
                "application/json".toMediaType(),
            ),
        )
        .build()

    private fun apiOrThrow(): ApiService = requireNotNull(api) { "服务地址尚未配置" }
    private fun authRepositoryOrThrow(): AuthRepository =
        requireNotNull(authRepository) { "服务地址尚未配置" }
    private fun bindingRepositoryOrThrow(): ChannelBindingRepository =
        requireNotNull(bindingRepository) { "服务地址尚未配置" }

    private fun requireNotificationPermission() {
        check(NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            "请先启用 CampusFlow 通知"
        }
        if (Build.VERSION.SDK_INT >= 33) {
            check(
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            ) { "请先授予 CampusFlow 通知权限" }
        }
    }

    private fun requireAccessibilityCaptureEnabled() {
        val globallyEnabled = Settings.Secure.getInt(
            context.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        ) == 1
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        val expected = ComponentName(context, ReadOnlyCaptureService::class.java).flattenToString()
        check(
            globallyEnabled && containsEnabledAccessibilityService(enabledServices, expected),
        ) { "请先启用 CampusFlow 只读补采权限" }
    }

    @Synchronized
    private fun scheduleAccessibilityTimeout() {
        accessibilityTimeoutJob?.cancel()
        accessibilityTimeoutJob = scope.launch {
            delay(ACCESSIBILITY_SESSION_TIMEOUT_MS)
            stopAccessibilityCapture()
        }
    }

    private fun deviceId(): UUID {
        val existing = preferences.getString(DEVICE_ID_KEY, null)
        if (existing != null) return UUID.fromString(existing)
        return UUID.randomUUID().also {
            preferences.edit().putString(DEVICE_ID_KEY, it.toString()).apply()
        }
    }

    private fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    private fun uuid7(): String = UuidCreator.getTimeOrderedEpoch().toString()

    private companion object {
        const val DATABASE_NAME = "campusflow.db"
        const val PREFERENCES_NAME = "campusflow_runtime"
        const val BASE_URL_KEY = "base_url"
        const val DEVICE_ID_KEY = "device_id"
        const val MODEL_POLICY_URL = "https://platform.openai.com/docs/guides/your-data"
        const val MODEL_POLICY_VERSION = "fetched-2026-08-24"
        const val ACCESSIBILITY_SESSION_TIMEOUT_MS = 300_000L
    }
}

data class ProjectionCaptureRequest(
    val sourceChannelKey: String,
    val packageName: String,
)

fun projectionPreparationNeedsRestore(
    preparedSourceChannelKey: String?,
    request: ProjectionCaptureRequest,
): Boolean {
    check(
        preparedSourceChannelKey == null || preparedSourceChannelKey == request.sourceChannelKey,
    ) { "另一个 OCR 补采会话已经准备完成" }
    return preparedSourceChannelKey == null
}

internal fun correctionsFor(
    action: ReviewUiAction,
    correctedTitle: String?,
): List<FieldCorrection> = if (action == ReviewUiAction.CORRECT) {
    val title = requireNotNull(correctedTitle?.trim()?.takeIf(String::isNotEmpty)) {
        "纠正任务时必须填写新标题"
    }
    listOf(FieldCorrection(path = "title", value = JsonPrimitive(title)))
} else {
    emptyList()
}
