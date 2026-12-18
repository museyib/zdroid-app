package az.inci.zdroid.ui.reports

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.approvals.ItemCatalog
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.PickList
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.toUiText
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// --- one report -------------------------------------------------------------------------------

enum class PickKind { CUSTOMER, ITEM }

data class ReportPick(val kind: PickKind, val query: String = "", val results: List<Choice> = emptyList())

data class ReportState(
    val input: ReportInput,
    val busy: Boolean = false,
    val result: ReportResult? = null,
    val message: UiText? = null,
    val pick: ReportPick? = null,
    val filter: String = "",
    val salesUnits: List<String> = emptyList(),
    /** [salesUnits] with their subunits and names, once loaded from the server. */
    val unitOptions: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
    val warehouses: List<String> = emptyList(),
    /** What the shown result was asked for, for printing it. */
    val ranWith: ReportInput? = null,
    /** The rows' order, for reports that can be sorted. */
    val order: ReportOrder? = null,
    /** A customer's open credit-memo requests over the report. */
    val memos: MemoView? = null,
) {
    val rows get() = ReportRules.sorted(ReportRules.filtered(result?.rows.orEmpty(), filter), result?.columns.orEmpty(), order)
}

data class MemoView(
    val customer: Choice,
    val rows: List<az.inci.zdroid.api.CreditMemoRequestDto>? = null,
    val message: UiText? = null,
)

/**
 * One report of the menu: the user sets what it asks for ([ReportKind.params]), then "Göstər".
 * Reports that ask for nothing that must be chosen first run when the screen opens.
 */
