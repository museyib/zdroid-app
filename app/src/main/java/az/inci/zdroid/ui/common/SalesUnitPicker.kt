package az.inci.zdroid.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import az.inci.zdroid.R

/** A sales unit to choose: its code and, when known, its name. */
data class UnitOption(val code: String, val name: String?) {
    val label get() = listOfNotNull(code, name?.takeIf { it.isNotBlank() && it != code }).joinToString(" - ")
}

object UnitPickerRules {
    /** Code or name containing the text, case ignored; the order given (the ERP's hierarchy order) is kept. */
    fun filter(units: List<UnitOption>, text: String): List<UnitOption> {
        val t = text.trim()
        if (t.isEmpty()) return units
        return units.filter { it.code.contains(t, ignoreCase = true) || it.name.orEmpty().contains(t, ignoreCase = true) }
    }

    /**
     * The units a document or payment may be booked to: the customer's assigned unit first (a manager
     * working for a subunit books to it), then the manager's own units (PARAM_MANAGER), named from
     * [names] where known.
     */
    fun bookingUnits(customerUnit: String?, customerUnitName: String?, ownUnits: String?, names: Map<String, String?>): List<UnitOption> {
        val own = ownUnits?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val first = customerUnit?.takeIf { it.isNotBlank() }?.let { UnitOption(it, customerUnitName ?: names[it]) }
        return (listOfNotNull(first) + own.map { UnitOption(it, names[it]) }).distinctBy { it.code.uppercase() }
    }
}

/** Names of sales units: the device's customers' units, completed from the server's hierarchy when online. */
class UnitNames(
    private val local: suspend () -> List<az.inci.zdroid.data.local.SalesUnitRow>,
    private val online: suspend () -> List<UnitOption>,
) {
    private var fetched: Map<String, String?>? = null

    suspend fun names(needed: Collection<String>): Map<String, String?> {
        val names = local().associate { it.code to it.name }.toMutableMap()
        fetched?.let { f -> f.forEach { (k, v) -> if (names[k] == null) names[k] = v } }
        if (needed.any { names[it].isNullOrBlank() } && fetched == null) {
            val f = runCatching { online() }.getOrNull()?.associate { it.code to it.name }
            if (!f.isNullOrEmpty()) {
                fetched = f
                f.forEach { (k, v) -> if (names[k].isNullOrBlank()) names[k] = v }
            }
        }
        return names
    }
}

/**
 * Legacy's sales-unit spinner ("Təmsilçi"), for a hierarchy that can hold hundreds of units: a button with the
 * choice, opening a searchable list. [allowAll] adds "all units" (null).
 */
@Composable
fun SalesUnitPicker(
    units: List<UnitOption>,
    selected: String?,
    allowAll: Boolean,
    onChoose: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val current = selected?.let { s -> units.firstOrNull { it.code == s }?.label ?: s } ?: stringResource(R.string.all_units)
    OutlinedButton(onClick = { open = true }, modifier = modifier) {
        Text(stringResource(R.string.sales_unit) + ": " + current, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (!open) return
    var text by remember { mutableStateOf("") }
    val shown = UnitPickerRules.filter(units, text)
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.sales_unit)) },
        text = {
            Column {
                // A short list (a document's own and customer's unit) needs no search.
                if (units.size > 8) {
                    OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.search)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    if (allowAll && text.isBlank()) item {
                        UnitRow(stringResource(R.string.all_units), selected == null) { open = false; onChoose(null) }
                    }
                    items(shown, key = { it.code }) { u ->
                        UnitRow(u.label, u.code == selected) { open = false; onChoose(u.code) }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun UnitRow(label: String, chosen: Boolean, onClick: () -> Unit) {
    Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (chosen) FontWeight.Bold else null,
        color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp))
    HorizontalDivider()
}