package az.inci.zdroid.ui.approvals

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.approvals.ApprovalAction
import az.inci.zdroid.data.approvals.ApprovalDoc
import az.inci.zdroid.data.approvals.ApprovalKind
import az.inci.zdroid.data.approvals.ApprovalLine
import az.inci.zdroid.data.approvals.ApprovalRepository
import az.inci.zdroid.data.approvals.ApprovalRules
import az.inci.zdroid.data.approvals.ItemCatalog
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesRules
import az.inci.zdroid.ui.common.LockKeeper
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.sales.NumberField
import az.inci.zdroid.ui.sales.PickList
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.parseNumber
import az.inci.zdroid.ui.sales.qty
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A line being changed: quantity, and for priced documents the discount and the discounted price.
 * [isNew]: an item being added to a request ("Mallar"); its price is only what the device knows.
 */
data class ApprovalLineEdit(
    val line: ApprovalLine,
    val quantity: String,
    val discount: String,
    val netPrice: String,
    val isNew: Boolean = false,
)

data class ItemPick(val query: String = "", val results: List<ItemEntity> = emptyList())

data class ApprovalState(
    val busy: Boolean = false,
    val message: UiText? = null,
    val doc: ApprovalDoc? = null,
    val canChangeLines: Boolean = false,
    val actions: List<ApprovalAction> = emptyList(),
    val locked: Boolean = false,
    val edit: ApprovalLineEdit? = null,
    val editError: UiText? = null,
    val pick: ItemPick? = null,
    /** Said on the open item list, which hides the lines: the item just added. */
    val added: UiText? = null,
    /** Items can be added: an open request whose lines the user may change, with the device's items at hand. */
    val canAddItems: Boolean = false,
    val lineToDelete: ApprovalLine? = null,
    val confirm: ApprovalAction? = null,
    val lastLineId: Long? = null,
    /** The action ran; what to tell the user before leaving. */
    val done: UiText? = null,
) {
    /** Open, and the lock is held. */
    val writable get() = doc?.open == true && locked && !busy
    val needsLock get() = doc?.open == true && (canChangeLines || actions.isNotEmpty())
}