class ReportViewModel(
    val kind: ReportKind,
    private val runner: ReportRunner,
    profile: () -> MeResponse?,
    private val customers: suspend (String) -> List<Choice>,
    private val items: ItemCatalog?,
    today: LocalDate = LocalDate.now(),
    /** Fixed choices, e.g. the customer when opened from order status. */
    preset: ReportInput? = null,
    /** The user's units and their subunits, for the unit choice; until loaded, only the user's own units. */
    private val unitHierarchy: suspend () -> List<az.inci.zdroid.ui.common.UnitOption> = { emptyList() },
) : ViewModel() {
    private val _state: MutableStateFlow<ReportState>
    val state: StateFlow<ReportState> get() = _state
    private var search: Job? = null
    private var shown = false

    init {
        val p = profile()
        val units = ReportRules.salesUnits(p)
        val start = preset ?: ReportInput.startingAt(today)
        val unit = start.salesUnit ?: if (ReportRules.needsOneUnit(kind)) units.firstOrNull() else null
        _state = MutableStateFlow(ReportState(start.copy(salesUnit = unit), salesUnits = units, warehouses = ReportRules.warehouses(p)))
        if (ReportParam.SALES_UNIT in kind.params) viewModelScope.launch {
            val all = runCatching { unitHierarchy() }.getOrNull().orEmpty()
            if (all.isNotEmpty()) _state.update { it.copy(unitOptions = all) }
        }
    }

    /** On first showing, reports that need no choice run straight away, as legacy's did. */
    fun onShown() {
        if (shown) return
        shown = true
        if (kind.runsAtOnce || _state.value.input.customer != null) show()
    }

    /** Order status and a customer's documents reload when shown again, as legacy's did in onResume. */
    fun onResumed() {
        if (_state.value.result != null && (kind == ReportKind.ORDER_STATUS || kind == ReportKind.CUSTOMER_DOCUMENTS)) show()
    }

    fun show() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val input = _state.value.input
                val result = runner.run(kind, input)
                _state.update { s ->
                    // A reload keeps the order the user chose, unless the columns changed.
                    val order = s.order?.takeIf { s.result?.columns == result.columns } ?: result.defaultOrder
                    s.copy(busy = false, result = result, ranWith = input, order = order)
                }
                // Choices changed while it ran (e.g. a unit picked during the opening run): show what is asked now.
                if (_state.value.input != input) show()
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    private fun set(change: (ReportInput) -> ReportInput) = _state.update { it.copy(input = change(it.input)) }

    fun setFrom(d: LocalDate) = set { it.copy(from = d) }
    fun setTo(d: LocalDate) = set { it.copy(to = d) }
    fun setSalesUnit(u: String?) = set { it.copy(salesUnit = u) }
    fun setYear(y: Int) = set { it.copy(year = y) }
    fun setMonth(m: Int) = set { it.copy(month = m) }
    fun setWarehouse(w: String?) = set { it.copy(warehouse = w) }
    fun setItemFilter(v: String) = set { it.copy(itemFilter = v) }
    fun setTypes(v: String) = set { it.copy(types = v) }

    /** Legacy's ✕ next to the customer and the item. */
    fun clearCustomer() { set { it.copy(customer = null) }; _state.update { it.copy(result = null) } }
    fun clearItem() { set { it.copy(item = null) }; _state.update { it.copy(result = null) } }
    /** Legacy switched the view of what was loaded; here the other view is loaded at once. */
    fun setView(v: TurnoverView) {
        val shown = _state.value.result != null
        set { it.copy(view = v) }; _state.update { it.copy(result = null) }
        if (shown) show()
    }

    /** Legacy reloaded on switching between orders and deliveries. */
    fun setDeliveries(v: Boolean) {
        if (_state.value.input.deliveries == v) return
        set { it.copy(deliveries = v) }
        _state.update { it.copy(result = null) }
        show()
    }

    fun setFilter(v: String) = _state.update { it.copy(filter = v) }

    /** Legacy tapped a column header: the same column again reverses the order; another keeps the direction. */
    fun sortBy(column: Int) = _state.update { s ->
        val o = s.order
        s.copy(order = if (o?.column == column) o.copy(descending = !o.descending) else ReportOrder(column, o?.descending ?: false))
    }

    /** Legacy: tapping the open credit memos of a balance row listed them. */
    fun showCreditMemos(link: ReportLink.CreditMemos) {
        _state.update { it.copy(memos = MemoView(link.customer)) }
        viewModelScope.launch {
            val view = try {
                MemoView(link.customer, rows = runner.creditMemos(link.customer.code, link.salesUnit))
            } catch (e: SalesException) {
                MemoView(link.customer, message = e.problem.toUiText())
            }
            _state.update { s -> if (s.memos?.customer == link.customer) s.copy(memos = view) else s }
        }
    }

    fun closeCreditMemos() = _state.update { it.copy(memos = null) }

    // --- choosing a customer or an item from the device's data ------------------------------------

    fun pick(kind: PickKind) {
        _state.update { it.copy(pick = ReportPick(kind)) }
        onQuery("")
    }

    fun closePick() = _state.update { it.copy(pick = null) }

    fun onQuery(q: String) {
        val pk = _state.value.pick?.kind ?: return
        _state.update { s -> s.copy(pick = s.pick?.copy(query = q)) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val found = when (pk) {
                PickKind.CUSTOMER -> customers(q)
                PickKind.ITEM -> items?.search(q).orEmpty().map { Choice(it.code, it.name) }
            }
            _state.update { s -> s.copy(pick = s.pick?.copy(results = found)) }
        }
    }

    fun choose(c: Choice) {
        val pk = _state.value.pick?.kind ?: return
        set { if (pk == PickKind.CUSTOMER) it.copy(customer = c) else it.copy(item = c) }
        _state.update { it.copy(pick = null, result = null) }
    }

    /** A scanned barcode chooses the item of the stock-movement report. */
    fun onScan(code: String) {
        if (ReportParam.ITEM !in kind.params || _state.value.busy) return
        val catalog = items ?: return
        viewModelScope.launch {
            val item = catalog.byScan(code)
            if (item == null) {
                _state.update { it.copy(message = UiText.Res(R.string.item_not_found)) }
            } else {
                set { it.copy(item = Choice(item.code, item.name)) }
                _state.update { it.copy(pick = null) }
                show()
            }
        }
    }
}

