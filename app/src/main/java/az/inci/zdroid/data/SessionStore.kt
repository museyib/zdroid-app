package az.inci.zdroid.data

import android.content.Context
import androidx.core.content.edit

/** Server address and the signed-in user's tokens. */
interface SessionStore {
    var serverUrl: String
    var userId: String?
    var accessToken: String?
    var refreshToken: String?
    /** The last profile (/me) as JSON, for working offline. */
    var profileJson: String?

    val isSignedIn: Boolean get() = refreshToken != null

    fun saveTokens(userId: String, accessToken: String, refreshToken: String) {
        this.userId = userId
        this.accessToken = accessToken
        this.refreshToken = refreshToken
    }

    fun clearTokens() {
        accessToken = null
        refreshToken = null
    }
}

/**
 * Kept in the app's private storage, which other apps cannot read. Tokens are short-lived
 * (access) or revocable on the server (refresh), and are cleared on sign-out.
 */
class PrefsSessionStore(context: Context, private val defaultServerUrl: String) : SessionStore {

    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    override var serverUrl: String
        get() = prefs.getString("server_url", null) ?: defaultServerUrl
        set(value) = prefs.edit { putString("server_url", value) }

    override var userId: String?
        get() = prefs.getString("user_id", null)
        set(value) = prefs.edit { putString("user_id", value) }

    override var accessToken: String?
        get() = prefs.getString("access_token", null)
        set(value) = prefs.edit { putString("access_token", value) }

    override var refreshToken: String?
        get() = prefs.getString("refresh_token", null)
        set(value) = prefs.edit { putString("refresh_token", value) }

    override var profileJson: String?
        get() = prefs.getString("profile", null)
        set(value) = prefs.edit { putString("profile", value) }
}

/** For tests. */
class MemorySessionStore(override var serverUrl: String = "http://localhost") : SessionStore {
    override var userId: String? = null
    override var accessToken: String? = null
    override var refreshToken: String? = null
    override var profileJson: String? = null
}
