package io.campusflow.app.core.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class CompatibleModelClientTest {
    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsAuthenticatedChatCompletionAndParsesTask() = runTest {
        server.enqueue(modelResponse(validAnalysis()))
        val analyzer = OpenAiCompatibleNoticeAnalyzer(json = json)

        val result = analyzer.analyze(config(), input())

        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/chat/completions")
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-key")
        assertThat(request.body.readUtf8()).contains("\"model\":\"campus-model\"")
        assertThat(result.title).isEqualTo("学籍登记")
        assertThat(result.requiredMaterialNames).containsExactly("学生证")
        assertThat(result.confidence).isWithin(0.0001).of(0.95)
    }

    @Test
    fun invalidStructureGetsOneRepairAttempt() = runTest {
        server.enqueue(contentResponse("not-json"))
        server.enqueue(modelResponse(validAnalysis(title = "修复后的任务")))
        val analyzer = OpenAiCompatibleNoticeAnalyzer(json = json)

        val result = analyzer.analyze(config(), input())

        assertThat(result.title).isEqualTo("修复后的任务")
        assertThat(server.requestCount).isEqualTo(2)
        server.takeRequest()
        assertThat(server.takeRequest().body.readUtf8()).contains("上一次输出不符合 JSON 结构")
    }

    @Test
    fun twoInvalidStructuresFailWithoutFurtherCalls() = runTest {
        server.enqueue(contentResponse("invalid-one"))
        server.enqueue(contentResponse("invalid-two"))
        val analyzer = OpenAiCompatibleNoticeAnalyzer(json = json)

        val result = runCatching { analyzer.analyze(config(), input()) }

        assertThat(result.exceptionOrNull())
            .isInstanceOf(ModelOutputInvalidException::class.java)
        assertThat(server.requestCount).isEqualTo(2)
    }

    private fun config() = AgentConfig(
        baseUrl = server.url("/v1/").toString(),
        model = "campus-model",
        apiKey = "test-key",
        profile = input().profile,
    )

    private fun input() = NoticeAnalysisInput(
        eventId = "018f78c8-7517-7a0d-8ab4-3b7749f8cc41",
        occurredAt = "2026-08-24T12:00:00+08:00",
        senderLabel = "通知发布人",
        text = "请于 8 月 28 日前完成学籍登记并携带学生证",
        profile = AgentProfile("计算机学院", "2023级", "软件工程", "1班"),
    )

    private fun validAnalysis(title: String = "学籍登记") = NoticeAnalysis(
        title = title,
        category = "registration",
        action = "填写学籍登记表",
        applicability = ApplicabilityLabel.RELEVANT,
        applicabilityReason = "适用于当前年级",
        deadlineOriginal = "8 月 28 日前",
        deadlineValue = "2026-08-28T18:00:00+08:00",
        requiredMaterialNames = listOf("学生证"),
        submissionUrl = null,
        missingInformation = emptyList(),
        relation = NoticeRelation.NEW,
        evidenceQuote = "完成学籍登记并携带学生证",
        confidence = 0.95,
    )

    private fun modelResponse(analysis: NoticeAnalysis): MockResponse =
        contentResponse(json.encodeToString(analysis))

    private fun contentResponse(content: String): MockResponse {
        val body = json.encodeToString(
            ChatCompletionResponse(
                choices = listOf(ChatChoice(ChatMessage(role = "assistant", content = content))),
            ),
        )
        return MockResponse().setResponseCode(200).setBody(body)
    }
}