@Composable
fun ReportScreen(vm: ReportViewModel, scans: ScanHub, onLink: (ReportLink) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.onShown() }
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    // Back from a cancelled order: its row changes.
    LifecycleResumeEffect(vm) {
        vm.onResumed()
        onPauseOrDispose { }
    }

    s.pick?.let { pick ->
        PickList(
            title = stringResource(if (pick.kind == PickKind.CUSTOMER) R.string.select_customer else R.string.choose_item),
            query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code }, onPick = vm::choose,
            item = if (pick.kind == PickKind.ITEM) { c -> c.code to c.name } else null,
        ) { c ->
            Text(c.name ?: c.code, style = MaterialTheme.typography.bodyLarge)
            Text(c.code, style = MaterialTheme.typography.bodySmall)
        }
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(vm.kind.title), style = MaterialTheme.typography.titleLarge)
                if (vm.kind == ReportKind.CUSTOMER_DOCUMENTS) s.input.customer?.let { Text(it.label, style = MaterialTheme.typography.bodySmall) }
            }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Params(vm, s)
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (s.result != null && s.result!!.rows.size > 5) {
            OutlinedTextField(s.filter, vm::setFilter, label = { Text(stringResource(R.string.filter_rows)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
        }
        val open: (ReportLink) -> Unit = { link -> if (link is ReportLink.CreditMemos) vm.showCreditMemos(link) else onLink(link) }
        val result = s.result
        if (result == null) {
            Spacer(Modifier.weight(1f))
        } else {
            val cards = result.cards
            if (cards != null) ReportCardList(cards, s.filter, Modifier.weight(1f).fillMaxWidth())
            else ReportTable(result, s.rows, s.order, vm::sortBy, open, Modifier.weight(1f).fillMaxWidth())
            result.notes.forEach { Text(it.asString(), style = MaterialTheme.typography.labelLarge) }
        }
    }
    s.memos?.let { CreditMemoDialog(it, vm::closeCreditMemos) }
}

/** Legacy's turnover list: a white card per sales unit, then the totals on a grey footer. */
@Composable
private fun ReportCardList(cards: ReportCards, filter: String, modifier: Modifier) {
    val shown = cards.cards.mapNotNull { it.filtered(filter) }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(shown.size) { i ->
                val c = shown[i]
                androidx.compose.material3.ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            c.total?.let { Text(it, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall) }
                        }
                        Figures(c.fields, Color.Unspecified, MaterialTheme.colorScheme.onSurfaceVariant)
                        c.linesCaption?.let {
                            Text(stringResource(it), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 4.dp))
                        }
                        c.lines.forEach { (label, value) ->
                            Row {
                                Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                Text(value, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
                            }
                        }
                    }
                }
            }
            if (shown.isEmpty()) item { Text(stringResource(R.string.no_rows), Modifier.padding(8.dp)) }
        }
        if (cards.footer.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp).background(Color(0xFF989696)).padding(10.dp)) {
                Figures(cards.footer, Color(0xFF0346F8), Color.White)
            }
        }
    }
}

