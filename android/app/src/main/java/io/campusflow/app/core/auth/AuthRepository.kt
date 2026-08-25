package io.campusflow.app.core.auth

import io.campusflow.app.core.network.AuthApi
import io.campusflow.generated.model.RefreshRequest
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AuthRepository(
    private val api: AuthApi,
    private val tokens: TokenStore,
    private val uuid7: () -> String,
) {
    private val refreshMutex = Mutex()
    private var pendingRefreshKey: String? = null

    suspend fun refreshAccessToken(failedAccessToken: String? = null): String? =
        refreshMutex.withLock {
            val currentAccessToken = tokens.accessToken()
            if (currentAccessToken != null && currentAccessToken != failedAccessToken) {
                return@withLock currentAccessToken
            }
            if (failedAccessToken != null && currentAccessToken == failedAccessToken) {
                tokens.setAccessToken(null)
            }
            val refreshToken = tokens.refreshToken() ?: return@withLock null
            val requestKey = pendingRefreshKey ?: uuid7().also { pendingRefreshKey = it }
            try {
                val result = api.refresh(requestKey, RefreshRequest(refreshToken))
                tokens.setAccessToken(result.accessToken)
                tokens.setRefreshToken(result.refreshToken)
                pendingRefreshKey = null
                result.accessToken
            } catch (_: IOException) {
                null
            } catch (_: Exception) {
                pendingRefreshKey = null
                tokens.clear()
                null
            }
        }
}
