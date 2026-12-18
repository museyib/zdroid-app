package az.inci.zdroid.ui.transfers

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import az.inci.zdroid.api.AmountLimitDto
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.TransferSummary
import az.inci.zdroid.data.local.WarehouseEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.stock.TransferRepository
import az.inci.zdroid.data.stock.TransferRules
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.qty
import az.inci.zdroid.ui.sales.statusText
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Legacy transfer screen's choice: direction ("Anbardan" / "Anbara") and the other warehouse. */
data class NewTransfer(
    val own: String,
    /** Goods come from the chosen warehouse into the user's own. */
    val incoming: Boolean = true,
    val all: Boolean = false,
    val choices: List<WarehouseEntity> = emptyList(),
    val selected: String? = null,
)

/** A scanned item to add to the transfer of the chosen pair (legacy scan on the transfer list). */
data class ScanAdd(
    val item: az.inci.zdroid.data.local.ItemEntity,
    val choice: NewTransfer,
    val quantity: String = "1",
    val error: UiText? = null,
)

data class TransferListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    val newTransfer: NewTransfer? = null,
    val scanAdd: ScanAdd? = null,
    val limit: AmountLimitDto? = null,
    val opened: Long? = null,
    val confirmDelete: TransferSummary? = null,
)

class TransferListViewModel(
    private val transfers: TransferRepository,
    private val outbox: Uploader,
    private val profile: () -> MeResponse?,
    private val itemByScan: suspend (String) -> az.inci.zdroid.data.local.ItemEntity? = { null },
) : ViewModel() {
    /** Legacy kept the direction and warehouse chosen on the list; scans reuse the last choice. */
    private var lastChoice: NewTransfer? = null
    val list: StateFlow<List<TransferSummary>> =
        transfers.observeList().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _state = MutableStateFlow(TransferListState())
    val state: StateFlow<TransferListState> = _state

    init {
        viewModelScope.launch { transfers.purgeSent() }
    }

    fun opened() = _state.update { it.copy(opened = null) }

    // --- a new transfer ---------------------------------------------------------------------------

    fun newTransfer() {
        val own = TransferRules.ownWarehouse(profile())
            ?: return _state.update { it.copy(message = UiText.Res(R.string.no_own_warehouse)) }
        _state.update { it.copy(newTransfer = NewTransfer(own), message = null) }
        loadChoices()
    }

    private fun loadChoices() {
        val n = _state.value.scanAdd?.choice ?: _state.value.newTransfer ?: return
        viewModelScope.launch {
            val choices = transfers.otherWarehouses(profile(), n.all)
            choose { cur ->
                cur.copy(choices = choices, selected = cur.selected?.takeIf { sel -> choices.any { it.code == sel } }
                    ?: choices.firstOrNull()?.code)
            }
        }
    }

    /** The direction and warehouse choice, in the new-transfer dialog or the scan dialog, whichever is open. */
    private fun choose(f: (NewTransfer) -> NewTransfer) = _state.update { s ->
        if (s.scanAdd != null) s.copy(scanAdd = s.scanAdd.copy(choice = f(s.scanAdd.choice), error = null))
        else s.copy(newTransfer = s.newTransfer?.let(f))
    }

    fun setIncoming(v: Boolean) = choose { it.copy(incoming = v) }
    fun setAll(v: Boolean) {
        choose { it.copy(all = v) }
        loadChoices()
    }
    fun select(code: String) = choose { it.copy(selected = code) }
    fun closeNew() = _state.update { it.copy(newTransfer = null) }

    // --- legacy scan on the list ------------------------------------------------------------------

    fun onScan(barcode: String) {
        val s = _state.value
        if (s.newTransfer != null || s.scanAdd != null || s.confirmDelete != null || s.limit != null) return
        val own = TransferRules.ownWarehouse(profile())
            ?: return _state.update { it.copy(message = UiText.Res(R.string.no_own_warehouse)) }
        viewModelScope.launch {
            val item = itemByScan(barcode)
                ?: return@launch _state.update { it.copy(message = UiText.Res(R.string.item_not_found)) }
            val choice = lastChoice?.takeIf { it.own == own } ?: NewTransfer(own)
            _state.update { it.copy(scanAdd = ScanAdd(item, choice), message = null) }
            loadChoices()
        }
    }

    fun onScanQuantity(v: String) = _state.update { s -> s.copy(scanAdd = s.scanAdd?.copy(quantity = v, error = null)) }
    fun closeScan() = _state.update { it.copy(scanAdd = null) }

    fun confirmScan() {
        val a = _state.value.scanAdd ?: return
        val other = a.choice.selected ?: return
        viewModelScope.launch {
            try {
                transfers.addScanned(profile(), other, a.choice.incoming, a.item, az.inci.zdroid.ui.sales.parseNumber(a.quantity))
                lastChoice = a.choice
                _state.update {
                    it.copy(scanAdd = null, message = UiText.Res(R.string.scan_added_to_transfer, listOf(a.item.name,
                        if (a.choice.incoming) other else a.choice.own, if (a.choice.incoming) a.choice.own else other)))
                }
            } catch (e: SalesException) {
                _state.update { s -> s.copy(scanAdd = s.scanAdd?.copy(error = e.problem.toUiText())) }
            }
        }
    }

    fun confirmNew() {
        val n = _state.value.newTransfer ?: return
        val other = n.selected ?: return
        viewModelScope.launch {
            try {
                val id = transfers.open(profile(), other, n.incoming)
                _state.update { it.copy(newTransfer = null, opened = id) }
            } catch (e: SalesException) {
                _state.update { it.copy(newTransfer = null, message = e.problem.toUiText()) }
            }
        }
    }

    // --- legacy "Anbar dəyəri" --------------------------------------------------------------------

    fun amountLimit() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val limit = transfers.amountLimit()
                _state.update { it.copy(busy = false, limit = limit) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun closeLimit() = _state.update { it.copy(limit = null) }

    // --- the device's transfers -------------------------------------------------------------------

    fun sendAll() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val r = outbox.sendAll()
            val msg = when {
                r.sent + r.rejected + r.waiting == 0 -> UiText.Res(R.string.nothing_to_send)
                r.waiting > 0 && r.sent == 0 && r.rejected == 0 && r.lastError != null -> r.lastError.toUiText()
                else -> UiText.Res(R.string.send_report, listOf(r.sent, r.rejected, r.waiting))
            }
            _state.update { it.copy(busy = false, message = msg) }
        }
    }

    fun askDelete(t: TransferSummary) = _state.update {
        if (transfers.canDelete(t.status, t.attempts)) it.copy(confirmDelete = t)
        else it.copy(message = UiText.Res(R.string.delete_not_allowed))
    }

    fun cancelDelete() = _state.update { it.copy(confirmDelete = null) }

    fun delete() {
        val t = _state.value.confirmDelete ?: return
        _state.update { it.copy(confirmDelete = null) }
        viewModelScope.launch {
            try {
                transfers.delete(t.id)
            } catch (e: SalesException) {
                _state.update { it.copy(message = e.problem.toUiText()) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TransferListScreen(vm: TransferListViewModel, scans: az.inci.zdroid.scan.ScanHub, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val list by vm.list.collectAsStateWithLifecycle()
    LaunchedEffect(s.opened) { s.opened?.let { vm.opened(); onOpen(it) } }
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.warehouse_transfers), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::newTransfer, enabled = !s.busy) { Text(stringResource(R.string.new_doc)) }
            OutlinedButton(onClick = vm::sendAll, enabled = !s.busy) { Text(stringResource(R.string.send_all)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = vm::amountLimit, enabled = !s.busy) { Text(stringResource(R.string.whs_amount)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        if (list.isEmpty()) Text(stringResource(R.string.no_documents))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(list, key = { it.id }) { t ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(t.id) }, onLongClick = { vm.askDelete(t) })
                        .padding(vertical = 8.dp)
                ) {
                    Row {
                        Text(t.documentNo, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(t.date.replace('T', ' ').take(16), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.transfer_route, t.fromWarehouse, t.toWarehouse), style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(stringResource(R.string.lines_quantity, t.lineCount, qty(t.quantity?.let { BigDecimal.valueOf(it) })),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(stringResource(statusText(t.status, t.attempts)), style = MaterialTheme.typography.labelMedium,
                            color = if (t.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                    }
                    if (t.status == DocStatus.REJECTED && t.errorMessage != null) {
                        Text(stringResource(R.string.error_value, t.errorMessage), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
            }
        }
    }

    s.newTransfer?.let { NewTransferDialog(vm, it) }
    s.scanAdd?.let { ScanAddDialog(vm, it) }

    s.limit?.let { l ->
        AlertDialog(
            onDismissRequest = vm::closeLimit,
            title = { Text(stringResource(R.string.whs_amount)) },
            text = { Text(stringResource(R.string.amount_limit_value, l.warehouseCode.orEmpty(), money(l.maxAmount), money(l.remainingAmount))) },
            confirmButton = { TextButton(onClick = vm::closeLimit) { Text(stringResource(R.string.ok)) } },
        )
    }

    s.confirmDelete?.let { t ->
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text(t.documentNo) },
            text = { Text(stringResource(R.string.want_to_delete)) },
            confirmButton = { TextButton(onClick = vm::delete) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Legacy: the scanned item, then the quantity; added to the transfer of the chosen direction and warehouse. */
@Composable
private fun ScanAddDialog(vm: TransferListViewModel, a: ScanAdd) {
    AlertDialog(
        onDismissRequest = vm::closeScan,
        title = { Text(a.item.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(a.item.code, style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.OutlinedTextField(a.quantity, vm::onScanQuantity, label = { Text(stringResource(R.string.quantity)) },
                    singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                a.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                HorizontalDivider()
                DirectionChoice(vm, a.choice)
            }
        },
        confirmButton = { TextButton(onClick = vm::confirmScan, enabled = a.choice.selected != null) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = vm::closeScan) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun NewTransferDialog(vm: TransferListViewModel, n: NewTransfer) {
    AlertDialog(
        onDismissRequest = vm::closeNew,
        title = { Text(stringResource(R.string.warehouse_transfer)) },
        text = { DirectionChoice(vm, n) },
        confirmButton = { TextButton(onClick = vm::confirmNew, enabled = n.selected != null) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = vm::closeNew) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Legacy's "Anbardan" / "Anbara", "Bütün anbarlar" and the other warehouse. */
@Composable
private fun DirectionChoice(vm: TransferListViewModel, n: NewTransfer) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(true to R.string.from_whs, false to R.string.to_whs).forEach { (incoming, label) ->
                    Row(Modifier.fillMaxWidth().selectable(selected = n.incoming == incoming, onClick = { vm.setIncoming(incoming) }),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = n.incoming == incoming, onClick = { vm.setIncoming(incoming) })
                        Text(stringResource(label))
                    }
                }
                Text(stringResource(if (n.incoming) R.string.transfer_in_hint else R.string.transfer_out_hint, n.own),
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = n.all, onCheckedChange = vm::setAll)
                    Text(stringResource(R.string.all_whs))
                }
                HorizontalDivider()
                Text(stringResource(R.string.choose_warehouse), style = MaterialTheme.typography.labelLarge)
                if (n.choices.isEmpty()) Text(stringResource(R.string.no_warehouses))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(n.choices, key = { it.code }) { w ->
                        Row(Modifier.fillMaxWidth().selectable(selected = n.selected == w.code, onClick = { vm.select(w.code) }),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = n.selected == w.code, onClick = { vm.select(w.code) })
                            Text(listOfNotNull(w.code, w.name).joinToString(" - "))
                        }
                    }
                }
            }
}
