package io.campusflow.app.core.agent

import androidx.room.withTransaction
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.EvidenceEntity
import io.campusflow.app.core.database.PayloadCipher
import io.campusflow.app.core.database.TaskEntity
import io.campusflow.app.core.sync.CachedTaskPayload
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class LocalAnalysisResult {
    COMPLETED,
    ALREADY_PROCESSED,
    NOT_CONFIGURED,
    NOT_FOUND,
    IN_PROGRESS,
    FAILED,
}

enum class LocalAgentPhase { NOT_CONFIGURED, READY, ANALYZING, ERROR }

enum class LocalReviewAction { CONFIRM, CORRECT, MARK_IRRELEVANT }

class LocalTaskVersionConflictException :
    IllegalStateException("任务版本已更新, 请重新加载")

data class LocalAgentRuntimeState(
    val phase: LocalAgentPhase,
    val message: String? = null,
)

class LocalAgentCoordinator(
    private val database: AppDatabase,
    private val cipher: PayloadCipher,
    private val configStore: AgentConfigStore,
    private val analyzer: NoticeAnalyzer,
    private val json: Json = Json { explicitNulls = false },
    private val now: () -> String = { OffsetDateTime.now().toString() },
) {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val mutableState = MutableStateFlow(
        if (configStore.load() == null) {
            LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED)
        } else {
            LocalAgentRuntimeState(LocalAgentPhase.READY)
        },
    )
    val state: StateFlow<LocalAgentRuntimeState> = mutableState.asStateFlow()

    suspend fun analyze(eventId: String): LocalAnalysisResult {
        if (database.taskDao().task(eventId) != null) {
            return LocalAnalysisResult.ALREADY_PROCESSED
        }
        val config = configStore.load() ?: run {
            mutableState.value = LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED)
            return LocalAnalysisResult.NOT_CONFIGURED
        }
        if (!inFlight.add(eventId)) return LocalAnalysisResult.IN_PROGRESS
        return try {
            val event = database.captureDao().byId(eventId)
                ?: return LocalAnalysisResult.NOT_FOUND
            mutableState.value = LocalAgentRuntimeState(LocalAgentPhase.ANALYZING)
            val payload = cipher.decrypt(event)
            val analysis = analyzer.analyze(
                config,
                NoticeAnalysisInput(
                    eventId = event.idempotencyKey,
                    occurredAt = event.occurredAt,
                    senderLabel = payload.senderLabel,
                    text = payload.normalizedText,
                    profile = config.profile,
                ),
            )
            val cachedPayload = CachedTaskPayload(
                applicability = analysis.applicability.name,
                deadlineOriginal = analysis.deadlineOriginal,
                missingFields = analysis.missingInformation,
                versionHistory = listOf(1),
                category = analysis.category,
                action = analysis.action,
                applicabilityReason = analysis.applicabilityReason,
                requiredMaterials = analysis.requiredMaterialNames,
                submissionUrl = analysis.submissionUrl,
                relation = analysis.relation.name,
                confidence = analysis.confidence,
            )
            var eventRemoved = false
            database.withTransaction {
                if (database.captureDao().byId(eventId) == null) {
                    eventRemoved = true
                } else if (database.taskDao().task(eventId) == null) {
                    database.taskDao().upsertTasks(
                        listOf(
                            TaskEntity(
                                id = eventId,
                                title = analysis.title,
                                status = localTaskState(analysis),
                                deadline = analysis.deadlineValue,
                                currentVersion = 1,
                                payloadJson = json.encodeToString(cachedPayload),
                                updatedAt = now(),
                            ),
                        ),
                    )
                    database.taskDao().upsertEvidence(
                        listOf(
                            EvidenceEntity(
                                taskId = eventId,
                                sourceEventUuid = eventId,
                                excerpt = analysis.evidenceQuote,
                                occurredAt = event.occurredAt,
                                contentSha256 = sha256(analysis.evidenceQuote),
                            ),
                        ),
                    )
                }
            }
            if (eventRemoved) {
                mutableState.value = LocalAgentRuntimeState(LocalAgentPhase.READY)
                return LocalAnalysisResult.NOT_FOUND
            }
            mutableState.value = LocalAgentRuntimeState(LocalAgentPhase.READY)
            LocalAnalysisResult.COMPLETED
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = LocalAgentRuntimeState(
                LocalAgentPhase.ERROR,
                error.message ?: "通知解析失败",
            )
            LocalAnalysisResult.FAILED
        } finally {
            inFlight.remove(eventId)
        }
    }

    suspend fun analyzePending(limit: Int = 50): Int {
        if (configStore.load() == null) {
            mutableState.value = LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED)
            return 0
        }
        var completed = 0
        database.captureDao().pendingLocalAnalysis(limit).forEach { event ->
            if (analyze(event.idempotencyKey) == LocalAnalysisResult.COMPLETED) completed += 1
        }
        return completed
    }

    suspend fun review(
        taskId: String,
        action: LocalReviewAction,
        expectedVersion: Int,
        correctedTitle: String?,
    ) {
        val task = requireNotNull(database.taskDao().task(taskId)) { "本地任务不存在" }
        val title = if (action == LocalReviewAction.CORRECT) {
            requireNotNull(correctedTitle).trim().also {
                require(it.isNotEmpty() && it != task.title) { "纠正任务时必须填写新标题" }
            }
        } else {
            task.title
        }
        val status = if (action == LocalReviewAction.MARK_IRRELEVANT) {
            "IRRELEVANT"
        } else {
            "CONFIRMED"
        }
        val updated = database.taskDao().reviewLocalTask(
            taskId = taskId,
            expectedVersion = expectedVersion,
            title = title,
            status = status,
            updatedAt = now(),
        )
        if (updated != 1) throw LocalTaskVersionConflictException()
    }

    fun configurationChanged() {
        mutableState.value = if (configStore.load() == null) {
            LocalAgentRuntimeState(LocalAgentPhase.NOT_CONFIGURED)
        } else {
            LocalAgentRuntimeState(LocalAgentPhase.READY)
        }
    }
}

fun localTaskState(analysis: NoticeAnalysis): String = when {
    analysis.relation == NoticeRelation.CANCELLATION -> "CANCELLED"
    analysis.applicability == ApplicabilityLabel.IRRELEVANT -> "IRRELEVANT"
    analysis.missingInformation.isNotEmpty() -> "WAITING_CONTEXT"
    analysis.confidence < 0.70 -> "NEEDS_USER_REVIEW"
    else -> "APPLICABILITY_CHECKED"
}

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
