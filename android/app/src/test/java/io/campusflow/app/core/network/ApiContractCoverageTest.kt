package io.campusflow.app.core.network

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header

class ApiContractCoverageTest {
    @Test
    fun apiServiceCoversGateAOperationsAndProtectsWrites() {
        val methods = ApiService::class.java.declaredMethods
        assertThat(methods.map { it.name }.toSet()).containsExactlyElementsIn(
            setOf(
                "bootstrap", "confirmRecoveryCodes", "login", "refresh", "logout", "recover",
                "devices", "revokeDevice", "profile", "updateProfile", "consent", "modelStatus",
                "sourceChannels", "registerSource", "updateSource", "deleteSource", "uploadEvent",
                "uploadBatch", "tasks", "task", "reviewTask", "deleteTask",
            ),
        )

        methods.filter { it.getAnnotation(GET::class.java) == null }.forEach { method ->
            val hasKey = method.parameterAnnotations.flatten().filterIsInstance<Header>().any {
                it.value == "Idempotency-Key"
            }
            assertThat(hasKey).isTrue()
        }

        methods.forEach { method ->
            method.parameterAnnotations.forEachIndexed { index, annotations ->
                if (annotations.none { it is Body }) return@forEachIndexed
                assertThat(method.parameterTypes[index].declaredFields.map { it.name })
                    .doesNotContain("idempotency_key")
            }
        }
    }
}
