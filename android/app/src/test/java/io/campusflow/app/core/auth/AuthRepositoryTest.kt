package io.campusflow.app.core.auth

import com.google.common.truth.Truth.assertThat
import io.campusflow.app.core.network.AuthApi
import io.campusflow.generated.model.RefreshRequest
import io.campusflow.generated.model.TokenPair
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Test

class AuthRepositoryTest {
    @Test
    fun concurrentCallersShareOneRefresh() = runTest {
        val api = FakeAuthApi(TokenPair("new-access", "new-refresh"))
        val store = InMemoryTokenStore(refresh = "old-refresh")
        val repository = AuthRepository(api, store) {
            "018f78c8-7517-7a0d-8ab4-3b7749f8cc41"
        }

        val results = List(5) { async { repository.refreshAccessToken() } }.awaitAll()

        assertThat(results).containsExactlyElementsIn(List(5) { "new-access" })
        assertThat(api.refreshCalls).isEqualTo(1)
        assertThat(store.refreshToken()).isEqualTo("new-refresh")
    }

    @Test
    fun networkRetryReusesRefreshIdempotencyKey() = runTest {
        val api = FakeAuthApi(TokenPair("new-access", "new-refresh"), failFirst = true)
        val store = InMemoryTokenStore(refresh = "old-refresh")
        var nextKey = 0
        val repository = AuthRepository(api, store) { "key-${++nextKey}" }

        assertThat(repository.refreshAccessToken()).isNull()
        assertThat(repository.refreshAccessToken()).isEqualTo("new-access")

        assertThat(api.keys).containsExactly("key-1", "key-1").inOrder()
    }
}

private class FakeAuthApi(
    private val result: TokenPair,
    private val failFirst: Boolean = false,
) : AuthApi {
    var refreshCalls = 0
    val keys = mutableListOf<String>()

    override suspend fun refresh(key: String, body: RefreshRequest): TokenPair {
        refreshCalls += 1
        keys += key
        if (failFirst && refreshCalls == 1) throw IOException("offline")
        return result
    }
}

private class InMemoryTokenStore(
    private var access: String? = null,
    private var refresh: String? = null,
) : TokenStore {
    override fun accessToken(): String? = access

    override fun setAccessToken(value: String?) {
        access = value
    }

    override fun refreshToken(): String? = refresh

    override fun setRefreshToken(value: String?) {
        refresh = value
    }
}
