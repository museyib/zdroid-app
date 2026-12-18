package az.inci.zdroid.ui.payments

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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.PaymentEntity
import az.inci.zdroid.data.local.PaymentKind
import az.inci.zdroid.data.payments.InvoiceRow
import az.inci.zdroid.data.payments.PaymentRepository
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.UnitPickerRules
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.parseNumber
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The amount dialog: for an invoice ([row] set) or the deposit. */
data class AmountEdit(val row: InvoiceRow?, val text: String)

/** Which "sıfırla" is being confirmed. */
enum class ClearWhat { INVOICES, DEPOSIT }

data class CustomerPaymentState(
    val customer: CustomerEntity? = null,
    val rows: List<InvoiceRow> = emptyList(),
    val deposit: BigDecimal? = null,
    val rejected: List<PaymentEntity> = emptyList(),
    val edit: AmountEdit? = null,
    val confirmClear: ClearWhat? = null,
    val message: UiText? = null,
    val busy: Boolean = false,
    /** The customer's unit and the manager's own, and the one the payments are booked to. */
    val bookUnits: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
    val bookUnit: String? = null,
) {
    val openTotal: BigDecimal get() = rows.fold(BigDecimal.ZERO) { s, r -> s + r.max }
    val paidTotal: BigDecimal get() = rows.fold(BigDecimal.ZERO) { s, r -> s + r.entered }
    val leftTotal: BigDecimal get() = (openTotal - paidTotal).max(BigDecimal.ZERO)
}

