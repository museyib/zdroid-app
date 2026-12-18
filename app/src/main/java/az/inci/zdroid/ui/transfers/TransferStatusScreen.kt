package az.inci.zdroid.ui.transfers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferDocSummaryDto
import az.inci.zdroid.api.TransferHeaderDto
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.stock.TransferStatusRepository
import az.inci.zdroid.data.stock.TransferStatusRules
import az.inci.zdroid.data.stock.TransferStep
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.NumberField
import az.inci.zdroid.ui.sales.parseNumber
import az.inci.zdroid.ui.sales.qty
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import az.inci.zdroid.ui.common.LockKeeper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The arrival count of one shipment line being entered. */
data class PickedEdit(val line: TransferDocLineDto, val value: String)

data class TransferStatusState(
    val busy: Boolean = false,
    val message: UiText? = null,
    val summary: TransferDocSummaryDto? = null,
    val header: TransferHeaderDto? = null,
    val lines: List<TransferDocLineDto> = emptyList(),
    /** The user may count this shipment as it arrives (once the lock is held). */
    val canCount: Boolean = false,
    val step: TransferStep? = null,
    /** The transfer needs the lock for the above, and the user holds it. */
    val needsLock: Boolean = false,
    val locked: Boolean = false,
    val edit: PickedEdit? = null,
    val editError: UiText? = null,
    val confirmStep: Boolean = false,
    val lastLineId: Long? = null,
    /** The step ran; what to tell the user before leaving. */
    val done: UiText? = null,
) {
    val canEdit: Boolean get() = canCount && locked && !busy
    val canStep: Boolean get() = step != null && locked && !busy
}

