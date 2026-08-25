package io.campusflow.app.core.network

import io.campusflow.app.core.auth.AuthRepository
import io.campusflow.app.core.auth.TokenStore
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

class AuthInterceptor(private val tokens: TokenStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokens.accessToken()
        val request = if (token == null) {
            chain.request()
        } else {
            chain.request().newBuilder().bearer(token).build()
        }
        return chain.proceed(request)
    }
}

class CampusFlowAuthenticator(
    private val repository: AuthRepository,
    private val tokens: TokenStore,
) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.priorResponse != null) return null
        val failedToken = response.request.header(AUTHORIZATION)?.removePrefix(BEARER_PREFIX)
        val currentToken = tokens.accessToken()
        if (currentToken != null && currentToken != failedToken) {
            return response.request.newBuilder().bearer(currentToken).build()
        }
        val refreshed = runBlocking { repository.refreshAccessToken(failedToken) } ?: return null
        if (refreshed == failedToken) return null
        return response.request.newBuilder().bearer(refreshed).build()
    }
}

private fun Request.Builder.bearer(token: String): Request.Builder =
    header(AUTHORIZATION, "$BEARER_PREFIX$token")

private const val AUTHORIZATION = "Authorization"
private const val BEARER_PREFIX = "Bearer "
