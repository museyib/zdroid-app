package az.inci.zdroid.ui.counts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedTextField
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
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.StockCountEntity
import az.inci.zdroid.data.local.StockCountLineEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.stock.CountScan
import az.inci.zdroid.data.stock.StockCountRepository
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.sales.NumberField
import az.inci.zdroid.ui.sales.PickList
import az.inci.zdroid.ui.sales.parseNumber
import az.inci.zdroid.ui.sales.qty
import az.inci.zdroid.ui.sales.statusText
import az.inci.zdroid.ui.sales.toUiText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The "Sayılmış" dialog of a line. */
data class CountedEdit(val line: StockCountLineEntity, val value: String)

data class ItemPick(val query: String = "", val results: List<ItemEntity> = emptyList())

data class CountState(
    val count: StockCountEntity? = null,
    val lines: List<StockCountLineEntity> = emptyList(),
    /** Narrows the lines by code, name or barcode (legacy search). */
    val filter: String = "",
    val edit: CountedEdit? = null,
    val lineToDelete: StockCountLineEntity? = null,
    val pick: ItemPick? = null,
    /** The line the last scan changed, shown highlighted. */
    val lastLine: Long? = null,
    val message: UiText? = null,
    val messageIsError: Boolean = false,
    val busy: Boolean = false,
) {
    val editable: Boolean get() = count?.status == DocStatus.DRAFT

    val visibleLines: List<StockCountLineEntity>
        get() = filter.trim().lowercase().let { f ->
            if (f.isEmpty()) lines
            else lines.filter { (it.itemCode + " " + it.itemName + " " + it.barcode.orEmpty()).lowercase().contains(f) }
        }

    val countedLines: Int get() = lines.count { it.counted.signum() > 0 }
}

class StockCountViewModel(
    private val trxNo: String,
    private val counts: StockCountRepository,
    private val data: MasterDataRepository,
    private val outbox: Uploader,
) : ViewModel() {
    private val _state = MutableStateFlow(CountState())
    val state: StateFlow<CountState> = _state
    private var search: Job? = null

    init {
        viewModelScope.launch {
            counts.observeCount(trxNo).combine(counts.observeLines(trxNo)) { c, l -> c to l }.collect { (c, l) ->
                _state.update { it.copy(count = c, lines = l) }
            }
        }
    }

    private fun info(text: UiText) = _state.update { it.copy(message = text, messageIsError = false) }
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
        val c = _state.value.count
        error(UiText.Res(if (c?.status == DocStatus.READY && c.attempts > 0) R.string.doc_locked_waiting else R.string.doc_changes_not_allowed))
        return false
    }

    fun onFilter(v: String) = _state.update { it.copy(filter = v) }

    // --- counting ---------------------------------------------------------------------------------

    fun onScan(code: String) {
        val s = _state.value
        if (s.edit != null || s.lineToDelete != null) return
        // A keyboard-output scanner also types the code into a focused filter field: take it out again.
        if (s.filter.contains(code)) _state.update { it.copy(filter = it.filter.replace(code, "").trim()) }
        if (!requireEditable()) return
        guarded {
            val r = counts.scan(trxNo, code)
            _state.update { it.copy(pick = null) }
            scanned(r)
        }
    }

    private fun scanned(r: CountScan) {
        val text = UiText.Res(if (r.added) R.string.added_to_count else R.string.scanned_value,
            listOf(r.line.itemName, qty(r.line.counted)))
        _state.update { it.copy(lastLine = r.line.id, message = text, messageIsError = false) }
    }

    fun editLine(line: StockCountLineEntity) {
        if (!requireEditable()) return
        _state.update { it.copy(edit = CountedEdit(line, qty(line.counted)), message = null) }
    }

    fun onCounted(v: String) = _state.update { s -> s.copy(edit = s.edit?.copy(value = v)) }
    fun closeEdit() = _state.update { it.copy(edit = null) }

    fun confirmEdit() = guarded {
        val e = _state.value.edit ?: return@guarded
        counts.setCounted(trxNo, e.line, parseNumber(e.value))
        _state.update { it.copy(edit = null, lastLine = e.line.id, message = null) }
    }

    /** Legacy: only blind counts let a line be deleted. */
    fun askDeleteLine(line: StockCountLineEntity) {
        if (_state.value.count?.blind != true) return
        if (requireEditable()) _state.update { it.copy(lineToDelete = line) }
    }

    fun cancelDeleteLine() = _state.update { it.copy(lineToDelete = null) }
    fun deleteLine() = guarded {
        val l = _state.value.lineToDelete ?: return@guarded
        counts.deleteLine(trxNo, l)
        _state.update { it.copy(lineToDelete = null) }
    }

    // --- legacy "Mal seç" (blind counts) ----------------------------------------------------------

    fun pickItem() {
        if (!requireEditable()) return
        _state.update { it.copy(pick = ItemPick(), message = null) }
        onQuery("")
    }

    fun closePick() = _state.update { it.copy(pick = null) }

    fun onQuery(q: String) {
        _state.update { s -> s.copy(pick = s.pick?.copy(query = q)) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val found = data.searchItems(q)
            _state.update { s -> s.copy(pick = s.pick?.copy(results = found)) }
        }
    }

    fun chooseItem(item: ItemEntity) = guarded {
        val r = counts.addItem(trxNo, item)
        _state.update { it.copy(pick = null) }
        scanned(r)
    }

    // --- saving and sending -----------------------------------------------------------------------

    fun save() = guarded {
        if (!requireEditable()) return@guarded
        _state.update { it.copy(busy = true, message = UiText.Res(R.string.saved_queued), messageIsError = false) }
        counts.save(trxNo)
        sendNow()
    }

    fun send() = guarded {
        _state.update { it.copy(busy = true, message = null) }
        sendNow()
    }

    private suspend fun sendNow() {
        val r = outbox.sendAll()
        val c = counts.count(trxNo)
        when {
            c?.status == DocStatus.SENT -> info(UiText.Res(R.string.count_sent_ok))
            r.lastError != null -> error(r.lastError.toUiText())
            else -> _state.update { it.copy(message = null) }
        }
        _state.update { it.copy(busy = false) }
    }

    fun reopen() = guarded {
        counts.reopen(trxNo)
        _state.update { it.copy(message = null) }
    }

    fun canReopen(): Boolean = _state.value.count?.let(counts::canReopen) ?: false
}

