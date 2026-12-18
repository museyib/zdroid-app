package az.inci.zdroid.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import az.inci.zdroid.R
import az.inci.zdroid.ui.common.asString
import java.io.File
import kotlinx.coroutines.launch

/** The update dialogs, as legacy showed them; on Home and in Settings. */
@Composable
fun UpdateDialogs(updater: AppUpdater) {
    val s by updater.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var needsPermission by remember { mutableStateOf(false) }

    when (val state = s) {
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_app)) },
            text = { Text(stringResource(R.string.update_available, state.versionCode)) },
            confirmButton = { TextButton(onClick = { scope.launch { updater.download(state.versionCode) } }) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = updater::dismiss) { Text(stringResource(R.string.no)) } },
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.update_app)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.update_downloading, state.percent?.let { "$it%" } ?: ""))
                    if (state.percent != null) LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
        )
        is UpdateState.Ready -> LaunchedEffect(state.apk) {
            needsPermission = !install(context, state.apk)
            updater.dismiss()
        }
        UpdateState.Latest -> AlertDialog(
            onDismissRequest = updater::dismiss,
            text = { Text(stringResource(R.string.update_latest)) },
            confirmButton = { TextButton(onClick = updater::dismiss) { Text(stringResource(R.string.ok)) } },
        )
        is UpdateState.Failed -> AlertDialog(
            onDismissRequest = updater::dismiss,
            title = { Text(stringResource(R.string.update_app)) },
            text = { Text(state.message.asString()) },
            confirmButton = { TextButton(onClick = updater::dismiss) { Text(stringResource(R.string.ok)) } },
        )
        UpdateState.Checking, UpdateState.Idle -> Unit
    }
    if (needsPermission) AlertDialog(
        onDismissRequest = { needsPermission = false },
        text = { Text(stringResource(R.string.update_allow_install)) },
        confirmButton = { TextButton(onClick = { needsPermission = false }) { Text(stringResource(R.string.ok)) } },
    )
}

/**
 * Opens the system installer. From Android 8 the user must first allow this app to install apps: then the
 * setting is opened instead and false returned, and the user updates again once it is allowed.
 */
private fun install(context: Context, apk: File): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return false
    }
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(FileProvider.getUriForFile(context, context.packageName + ".files", apk), APK_TYPE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    } else {
        // Android 6 installs only from a file it can read itself, as legacy did.
        val outside = File(context.getExternalFilesDir(null), apk.name)
        apk.copyTo(outside, overwrite = true)
        Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(outside), APK_TYPE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

private const val APK_TYPE = "application/vnd.android.package-archive"

/** What the package manager reads from an APK file, without installing it. */
fun apkIdentity(context: Context, apk: File): ApkIdentity? {
    @Suppress("DEPRECATION")
    val info = context.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return null
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    return ApkIdentity(info.packageName, code)
}