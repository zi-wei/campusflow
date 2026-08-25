package io.campusflow.app.core.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable

@Serializable
data class AgentProfile(
    val college: String = "",
    val grade: String = "",
    val major: String = "",
    val className: String = "",
)

data class AgentConfigDraft(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val profile: AgentProfile,
)

data class AgentConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val profile: AgentProfile,
)

data class AgentConfigSummary(
    val baseUrl: String,
    val model: String,
    val profile: AgentProfile,
    val hasApiKey: Boolean,
)

interface AgentConfigStore {
    fun load(): AgentConfig?

    fun summary(): AgentConfigSummary?

    fun save(draft: AgentConfigDraft): AgentConfigSummary

    fun clear()
}

interface AgentSecretCipher {
    fun encrypt(plaintext: String): String

    fun decrypt(encoded: String): String
}

class SecureAgentConfigStore(
    context: Context,
    private val secretCipher: AgentSecretCipher = AndroidKeystoreAgentSecretCipher(),
) : AgentConfigStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun load(): AgentConfig? {
        val stored = summary() ?: return null
        val encodedKey = preferences.getString(API_KEY, null) ?: return null
        val apiKey = runCatching { secretCipher.decrypt(encodedKey) }.getOrElse {
            preferences.edit().remove(API_KEY).apply()
            return null
        }
        return AgentConfig(
            baseUrl = stored.baseUrl,
            model = stored.model,
            apiKey = apiKey,
            profile = stored.profile,
        )
    }

    override fun summary(): AgentConfigSummary? {
        val baseUrl = preferences.getString(BASE_URL, null) ?: return null
        val model = preferences.getString(MODEL, null) ?: return null
        return AgentConfigSummary(
            baseUrl = baseUrl,
            model = model,
            profile = AgentProfile(
                college = preferences.getString(COLLEGE, "").orEmpty(),
                grade = preferences.getString(GRADE, "").orEmpty(),
                major = preferences.getString(MAJOR, "").orEmpty(),
                className = preferences.getString(CLASS_NAME, "").orEmpty(),
            ),
            hasApiKey = preferences.contains(API_KEY),
        )
    }

    override fun save(draft: AgentConfigDraft): AgentConfigSummary {
        val baseUrl = normalizeAgentBaseUrl(draft.baseUrl)
        val model = draft.model.trim()
        require(model.isNotEmpty()) { "模型名称不能为空" }
        val existingKey = preferences.getString(API_KEY, null)
        val existingBaseUrl = preferences.getString(BASE_URL, null)
        val newKey = draft.apiKey.trim()
        require(
            newKey.isNotEmpty() || (existingKey != null && existingBaseUrl == baseUrl),
        ) { "首次配置或更改模型地址时必须填写 API Key" }
        val encodedKey = if (newKey.isNotEmpty()) {
            secretCipher.encrypt(newKey)
        } else {
            requireNotNull(existingKey)
        }
        preferences.edit()
            .putString(BASE_URL, baseUrl)
            .putString(MODEL, model)
            .putString(API_KEY, encodedKey)
            .putString(COLLEGE, draft.profile.college.trim())
            .putString(GRADE, draft.profile.grade.trim())
            .putString(MAJOR, draft.profile.major.trim())
            .putString(CLASS_NAME, draft.profile.className.trim())
            .apply()
        return requireNotNull(summary())
    }

    override fun clear() {
        preferences.edit().clear().apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "campusflow_agent"
        const val BASE_URL = "base_url"
        const val MODEL = "model"
        const val API_KEY = "api_key_ciphertext"
        const val COLLEGE = "college"
        const val GRADE = "grade"
        const val MAJOR = "major"
        const val CLASS_NAME = "class_name"
    }
}

fun normalizeAgentBaseUrl(value: String): String {
    val trimmed = value.trim()
    val uri = runCatching { URI(trimmed) }.getOrNull()
    require(
        uri != null && uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null,
    ) { "只允许 HTTPS 模型地址" }
    return trimmed.trimEnd('/') + "/"
}

private class AndroidKeystoreAgentSecretCipher : AgentSecretCipher {
    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return listOf(cipher.iv, ciphertext).joinToString(".") {
            Base64.encodeToString(it, Base64.NO_WRAP)
        }
    }

    override fun decrypt(encoded: String): String {
        val parts = encoded.split('.', limit = 2)
        require(parts.size == 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(GCM_TAG_BITS, Base64.decode(parts[0], Base64.NO_WRAP)),
        )
        return cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
            .toString(Charsets.UTF_8)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "campusflow_agent_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
