package az.inci.zdroid.ui.sales

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import az.inci.zdroid.R
import az.inci.zdroid.api.SalesLevel
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.data.sales.LineLevel
import az.inci.zdroid.data.sales.SalesRules
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.items.ItemInfoDialog
import az.inci.zdroid.ui.items.ItemOrderBar

@Composable
fun DocumentScreen(vm: DocumentViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    val doc = s.doc ?: return
    // Back closes the open list, not the document.
    BackHandler(enabled = s.pick != null, onBack = vm::closePick)

    when (val pick = s.pick) {
        is Pick.Customer -> PickList(
            title = stringResource(R.string.select_customer), query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code + "|" + it.salesUnitCode },
            onPick = vm::chooseCustomer,
            header = if (pick.units.size > 1) {
                { az.inci.zdroid.ui.common.SalesUnitPicker(pick.units, pick.unit, allowAll = true, onChoose = vm::setCustomerUnit,
                    modifier = Modifier.fillMaxWidth()) }
            } else null,
        ) { c ->
            Text(c.name, style = MaterialTheme.typography.bodyLarge)
            Text(listOfNotNull(c.code, c.salesUnitName ?: c.salesUnitCode).joinToString(" · ") +
                "  ·  " + stringResource(R.string.balance_limit, money(c.balance), money(c.creditLimit)),
                style = MaterialTheme.typography.bodySmall)
        }
        is Pick.Item -> PickList(
            title = stringResource(R.string.choose_item), query = pick.query, onQuery = vm::onQuery, onClose = vm::closePick,
            rows = pick.results, key = { it.code }, onPick = vm::chooseItem, item = { it.code to it.name },
            note = pick.note?.asString(), message = s.message?.asString(),
        ) { i ->
            Text(i.name, style = MaterialTheme.typography.bodyLarge)
            val stock = pick.warehouseStock?.let { it[i.code.uppercase()] } ?: i.quantity
            Text(listOfNotNull(i.code, pick.prices[i.code]?.let { money(it) },
                stock.takeIf { pick.showStock }?.let { qty(it) }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
        }
        null -> Editor(vm, s, scans, onBack)
    }

    Dialogs(vm, s)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Editor(vm: DocumentViewModel, s: DocState, scans: ScanHub, onBack: () -> Unit) {
    val doc = s.doc ?: return
    val isReturn = doc.type == SalesDocType.RETURN
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(singularTitle(doc.type)), style = MaterialTheme.typography.titleLarge)
                Text("${doc.documentNo} · ${doc.date.replace('T', ' ').take(16)}", style = MaterialTheme.typography.bodySmall)
            }
            // Legacy printed only returns, for the customer to sign.
            if (doc.type == SalesDocType.RETURN) {
                val printer = az.inci.zdroid.ui.common.rememberA4Printer()
                TextButton(onClick = { printer(doc.documentNo) { az.inci.zdroid.ui.reports.DocumentPrint.saleReturn(doc, s.lines, it) } },
                    enabled = s.lines.isNotEmpty()) { Text(stringResource(R.string.print_a4)) }
            }
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }

        // Header
        Text(
            doc.customerName?.let { "${doc.customerCode} · $it" } ?: stringResource(R.string.select_customer),
            style = MaterialTheme.typography.titleMedium,
            color = if (doc.customerCode == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth().clickable(enabled = s.editable, onClick = vm::pickCustomer).padding(vertical = 4.dp),
        )
        if (doc.salesUnitCode != null) {
            if (s.editable && s.bookUnits.size > 1) {
                az.inci.zdroid.ui.common.SalesUnitPicker(s.bookUnits, doc.bookUnitCode ?: doc.salesUnitCode, allowAll = false,
                    onChoose = vm::setBookUnit, modifier = Modifier.fillMaxWidth())
            } else {
                val code = doc.bookUnitCode ?: doc.salesUnitCode
                val name = if (doc.bookUnitCode != null) doc.bookUnitName else doc.salesUnitName
                Text(stringResource(R.string.sbe_value, az.inci.zdroid.ui.common.UnitOption(code, name).label), style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            WarehouseField(s, vm, Modifier.weight(1f))
            Checkbox(checked = doc.taxCode == "V18", onCheckedChange = vm::setTaxed, enabled = s.editable)
            Text(stringResource(R.string.taxed))
        }
        if (s.editable) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = vm::pickItem) { Text(stringResource(R.string.add_item)) }
                OutlinedButton(onClick = vm::editNote) { Text(stringResource(R.string.note)) }
                if (!isReturn) OutlinedButton(onClick = vm::editDiscountAll) { Text(stringResource(R.string.discount)) }
            }
        }
        doc.note?.let { Text("${stringResource(R.string.note)}: $it", style = MaterialTheme.typography.bodySmall) }

        // Status
        val status = stringResource(statusText(doc.status, doc.attempts))
        Text(status, style = MaterialTheme.typography.labelLarge,
            color = if (doc.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
        if (doc.status != DocStatus.SENT && doc.errorMessage != null) {
            Text(stringResource(R.string.error_value, doc.errorMessage), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        doc.overDiscountItems?.let { Text(stringResource(R.string.over_discount_items, it), style = MaterialTheme.typography.bodySmall) }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        HorizontalDivider()

        // Lines
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(s.lines, key = { it.id }) { l ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { vm.editLine(l) }, onLongClick = { vm.askDeleteLine(l) })
                        .padding(vertical = 6.dp)
                ) {
                    Text(l.itemName, style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text("${l.itemCode} · ${qty(l.quantity)} × ${money(l.price)}" +
                            (if (l.discount.signum() > 0) " · -${qty(l.discount)}%" else ""),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                            color = if (doc.type == SalesDocType.SALE && SalesRules.overMaxDiscount(l)) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(money(SalesRules.lineAmount(l)), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (SalesRules.showsProfit(doc.type)) {
                        SalesRules.profitPercent(l, s.unitCosts[l.itemCode])?.let {
                            Text(stringResource(R.string.line_profit, it.setScale(3, java.math.RoundingMode.HALF_UP).toPlainString()), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (s.showsLevels) s.lineLevel(l)?.let { LevelLabel(it) }
                    l.prevTrxNo?.let { Text(stringResource(R.string.invoice_line_value, it), style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider()
            }
        }

        // Footer
        Row {
            Text(stringResource(R.string.item_count, s.lines.size), modifier = Modifier.weight(1f))
            if (SalesRules.showsProfit(doc.type)) {
                s.profitPercent?.let { Text(stringResource(R.string.total_profit, it.setScale(3, java.math.RoundingMode.HALF_UP).toPlainString()), Modifier.padding(end = 12.dp)) }
            }
            Text(stringResource(R.string.total, money(s.total)), style = MaterialTheme.typography.titleMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                s.editable -> Button(onClick = vm::askSave, enabled = !s.busy) { Text(stringResource(R.string.save_doc)) }
                doc.status == DocStatus.READY -> Button(onClick = vm::send, enabled = !s.busy) { Text(stringResource(R.string.send)) }
            }
            if (!s.editable && vm.canReopen()) {
                OutlinedButton(onClick = vm::reopen, enabled = !s.busy) { Text(stringResource(R.string.edit_doc)) }
            }
            if (s.busy) CircularProgressIndicator()
        }
    }
}

/** "Səviyyə: Brend"; Brend and Qeyri Çeşid stand out. */
@Composable
private fun LevelLabel(l: LineLevel, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall) {
    Text(stringResource(R.string.level_value, levelText(l).asString()), style = style, color = when (l.level) {
        SalesLevel.BRAND -> MaterialTheme.colorScheme.primary
        SalesLevel.NON_ASSORTMENT -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    })
}

@Composable
private fun WarehouseField(s: DocState, vm: DocumentViewModel, modifier: Modifier) {
    val doc = s.doc ?: return
    var open by remember { mutableStateOf(false) }
    val code = doc.warehouseCode
    val name = s.warehouses.firstOrNull { it.code.equals(code, true) }?.name
    val label = stringResource(R.string.whs_value, listOfNotNull(code, name).joinToString(" - ").ifEmpty { "-" })
    // Van sales always use the user's own warehouse.
    val choosable = s.editable && doc.type != SalesDocType.SALE && s.warehouses.size > 1 && s.lines.size <= 1
    Box(modifier) {
        Text(label, modifier = Modifier.clickable(enabled = choosable) { open = true }.padding(vertical = 8.dp),
            color = if (choosable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            s.warehouses.forEach { w ->
                DropdownMenuItem(text = { Text(listOfNotNull(w.code, w.name).joinToString(" - ")) },
                    onClick = { open = false; vm.setWarehouse(w.code) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T> PickList(
    title: String,
    query: String,
    onQuery: (String) -> Unit,
    onClose: () -> Unit,
    rows: List<T>,
    key: (T) -> Any,
    onPick: (T) -> Unit,
    /** For item lists: a row's item code and name. Adds the sort bar, and long press or "Info" opens the item dialog. */
    item: ((T) -> Pair<String, String?>)? = null,
    /** A line under the search field, such as why the list is not what it should be. */
    note: String? = null,
    /** What happened to the last chosen row, for a list that stays open. */
    message: String? = null,
    messageIsError: Boolean = false,
    /** Above the search field, such as the sales-unit filter of a customer list. */
    header: (@Composable () -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    var info by remember { mutableStateOf<Pair<String, String?>?>(null) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(stringResource(R.string.back)) }
        }
        header?.invoke()
        OutlinedTextField(query, onQuery, label = { Text(stringResource(R.string.search_or_scan)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium,
                color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
        if (item != null) ItemOrderBar { onQuery(query) }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(rows, key = key) { r ->
                if (item == null) {
                    Column(Modifier.fillMaxWidth().clickable { onPick(r) }.padding(vertical = 8.dp)) { row(r) }
                } else {
                    Row(
                        Modifier.fillMaxWidth().combinedClickable(onClick = { onPick(r) }, onLongClick = { info = item(r) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) { row(r) }
                        TextButton(onClick = { info = item(r) }) { Text(stringResource(R.string.info)) }
                    }
                }
                HorizontalDivider()
            }
        }
    }
    info?.let { (code, name) -> ItemInfoDialog(code, name) { info = null } }
}

@Composable
private fun Dialogs(vm: DocumentViewModel, s: DocState) {
    val doc = s.doc ?: return

    s.lineEdit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeLine,
            title = { Text(e.offer.item.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.price_value, money(e.offer.price)))
                    NumberField(e.quantity, vm::onLineQuantity,
                        e.offer.available?.let { stringResource(R.string.quantity_max, qty(it)) } ?: stringResource(R.string.quantity))
                    NumberField(e.discount, vm::onLineDiscount, stringResource(R.string.discount_max, qty(e.offer.maxDiscount)))
                    NumberField(e.netPrice, vm::onLineNetPrice, stringResource(R.string.discount_price))
                    if (SalesRules.showsProfit(doc.type)) {
                        val q = parseNumber(e.quantity)
                        val net = parseNumber(e.netPrice)
                        val p = if (q != null && net != null) SalesRules.profitPercent(q.multiply(net), e.offer.unitCost?.let { q.multiply(it) }) else null
                        Text(stringResource(R.string.profit_percent_value, p?.toPlainString() ?: "-"))
                    }
                    if (s.showsLevels) {
                        val level = s.editLevel
                        when {
                            level != null -> LevelLabel(level, MaterialTheme.typography.titleMedium)
                            parseNumber(e.discount) == null -> Text(stringResource(R.string.level_value, "-"))
                            else -> Text(stringResource(R.string.level_value,
                                stringResource(if (s.levelLimits.failed) R.string.level_unavailable else R.string.level_loading)))
                        }
                    }
                    if (e.lineId == null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = e.asNewLine, onCheckedChange = vm::onLineNewLine)
                            Text(stringResource(R.string.add_as_new_line))
                        }
                    }
                    s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmLine) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeLine) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.returnEdit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeReturn,
            title = { Text(e.item.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NumberField(e.quantity, vm::onReturnQuantity, stringResource(R.string.quantity))
                    if (e.loading) Text(stringResource(R.string.loading))
                    e.split?.let { split ->
                        Text(stringResource(R.string.invoices_to_select), style = MaterialTheme.typography.labelLarge)
                        split.parts.forEach { (sale, q) ->
                            Text(stringResource(R.string.return_line, sale.date.orEmpty(), sale.trxNo, qty(q), money(sale.price),
                                qty(sale.discount)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                if (e.split == null) TextButton(onClick = vm::findSales, enabled = !e.loading) { Text(stringResource(R.string.search)) }
                else TextButton(onClick = vm::addReturn) { Text(stringResource(R.string.add)) }
            },
            dismissButton = { TextButton(onClick = vm::closeReturn) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (s.payDialog) {
        // Legacy asked twice: the method, then "DİQQƏT!!!" with nothing ticked, and saved the second answer.
        var first by remember { mutableStateOf(doc.payMethod) }
        var again by remember { mutableStateOf<String?>(null) }
        var confirming by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = vm::closePay,
            title = { Text(stringResource(if (confirming) R.string.attention else R.string.choose_pay_method)) },
            text = {
                Column {
                    val choice = if (confirming) again else first
                    listOf("CSH" to R.string.cash, "BANK" to R.string.bank).forEach { (code, label) ->
                        val pick = { if (confirming) again = code else first = code }
                        Row(Modifier.fillMaxWidth().selectable(selected = choice == code, onClick = pick),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = choice == code, onClick = pick)
                            Text(stringResource(label))
                        }
                    }
                    if (confirming) Text(stringResource(R.string.be_sure_pay_method), color = MaterialTheme.colorScheme.error,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                }
            },
            confirmButton = {
                if (confirming) TextButton(onClick = { again?.let(vm::save) }, enabled = again != null) { Text(stringResource(R.string.ok)) }
                else TextButton(onClick = { confirming = true }, enabled = first != null) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = vm::closePay) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.noteDialog?.let { note ->
        AlertDialog(
            onDismissRequest = vm::closeNote,
            title = { Text(stringResource(R.string.note)) },
            text = { OutlinedTextField(note, vm::onNote, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = vm::saveNote) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeNote) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.discountDialog?.let { v ->
        AlertDialog(
            onDismissRequest = vm::closeDiscountAll,
            title = { Text(stringResource(R.string.discount)) },
            text = { NumberField(v, vm::onDiscountAll, stringResource(R.string.total_discount)) },
            confirmButton = { TextButton(onClick = vm::applyDiscountAll) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeDiscountAll) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.lineToDelete?.let { l: SalesLineEntity ->
        AlertDialog(
            onDismissRequest = vm::cancelDeleteLine,
            title = { Text(l.itemName) },
            text = { Text(stringResource(R.string.want_to_delete)) },
            confirmButton = { TextButton(onClick = vm::deleteLine) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelDeleteLine) { Text(stringResource(R.string.no)) } },
        )
    }

    s.warning?.let { w ->
        AlertDialog(
            onDismissRequest = vm::dismissWarning,
            title = { Text(stringResource(R.string.attention)) },
            text = { Text(w.asString()) },
            confirmButton = { TextButton(onClick = vm::dismissWarning) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
internal fun NumberField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}