class TransferStatusViewModel(
    private val trxNo: String,
    private val repo: TransferStatusRepository,
    private val profile: () -> MeResponse?,
    /** Outlives this screen, so leaving it still releases the lock. */
    private val background: CoroutineScope,
) : ViewModel() {
    private val _state = MutableStateFlow(TransferStatusState(summary = repo.summary(trxNo)))
    val state: StateFlow<TransferStatusState> = _state

    private val lock = LockKeeper(viewModelScope, background, { repo.lock(trxNo) }, { repo.unlock(trxNo) })

    fun onStart() = lock.start { open() }

    fun onStop() {
        lock.stop()
        _state.update { it.copy(locked = false, edit = null, confirmStep = false) }
    }

    override fun onCleared() = lock.stop()

    private suspend fun open() {
        _state.update { it.copy(busy = true, message = null) }
        try {
            val d = repo.load(trxNo)
            val p = profile()
            val needsLock = TransferStatusRules.needsLock(d.transfer, p)
            _state.update {
                it.copy(header = d.transfer, lines = d.lines.orEmpty(), canCount = TransferStatusRules.canCount(d.transfer, p),
                    step = TransferStatusRules.step(d.transfer, p), needsLock = needsLock)
            }
            if (needsLock) {
                try {
                    lock.acquire()
                    _state.update { it.copy(locked = true) }
                } catch (e: SalesException) {
                    // Open by someone else, or no connection: the lines are shown, nothing can change.
                    _state.update { it.copy(locked = false, message = e.problem.toUiText()) }
                }
            }
        } catch (e: SalesException) {
            _state.update { it.copy(message = e.problem.toUiText()) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun retry() = onStart()

    // --- counting a shipment on arrival -------------------------------------------------------

    /** Legacy: a scan opens the line's count; a code not on the shipment is refused. */
    fun onScan(code: String) {
        val s = _state.value
        if (!s.canEdit || s.edit != null || s.confirmStep) return
        viewModelScope.launch {
            val line = repo.findLine(s.lines, code)
            if (line == null) {
                _state.update { it.copy(message = UiText.Res(R.string.item_code_not_found)) }
            } else {
                editLine(line)
            }
        }
    }

    fun editLine(line: TransferDocLineDto) {
        if (!_state.value.canEdit) return
        _state.update { it.copy(edit = PickedEdit(line, qty(line.pickedQuantity ?: BigDecimal.ZERO)), editError = null, message = null) }
    }

    fun onEditValue(v: String) = _state.update { s -> s.copy(edit = s.edit?.copy(value = v), editError = null) }
    fun closeEdit() = _state.update { it.copy(edit = null, editError = null) }

    fun confirmEdit() {
        val e = _state.value.edit ?: return
        if (_state.value.busy) return
        // Legacy: an empty count means all of the shipped quantity arrived.
        val q = if (e.value.isBlank()) e.line.quantity else parseNumber(e.value)
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val lines = repo.setPicked(trxNo, e.line, q)
                _state.update { it.copy(busy = false, lines = lines, edit = null, lastLineId = e.line.lineId) }
            } catch (ex: SalesException) {
                _state.update { it.copy(busy = false, editError = ex.problem.toUiText()) }
            }
        }
    }

    // --- the step that moves the transfer on --------------------------------------------------

    fun askStep() {
        if (_state.value.canStep) _state.update { it.copy(confirmStep = true, message = null) }
    }

    fun cancelStep() = _state.update { it.copy(confirmStep = false) }

    fun runStep() {
        val step = _state.value.step ?: return
        if (!_state.value.canStep) return
        _state.update { it.copy(confirmStep = false, busy = true) }
        viewModelScope.launch {
            try {
                repo.run(trxNo, step)
                _state.update { it.copy(busy = false, done = UiText.Res(doneText(step))) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }
}

private fun stepLabel(step: TransferStep) = when (step) {
    TransferStep.RECEIVE -> R.string.copy_to_iti
    TransferStep.TO_ORDER -> R.string.copy_to_iro
    TransferStep.SHIP -> R.string.copy_to_ito
}

private fun stepQuestion(step: TransferStep) = when (step) {
    TransferStep.RECEIVE -> R.string.ask_copy_to_iti
    TransferStep.TO_ORDER -> R.string.ask_copy_to_iro
    TransferStep.SHIP -> R.string.ask_copy_to_ito
}

private fun doneText(step: TransferStep) = when (step) {
    TransferStep.RECEIVE -> R.string.done_received
    TransferStep.TO_ORDER -> R.string.done_ordered
    TransferStep.SHIP -> R.string.done_shipped
}

@Composable
fun TransferStatusScreen(vm: TransferStatusViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(vm) {
        vm.onStart()
        onStopOrDispose { vm.onStop() }
    }
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }

    val h = s.header
    val sum = s.summary
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(h?.trxNo ?: sum?.trxNo.orEmpty(), style = MaterialTheme.typography.titleLarge)
                sum?.date?.let { Text(it.replace('T', ' ').take(16), style = MaterialTheme.typography.bodySmall) }
            }
            val printer = az.inci.zdroid.ui.common.rememberA4Printer()
            val trxNo = h?.trxNo ?: sum?.trxNo.orEmpty()
            TextButton(onClick = { printer(trxNo) { az.inci.zdroid.ui.reports.DocumentPrint.transfer(sum, trxNo, s.lines, it) } },
                enabled = s.lines.isNotEmpty()) { Text(stringResource(R.string.print_a4)) }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        val source = listOfNotNull(h?.sourceWarehouseCode ?: sum?.sourceWarehouseCode, sum?.sourceWarehouseName).joinToString(" - ")
        val target = listOfNotNull(h?.targetWarehouseCode ?: sum?.targetWarehouseCode, sum?.targetWarehouseName).joinToString(" - ")
        Text(stringResource(R.string.source_whs_value, source))
        Text(stringResource(R.string.target_whs_value, target))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(stageText(h?.stage ?: sum?.stage)), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.item_count, s.lines.size), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            s.step?.let { step -> Button(onClick = vm::askStep, enabled = s.canStep) { Text(stringResource(stepLabel(step))) } }
            if (s.needsLock && !s.locked && !s.busy) OutlinedButton(onClick = vm::retry) { Text(stringResource(R.string.refresh)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (s.canEdit) Text(stringResource(R.string.count_arrived_hint), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth()) {
            items(s.lines, key = { it.lineId }) { l ->
                val picked = l.pickedQuantity ?: BigDecimal.ZERO
                val complete = l.quantity != null && picked.compareTo(l.quantity) == 0
                Column(
                    Modifier.fillMaxWidth()
                        .then(if (l.lineId == s.lastLineId) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                        .clickable(enabled = s.canEdit) { vm.editLine(l) }
                        .padding(vertical = 6.dp)
                ) {
                    Text(l.itemName ?: l.itemCode, style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(l.itemCode, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.quantity_value, qty(l.quantity)), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.picked_value, qty(picked)), style = MaterialTheme.typography.bodyMedium,
                        color = if (complete) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.align(Alignment.End))
                }
                HorizontalDivider()
            }
        }
    }

    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(stringResource(R.string.count_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${e.line.itemCode} - ${e.line.itemName.orEmpty()}")
                    NumberField(e.value, vm::onEditValue, stringResource(R.string.quantity_max, qty(e.line.quantity)))
                    s.editError?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmEdit, enabled = !s.busy) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (s.confirmStep) s.step?.let { step ->
        val short = if (step == TransferStep.RECEIVE) TransferStatusRules.shortLines(s.lines) else 0
        AlertDialog(
            onDismissRequest = vm::cancelStep,
            title = { Text(stringResource(stepLabel(step))) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (short > 0) Text(stringResource(R.string.short_lines_warning, short), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(stepQuestion(step)))
                }
            },
            confirmButton = { TextButton(onClick = vm::runStep) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelStep) { Text(stringResource(R.string.no)) } },
        )
    }

    s.done?.let { text ->
        AlertDialog(
            onDismissRequest = onBack,
            text = { Text(text.asString()) },
            confirmButton = { TextButton(onClick = onBack) { Text(stringResource(R.string.ok)) } },
        )
    }
}