/** Legacy's grid of figures, two to a line: the label above, the value under it on the right. */
@Composable
private fun Figures(fields: List<Pair<Int, String>>, valueColor: Color, labelColor: Color) {
    fields.chunked(2).forEach { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            pair.forEach { (label, value) ->
                Column(Modifier.weight(1f)) {
                    Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = labelColor)
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun CreditMemoDialog(m: MemoView, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.open_credit_memo)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(m.customer.label, style = MaterialTheme.typography.bodySmall)
                when {
                    m.message != null -> Text(m.message.asString(), color = MaterialTheme.colorScheme.error)
                    m.rows == null -> CircularProgressIndicator()
                    m.rows.isEmpty() -> Text(stringResource(R.string.no_rows))
                    else -> m.rows.forEach { r ->
                        Text(listOfNotNull(r.trxNo, r.date, r.salesUnitCode, r.warehouseCode, money(r.amount)).joinToString(" · "))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Params(vm: ReportViewModel, s: ReportState) {
    val p = vm.kind.params
    val input = s.input
    val context = LocalContext.current
    fun pickDate(d: LocalDate, onPicked: (LocalDate) -> Unit) =
        DatePickerDialog(context, { _, y, m, day -> onPicked(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (ReportParam.CUSTOMER in p && vm.kind != ReportKind.CUSTOMER_DOCUMENTS) {
            OutlinedButton(onClick = { vm.pick(PickKind.CUSTOMER) }) { Text(input.customer?.label ?: stringResource(R.string.select_customer)) }
            if (input.customer != null && vm.kind == ReportKind.CUSTOMER_TRANSACTIONS) TextButton(onClick = vm::clearCustomer) { Text("✕") }
        }
        if (ReportParam.ITEM in p) {
            OutlinedButton(onClick = { vm.pick(PickKind.ITEM) }) { Text(input.item?.label ?: stringResource(R.string.choose_item)) }
            if (input.item != null) TextButton(onClick = vm::clearItem) { Text("✕") }
        }
        if (ReportParam.PERIOD in p) {
            OutlinedButton(onClick = { pickDate(input.from, vm::setFrom) }) { Text(stringResource(R.string.from_date, input.from.toString())) }
            OutlinedButton(onClick = { pickDate(input.to, vm::setTo) }) { Text(stringResource(R.string.to_date, input.to.toString())) }
        }
        if (ReportParam.YEAR in p) {
            val now = LocalDate.now().year
            Choose(stringResource(R.string.year) + ": " + input.year, (now downTo ReportRules.FIRST_TARGET_YEAR).map { it.toString() to it }, vm::setYear)
        }
        if (ReportParam.MONTH in p) {
            Choose(stringResource(R.string.month) + ": " + input.month, (1..12).map { it.toString() to it }, vm::setMonth)
        }
        if (ReportParam.SALES_UNIT in p && s.salesUnits.isNotEmpty()) {
            val options = s.unitOptions.ifEmpty { s.salesUnits.map { az.inci.zdroid.ui.common.UnitOption(it, null) } }
            az.inci.zdroid.ui.common.SalesUnitPicker(options, input.salesUnit, allowAll = !ReportRules.needsOneUnit(vm.kind),
                onChoose = { vm.setSalesUnit(it) })
        }
        if (ReportParam.WAREHOUSE in p && s.warehouses.size > 1) {
            Choose(stringResource(R.string.whs_value, input.warehouse ?: stringResource(R.string.own_warehouse)),
                listOf(stringResource(R.string.own_warehouse) to null) + s.warehouses.map { it to it }, vm::setWarehouse)
        }
        if (ReportParam.TURNOVER_VIEW in p) {
            TurnoverView.entries.forEach { v ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = input.view == v, onClick = { vm.setView(v) })
                    Text(stringResource(v.label))
                }
            }
        }
    }
    if (ReportParam.ITEM_FILTER in p && input.item == null) {
        OutlinedTextField(input.itemFilter, vm::setItemFilter, label = { Text(stringResource(R.string.item_filter)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
    }
    if (ReportParam.TRX_TYPES in p) {
        OutlinedTextField(input.types, vm::setTypes, label = { Text(stringResource(R.string.trx_types)) }, singleLine = true,
            placeholder = { Text("17, 19") }, modifier = Modifier.fillMaxWidth())
    }
    if (ReportParam.DELIVERIES in p) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(false to R.string.orders, true to R.string.deliveries).forEach { (v, label) ->
                Row(Modifier.selectable(selected = input.deliveries == v, onClick = { vm.setDeliveries(v) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = input.deliveries == v, onClick = { vm.setDeliveries(v) })
                    Text(stringResource(label))
                }
            }
        }
    }
    val printer = az.inci.zdroid.ui.common.rememberA4Printer()
    val res = androidx.compose.ui.platform.LocalResources.current
    val title = stringResource(vm.kind.title)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = vm::show, enabled = !s.busy) { Text(stringResource(R.string.show)) }
        val result = s.result
        val ranWith = s.ranWith
        if (result != null && ranWith != null && result.rows.isNotEmpty()) {
            OutlinedButton(onClick = {
                printer(title) { text ->
                    DocumentPrint.report(title, ReportPrint.asked(vm.kind, ranWith, text), result, s.rows, text) { it.resolve(res) }
                }
            }, enabled = !s.busy) { Text(stringResource(R.string.print_a4)) }
        }
        if (s.busy) CircularProgressIndicator()
    }
}

@Composable
private fun <T> Choose(label: String, options: List<Pair<String, T>>, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (text, value) -> DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onChoose(value) }) }
        }
    }
}

/** Legacy's target bar: the share in text over a bar coloured by how far it got, full at 100%. */
@Composable
private fun ProgressCell(p: Progress, modifier: Modifier) {
    val color = when (p.band) {
        Band.RED -> Color(0xFFD32F2F)
        Band.YELLOW -> Color(0xFFF9A825)
        Band.GREEN -> Color(0xFF2E7D32)
        Band.BLUE -> Color(0xFF1565C0)
        Band.GREY -> Color(0xFF9E9E9E)
    }
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(p.percent.stripTrailingZeros().toPlainString() + "%", style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(
            progress = { (p.percent.toFloat() / 100f).coerceIn(0f, 1f) },
            color = color, trackColor = color.copy(alpha = 0.2f), drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().height(6.dp),
        )
    }
}

