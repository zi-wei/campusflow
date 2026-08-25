package io.campusflow.app.core.agent

import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

@Serializable
enum class ApplicabilityLabel { RELEVANT, IRRELEVANT, UNKNOWN }

@Serializable
enum class NoticeRelation { NEW, SUPPLEMENT, CORRECTION, CANCELLATION }

@Serializable
data class NoticeAnalysisInput(
    val eventId: String,
    val occurredAt: String,
    val senderLabel: String?,
    val text: String,
    val profile: AgentProfile,
)

@Serializable
data class NoticeAnalysis(
    val title: String,
    val category: String,
    val action: String,
    val applicability: ApplicabilityLabel,
    val applicabilityReason: String,
    val deadlineOriginal: String?,
    val deadlineValue: String?,
    val requiredMaterialNames: List<String> = emptyList(),
    val submissionUrl: String?,
    val missingInformation: List<String> = emptyList(),
    val relation: NoticeRelation,
    val evidenceQuote: String,
    val confidence: Double,
)

@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
)

@Serializable
data class ChatResponseFormat(val type: String = "json_object")

@Serializable
data class ChatCompletionRequest(
    val model: String,
    val messages: List<ChatMessage>,
    @SerialName("response_format")
    val responseFormat: ChatResponseFormat = ChatResponseFormat(),
)

@Serializable
data class ChatChoice(val message: ChatMessage)

@Serializable
data class ChatCompletionResponse(val choices: List<ChatChoice>)

fun interface NoticeAnalyzer {
    suspend fun analyze(config: AgentConfig, input: NoticeAnalysisInput): NoticeAnalysis
}

class ModelOutputInvalidException : IllegalStateException("模型连续两次返回无效任务结构")

class ModelProviderException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

class OpenAiCompatibleNoticeAnalyzer(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(45, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    },
) : NoticeAnalyzer {
    override suspend fun analyze(
        config: AgentConfig,
        input: NoticeAnalysisInput,
    ): NoticeAnalysis {
        val service = Retrofit.Builder()
            .baseUrl(config.baseUrl)
            .client(client)
            .addConverterFactory(
                json.asConverterFactory("application/json".toMediaType()),
            )
            .build()
            .create(ChatCompletionService::class.java)
        repeat(MAX_ATTEMPTS) { attempt ->
            val response = try {
                service.complete(
                    authorization = "Bearer ${config.apiKey}",
                    request = ChatCompletionRequest(
                        model = config.model,
                        messages = promptMessages(input, repair = attempt > 0),
                    ),
                )
            } catch (error: Exception) {
                throw ModelProviderException("模型服务调用失败", error)
            }
            val content = response.choices.firstOrNull()?.message?.content.orEmpty()
            val parsed = runCatching {
                json.decodeFromString<NoticeAnalysis>(content).validated()
            }.getOrNull()
            if (parsed != null) return parsed
        }
        throw ModelOutputInvalidException()
    }

    private fun promptMessages(input: NoticeAnalysisInput, repair: Boolean): List<ChatMessage> {
        val repairInstruction = if (repair) {
            "上一次输出不符合 JSON 结构. 重新检查全部字段并只返回合法 JSON 对象."
        } else {
            ""
        }
        return listOf(
            ChatMessage(
                role = "system",
                content = SYSTEM_PROMPT,
            ),
            ChatMessage(
                role = "user",
                content = buildString {
                    if (repairInstruction.isNotEmpty()) appendLine(repairInstruction)
                    append(json.encodeToString(input))
                },
            ),
        )
    }

    private fun NoticeAnalysis.validated(): NoticeAnalysis {
        require(title.isNotBlank() && title.length <= 200)
        require(category.isNotBlank() && category.length <= 80)
        require(action.isNotBlank() && action.length <= 500)
        require(applicabilityReason.length <= 500)
        require(deadlineOriginal == null || deadlineOriginal.length <= 200)
        deadlineValue?.let(OffsetDateTime::parse)
        require(requiredMaterialNames.size <= 30)
        require(requiredMaterialNames.all { it.isNotBlank() && it.length <= 100 })
        require(submissionUrl == null || submissionUrl.length <= 2_048)
        require(missingInformation.size <= 30)
        require(missingInformation.all { it.isNotBlank() && it.length <= 200 })
        require(evidenceQuote.isNotBlank() && evidenceQuote.length <= 500)
        require(confidence in 0.0..1.0)
        return this
    }

    private interface ChatCompletionService {
        @POST("chat/completions")
        suspend fun complete(
            @Header("Authorization") authorization: String,
            @Body request: ChatCompletionRequest,
        ): ChatCompletionResponse
    }

    private companion object {
        const val MAX_ATTEMPTS = 2
        val SYSTEM_PROMPT = """
            你负责把校园通知转换为可执行任务. 只能输出单个 JSON 对象, 禁止 Markdown.
            必须包含字段: title, category, action, applicability, applicabilityReason,
            deadlineOriginal, deadlineValue, requiredMaterialNames, submissionUrl,
            missingInformation, relation, evidenceQuote, confidence.
            applicability 只能为 RELEVANT, IRRELEVANT, UNKNOWN.
            relation 只能为 NEW, SUPPLEMENT, CORRECTION, CANCELLATION.
            deadlineValue 使用带时区的 ISO-8601, 无法确定时填 null.
            evidenceQuote 必须直接摘自通知正文, confidence 必须位于 0 到 1.
        """.trimIndent()
    }
}
