package az.inci.zdroid.data

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.LoginRequest
import az.inci.zdroid.api.MeResponse
import com.google.gson.Gson
import kotlin.coroutines.cancellation.CancellationException

/** This device, as the API wants it described at sign-in. */
data class DeviceInfo(val deviceId: String, val deviceType: String, val appVersion: Int)

class AuthRepository(
    private val session: SessionStore,
    private val client: ApiClient,
    private val device: DeviceInfo,
) {
    val isSignedIn: Boolean get() = session.isSignedIn
    val userId: String? get() = session.userId

    /** Signs in and loads the user's profile. Throws [ApiError]. */
    suspend fun signIn(userId: String, password: String): MeResponse {
        val tokens = call {
            client.api().login(LoginRequest(userId.trim(), password, device.deviceId, device.deviceType, device.appVersion))
        }
        session.saveTokens(userId.trim(), tokens.accessToken, tokens.refreshToken)
        return me()
    }

    /** The signed-in user's profile, scope and permissions, kept for offline use. Throws [ApiError]. */
    suspend fun me(): MeResponse = call { client.api().me() }.also { session.profileJson = gson.toJson(it) }

    /** The profile last loaded for the signed-in user, if any. */
    fun cachedProfile(): MeResponse? = session.profileJson
        ?.let { runCatching { gson.fromJson(it, MeResponse::class.java) }.getOrNull() }
        ?.takeIf { it.userId.equals(session.userId, ignoreCase = true) }

    fun signOut() = session.clearTokens()

    private val gson = Gson()

    private suspend fun <T> call(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ApiError.from(e)
    }
}
