package az.inci.zdroid.update

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.ui.common.UiText
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    /** A newer version is published; legacy asked "Yeni versiya var! Yükləmək istəyirsinizmi?". */
    data class Available(val versionCode: Int) : UpdateState
    data class Downloading(val percent: Int?) : UpdateState
    /** Downloaded and checked; the screen hands it to the installer. */
    data class Ready(val apk: File) : UpdateState
    /** Legacy "Yeni versiya yoxdur." */
    data object Latest : UpdateState
    data class Failed(val message: UiText) : UpdateState
}

/** What an APK says it is: its package name and version code. */
data class ApkIdentity(val packageName: String, val versionCode: Long)

/**
 * Legacy "Proqramı yenilə": checks the latest release, downloads its APK into [dir], and makes sure it is
 * this app at that version before it is offered to the installer ([identify] reads the APK, as Android's
 * package manager does). The installer itself refuses an APK signed with another key.
 */
class AppUpdater(
    private val client: ApiClient,
    private val dir: File,
    private val currentVersion: Int,
    private val packageName: String,
    private val identify: (File) -> ApkIdentity?,
    private val log: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state
    private var checkedOnce = false

    /** Once per app start, quietly: only a newer version is shown (legacy checked on the main menu). */
    suspend fun checkOnce() {
        if (checkedOnce) return
        checkedOnce = true
        check(silent = true)
    }

    suspend fun check(silent: Boolean = false) {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading) return
        if (!silent) _state.value = UpdateState.Checking
        _state.value = try {
            val r = client.api().latestRelease()
            when {
                r.versionCode <= currentVersion -> if (silent) UpdateState.Idle else UpdateState.Latest
                !r.downloadable -> if (silent) UpdateState.Idle else UpdateState.Failed(UiText.Res(R.string.err_apk_not_found))
                else -> UpdateState.Available(r.versionCode)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = ApiError.from(e)
            when {
                silent -> UpdateState.Idle
                error.code == "release_not_found" -> UpdateState.Latest
                else -> UpdateState.Failed(UiText.Error(error))
            }
        }
    }

    suspend fun download(versionCode: Int) {
        _state.value = UpdateState.Downloading(null)
        _state.value = try {
            val apk = withContext(Dispatchers.IO) { fetch() }
            val id = identify(apk)
            if (id == null || id.packageName != packageName || id.versionCode < versionCode) {
                apk.delete()
                log("Downloaded APK refused: $id, expected $packageName $versionCode")
                UpdateState.Failed(UiText.Res(R.string.err_update_invalid))
            } else {
                UpdateState.Ready(apk)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("Update download failed: ${e.javaClass.simpleName}: ${e.message}")
            UpdateState.Failed(UiText.Error(ApiError.from(e)))
        }
    }

    private suspend fun fetch(): File {
        dir.mkdirs()
        val part = File(dir, "ZDroid.apk.part")
        val apk = File(dir, "ZDroid.apk")
        client.api().latestApk().use { body ->
            val total = body.contentLength().takeIf { it > 0 }
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val p = total?.let { (done * 100 / it).toInt() }
                        if (p != null && p != shown) {
                            shown = p
                            _state.value = UpdateState.Downloading(p)
                        }
                    }
                }
            }
        }
        apk.delete()
        if (!part.renameTo(apk)) throw java.io.IOException("cannot store the update")
        return apk
    }

    /** After the installer was opened or the user said no. */
    fun dismiss() {
        _state.value = UpdateState.Idle
    }
}