@Composable
fun StockCountScreen(vm: StockCountViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    if (s.count == null) return

    s.pick?.let { pick ->
        PickList(
            title = stringResource(R.string.choose_item), query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code }, onPick = vm::chooseItem, item = { it.code to it.name },
        ) { i ->
            Text(i.name, style = MaterialTheme.typography.bodyLarge)
            Text(i.code, style = MaterialTheme.typography.bodySmall)
        }
    } ?: Counting(vm, s, scans, onBack)

    Dialogs(vm, s)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Counting(vm: StockCountViewModel, s: CountState, scans: ScanHub, onBack: () -> Unit) {
    val c = s.count ?: return
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (c.blind) R.string.stock_count_blind else R.string.stock_count),
                    style = MaterialTheme.typography.titleLarge)
                Text(c.trxNo, style = MaterialTheme.typography.bodySmall)
            }
            val printer = az.inci.zdroid.ui.common.rememberA4Printer()
            TextButton(onClick = { printer(c.trxNo) { az.inci.zdroid.ui.reports.DocumentPrint.count(c, s.lines, it) } }, enabled = s.lines.isNotEmpty()) {
                Text(stringResource(R.string.print_a4))
            }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text(listOfNotNull(c.date, c.warehouseCode?.let { stringResource(R.string.whs_value, it) }, c.description)
            .joinToString(" · "), style = MaterialTheme.typography.bodySmall)

        Text(stringResource(statusText(c.status, c.attempts)), style = MaterialTheme.typography.labelLarge,
            color = if (c.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
        if (c.status != DocStatus.SENT && c.errorMessage != null) {
            Text(stringResource(R.string.error_value, c.errorMessage), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (c.status == DocStatus.SENT) Text(stringResource(R.string.count_saved_kept), style = MaterialTheme.typography.bodySmall)
        s.message?.let {
            Text(it.asString(), style = MaterialTheme.typography.titleMedium,
                color = if (s.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }

        OutlinedTextField(s.filter, vm::onFilter, label = { Text(stringResource(R.string.search)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        if (s.editable && c.blind) {
            OutlinedButton(onClick = vm::pickItem) { Text(stringResource(R.string.add_item)) }
        }
        HorizontalDivider()

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(s.visibleLines, key = { it.id }) { l ->
                Column(
                    Modifier.fillMaxWidth()
                        .then(if (l.id == s.lastLine) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                        .combinedClickable(onClick = { vm.editLine(l) }, onLongClick = { vm.askDeleteLine(l) })
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                ) {
                    Text(l.itemName, style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(l.itemCode, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // A blind count never shows what the ERP expects.
                        if (!c.blind) {
                            Text(stringResource(R.string.expected_value, qty(l.expected)), style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(end = 12.dp))
                        }
                        Text(stringResource(R.string.counted_value, qty(l.counted)), style = MaterialTheme.typography.bodyMedium,
                            color = if (l.counted.signum() > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                }
                HorizontalDivider()
            }
        }

        Text(stringResource(R.string.count_lines_summary, s.lines.size, s.countedLines))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                s.editable -> Button(onClick = vm::save, enabled = !s.busy) { Text(stringResource(R.string.save_and_send)) }
                c.status == DocStatus.READY -> Button(onClick = vm::send, enabled = !s.busy) { Text(stringResource(R.string.send)) }
            }
            if (!s.editable && vm.canReopen()) {
                OutlinedButton(onClick = vm::reopen, enabled = !s.busy) { Text(stringResource(R.string.edit_doc)) }
            }
            if (s.busy) CircularProgressIndicator()
        }
    }
}

@Composable
private fun Dialogs(vm: StockCountViewModel, s: CountState) {
    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(e.line.itemName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.inv_code_value, e.line.itemCode))
                    if (s.count?.blind == false) Text(stringResource(R.string.expected_value, qty(e.line.expected)))
                    NumberField(e.value, vm::onCounted, stringResource(R.string.posted_qty))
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
            title = { Text(stringResource(R.string.item_will_be_deleted)) },
            text = { Text(l.itemName) },
            confirmButton = { TextButton(onClick = vm::deleteLine) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelDeleteLine) { Text(stringResource(R.string.no)) } },
        )
    }
}
