package az.inci.zdroid.ui.items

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.ItemDetails
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.scan.ScanHub
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ItemsState(
    val query: String = "",
    val results: List<ItemEntity> = emptyList(),
    /** Each row's price in the user's price list (PARAM_PRICE_CODE). */
    val prices: Map<String, BigDecimal> = emptyMap(),
    /** Legacy PARAM_QTY_VISIBLE. */
    val showStock: Boolean = false,
    val selected: ItemDetails? = null,
    val message: UiText? = null,
)

/** Item lookup on the device's data: scan a barcode, or search by name, code or barcode. */
class ItemsViewModel(private val data: MasterDataRepository, private val profile: () -> MeResponse? = { null }) : ViewModel() {
    private val _state = MutableStateFlow(ItemsState())
    val state: StateFlow<ItemsState> = _state
    private var search: Job? = null

    init {
        onQuery("")
    }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q, message = null) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)   // wait for the user to stop typing
            val found = data.searchItems(q)
            val me = profile()
            val prices = data.pricesOf(found, me?.scope?.priceCode)
            _state.update { it.copy(results = found, prices = prices, showStock = ItemInfoRules.showsStock(me)) }
        }
    }

    fun onScan(barcode: String) {
        viewModelScope.launch {
            val d = data.itemByScan(barcode)
            _state.update {
                if (d == null) it.copy(selected = null, message = UiText.Res(R.string.barcode_not_found, listOf(barcode)))
                else it.copy(selected = d, message = null)
            }
        }
    }

    fun select(item: ItemEntity) {
        viewModelScope.launch { _state.update { it.copy(selected = data.details(item), message = null) } }
    }

    fun clearSelection() = _state.update { it.copy(selected = null) }
}

@Composable
fun ItemsScreen(vm: ItemsViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.goods), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        OutlinedTextField(s.query, vm::onQuery, label = { Text(stringResource(R.string.search_or_scan)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        ItemOrderBar { vm.onQuery(s.query) }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        s.selected?.let { ItemCard(it, s.showStock, vm::clearSelection) }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(s.results, key = { it.code }) { item ->
                Row(Modifier.fillMaxWidth().clickable { vm.select(item) }.padding(vertical = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.bodyLarge)
                        Text(listOfNotNull(item.code, item.brand).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        s.prices[item.code]?.let { Text(money(it), style = MaterialTheme.typography.bodyMedium) }
                        if (s.showStock) Text(qty(item.quantity), style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun ItemCard(d: ItemDetails, showStock: Boolean, onClose: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(d.item.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
            Text(stringResource(R.string.inv_code_value, d.item.code))
            d.item.brand?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.brand_value, it)) }
            if (showStock) Text(stringResource(R.string.stock_value, qty(d.item.quantity)))
            val barcodes = (listOfNotNull(d.item.barcode) + d.barcodes).distinct()
            if (barcodes.isNotEmpty()) Text(stringResource(R.string.barcodes_value, barcodes.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
            d.prices.forEach { p ->
                Row {
                    Text(p.priceCode, modifier = Modifier.weight(1f))
                    val maxDisc = p.discount?.takeIf { it.signum() > 0 }
                        ?.let { "  " + stringResource(R.string.max_disc_value, it.stripTrailingZeros().toPlainString()) }
                    Text(money(p.price) + maxDisc.orEmpty())
                }
            }
            d.item.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            ItemOnlineInfo(d.item.code, d.item.name)
        }
    }
}

private fun qty(v: BigDecimal?) = v?.stripTrailingZeros()?.toPlainString() ?: "-"
private fun money(v: BigDecimal?) = v?.setScale(2, java.math.RoundingMode.HALF_UP)?.toPlainString() ?: "-"
