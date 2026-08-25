package io.campusflow.app.core.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface TokenStore {
    fun accessToken(): String?

    fun setAccessToken(value: String?)

    fun refreshToken(): String?

    fun setRefreshToken(value: String?)

    fun clear() {
        setAccessToken(null)
        setRefreshToken(null)
    }
}

class SecureTokenStore(context: Context) : TokenStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    @Volatile
    private var access: String? = null

    override fun accessToken(): String? = access

    override fun setAccessToken(value: String?) {
        access = value
    }

    override fun refreshToken(): String? {
        val encoded = preferences.getString(REFRESH_TOKEN_KEY, null) ?: return null
        return try {
            val parts = encoded.split('.', limit = 2)
            require(parts.size == 2)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(),
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(parts[0], Base64.NO_WRAP)),
            )
            val plaintext = cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
            plaintext.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            preferences.edit().remove(REFRESH_TOKEN_KEY).apply()
            null
        }
    }

    override fun setRefreshToken(value: String?) {
        if (value == null) {
            preferences.edit().remove(REFRESH_TOKEN_KEY).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val encoded = listOf(cipher.iv, ciphertext).joinToString(".") {
            Base64.encodeToString(it, Base64.NO_WRAP)
        }
        preferences.edit().putString(REFRESH_TOKEN_KEY, encoded).apply()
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
        const val KEY_ALIAS = "campusflow_refresh_token"
        const val PREFERENCES_NAME = "campusflow_auth"
        const val REFRESH_TOKEN_KEY = "refresh_token_ciphertext"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
