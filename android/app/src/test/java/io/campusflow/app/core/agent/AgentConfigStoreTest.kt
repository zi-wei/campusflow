package io.campusflow.app.core.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AgentConfigStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: SecureAgentConfigStore

    @Before
    fun setUp() {
        context.getSharedPreferences("campusflow_agent", Context.MODE_PRIVATE)
            .edit().clear().commit()
        store = SecureAgentConfigStore(context, ReversibleTestSecretCipher())
    }

    @Test
    fun rejectsInsecureEndpointAndBlankModel() {
        val insecure = runCatching {
            store.save(draft(baseUrl = "http://model.example/v1/"))
        }
        val blankModel = runCatching {
            store.save(draft(model = "  "))
        }

        assertThat(insecure.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(blankModel.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun firstSaveRequiresApiKey() {
        val result = runCatching { store.save(draft(apiKey = "")) }

        assertThat(result.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun blankApiKeyOnLaterSavePreservesExistingSecret() {
        store.save(draft(apiKey = "secret-first"))

        val summary = store.save(
            draft(model = "model-next", apiKey = ""),
        )

        assertThat(summary.model).isEqualTo("model-next")
        assertThat(summary.hasApiKey).isTrue()
        assertThat(store.load()?.apiKey).isEqualTo("secret-first")
    }

    @Test
    fun blankApiKeyCannotMoveStoredSecretToAnotherModelHost() {
        store.save(draft(baseUrl = "https://first.example/v1/", apiKey = "first-secret"))

        val changedHost = runCatching {
            store.save(draft(baseUrl = "https://second.example/v1/", apiKey = ""))
        }

        assertThat(changedHost.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(store.load()?.baseUrl).isEqualTo("https://first.example/v1/")
        assertThat(store.load()?.apiKey).isEqualTo("first-secret")
    }

    @Test
    fun plaintextApiKeyIsNeverWrittenToPreferences() {
        store.save(draft(apiKey = "plain-secret-value"))

        val storedValues = context.getSharedPreferences("campusflow_agent", Context.MODE_PRIVATE)
            .all.values.joinToString("|")

        assertThat(storedValues).doesNotContain("plain-secret-value")
        assertThat(store.load()?.baseUrl).isEqualTo("https://model.example/v1/")
    }

    private fun draft(
        baseUrl: String = "https://model.example/v1",
        model: String = "campus-model",
        apiKey: String = "secret",
    ) = AgentConfigDraft(
        baseUrl = baseUrl,
        model = model,
        apiKey = apiKey,
        profile = AgentProfile(
            college = "计算机学院",
            grade = "2023级",
            major = "软件工程",
            className = "1班",
        ),
    )
}

private class ReversibleTestSecretCipher : AgentSecretCipher {
    override fun encrypt(plaintext: String): String = "sealed:${plaintext.reversed()}"

    override fun decrypt(encoded: String): String =
        encoded.removePrefix("sealed:").reversed()
}
