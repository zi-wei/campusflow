package io.campusflow.app.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun AuthScreen(
    state: AuthUiState,
    onUseService: (String) -> Unit = {},
    onBootstrap: (String) -> Unit = {},
    onRecoverySaved: (Boolean) -> Unit = {},
    onContinue: () -> Unit = {},
    onProfile: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onOpenPolicy: (String) -> Unit = {},
    onConsent: (List<String>) -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("CampusFlow")
        when (state) {
            is ServiceSetup -> ServiceSetupContent(state, onUseService)
            is Bootstrap -> BootstrapContent(state, onBootstrap)
            is RecoveryCodes -> RecoveryCodesContent(state, onRecoverySaved, onContinue)
            is ProfileSetup -> ProfileContent(state, onProfile)
            is ModelConsent -> {
                Text("模型服务商: ${state.provider}")
                Text("仅发送: ${AuthRules.allowedModelFields.joinToString()}")
                Button(onClick = { onOpenPolicy(state.policyUrl) }) { Text("查看官方数据政策") }
                Button(onClick = { onConsent(AuthRules.allowedModelFields) }) { Text("同意并继续") }
            }
            is Login -> PasswordAction("登录", state.password, onBootstrap)
            is Recover -> PasswordAction("恢复账号", state.newPassword, onBootstrap)
            Authenticated -> Text("已登录")
            is Error -> Text(state.message)
        }
    }
}

@Composable
private fun ServiceSetupContent(state: ServiceSetup, submit: (String) -> Unit) {
    var value by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    OutlinedTextField(value, { value = it }, label = { Text("HTTPS 服务地址") })
    Button(onClick = { submit(value) }, enabled = AuthRules.validBaseUrl(value)) { Text("继续") }
}

@Composable
private fun BootstrapContent(state: Bootstrap, submit: (String) -> Unit) {
    Text("服务: ${state.baseUrl}")
    PasswordAction("创建账号", state.password, submit)
}

@Composable
private fun PasswordAction(label: String, initial: String, submit: (String) -> Unit) {
    var password by remember(initial) { mutableStateOf(initial) }
    OutlinedTextField(
        password,
        { password = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("至少 12 位密码") },
        visualTransformation = PasswordVisualTransformation(),
    )
    Button(onClick = { submit(password) }, enabled = AuthRules.validPassword(password)) {
        Text(label)
    }
}

@Composable
private fun RecoveryCodesContent(
    state: RecoveryCodes,
    saved: (Boolean) -> Unit,
    next: () -> Unit,
) {
    Text("恢复码只显示一次, 请离线保存")
    state.codes.forEach { Text(it) }
    Checkbox(checked = state.saved, onCheckedChange = saved)
    Text("I saved these codes")
    Button(onClick = next, enabled = state.saved) { Text("继续") }
}

@Composable
private fun ProfileContent(
    state: ProfileSetup,
    submit: (String, String, String, String) -> Unit,
) {
    var college by remember { mutableStateOf(state.college) }
    var grade by remember { mutableStateOf(state.grade) }
    var major by remember { mutableStateOf(state.major) }
    var className by remember { mutableStateOf(state.className) }
    listOf(
        "学院" to college,
        "年级" to grade,
        "专业" to major,
        "班级" to className,
    ).forEachIndexed { index, pair ->
        OutlinedTextField(pair.second, {
            when (index) {
                0 -> college = it
                1 -> grade = it
                2 -> major = it
                else -> className = it
            }
        }, label = { Text(pair.first) })
    }
    Button(
        onClick = { submit(college, grade, major, className) },
        enabled = AuthRules.validProfile(college, grade, major, className),
    ) { Text("保存资料") }
}