@OptIn(ExperimentalCoroutinesApi::class)
class CustomerPaymentViewModel(
    private val code: String,
    private val salesUnit: String,
    private val payments: PaymentRepository,
    private val outbox: Uploader,
    private val profile: () -> az.inci.zdroid.api.MeResponse? = { null },
    private val unitNames: az.inci.zdroid.ui.common.UnitNames? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(CustomerPaymentState())
    val state: StateFlow<CustomerPaymentState> = _state

    init {
        viewModelScope.launch {
            val c = payments.customer(code, salesUnit) ?: return@launch
            _state.update { it.copy(customer = c, bookUnit = payments.bookUnit(c) ?: c.salesUnitCode) }
            launch {
                val own = profile()?.scope?.salesUnitList
                val codes = UnitPickerRules.bookingUnits(c.salesUnitCode, c.salesUnitName, own, emptyMap()).map { it.code }
                val names = unitNames?.names(codes).orEmpty()
                _state.update { it.copy(bookUnits = UnitPickerRules.bookingUnits(c.salesUnitCode, c.salesUnitName, own, names)) }
            }
            payments.observeOpen(c).flatMapLatest { open ->
                val draftInvoice = open.firstOrNull { it.kind == PaymentKind.INVOICE && it.status == DocStatus.DRAFT }
                val allocations = draftInvoice?.let { payments.observeInvoices(listOf(it.id)) } ?: flowOf(emptyList())
                allocations.map { open to it }
            }.collect { (open, allocations) ->
                val entered = allocations.associate { it.trxId to it.amount }
                val rows = payments.invoiceRows(c, entered)
                _state.update { s ->
                    s.copy(
                        rows = rows,
                        deposit = open.firstOrNull { it.kind == PaymentKind.DEPOSIT && it.status == DocStatus.DRAFT }?.amount,
                        rejected = open.filter { it.status == DocStatus.REJECTED },
                    )
                }
            }
        }
    }

    private fun guarded(block: suspend (CustomerEntity) -> Unit) {
        val c = _state.value.customer ?: return
        viewModelScope.launch {
            try {
                block(c)
            } catch (e: SalesException) {
                _state.update { it.copy(message = e.problem.toUiText(), busy = false) }
            }
        }
    }

    fun editInvoice(row: InvoiceRow) = _state.update {
        it.copy(edit = AmountEdit(row, if (row.entered.signum() > 0) row.entered.toPlainString() else ""), message = null)
    }

    fun editDeposit() = _state.update { it.copy(edit = AmountEdit(null, it.deposit?.toPlainString().orEmpty()), message = null) }
    fun onAmount(v: String) = _state.update { s -> s.copy(edit = s.edit?.copy(text = v)) }
    fun closeEdit() = _state.update { it.copy(edit = null) }

    /** Legacy "+": the whole amount still open on the invoice. */
    fun fillMax() = _state.update { s -> s.copy(edit = s.edit?.let { e -> e.copy(text = e.row?.max?.toPlainString() ?: e.text) }) }

    fun confirmAmount() = guarded { c ->
        val e = _state.value.edit ?: return@guarded
        val amount = parseNumber(e.text)
        if (e.row != null) payments.setInvoiceAmount(c, e.row, amount) else payments.setDeposit(c, amount)
        _state.update { it.copy(edit = null, message = null) }
    }

    fun clearInvoice(row: InvoiceRow) = guarded { c -> payments.clearInvoice(c, row.invoice.trxId) }

    fun askClear(what: ClearWhat) = _state.update { it.copy(confirmClear = what) }
    fun cancelClear() = _state.update { it.copy(confirmClear = null) }
    fun clear() = guarded { c ->
        when (_state.value.confirmClear) {
            ClearWhat.INVOICES -> payments.clearInvoices(c)
            ClearWhat.DEPOSIT -> payments.clearDeposit(c)
            null -> {}
        }
        _state.update { it.copy(confirmClear = null) }
    }

    fun reopen(p: PaymentEntity) = guarded { c ->
        payments.reopen(p.id)
        _state.update { it.copy(bookUnit = p.bookUnitCode ?: c.salesUnitCode) }
    }

    /** Books the payments to the customer's unit or to one of the manager's own. */
    fun setBookUnit(code: String?) = _state.update { it.copy(bookUnit = code) }

    fun saveAndSend() = guarded { c ->
        _state.update { it.copy(busy = true, message = UiText.Res(R.string.saved_queued)) }
        val s = _state.value
        payments.save(c, s.bookUnit?.let { code -> code to s.bookUnits.firstOrNull { it.code == code }?.name })
        val r = outbox.sendAll()
        val msg = when {
            r.lastError != null -> r.lastError.toUiText()
            r.sent > 0 -> UiText.Res(R.string.sent_ok)
            else -> null
        }
        _state.update { it.copy(busy = false, message = msg) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CustomerPaymentScreen(vm: CustomerPaymentViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c = s.customer

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.payment), style = MaterialTheme.typography.titleLarge)
                Text(c?.let { "${it.code} · ${it.name}" }.orEmpty(), style = MaterialTheme.typography.titleMedium)
                if (c != null && s.bookUnits.size <= 1) {
                    Text(stringResource(R.string.sbe_value, c.salesUnitName ?: c.salesUnitCode), style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        if (c != null && s.bookUnits.size > 1) {
            az.inci.zdroid.ui.common.SalesUnitPicker(s.bookUnits, s.bookUnit ?: c.salesUnitCode, allowAll = false,
                onChoose = vm::setBookUnit, modifier = Modifier.fillMaxWidth())
        }
        s.rejected.forEach { p ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.payment_rejected, stringResource(kindText(p.kind)), p.errorMessage.orEmpty()),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.reopen(p) }) { Text(stringResource(R.string.edit_doc)) }
            }
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        HorizontalDivider()

        if (s.rows.isEmpty()) Text(stringResource(R.string.no_open_invoices_customer))
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(s.rows, key = { it.invoice.trxId }) { r ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { vm.editInvoice(r) }, onLongClick = { vm.clearInvoice(r) })
                        .padding(vertical = 6.dp)
                ) {
                    Text(stringResource(R.string.trx_no_date, r.invoice.trxNo, r.invoice.trxDate.orEmpty().take(10)),
                        style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.invoice_amounts, money(r.max), r.invoice.currency ?: "AZN", money(r.entered), money(r.left)),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (r.entered.signum() > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }

        Total(R.string.open_amount, s.openTotal)
        Total(R.string.paid_amount, s.paidTotal)
        Total(R.string.remained_amount, s.leftTotal)
        Total(R.string.deposit_now, s.deposit ?: BigDecimal.ZERO)
        c?.let { Total(R.string.customer_balance, it.balance ?: BigDecimal.ZERO) }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = vm::editDeposit) { Text(stringResource(R.string.add_payment)) }
            OutlinedButton(onClick = { vm.askClear(ClearWhat.INVOICES) }) { Text(stringResource(R.string.clear_payments)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { vm.askClear(ClearWhat.DEPOSIT) }) { Text(stringResource(R.string.clear_deposit)) }
            Button(onClick = vm::saveAndSend, enabled = !s.busy) { Text(stringResource(R.string.save_and_send)) }
            if (s.busy) CircularProgressIndicator()
        }
    }

    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(stringResource(if (e.row == null) R.string.kind_deposit else R.string.payment)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    e.row?.let {
                        Text(it.invoice.trxNo)
                        Text(stringResource(R.string.max_amount, money(it.max)))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(e.text, vm::onAmount, label = { Text(stringResource(R.string.enter_amount)) },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f))
                        if (e.row != null) TextButton(onClick = vm::fillMax) { Text("+") }
                    }
                    s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmAmount) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) } },
        )
    }

    s.confirmClear?.let { what ->
        AlertDialog(
            onDismissRequest = vm::cancelClear,
            text = { Text(stringResource(if (what == ClearWhat.INVOICES) R.string.clear_payments_q else R.string.clear_deposit_q)) },
            confirmButton = { TextButton(onClick = vm::clear) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::cancelClear) { Text(stringResource(R.string.no)) } },
        )
    }
}

@Composable
private fun Total(label: Int, value: BigDecimal) {
    Row(Modifier.fillMaxWidth()) {
        Text(stringResource(label), modifier = Modifier.weight(1f))
        Text(stringResource(R.string.amount_azn, money(value)))
    }
}
