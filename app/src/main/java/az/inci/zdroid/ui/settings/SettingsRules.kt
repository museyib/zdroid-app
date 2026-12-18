package az.inci.zdroid.ui.settings

import az.inci.zdroid.api.TerminalParam

/**
 * Legacy "Bazanı sıfırla": everything on the device is deleted after support's password (the same one legacy
 * asked for, so support's routine does not change). Unsent documents are lost too, so the screen says how many.
 */
class DatabaseReset(private val clear: suspend () -> Unit, private val password: String = PASSWORD) {
    /** False when the password is wrong; nothing is deleted then. */
    suspend fun reset(entered: String): Boolean {
        if (entered != password) return false
        clear()
        return true
    }

    companion object {
        const val PASSWORD = "ZDBAdmin"
    }
}

object SettingsRules {
    /** The parameters the ERP lets the user see, in its display order (legacy "Parametrlər"). */
    fun visibleParams(params: List<TerminalParam>?): List<TerminalParam> =
        params.orEmpty().filter { !it.hidden && !it.name.isNullOrBlank() }
            .sortedWith(compareBy({ it.displayOrder?.trim()?.toIntOrNull() ?: Int.MAX_VALUE }, { it.displayOrder.orEmpty() }, { it.name }))
}