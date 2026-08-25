package io.campusflow.app.core.sync

import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.EvidenceEntity
import io.campusflow.app.core.database.SyncCursorEntity
import io.campusflow.app.core.database.TaskEntity
import io.campusflow.app.core.network.ApiService
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.HttpException

@Serializable
data class CachedTaskPayload(
    val applicability: String?,
    val deadlineOriginal: String?,
    val missingFields: List<String>,
    val versionHistory: List<Int>,
    val category: String? = null,
    val action: String? = null,
    val applicabilityReason: String? = null,
    val requiredMaterials: List<String> = emptyList(),
    val submissionUrl: String? = null,
    val relation: String? = null,
    val confidence: Double? = null,
)

data class PulledEvidence(
    val sourceEventUuid: String,
    val excerpt: String,
    val occurredAt: String,
    val contentSha256: String,
)

data class PulledTask(
    val id: String,
    val title: String,
    val status: String,
    val deadline: String?,
    val currentVersion: Int,
    val applicability: String?,
    val deadlineOriginal: String?,
    val missingFields: List<String>,
    val versionHistory: List<Int>,
    val evidence: List<PulledEvidence>,
)

data class TaskPullPage(val tasks: List<PulledTask>, val nextCursor: String?)

class InvalidTaskCursorException : IllegalStateException("Task cursor is invalid")

fun interface TaskPullApi {
    suspend fun pull(cursor: String?): TaskPullPage
}

class RetrofitTaskPullApi(private val api: ApiService) : TaskPullApi {
    override suspend fun pull(cursor: String?): TaskPullPage {
        val page = try {
            api.tasks(cursor)
        } catch (error: HttpException) {
            if (error.code() == 400 || error.code() == 410 || error.code() == 422) {
                throw InvalidTaskCursorException()
            }
            throw error
        }
        return TaskPullPage(
            tasks = page.items.map { summary ->
                val detail = api.task(summary.id.toString())
                PulledTask(
                    id = detail.id.toString(),
                    title = detail.title,
                    status = detail.status,
                    deadline = detail.deadline?.toString(),
                    currentVersion = detail.currentVersion,
                    applicability = detail.payload["applicability"]?.jsonPrimitive?.contentOrNull,
                    deadlineOriginal = detail.payload["deadline_original"]?.jsonPrimitive?.contentOrNull,
                    missingFields = detail.payload["missing_fields"]?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        .orEmpty(),
                    versionHistory = detail.versionHistory,
                    evidence = detail.evidence.map { evidence ->
                        PulledEvidence(
                            sourceEventUuid = evidence.sourceEventUuid.toString(),
                            excerpt = evidence.excerpt,
                            occurredAt = evidence.occurredAt.toString(),
                            contentSha256 = evidence.contentSha256,
                        )
                    },
                )
            },
            nextCursor = page.nextCursor,
        )
    }
}

enum class TaskPullResult { SUCCESS, RETRY }

suspend fun pullTasksOnce(
    database: AppDatabase,
    api: TaskPullApi,
    now: () -> String = { OffsetDateTime.now().toString() },
): TaskPullResult {
    val cursor = database.taskDao().cursor(TASK_CURSOR_COLLECTION)?.cursor
    val page = try {
        try {
            api.pull(cursor)
        } catch (_: InvalidTaskCursorException) {
            api.pull(null)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        return TaskPullResult.RETRY
    }
    database.withTransaction {
        page.tasks.forEach { task ->
            database.taskDao().upsertTasks(
                listOf(
                    TaskEntity(
                        id = task.id,
                        title = task.title,
                        status = task.status,
                        deadline = task.deadline,
                        currentVersion = task.currentVersion,
                        payloadJson = Json.encodeToString(
                            CachedTaskPayload(
                                applicability = task.applicability,
                                deadlineOriginal = task.deadlineOriginal,
                                missingFields = task.missingFields,
                                versionHistory = task.versionHistory,
                            ),
                        ),
                        updatedAt = now(),
                    ),
                ),
            )
            database.taskDao().deleteEvidenceForTask(task.id)
            database.taskDao().upsertEvidence(
                task.evidence.map { evidence ->
                    EvidenceEntity(
                        taskId = task.id,
                        sourceEventUuid = evidence.sourceEventUuid,
                        excerpt = evidence.excerpt,
                        occurredAt = evidence.occurredAt,
                        contentSha256 = evidence.contentSha256,
                    )
                },
            )
        }
        database.taskDao().upsertCursor(
            SyncCursorEntity(TASK_CURSOR_COLLECTION, page.nextCursor),
        )
    }
    return TaskPullResult.SUCCESS
}

data class TaskPullDependencies(val database: AppDatabase, val api: TaskPullApi)

object TaskPullRuntime {
    @Volatile
    var dependencies: TaskPullDependencies? = null
}

class TaskPullWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val dependencies = TaskPullRuntime.dependencies ?: return Result.retry()
        return when (pullTasksOnce(dependencies.database, dependencies.api)) {
            TaskPullResult.SUCCESS -> Result.success()
            TaskPullResult.RETRY -> Result.retry()
        }
    }
}

fun enqueueTaskPull(context: Context) {
    val request = OneTimeWorkRequestBuilder<TaskPullWorker>()
        .setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
        )
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
        TASK_PULL_WORK,
        ExistingWorkPolicy.KEEP,
        request,
    )
}

private const val TASK_CURSOR_COLLECTION = "tasks"
private const val TASK_PULL_WORK = "task-pull"
