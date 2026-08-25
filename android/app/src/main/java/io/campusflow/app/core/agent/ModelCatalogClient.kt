package io.campusflow.app.core.agent

import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header

fun interface ModelCatalog {
    suspend fun fetch(baseUrl: String, apiKey: String): List<String>
}

@Serializable
data class ModelCatalogItem(val id: String)

@Serializable
data class ModelCatalogResponse(val data: List<ModelCatalogItem>)

class ModelCatalogEmptyException : IllegalStateException("模型服务没有返回可用模型")

class OpenAiCompatibleModelCatalog(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val json: Json = Json { ignoreUnknownKeys = true },
) : ModelCatalog {
    override suspend fun fetch(baseUrl: String, apiKey: String): List<String> {
        val normalizedBaseUrl = baseUrl.trim().trimEnd('/') + "/"
        val service = Retrofit.Builder()
            .baseUrl(normalizedBaseUrl)
            .client(client)
            .addConverterFactory(
                json.asConverterFactory("application/json".toMediaType()),
            )
            .build()
            .create(ModelCatalogService::class.java)
        val models = service.models("Bearer ${apiKey.trim()}")
            .data
            .map { it.id.trim() }
            .filter(String::isNotEmpty)
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
        if (models.isEmpty()) throw ModelCatalogEmptyException()
        return models
    }

    private interface ModelCatalogService {
        @GET("models")
        suspend fun models(
            @Header("Authorization") authorization: String,
        ): ModelCatalogResponse
    }
}

fun resolveModelCatalogApiKey(
    requestedBaseUrl: String,
    typedApiKey: String,
    storedConfig: AgentConfig?,
): String {
    val typed = typedApiKey.trim()
    if (typed.isNotEmpty()) return typed
    val normalizedRequestedUrl = normalizeAgentBaseUrl(requestedBaseUrl)
    val stored = requireNotNull(storedConfig) { "请填写 API Key" }
    require(normalizeAgentBaseUrl(stored.baseUrl) == normalizedRequestedUrl) {
        "模型地址已更改, 请填写该地址的 API Key"
    }
    return stored.apiKey
}
