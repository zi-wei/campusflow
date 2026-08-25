package io.campusflow.app.core.agent

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test

class ModelCatalogClientTest {
    private lateinit var server: MockWebServer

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
    fun fetchesAuthenticatedModelsAndReturnsCleanSortedIds() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "data": [
                    {"id": "zeta"},
                    {"id": " Alpha "},
                    {"id": ""},
                    {"id": "beta"},
                    {"id": "zeta"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val catalog = OpenAiCompatibleModelCatalog()

        val models = catalog.fetch(server.url("/v1").toString(), "test-key")

        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/models")
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-key")
        assertThat(models).containsExactly("Alpha", "beta", "zeta").inOrder()
    }

    @Test
    fun emptyCleanModelListThrowsStructuredFailure() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"data":[{"id":""},{"id":"   "}]}""",
            ),
        )
        val catalog = OpenAiCompatibleModelCatalog()

        val result = runCatching {
            catalog.fetch(server.url("/v1/").toString(), "test-key")
        }

        assertThat(result.exceptionOrNull()).isInstanceOf(ModelCatalogEmptyException::class.java)
    }

    @Test
    fun typedKeyAlwaysWinsForModelDiscovery() {
        val key = resolveModelCatalogApiKey(
            requestedBaseUrl = "https://new.example/v1",
            typedApiKey = " new-key ",
            storedConfig = storedConfig("https://old.example/v1/", "old-key"),
        )

        assertThat(key).isEqualTo("new-key")
    }

    @Test
    fun storedKeyIsOnlyUsedForTheSameNormalizedBaseUrl() {
        val key = resolveModelCatalogApiKey(
            requestedBaseUrl = "https://model.example/v1",
            typedApiKey = "",
            storedConfig = storedConfig("https://model.example/v1/", "stored-key"),
        )
        val changedHost = runCatching {
            resolveModelCatalogApiKey(
                requestedBaseUrl = "https://other.example/v1/",
                typedApiKey = "",
                storedConfig = storedConfig("https://model.example/v1/", "stored-key"),
            )
        }

        assertThat(key).isEqualTo("stored-key")
        assertThat(changedHost.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    private fun storedConfig(baseUrl: String, apiKey: String) = AgentConfig(
        baseUrl = baseUrl,
        model = "saved-model",
        apiKey = apiKey,
        profile = AgentProfile(),
    )
}
