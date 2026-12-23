package az.inci.zdroid.ui.transfers

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.TransferEntity
import az.inci.zdroid.data.local.TransferLineEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.stock.TransferOffer
import az.inci.zdroid.data.stock.TransferRepository
import az.inci.zdroid.data.stock.TransferRules
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.counts.ItemPick
import az.inci.zdroid.ui.sales.NumberField
import az.inci.zdroid.ui.sales.PickList
import az.inci.zdroid.ui.sales.parseNumber
import az.inci.zdroid.ui.sales.qty
import az.inci.zdroid.ui.sales.statusText
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The quantity dialog: a new item ([line] null) or a change to a line. */
data class QuantityEdit(val offer: TransferOffer, val line: TransferLineEntity?, val value: String)

/** Stock of the source warehouse, needed when goods come from another warehouse. */
sealed interface SourceStock {
    data object NotNeeded : SourceStock
    data object Loading : SourceStock
    data object Unknown : SourceStock
    data class Loaded(val stock: Map<String, BigDecimal>) : SourceStock
}

data class TransferState(
    val transfer: TransferEntity? = null,
    /** The first read of the transfer is done ([transfer] null then means it is gone). */
    val loaded: Boolean = false,
    val lines: List<TransferLineEntity> = emptyList(),
    val source: SourceStock = SourceStock.Loading,
    val pick: ItemPick? = null,
    val edit: QuantityEdit? = null,
    val lineToDelete: TransferLineEntity? = null,
    val message: UiText? = null,
    val messageIsError: Boolean = false,
    val busy: Boolean = false,
) {
    val editable: Boolean get() = transfer?.status == DocStatus.DRAFT
    val total: BigDecimal get() = lines.fold(BigDecimal.ZERO) { s, l -> s + l.quantity }
}

