package az.inci.zdroid.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.data.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoginState(
    val userId: String = "",
    val password: String = "",
    val busy: Boolean = false,
    val error: UiText? = null,
    val signedIn: Boolean = false,
)

class LoginViewModel(private val auth: AuthRepository, lastUser: String?) : ViewModel() {
    private val _state = MutableStateFlow(LoginState(userId = lastUser.orEmpty()))
    val state: StateFlow<LoginState> = _state

    fun onUserId(v: String) = _state.update { it.copy(userId = v, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, error = null) }

    fun signIn() {
        val s = _state.value
        if (s.busy) return
        if (s.userId.isBlank() || s.password.isEmpty()) {
            _state.update { it.copy(error = UiText.Res(R.string.enter_username_password)) }
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                auth.signIn(s.userId, s.password)
                _state.update { it.copy(busy = false, password = "", signedIn = true) }
            } catch (e: ApiError) {
                _state.update { it.copy(busy = false, error = e.toUiText()) }
            }
        }
    }
}

@Composable
fun LoginScreen(vm: LoginViewModel, onSignedIn: () -> Unit, onSettings: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(s.signedIn) { if (s.signedIn) onSignedIn() }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(
            value = s.userId, onValueChange = vm::onUserId, label = { Text(stringResource(R.string.username)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = s.password, onValueChange = vm::onPassword, label = { Text(stringResource(R.string.password)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        s.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        Button(onClick = vm::signIn, enabled = !s.busy, modifier = Modifier.fillMaxWidth()) {
            if (s.busy) CircularProgressIndicator(Modifier.padding(2.dp)) else Text(stringResource(R.string.sign_in))
        }
        TextButton(onClick = onSettings) { Text(stringResource(R.string.server_settings)) }
    }
}
