package az.inci.zdroid.ui.customers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.data.CustomerDetails
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.local.CustomerEntity
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Legacy CustomerActivity's location line: being read, read (with or without a location), or no network. */
sealed interface Locations {
    data object Loading : Locations
    data object Failed : Locations
    /** Latitude and longitude by upper-case customer code; customers without one are missing. */
    data class Loaded(val byCustomer: Map<String, Pair<String, String>>) : Locations
}

data class CustomersState(
    val query: String = "",
    val results: List<CustomerEntity> = emptyList(),
    val selected: CustomerDetails? = null,
    val locations: Locations = Locations.Loading,
    /** The customers' sales units and the one the list is narrowed to (shared with sales and payments). */
    val units: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
    val unit: String? = null,
)

/** The user's customers on the device, one row per customer and sales unit. */
class CustomersViewModel(
    private val data: MasterDataRepository,
    private val locations: suspend () -> List<az.inci.zdroid.api.CustomerLocationDto> = { emptyList() },
) : ViewModel() {
    private val _state = MutableStateFlow(CustomersState())
    val state: StateFlow<CustomersState> = _state
    private var search: Job? = null

    init {
        _state.update { it.copy(unit = data.unitFilter.value) }
        onQuery("")
        viewModelScope.launch {
            val units = data.customerUnits().map { az.inci.zdroid.ui.common.UnitOption(it.code, it.name) }
            _state.update { it.copy(units = units, unit = data.unitFilter.value) }
        }
    }

    fun setUnit(unit: String?) {
        data.unitFilter.value = unit
        _state.update { it.copy(unit = unit) }
        onQuery(_state.value.query)
    }

    /** Read on every visit, so a location just added shows. */
    fun loadLocations() {
        viewModelScope.launch {
            val loaded = try {
                Locations.Loaded(CustomerRules.locations(locations()))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Locations.Failed
            }
            _state.update { it.copy(locations = loaded) }
        }
    }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val found = data.searchCustomers(q)
            _state.update { it.copy(results = found) }
        }
    }

    fun select(c: CustomerEntity) {
        viewModelScope.launch { _state.update { it.copy(selected = data.customerDetails(c)) } }
    }

    fun clearSelection() = _state.update { it.copy(selected = null) }
}

/** [onAccount]: legacy "Kredit limiti" for the chosen customer, read online. */
@Composable
fun CustomersScreen(vm: CustomersViewModel, onAccount: (az.inci.zdroid.ui.reports.Choice) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleStartEffect(vm) {
        vm.loadLocations()
        onStopOrDispose { }
    }
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.customers), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        if (s.units.size > 1) {
            az.inci.zdroid.ui.common.SalesUnitPicker(s.units, s.unit, allowAll = true, onChoose = vm::setUnit, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(s.query, vm::onQuery, label = { Text(stringResource(R.string.search_by_name_or_code)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        s.selected?.let { d -> CustomerCard(d, vm::clearSelection) { onAccount(az.inci.zdroid.ui.reports.Choice(d.customer.code, d.customer.name)) } }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(s.results, key = { it.code + "|" + it.salesUnitCode }) { c ->
                Row(Modifier.fillMaxWidth().clickable { vm.select(c) }.padding(vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                        Text(listOfNotNull(c.code, c.salesUnitName ?: c.salesUnitCode).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                        LocationLine(s.locations, c.code) { lat, lon -> runCatching { uri.openUri(CustomerRules.mapsUrl(lat, lon)) } }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(money(c.balance), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.limit_value, money(c.creditLimit)), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** Legacy: blue and underlined, opening Google Maps; in red when there is none or no network. */
@Composable
private fun LocationLine(locations: Locations, customer: String, onOpen: (String, String) -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    when (locations) {
        Locations.Loading -> Text(stringResource(R.string.loading), style = small)
        Locations.Failed -> Text(stringResource(R.string.no_network), style = small, color = MaterialTheme.colorScheme.error)
        is Locations.Loaded -> {
            val at = locations.byCustomer[customer.uppercase()]
            if (at == null) {
                Text(stringResource(R.string.location_not_defined), style = small, color = MaterialTheme.colorScheme.error)
            } else {
                Text("${at.first}, ${at.second}", style = small, color = MaterialTheme.colorScheme.primary,
                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                    modifier = Modifier.clickable { onOpen(at.first, at.second) }.padding(vertical = 2.dp))
            }
        }
    }
}

/** Legacy CustomerActivity's location rules, free of Android. */
object CustomerRules {
    /** Only customers with both coordinates, as legacy showed them. */
    fun locations(rows: List<az.inci.zdroid.api.CustomerLocationDto>): Map<String, Pair<String, String>> = rows.mapNotNull { r ->
        val code = r.customerCode?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val lat = r.latitude?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val lon = r.longitude?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        code to (lat to lon)
    }.toMap()

    /** The address legacy opened. */
    fun mapsUrl(latitude: String, longitude: String) = "https://www.google.com/maps/search/?api=1&query=$latitude,$longitude"
}

@Composable
private fun CustomerCard(d: CustomerDetails, onClose: () -> Unit, onAccount: () -> Unit) {
    val c = d.customer
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onAccount) { Text(stringResource(R.string.account)) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
            Text(stringResource(R.string.bp_code_sbe, c.code, c.salesUnitName ?: c.salesUnitCode))
            Text(stringResource(R.string.balance_limit, money(c.balance), money(c.creditLimit)))
            Text(stringResource(R.string.price_tax_code, c.priceCode ?: "-", c.taxCode ?: "-"), style = MaterialTheme.typography.bodySmall)
            if (d.openInvoices.isEmpty()) {
                Text(stringResource(R.string.no_open_invoices), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.open_invoices), style = MaterialTheme.typography.labelLarge)
                d.openInvoices.forEach { inv ->
                    Row {
                        Text("${inv.trxNo}  ${inv.trxDate.orEmpty()}", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Text("${money(inv.openAmount)} ${inv.currency.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun money(v: BigDecimal?) = v?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "-"