class TransferViewModel(
    private val id: Long,
    private val transfers: TransferRepository,
    private val data: MasterDataRepository,
    private val outbox: Uploader,
    private val profile: () -> MeResponse?,
) : ViewModel() {
    private val _state = MutableStateFlow(TransferState())
    val state: StateFlow<TransferState> = _state
    private var search: Job? = null

    init {
        viewModelScope.launch {
            transfers.observeTransfer(id).combine(transfers.observeLines(id)) { t, l -> t to l }.collect { (t, l) ->
                _state.update { it.copy(transfer = t, lines = l, loaded = true) }
            }
        }
        viewModelScope.launch { loadSourceStock() }
    }

    /** Out of the user's own warehouse the device's catalog has the stock; out of another one the server has it. */
    private suspend fun loadSourceStock() {
        val t = transfers.transfer(id) ?: return
        if (t.fromWarehouse.equals(TransferRules.ownWarehouse(profile()), ignoreCase = true)) {
            _state.update { it.copy(source = SourceStock.NotNeeded) }
            return
        }
        _state.update { it.copy(source = SourceStock.Loading) }
        val source = try {
            SourceStock.Loaded(transfers.warehouseStock(t.fromWarehouse))
        } catch (_: SalesException) {
            SourceStock.Unknown
        }
        _state.update { it.copy(source = source) }
        _state.value.pick?.let { onQuery(it.query) } // the list was opened before the stock came
    }

    fun retrySourceStock() {
        viewModelScope.launch { loadSourceStock() }
    }

    private val sourceStock: Map<String, BigDecimal>? get() = (_state.value.source as? SourceStock.Loaded)?.stock

    private fun error(text: UiText) = _state.update { it.copy(message = text, messageIsError = true, busy = false) }

    private fun guarded(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: SalesException) {
                error(e.problem.toUiText())
            }
        }
    }

    private fun requireEditable(): Boolean {
        if (_state.value.editable) return true
        val t = _state.value.transfer
        error(UiText.Res(if (t?.status == DocStatus.READY && t.attempts > 0) R.string.doc_locked_waiting else R.string.doc_changes_not_allowed))
        return false
    }

    // --- adding items -----------------------------------------------------------------------------

    fun onScan(code: String) {
        val s = _state.value
        if (s.edit != null || s.lineToDelete != null) return
        if (!requireEditable()) return
        guarded {
            val item = data.itemByScan(code)?.item ?: throw SalesException(SalesProblem.ItemNotFound)
            chooseItemNow(item)
        }
    }

    fun pickItem() {
        if (!requireEditable()) return
        _state.update { it.copy(pick = ItemPick(), message = null) }
        onQuery("")
    }

    /** The list's last message goes with it. */
    fun closePick() = _state.update { it.copy(pick = null, message = null) }

    fun onQuery(q: String) {
        _state.update { s -> s.copy(pick = s.pick?.copy(query = q)) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            // Legacy listed only what the source warehouse holds: the device's stock out of the own warehouse,
            // the server's out of another one. Unknown stock lists the whole catalog.
            val found = when (val src = _state.value.source) {
                SourceStock.NotNeeded -> data.searchItems(q, inStockOnly = true)
                is SourceStock.Loaded -> data.order.value.let { o ->
                    az.inci.zdroid.data.sales.SalesRules.itemsHeld(data.searchItems(q, limit = 5000),
                        src.stock.filterValues { it.signum() > 0 }, o.sort == az.inci.zdroid.data.ItemSort.STOCK, o.reverse)
                }
                else -> data.searchItems(q)
            }
            _state.update { s -> s.copy(pick = s.pick?.copy(results = found)) }
        }
    }

    fun chooseItem(item: ItemEntity) = guarded { chooseItemNow(item) }

    /** The item list, if open, stays under the dialog so that items can be added one after another; the user closes it. */
    private suspend fun chooseItemNow(item: ItemEntity) {
        val offer = transfers.offer(id, item, profile(), sourceStock)
        if (offer.available != null && offer.available.signum() <= 0) throw SalesException(SalesProblem.Stock(offer.available))
        _state.update { it.copy(message = null, edit = QuantityEdit(offer, null, "1")) }
    }

    fun editLine(line: TransferLineEntity) = guarded {
        if (!requireEditable()) return@guarded
        val item = data.itemByScan(line.itemCode)?.item ?: ItemEntity(line.itemCode, null, line.itemName, null, null, null, false)
        val offer = transfers.offer(id, item, profile(), sourceStock, exceptLine = line.id)
        _state.update { it.copy(edit = QuantityEdit(offer, line, qty(line.quantity)), message = null) }
    }

    fun onQuantity(v: String) = _state.update { s -> s.copy(edit = s.edit?.copy(value = v)) }
    fun closeEdit() = _state.update { it.copy(edit = null) }

    fun confirmEdit() = guarded {
        val e = _state.value.edit ?: return@guarded
        val q = parseNumber(e.value)
        if (e.line == null) transfers.addItem(id, e.offer, q) else transfers.updateLine(id, e.line, e.offer, q)
        _state.update {
            // The open list hides the lines, so it says what was added.
            val added = if (e.line == null && it.pick != null) UiText.Res(R.string.item_added, listOf(e.offer.item.name)) else null
            it.copy(edit = null, message = added, messageIsError = false)
        }
    }

    fun askDeleteLine(line: TransferLineEntity) { if (requireEditable()) _state.update { it.copy(lineToDelete = line) } }
    fun cancelDeleteLine() = _state.update { it.copy(lineToDelete = null) }
    fun deleteLine() = guarded {
        val l = _state.value.lineToDelete ?: return@guarded
        transfers.deleteLine(id, l.id)
        _state.update { it.copy(lineToDelete = null) }
    }

    // --- saving and sending -----------------------------------------------------------------------

    fun save() = guarded {
        if (!requireEditable()) return@guarded
        _state.update { it.copy(busy = true, message = UiText.Res(R.string.saved_queued), messageIsError = false) }
        transfers.save(id)
        sendNow()
    }

    fun send() = guarded {
        _state.update { it.copy(busy = true, message = null) }
        sendNow()
    }

    private suspend fun sendNow() {
        val r = outbox.sendAll()
        val t = transfers.transfer(id)
        when {
            t?.status == DocStatus.SENT -> _state.update { it.copy(message = UiText.Res(R.string.sent_ok), messageIsError = false) }
            r.lastError != null -> error(r.lastError.toUiText())
            else -> _state.update { it.copy(message = null) }
        }
        _state.update { it.copy(busy = false) }
    }

    /** Reopening may merge into an open transfer of the same pair; the screen then has nothing left to show. */
    fun reopen() = guarded {
        transfers.reopen(id)
        _state.update { it.copy(message = null) }
    }

    fun canReopen(): Boolean = _state.value.transfer?.let(transfers::canReopen) ?: false
}

