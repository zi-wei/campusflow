package io.campusflow.app.core.agent

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CaptureEventEntity
import io.campusflow.app.core.database.EncryptedPayload
import io.campusflow.app.core.database.EventPayload
import io.campusflow.app.core.database.PayloadCipher
import io.campusflow.app.core.sync.CachedTaskPayload
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LocalAgentCoordinatorTest {
    @Test
    fun successfulAnalysisWritesOneTaskAndOneEvidenceIdempotently() = runTest {
        val database = database()
        try {
            database.captureDao().insert(captureEvent())
            val analyzer = RecordingAnalyzer(analysis())
            val coordinator = LocalAgentCoordinator(
                database = database,
                cipher = StaticPayloadCipher(),
                configStore = StaticAgentConfigStore(config()),
                analyzer = analyzer,
                now = { "2026-08-25T00:10:00+08:00" },
            )

            assertThat(coordinator.analyze(EVENT_ID)).isEqualTo(LocalAnalysisResult.COMPLETED)
            assertThat(coordinator.analyze(EVENT_ID))
                .isEqualTo(LocalAnalysisResult.ALREADY_PROCESSED)

            val task = requireNotNull(database.taskDao().task(EVENT_ID))
            val payload = Json.decodeFromString<CachedTaskPayload>(requireNotNull(task.payloadJson))
            val evidence = database.taskDao().evidenceForTask(EVENT_ID)
            assertThat(analyzer.calls).isEqualTo(1)
            assertThat(task.title).isEqualTo("学籍登记")
            assertThat(task.status).isEqualTo("APPLICABILITY_CHECKED")
            assertThat(payload.action).isEqualTo("填写登记表")
            assertThat(payload.requiredMaterials).containsExactly("学生证")
            assertThat(evidence).hasSize(1)
            assertThat(evidence.single().excerpt).isEqualTo("请完成学籍登记")
            assertThat(evidence.single().contentSha256).hasLength(64)
        } finally {
            database.close()
        }
    }

    @Test
    fun stateDerivationPrioritizesCancellationApplicabilityMissingFieldsAndConfidence() {
        assertThat(localTaskState(analysis(relation = NoticeRelation.CANCELLATION)))
            .isEqualTo("CANCELLED")
        assertThat(localTaskState(analysis(applicability = ApplicabilityLabel.IRRELEVANT)))
            .isEqualTo("IRRELEVANT")
        assertThat(localTaskState(analysis(missingInformation = listOf("提交入口"))))
            .isEqualTo("WAITING_CONTEXT")
        assertThat(localTaskState(analysis(confidence = 0.69)))
            .isEqualTo("NEEDS_USER_REVIEW")
        assertThat(localTaskState(analysis())).isEqualTo("APPLICABILITY_CHECKED")
    }

    @Test
    fun localReviewUpdatesStatusTitleAndVersionWithoutServer() = runTest {
        val database = database()
        try {
            database.captureDao().insert(captureEvent())
            val coordinator = LocalAgentCoordinator(
                database = database,
                cipher = StaticPayloadCipher(),
                configStore = StaticAgentConfigStore(config()),
                analyzer = RecordingAnalyzer(analysis(confidence = 0.60)),
                now = { "2026-08-25T00:10:00+08:00" },
            )
            coordinator.analyze(EVENT_ID)

            coordinator.review(
                taskId = EVENT_ID,
                action = LocalReviewAction.CORRECT,
                expectedVersion = 1,
                correctedTitle = "学籍信息登记",
            )

            val task = requireNotNull(database.taskDao().task(EVENT_ID))
            assertThat(task.title).isEqualTo("学籍信息登记")
            assertThat(task.status).isEqualTo("CONFIRMED")
            assertThat(task.currentVersion).isEqualTo(2)
            assertThat(
                runCatching {
                    coordinator.review(EVENT_ID, LocalReviewAction.CONFIRM, 1, null)
                }.exceptionOrNull(),
            ).isInstanceOf(LocalTaskVersionConflictException::class.java)
        } finally {
            database.close()
        }
    }

    @Test
    fun eventRemovedWhileAnalyzingCannotCreateAnOrphanTask() = runTest {
        val database = database()
        try {
            database.captureDao().insert(captureEvent())
            val coordinator = LocalAgentCoordinator(
                database = database,
                cipher = StaticPayloadCipher(),
                configStore = StaticAgentConfigStore(config()),
                analyzer = NoticeAnalyzer { _, _ ->
                    database.captureDao().deleteAcknowledged(listOf(EVENT_ID))
                    analysis()
                },
            )

            val result = coordinator.analyze(EVENT_ID)

            assertThat(result).isEqualTo(LocalAnalysisResult.NOT_FOUND)
            assertThat(database.taskDao().task(EVENT_ID)).isNull()
            assertThat(database.taskDao().evidenceForTask(EVENT_ID)).isEmpty()
        } finally {
            database.close()
        }
    }

    private fun database(): AppDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private fun captureEvent() = CaptureEventEntity(
        idempotencyKey = EVENT_ID,
        sourceChannelKey = null,
        captureMethod = "NOTIFICATION",
        occurredAt = "2026-08-24T12:00:00+08:00",
        adapterVersion = "dingtalk-notification-v2",
        payloadIv = byteArrayOf(1),
        payloadCiphertext = byteArrayOf(2),
        state = "HELD_UNBOUND",
        candidateId = "candidate-1",
    )

    private fun config() = AgentConfig(
        baseUrl = "https://model.example/v1/",
        model = "campus-model",
        apiKey = "secret",
        profile = AgentProfile("计算机学院", "2023级", "软件工程", "1班"),
    )

    private fun analysis(
        applicability: ApplicabilityLabel = ApplicabilityLabel.RELEVANT,
        missingInformation: List<String> = emptyList(),
        relation: NoticeRelation = NoticeRelation.NEW,
        confidence: Double = 0.95,
    ) = NoticeAnalysis(
        title = "学籍登记",
        category = "registration",
        action = "填写登记表",
        applicability = applicability,
        applicabilityReason = "适用于当前年级",
        deadlineOriginal = "8 月 28 日前",
        deadlineValue = "2026-08-28T18:00:00+08:00",
        requiredMaterialNames = listOf("学生证"),
        submissionUrl = "https://example.edu/form",
        missingInformation = missingInformation,
        relation = relation,
        evidenceQuote = "请完成学籍登记",
        confidence = confidence,
    )
}

private class StaticPayloadCipher : PayloadCipher {
    override fun encrypt(payload: EventPayload): EncryptedPayload = error("not used")

    override fun decrypt(entity: CaptureEventEntity): EventPayload = EventPayload(
        senderLabel = "通知发布人",
        normalizedText = "请完成学籍登记",
    )
}

private class StaticAgentConfigStore(private val value: AgentConfig?) : AgentConfigStore {
    override fun load(): AgentConfig? = value
    override fun summary(): AgentConfigSummary? = value?.let {
        AgentConfigSummary(it.baseUrl, it.model, it.profile, hasApiKey = true)
    }
    override fun save(draft: AgentConfigDraft): AgentConfigSummary = error("not used")
    override fun clear() = Unit
}

private class RecordingAnalyzer(private val result: NoticeAnalysis) : NoticeAnalyzer {
    var calls = 0

    override suspend fun analyze(
        config: AgentConfig,
        input: NoticeAnalysisInput,
    ): NoticeAnalysis {
        calls += 1
        return result
    }
}

private const val EVENT_ID = "018f78c8-7517-7a0d-8ab4-3b7749f8cd01"