class ApprovalViewModel(
    private val kind: ApprovalKind,
    private val trxNo: String,
    private val repo: ApprovalRepository,
    private val profile: () -> MeResponse?,
    background: CoroutineScope,
    private val items: ItemCatalog? = null,
) : ViewModel() {
    private var search: Job? = null
    private val _state = MutableStateFlow(ApprovalState())
    val state: StateFlow<ApprovalState> = _state

    private val lock = LockKeeper(viewModelScope, background, { repo.lock(kind, trxNo) }, { repo.unlock(kind, trxNo) })

    fun onStart() = lock.start { open() }

    fun onStop() {
        lock.stop()
        _state.update { it.copy(locked = false, edit = null, lineToDelete = null, confirm = null, pick = null, added = null) }
    }

    override fun onCleared() = lock.stop()

    fun retry() = onStart()

    private suspend fun open() {
        _state.update { it.copy(busy = true, message = null) }
        try {
            val doc = repo.load(kind, trxNo)
            val p = profile()
            _state.update {
                val canChange = ApprovalRules.canChangeLines(kind, p)
                it.copy(doc = doc, canChangeLines = canChange, actions = ApprovalRules.actions(kind, p),
                    canAddItems = kind == ApprovalKind.SALE_REQUEST && canChange && items != null)
            }
            if (_state.value.needsLock) {
                try {
                    lock.acquire()
                    _state.update { it.copy(locked = true) }
                } catch (e: SalesException) {
                    // Open by someone else, or no connection: shown read-only.
                    _state.update { it.copy(message = e.problem.toUiText()) }
                }
            } else if (!doc.open) {
                _state.update { it.copy(message = UiText.Res(R.string.doc_no_longer_open)) }
            }
        } catch (e: SalesException) {
            _state.update { it.copy(message = e.problem.toUiText()) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    // --- lines ------------------------------------------------------------------------------------

    private val canEditLines get() = _state.value.let { it.writable && it.canChangeLines }

    fun editLine(l: ApprovalLine) {
        if (!canEditLines) return
        val net = if (l.price != null && l.discount != null) SalesRules.netPrice(l.price, l.discount) else null
        _state.update {
            it.copy(edit = ApprovalLineEdit(l, plain(l.quantity), plain(l.discount), net?.let(::plain).orEmpty()),
                editError = null, message = null)
        }
    }

    fun onQuantity(v: String) = _state.update { s -> s.copy(edit = s.edit?.copy(quantity = v), editError = null) }

    /** The discount and the discounted price follow each other, as in legacy and the sales screens. */
    fun onDiscount(v: String) = _state.update { s ->
        val e = s.edit ?: return@update s
        val net = e.line.price?.let { p -> parseNumber(v)?.let { plain(SalesRules.netPrice(p, it)) } } ?: e.netPrice
        s.copy(edit = e.copy(discount = v, netPrice = net), editError = null)
    }

    fun onNetPrice(v: String) = _state.update { s ->
        val e = s.edit ?: return@update s
        val disc = e.line.price?.let { p -> parseNumber(v)?.let { plain(SalesRules.discountFor(p, it)) } } ?: e.discount
        s.copy(edit = e.copy(netPrice = v, discount = disc), editError = null)
    }

    fun closeEdit() = _state.update { it.copy(edit = null, editError = null) }

    fun confirmEdit() {
        val e = _state.value.edit ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val before = _state.value.doc?.lines.orEmpty().map { it.lineId }.toSet()
                val lines = if (e.isNew) {
                    repo.addRequestLine(trxNo, e.line.itemCode, parseNumber(e.quantity), parseNumber(e.discount))
                } else {
                    repo.changeLine(kind, trxNo, e.line.lineId, parseNumber(e.quantity), parseNumber(e.discount))
                }
                val shown = if (e.isNew) lines.firstOrNull { it.lineId !in before }?.lineId else e.line.lineId
                _state.update { s ->
                    s.copy(busy = false, edit = null, lastLineId = shown, doc = s.doc?.copy(lines = lines),
                        added = if (e.isNew && s.pick != null) UiText.Res(R.string.item_added, listOf(e.line.itemName)) else null)
                }
            } catch (ex: SalesException) {
                _state.update { it.copy(busy = false, editError = ex.problem.toUiText()) }
            }
        }
    }

    // --- adding items to a request ("Mallar") -----------------------------------------------------

    fun pickItem() {
        if (!canAddNow()) return
        _state.update { it.copy(pick = ItemPick(), message = null) }
        onQuery("")
    }

    /** The list's last message goes with it. */
    fun closePick() = _state.update { it.copy(pick = null, added = null, message = null) }

    fun onQuery(q: String) {
        val catalog = items ?: return
        _state.update { s -> s.copy(pick = s.pick?.copy(query = q)) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val found = catalog.search(q)
            _state.update { s -> s.copy(pick = s.pick?.copy(results = found)) }
        }
    }

    /** A scanned barcode adds its item, as picking it from the list does. */
    fun onScan(code: String) {
        val s = _state.value
        if (s.edit != null || s.lineToDelete != null || s.confirm != null || !canAddNow()) return
        val catalog = items ?: return
        viewModelScope.launch {
            val item = catalog.byScan(code)
            if (item == null) _state.update { it.copy(added = null, message = UiText.Res(R.string.item_not_found)) } else chooseItem(item)
        }
    }

    /** The item list, if open, stays under the dialog so that items can be added one after another; the user closes it. */
    fun chooseItem(item: ItemEntity) {
        val doc = _state.value.doc ?: return
        if (!canAddNow()) return
        if (doc.lines.any { it.itemCode.equals(item.code, ignoreCase = true) }) {
            _state.update { it.copy(added = null, message = UiText.Res(R.string.err_item_on_request)) }
            return
        }
        viewModelScope.launch {
            val p = doc.priceCode?.let { items?.price(item.code, it) }
            // Legacy: the discount starts at the price list's maximum.
            val discount = p?.discount ?: BigDecimal.ZERO
            val line = ApprovalLine(0, item.code, item.name, BigDecimal.ONE, price = p?.price, discount = discount,
                maxDiscount = p?.discount)
            val net = p?.price?.let { SalesRules.netPrice(it, discount) }
            _state.update {
                it.copy(added = null, message = null, editError = null,
                    edit = ApprovalLineEdit(line, "1", plain(discount), net?.let(::plain).orEmpty(), isNew = true))
            }
        }
    }

    private fun canAddNow() = _state.value.let { it.canAddItems && it.writable }

    fun askDeleteLine(l: ApprovalLine) {
        if (canEditLines) _state.update { it.copy(lineToDelete = l, message = null) }
    }

    fun cancelDeleteLine() = _state.update { it.copy(lineToDelete = null) }

    fun deleteLine() {
        val l = _state.value.lineToDelete ?: return
        _state.update { it.copy(lineToDelete = null, busy = true) }
        viewModelScope.launch {
            try {
                val lines = repo.deleteLine(kind, trxNo, l.lineId)
                _state.update { s -> s.copy(busy = false, doc = s.doc?.copy(lines = lines)) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    // --- approve, cancel, turn into an order ------------------------------------------------------

    fun ask(action: ApprovalAction) {
        if (_state.value.writable && action in _state.value.actions) _state.update { it.copy(confirm = action, message = null) }
    }

    fun cancelAsk() = _state.update { it.copy(confirm = null) }

    fun run() {
        val action = _state.value.confirm ?: return
        if (!_state.value.writable) return
        _state.update { it.copy(confirm = null, busy = true) }
        viewModelScope.launch {
            try {
                repo.run(kind, trxNo, action)
                _state.update { it.copy(busy = false, done = UiText.Res(doneText(action))) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    private fun plain(v: BigDecimal?) = v?.stripTrailingZeros()?.toPlainString().orEmpty()
}

private fun actionLabel(a: ApprovalAction) = when (a) {
    ApprovalAction.APPROVE -> R.string.confirm
    ApprovalAction.CANCEL -> R.string.cancel
    ApprovalAction.TO_ORDER -> R.string.copy_to_sor
}

private fun actionQuestion(a: ApprovalAction) = when (a) {
    ApprovalAction.APPROVE -> R.string.ask_confirm
    ApprovalAction.CANCEL -> R.string.ask_cancel
    ApprovalAction.TO_ORDER -> R.string.ask_copy_to_iro
}

private fun doneText(a: ApprovalAction) = when (a) {
    ApprovalAction.APPROVE -> R.string.done_approved
    ApprovalAction.CANCEL -> R.string.done_cancelled
    ApprovalAction.TO_ORDER -> R.string.done_ordered
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ApprovalScreen(vm: ApprovalViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(vm) {
        vm.onStart()
        onStopOrDispose { vm.onStop() }
    }
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    val doc = s.doc

    // Back closes the open list, not the document.
    BackHandler(enabled = s.pick != null, onBack = vm::closePick)
    s.pick?.let { pick ->
        PickList(
            title = stringResource(R.string.choose_item), query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code }, onPick = vm::chooseItem, item = { it.code to it.name },
            message = (s.message ?: s.added)?.asString(), messageIsError = s.message != null,
        ) { i ->
            Text(i.name, style = MaterialTheme.typography.bodyLarge)
            Text("${i.code} · ${qty(i.quantity)}", style = MaterialTheme.typography.bodySmall)
        }
        Dialogs(vm, s, onBack)
        return
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(doc?.trxNo.orEmpty(), style = MaterialTheme.typography.titleLarge)
                doc?.date?.let { Text(it.replace('T', ' ').take(16), style = MaterialTheme.typography.bodySmall) }
            }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        if (doc != null) Header(doc)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.canAddItems) OutlinedButton(onClick = vm::pickItem, enabled = s.writable) { Text(stringResource(R.string.goods)) }
            s.actions.forEach { a ->
                if (a == ApprovalAction.CANCEL) {
                    OutlinedButton(onClick = { vm.ask(a) }, enabled = s.writable) { Text(stringResource(actionLabel(a))) }
                } else {
                    Button(onClick = { vm.ask(a) }, enabled = s.writable) { Text(stringResource(actionLabel(a))) }
                }
            }
            if (s.needsLock && !s.locked && !s.busy) OutlinedButton(onClick = vm::retry) { Text(stringResource(R.string.refresh)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (s.writable && s.canChangeLines) Text(stringResource(R.string.lines_edit_hint), style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth()) {
            items(doc?.lines.orEmpty(), key = { it.lineId }) { l ->
                Column(
                    Modifier.fillMaxWidth()
                        .then(if (l.lineId == s.lastLineId) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                        .combinedClickable(onClick = { vm.editLine(l) }, onLongClick = { vm.askDeleteLine(l) })
                        .padding(vertical = 6.dp)
                ) {
                    Text(l.itemName, style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(l.itemCode, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.quantity_value, qty(l.quantity)), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (doc?.kind?.priced == true) PricedLine(l, doc.kind) else TransferLine(l)
                }
                HorizontalDivider()
            }
        }
    }

    Dialogs(vm, s, onBack)
}

@Composable
private fun Header(doc: ApprovalDoc) {
    val small = MaterialTheme.typography.bodySmall
    when (doc.kind) {
        ApprovalKind.TRANSFER_ORDER -> {
            Text(stringResource(R.string.source_whs_value, doc.sourceWarehouse.orEmpty()))
            Text(stringResource(R.string.target_whs_value, doc.targetWarehouse.orEmpty()))
        }
        else -> {
            Text(ApprovalRules.warehouse(doc.customerCode, doc.customerName), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.sbe_value, ApprovalRules.warehouse(doc.salesUnitCode, doc.salesUnitName)), style = small)
            doc.warehouseCode?.let { Text(stringResource(R.string.whs_value, it), style = small) }
        }
    }
    if (doc.kind == ApprovalKind.SALE_REQUEST && (doc.customerBalance != null || doc.remainingCreditLimit != null)) {
        Text(stringResource(R.string.balance_credit_left, money(doc.customerBalance),
            doc.remainingCreditLimit?.let { money(it) } ?: stringResource(R.string.no_limit)), style = small)
    }
    doc.priceCode?.let { Text(stringResource(R.string.price_list_value, it), style = small) }
    doc.description?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.description_value, it), style = small) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (doc.kind.priced) {
            val t = ApprovalRules.totals(doc.lines)
            Text(stringResource(R.string.doc_totals, money(t.amount), qty(t.discountPercent), money(t.tax)),
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        } else {
            Text("", Modifier.weight(1f))
        }
        Text(stringResource(R.string.item_count, doc.lines.size), style = small)
    }
}

@Composable
private fun PricedLine(l: ApprovalLine, kind: ApprovalKind) {
    val small = MaterialTheme.typography.bodySmall
    val net = if (l.price != null && l.discount != null) SalesRules.netPrice(l.price, l.discount) else null
    Text(stringResource(R.string.price_line, money(l.price), qty(l.discount), money(net), money(l.discountAmount)),
        style = small, color = if (ApprovalRules.overMaxDiscount(l)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
    Text(stringResource(R.string.line_amount, money(ApprovalRules.lineAmount(l))), style = small, fontWeight = FontWeight.Bold)
    if (kind == ApprovalKind.SALE_ORDER) {
        Text(stringResource(R.string.order_line_info, l.maxDiscount?.let(::qty) ?: "-", money(l.lastSalePrice), money(l.lastPurchasePrice)),
            style = small)
    }
    Text(stringResource(R.string.tax_line, l.taxCode.orEmpty(), money(l.taxAmount)), style = small)
}

@Composable
private fun TransferLine(l: ApprovalLine) {
    Text(stringResource(R.string.target_stock_line, qty(l.targetQuantity), qty(l.targetSales), qty(l.targetTransfers)),
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Dialogs(vm: ApprovalViewModel, s: ApprovalState, onBack: () -> Unit) {
    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(e.line.itemName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (e.line.price != null) Text(stringResource(R.string.price_value, money(e.line.price)))
                    if (e.isNew) {
                        // The device's price is a preview; the server prices the line from the request's price list.
                        Text(stringResource(R.string.price_set_by_server, s.doc?.priceCode ?: "-"), style = MaterialTheme.typography.bodySmall)
                    }
                    NumberField(e.quantity, vm::onQuantity, stringResource(R.string.quantity))
                    if (s.doc?.kind?.priced == true) {
                        NumberField(e.discount, vm::onDiscount, stringResource(R.string.discount_max, e.line.maxDiscount?.let(::qty) ?: "-"))
                        if (e.line.price != null) NumberField(e.netPrice, vm::onNetPrice, stringResource(R.string.discount_price))
                    }
                    s.editError?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmEdit, enabled = !s.busy) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.lineToDelete?.let { l ->
        AlertDialog(
            onDismissRequest = vm::cancelDeleteLine,
            title = { Text(stringResource(R.string.delete)) },
            text = { Text("${l.itemName}\n${stringResource(R.string.want_to_delete)}") },
            confirmButton = { TextButton(onClick = vm::deleteLine) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelDeleteLine) { Text(stringResource(R.string.no)) } },
        )
    }

    s.confirm?.let { a ->
        AlertDialog(
            onDismissRequest = vm::cancelAsk,
            title = { Text(stringResource(actionLabel(a))) },
            text = { Text(stringResource(actionQuestion(a))) },
            confirmButton = { TextButton(onClick = vm::run) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelAsk) { Text(stringResource(R.string.no)) } },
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
