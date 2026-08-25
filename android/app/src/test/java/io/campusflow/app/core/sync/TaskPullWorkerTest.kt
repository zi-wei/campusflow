package io.campusflow.app.core.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.SyncCursorEntity
import io.campusflow.app.core.network.ApiService
import io.campusflow.generated.infrastructure.Serializer
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TaskPullWorkerTest {
    @Test
    fun retrofitMapsBackendInvalidCursorResponseToFullResyncSignal() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(422)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"detail":{"code":"INVALID_TASK_CURSOR"}}"""),
        )
        server.start()
        try {
            val service = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(
                    Serializer.kotlinxSerializationJson.asConverterFactory(
                        "application/json".toMediaType(),
                    ),
                )
                .build()
                .create(ApiService::class.java)

            val failure = runCatching { RetrofitTaskPullApi(service).pull("stale") }
                .exceptionOrNull()

            assertThat(failure).isInstanceOf(InvalidTaskCursorException::class.java)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun invalidCursorPerformsOneFullResyncAndCommitsEvidenceWithCursor() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            database.taskDao().upsertCursor(SyncCursorEntity("tasks", "stale"))
            val api = FakeTaskPullApi()

            assertThat(pullTasksOnce(database, api, now = { "2026-08-24T12:00:00+08:00" }))
                .isEqualTo(TaskPullResult.SUCCESS)

            assertThat(api.requestedCursors).containsExactly("stale", null).inOrder()
            assertThat(database.taskDao().allTasks().single().title).isEqualTo("学籍信息登记")
            assertThat(database.taskDao().evidenceForTask(TASK_ID).single().excerpt)
                .isEqualTo("请于8月28日18:00前填写")
            assertThat(database.taskDao().cursor("tasks")?.cursor).isEqualTo("fresh")
        } finally {
            database.close()
        }
    }
}

private class FakeTaskPullApi : TaskPullApi {
    val requestedCursors = mutableListOf<String?>()

    override suspend fun pull(cursor: String?): TaskPullPage {
        requestedCursors += cursor
        if (cursor == "stale") throw InvalidTaskCursorException()
        return TaskPullPage(
            tasks = listOf(
                PulledTask(
                    id = TASK_ID,
                    title = "学籍信息登记",
                    status = "WAITING_REVIEW",
                    deadline = "2026-08-28T18:00:00+08:00",
                    currentVersion = 1,
                    applicability = "RELEVANT",
                    deadlineOriginal = "8月28日18:00前",
                    missingFields = emptyList(),
                    versionHistory = listOf(1),
                    evidence = listOf(
                        PulledEvidence(
                            sourceEventUuid = EVENT_ID,
                            excerpt = "请于8月28日18:00前填写",
                            occurredAt = "2026-08-24T12:00:00+08:00",
                            contentSha256 = "a".repeat(64),
                        ),
                    ),
                ),
            ),
            nextCursor = "fresh",
        )
    }
}

private const val TASK_ID = "018f78c8-7517-7a0d-8ab4-3b7749f8cc21"
private const val EVENT_ID = "018f78c8-7517-7a0d-8ab4-3b7749f8cc22"