/**
 * The result as a table, as legacy's report screens were: a header that sorts on a tap (again to reverse), the rows,
 * and the totals under their columns. Wider than the screen, it scrolls sideways; narrower, the text columns widen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReportTable(
    result: ReportResult,
    rows: List<ReportRow>,
    order: ReportOrder?,
    onSort: (Int) -> Unit,
    onLink: (ReportLink) -> Unit,
    modifier: Modifier,
) {
    val columns = result.columns
    BoxWithConstraints(modifier) {
        val natural = columns.sumOf { it.width }.toFloat()
        val spare = (maxWidth.value - natural).coerceAtLeast(0f)
        val growing = columns.count { !it.numeric }.takeIf { it > 0 }
        val widths = columns.map { c ->
            val extra = when {
                growing == null -> spare / columns.size
                c.numeric -> 0f
                else -> spare / growing
            }
            (c.width + extra).dp
        }
        val total = widths.fold(0.dp) { a, b -> a + b }
        val labels = columns.map { it.title ?: stringResource(it.label) }
        val stripe = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)

        Column(Modifier.fillMaxHeight().horizontalScroll(rememberScrollState())) {
            Row(Modifier.width(total).background(MaterialTheme.colorScheme.surfaceVariant)) {
                columns.forEachIndexed { i, c ->
                    val arrow = if (order?.column == i) (if (order.descending) " ↓" else " ↑") else ""
                    Text(labels[i] + arrow, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                        textAlign = if (c.numeric) TextAlign.End else TextAlign.Start, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(widths[i]).clickable { onSort(i) }.padding(horizontal = 6.dp, vertical = 8.dp))
                }
            }
            LazyColumn(Modifier.width(total).weight(1f)) {
                itemsIndexed(rows) { index, r ->
                    val background = when {
                        r.highlight -> MaterialTheme.colorScheme.errorContainer
                        r.heading -> MaterialTheme.colorScheme.secondaryContainer
                        index % 2 == 1 -> stripe
                        else -> Color.Transparent
                    }
                    Row(
                        Modifier.width(total).background(background).then(
                            if (r.longLink != null) Modifier.combinedClickable(onClick = { r.link?.let(onLink) }, onLongClick = { onLink(r.longLink) })
                            else if (r.link != null) Modifier.clickable { onLink(r.link) } else Modifier
                        ),
                    ) {
                        columns.forEachIndexed { i, c ->
                            val link = r.cellLinks[i]
                            val bar = r.progress[i]
                            if (bar != null) {
                                ProgressCell(bar, Modifier.width(widths[i]).padding(horizontal = 6.dp, vertical = 6.dp))
                                return@forEachIndexed
                            }
                            Text(r.cells.getOrNull(i).orEmpty(), style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (r.heading) FontWeight.Bold else null,
                                textAlign = if (c.numeric) TextAlign.End else TextAlign.Start, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                color = when {
                                    link != null -> MaterialTheme.colorScheme.primary
                                    i in r.alertCells -> MaterialTheme.colorScheme.error
                                    else -> Color.Unspecified
                                },
                                textDecoration = if (link != null) TextDecoration.Underline else null,
                                modifier = Modifier.width(widths[i]).then(if (link != null) Modifier.clickable { onLink(link) } else Modifier)
                                    .padding(horizontal = 6.dp, vertical = 8.dp))
                        }
                    }
                }
                if (rows.isEmpty()) item { Text(stringResource(R.string.no_rows), Modifier.padding(8.dp)) }
            }
            result.totals?.let { totals ->
                HorizontalDivider(Modifier.width(total), thickness = 2.dp)
                val labelAt = columns.indices.firstOrNull { totals.getOrNull(it) == null && !columns[it].numeric }
                Row(Modifier.width(total)) {
                    columns.forEachIndexed { i, c ->
                        Text(if (i == labelAt) stringResource(R.string.p_gross) else totals.getOrNull(i).orEmpty(),
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                            textAlign = if (c.numeric) TextAlign.End else TextAlign.Start, maxLines = 1,
                            modifier = Modifier.width(widths[i]).padding(horizontal = 6.dp, vertical = 8.dp))
                    }
                }
            }
        }
    }
}
// --- a document, and cancelling an order refused in picking -----------------------------------

data class DocumentReportState(
    val busy: Boolean = false,
    val doc: az.inci.zdroid.api.DocumentReportDto? = null,
    val message: UiText? = null,
    val locked: Boolean = false,
    val confirm: Boolean = false,
    val done: Boolean = false,
    val askEInvoice: Boolean = false,
    /** The e-invoice request made or found for this invoice. */
    val eInvoice: UiText? = null,
) {
    val canRequestEInvoice get() = doc?.header?.let {
        az.inci.zdroid.ui.customers.AccountRules.canRequestEInvoice(it.trxNo, it.payMethod, it.taxed)
    } == true
}