@Composable
fun TransferScreen(vm: TransferViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    // Gone: deleted, or merged into the open transfer of the same pair on reopening.
    if (s.transfer == null) {
        if (s.loaded) LaunchedEffect(Unit) { onBack() }
        return
    }

    // Back closes the open list, not the transfer.
    BackHandler(enabled = s.pick != null, onBack = vm::closePick)
    s.pick?.let { pick ->
        val stock = (s.source as? SourceStock.Loaded)?.stock
        PickList(
            title = stringResource(R.string.choose_item), query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code }, onPick = vm::chooseItem, item = { it.code to it.name },
            message = s.message?.asString(), messageIsError = s.messageIsError,
        ) { i ->
            Text(i.name, style = MaterialTheme.typography.bodyLarge)
            val q = when (s.source) {
                SourceStock.NotNeeded -> i.quantity
                else -> stock?.get(i.code.uppercase())
            }
            Text(listOfNotNull(i.code, q?.let { qty(it) }).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    } ?: Editor(vm, s, scans, onBack)

    Dialogs(vm, s)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Editor(vm: TransferViewModel, s: TransferState, scans: ScanHub, onBack: () -> Unit) {
    val t = s.transfer ?: return
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.warehouse_transfer), style = MaterialTheme.typography.titleLarge)
                Text("${t.documentNo} · ${t.date.replace('T', ' ').take(16)}", style = MaterialTheme.typography.bodySmall)
            }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text("${stringResource(R.string.from_whs)}: ${t.fromWarehouse}   ${stringResource(R.string.to_whs)}: ${t.toWarehouse}",
            style = MaterialTheme.typography.titleMedium)
        when (s.source) {
            SourceStock.Loading -> Text(stringResource(R.string.loading), style = MaterialTheme.typography.bodySmall)
            SourceStock.Unknown -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.source_stock_unknown), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::retrySourceStock) { Text(stringResource(R.string.try_again)) }
            }
            else -> Unit
        }

        Text(stringResource(statusText(t.status, t.attempts)), style = MaterialTheme.typography.labelLarge,
            color = if (t.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
        if (t.status != DocStatus.SENT && t.errorMessage != null) {
            Text(stringResource(R.string.error_value, t.errorMessage), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        s.message?.let {
            Text(it.asString(), color = if (s.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
        if (s.editable) Button(onClick = vm::pickItem) { Text(stringResource(R.string.add_item)) }
        HorizontalDivider()

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(s.lines, key = { it.id }) { l ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { vm.editLine(l) }, onLongClick = { vm.askDeleteLine(l) })
                        .padding(vertical = 6.dp)
                ) {
                    Text(l.itemName, style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(l.itemCode, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.quantity_value, qty(l.quantity)), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                HorizontalDivider()
            }
        }

        Text(stringResource(R.string.lines_quantity, s.lines.size, qty(s.total)))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                s.editable -> Button(onClick = vm::save, enabled = !s.busy) { Text(stringResource(R.string.save_and_send)) }
                t.status == DocStatus.READY -> Button(onClick = vm::send, enabled = !s.busy) { Text(stringResource(R.string.send)) }
            }
            if (!s.editable && vm.canReopen()) {
                OutlinedButton(onClick = vm::reopen, enabled = !s.busy) { Text(stringResource(R.string.edit_doc)) }
            }
            if (s.busy) CircularProgressIndicator()
        }
    }
}

@Composable
private fun Dialogs(vm: TransferViewModel, s: TransferState) {
    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(e.offer.item.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.inv_code_value, e.offer.item.code))
                    NumberField(e.value, vm::onQuantity,
                        e.offer.available?.let { stringResource(R.string.quantity_max, qty(it)) } ?: stringResource(R.string.quantity))
                    if (s.messageIsError) s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmEdit) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.lineToDelete?.let { l ->
        AlertDialog(
            onDismissRequest = vm::cancelDeleteLine,
            title = { Text(l.itemName) },
            text = { Text(stringResource(R.string.want_to_delete)) },
            confirmButton = { TextButton(onClick = vm::deleteLine) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelDeleteLine) { Text(stringResource(R.string.no)) } },
        )
    }
}
