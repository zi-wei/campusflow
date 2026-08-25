package io.campusflow.app.feature.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import java.net.URI

sealed interface AuthUiState

data class ServiceSetup(val baseUrl: String = "") : AuthUiState
data class Bootstrap(val baseUrl: String, val password: String = "") : AuthUiState
data class RecoveryCodes(val codes: List<String>, val saved: Boolean = false) : AuthUiState
data class ProfileSetup(
    val college: String = "",
    val grade: String = "",
    val major: String = "",
    val className: String = "",
) : AuthUiState
data class ModelConsent(val policyUrl: String, val provider: String) : AuthUiState
data class Login(val password: String = "") : AuthUiState
data class Recover(val recoveryCode: String = "", val newPassword: String = "") : AuthUiState
data object Authenticated : AuthUiState
data class Error(val message: String, val previous: AuthUiState) : AuthUiState

object AuthRules {
    val allowedModelFields = listOf(
        "message_text",
        "college",
        "grade",
        "major",
        "class_name",
    )

    fun validBaseUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)

    fun validPassword(value: String): Boolean = value.length >= 12

    fun validProfile(college: String, grade: String, major: String, className: String): Boolean =
        listOf(college, grade, major, className).all { it.isNotBlank() }
}

class AuthViewModel : ViewModel() {
    var state: AuthUiState by mutableStateOf(ServiceSetup())
        private set

    fun useService(baseUrl: String) {
        if (AuthRules.validBaseUrl(baseUrl)) state = Bootstrap(baseUrl)
    }

    fun showRecoveryCodes(codes: List<String>) {
        require(codes.size == 8)
        state = RecoveryCodes(codes.toList())
    }

    fun markRecoveryCodesSaved(saved: Boolean) {
        val current = state as? RecoveryCodes ?: return
        state = current.copy(saved = saved)
    }

    fun continueToProfile() {
        if ((state as? RecoveryCodes)?.saved == true) state = ProfileSetup()
    }

    fun clearRecoveryCodesAfterConfirmation() {
        check(state is RecoveryCodes)
        state = ProfileSetup()
    }

    fun authenticate() {
        state = Authenticated
    }
}