/**
 * A document from a report. A [refused] order (order status) is locked while on screen, as legacy
 * locked it, and can be cancelled; other documents are only shown, without a lock.
 */
class DocumentReportViewModel(
    private val trxNo: String,
    val refused: Boolean,
    private val runner: ReportRunner,
    background: kotlinx.coroutines.CoroutineScope,
    private val eInvoice: (suspend (String) -> az.inci.zdroid.api.EInvoiceRequestDto)? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(DocumentReportState())
    val state: StateFlow<DocumentReportState> = _state
    private val lock = az.inci.zdroid.ui.common.LockKeeper(viewModelScope, background,
        { runner.lockRefused(trxNo) }, { runner.unlockRefused(trxNo) })

    val offersEInvoice get() = eInvoice != null

    fun onStart() = lock.start { open() }

    fun onStop() {
        lock.stop()
        _state.update { it.copy(locked = false, confirm = false) }
    }

    override fun onCleared() = lock.stop()

    private suspend fun open() {
        _state.update { it.copy(busy = true, message = null) }
        try {
            val doc = runner.document(trxNo)
            _state.update { it.copy(doc = doc) }
            if (refused) {
                try {
                    lock.acquire()
                    _state.update { it.copy(locked = true) }
                } catch (e: SalesException) {
                    _state.update { it.copy(message = e.problem.toUiText()) }
                }
            }
        } catch (e: SalesException) {
            _state.update { it.copy(message = e.problem.toUiText()) }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun askCancel() {
        if (refused && _state.value.locked && !_state.value.busy) _state.update { it.copy(confirm = true, message = null) }
    }

    fun closeAsk() = _state.update { it.copy(confirm = false) }

    // --- legacy "E-Qaiməyə çevir" (copyToVhf) ---------------------------------------------------------

    fun askEInvoice() {
        if (eInvoice != null && _state.value.canRequestEInvoice && !_state.value.busy) _state.update { it.copy(askEInvoice = true, message = null) }
    }

    fun closeEInvoice() = _state.update { it.copy(askEInvoice = false, eInvoice = null) }

    /** Safe to repeat: the server gives back an open request instead of making another. */
    fun requestEInvoice() {
        val call = eInvoice ?: return
        _state.update { it.copy(askEInvoice = false, busy = true) }
        viewModelScope.launch {
            try {
                val r = call(trxNo)
                val text = UiText.Res(if (r.created) R.string.einvoice_created else R.string.einvoice_exists, listOf(r.requestNo.orEmpty()))
                _state.update { it.copy(busy = false, eInvoice = text) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun cancel() {
        if (!_state.value.locked) return
        _state.update { it.copy(confirm = false, busy = true) }
        viewModelScope.launch {
            try {
                runner.cancelRefused(trxNo)
                _state.update { it.copy(busy = false, done = true) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }
}

@Composable
fun DocumentReportScreen(vm: DocumentReportViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleStartEffect(vm) {
        vm.onStart()
        onStopOrDispose { vm.onStop() }
    }
    val doc = s.doc
    val small = MaterialTheme.typography.bodySmall
    val printer = az.inci.zdroid.ui.common.rememberA4Printer()
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(doc?.header?.trxNo.orEmpty(), style = MaterialTheme.typography.titleLarge)
                doc?.header?.date?.let { Text(it, style = small) }
            }
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        doc?.header?.let { h ->
            Text(Choice(h.customerCode.orEmpty(), h.customerName).label, style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.sbe_value, Choice(h.salesUnitCode.orEmpty(), h.salesUnitName).label), style = small)
            h.warehouseCode?.let { Text(stringResource(R.string.whs_value, Choice(it, h.warehouseName).label), style = small) }
            h.invoiceNumber?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.r_invoice_number, it), style = small) }
            Text(stringResource(R.string.item_count, doc.lines.orEmpty().size), style = small, fontWeight = FontWeight.Bold)
        }
        doc?.totals?.let { t ->
            Text(stringResource(R.string.r_doc_totals, az.inci.zdroid.ui.sales.money(t.gross), az.inci.zdroid.ui.sales.money(t.discount),
                az.inci.zdroid.ui.sales.money(t.tax), az.inci.zdroid.ui.sales.money(t.total)), style = MaterialTheme.typography.labelLarge)
        }
        if (vm.refused) {
            Text(stringResource(R.string.r_refused_order), color = MaterialTheme.colorScheme.error, style = small)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = vm::askCancel, enabled = s.locked && !s.busy) { Text(stringResource(R.string.cancel)) }
                if (!s.locked && !s.busy) OutlinedButton(onClick = vm::onStart) { Text(stringResource(R.string.refresh)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (doc != null) {
                OutlinedButton(onClick = { printer(doc.header.trxNo) { DocumentPrint.document(doc, it) } }) { Text(stringResource(R.string.print_a4)) }
            }
            if (s.canRequestEInvoice && vm.offersEInvoice) {
                OutlinedButton(onClick = vm::askEInvoice, enabled = !s.busy) { Text(stringResource(R.string.copy_to_invoice)) }
            }
        }
        if (s.busy) CircularProgressIndicator()
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (doc != null) {
            val lines = remember(doc) { ReportRules.documentLines(doc.lines.orEmpty()) }
            var order by remember(doc) { mutableStateOf<ReportOrder?>(null) }
            ReportTable(lines, ReportRules.sorted(lines.rows, lines.columns, order), order,
                { c -> order = order.let { o -> if (o?.column == c) o.copy(descending = !o.descending) else ReportOrder(c, o?.descending ?: false) } },
                {}, Modifier.weight(1f).fillMaxWidth())
        }
    }

    if (s.confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::closeAsk,
            title = { Text(stringResource(R.string.cancel)) },
            text = { Text(stringResource(R.string.ask_cancel)) },
            confirmButton = { TextButton(onClick = vm::cancel) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::closeAsk) { Text(stringResource(R.string.no)) } },
        )
    }
    if (s.askEInvoice) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::closeEInvoice,
            title = { Text(stringResource(R.string.copy_to_invoice)) },
            text = { Text(stringResource(R.string.ask_copy_to_invoice)) },
            confirmButton = { TextButton(onClick = vm::requestEInvoice) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::closeEInvoice) { Text(stringResource(R.string.no)) } },
        )
    }
    s.eInvoice?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::closeEInvoice,
            text = { Text(text.asString()) },
            confirmButton = { TextButton(onClick = vm::closeEInvoice) { Text(stringResource(R.string.ok)) } },
        )
    }
    if (s.done) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onBack,
            text = { Text(stringResource(R.string.done_cancelled)) },
            confirmButton = { TextButton(onClick = onBack) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** What a printed report was asked for, as "label: value" lines under its title. */
object ReportPrint {
    fun asked(kind: ReportKind, i: ReportInput, text: (Int) -> String): List<Pair<String, String?>> {
        val p = kind.params
        return listOfNotNull(
            i.customer?.let { text(R.string.p_customer) to it.label },
            (ReportParam.PERIOD in p).takeIf { it }?.let { text(R.string.p_period) to "${i.from} – ${i.to}" },
            (ReportParam.YEAR in p).takeIf { it }?.let { text(R.string.year) to i.year.toString() },
            (ReportParam.MONTH in p).takeIf { it }?.let { text(R.string.month) to i.month.toString() },
            (ReportParam.SALES_UNIT in p).takeIf { it }?.let { text(R.string.sales_unit) to (i.salesUnit ?: text(R.string.all_units)) },
            i.item?.let { text(R.string.item) to it.label },
            (ReportParam.WAREHOUSE in p).takeIf { it }?.let { text(R.string.p_warehouse) to (i.warehouse ?: text(R.string.own_warehouse)) },
            i.itemFilter.takeIf { it.isNotBlank() && i.item == null }?.let { text(R.string.item_filter) to it.trim() },
            i.types.takeIf { it.isNotBlank() && ReportParam.TRX_TYPES in p }?.let { text(R.string.trx_types) to it.trim() },
            (ReportParam.DELIVERIES in p).takeIf { it }?.let { "" to text(if (i.deliveries) R.string.deliveries else R.string.orders) },
            (ReportParam.TURNOVER_VIEW in p && i.view != TurnoverView.CATEGORY).takeIf { it }?.let { "" to text(i.view.label) },
        )
    }
}
