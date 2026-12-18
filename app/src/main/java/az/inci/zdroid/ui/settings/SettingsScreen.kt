package az.inci.zdroid.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import az.inci.zdroid.AppContainer
import az.inci.zdroid.BuildConfig
import az.inci.zdroid.api.ApiClient
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(container: AppContainer, scannerName: String, onLog: () -> Unit, onScanTest: () -> Unit, onBack: () -> Unit) {
    var server by remember { mutableStateOf(container.session.serverUrl) }
    var saved by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var resetMessage by remember { mutableIntStateOf(0) }
    val unsent by container.unsentCount.collectAsStateWithLifecycle(0)
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        OutlinedTextField(
            value = server, onValueChange = { server = it; saved = false },
            label = { Text(stringResource(R.string.server_address)) }, singleLine = true,
            supportingText = { Text(stringResource(R.string.server_address_example)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = {
            container.session.serverUrl = ApiClient.baseUrl(server).removeSuffix("/")
            server = container.session.serverUrl
            saved = true
        }) { Text(stringResource(R.string.save)) }
        if (saved) Text(stringResource(R.string.saved))

        Text(stringResource(R.string.app_version_value, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        Text(stringResource(R.string.device_value, container.device.deviceId, container.device.deviceType))
        Text(stringResource(R.string.scanner_value, scannerName))
        androidx.compose.material3.OutlinedButton(onClick = onScanTest) { Text(stringResource(R.string.scanner_test)) }
        az.inci.zdroid.update.UpdateDialogs(container.updater)
        androidx.compose.material3.OutlinedButton(onClick = { scope.launch { container.updater.check() } }) {
            Text(stringResource(R.string.update_app))
        }
        androidx.compose.material3.OutlinedButton(onClick = onLog) { Text(stringResource(R.string.logs)) }
        androidx.compose.material3.OutlinedButton(onClick = { resetting = true }) { Text(stringResource(R.string.reset_database)) }
        if (resetMessage != 0) Text(stringResource(resetMessage), color = MaterialTheme.colorScheme.secondary)

        ParamsSection(container)
    }

    if (resetting) ResetDialog(unsent, onDismiss = { resetting = false }) { entered ->
        scope.launch {
            resetting = false
            resetMessage = if (container.databaseReset.reset(entered)) R.string.reset_done else R.string.wrong_password
        }
    }
}

/** Legacy "Parametrlər": the terminal parameters the ERP set for this user, read-only. */
@Composable
private fun ParamsSection(container: AppContainer) {
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf(container.auth.cachedProfile()) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    if (!container.auth.isSignedIn) return
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.terminal_params), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        TextButton(enabled = !loading, onClick = {
            loading = true
            scope.launch {
                val fresh = runCatching { container.auth.me() }.getOrNull()
                failed = fresh == null
                if (fresh != null) me = fresh
                loading = false
            }
        }) { Text(stringResource(R.string.refresh)) }
    }
    if (failed) Text(stringResource(R.string.no_network), color = MaterialTheme.colorScheme.error)
    val params = SettingsRules.visibleParams(me?.params)
    if (params.isEmpty()) Text(stringResource(R.string.no_params))
    params.forEach { p ->
        Column {
            Text(p.description?.takeIf { it.isNotBlank() } ?: p.name.orEmpty(), style = MaterialTheme.typography.labelMedium)
            Text(listOfNotNull(p.name, p.value?.takeIf { it.isNotBlank() }).joinToString(": "), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ResetDialog(unsent: Int, onDismiss: () -> Unit, onReset: (String) -> Unit) {
    var entered by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reset_database)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (unsent > 0) Text(stringResource(R.string.reset_loses_unsent, unsent), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.reset_enter_password))
                OutlinedTextField(entered, { entered = it }, label = { Text(stringResource(R.string.password)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(onClick = { onReset(entered) }, enabled = entered.isNotEmpty()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
