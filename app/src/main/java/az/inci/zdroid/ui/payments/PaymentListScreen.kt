package az.inci.zdroid.ui.payments

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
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
import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.PaymentKind
import az.inci.zdroid.data.local.PaymentSummaryRow
import az.inci.zdroid.data.payments.PaymentRepository
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.statusText
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PaymentListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    /** Non-null while the customer list is open. */
    val customerQuery: String? = null,
    val customers: List<CustomerEntity> = emptyList(),
    val confirmDelete: PaymentSummaryRow? = null,
    /** The customers' sales units and the one the list is narrowed to (shared with sales and customers). */
    val units: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
    val unit: String? = null,
)

class PaymentListViewModel(
    private val payments: PaymentRepository,
    private val data: MasterDataRepository,
    private val outbox: Uploader,
) : ViewModel() {
    val rows: StateFlow<List<PaymentSummaryRow>> =
        payments.observeList().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _state = MutableStateFlow(PaymentListState())
    val state: StateFlow<PaymentListState> = _state
    private var search: Job? = null

    init {
        viewModelScope.launch { payments.purgeSent() }
    }

    /** Legacy: any of the user's customers (no credit filter for payments). */
    fun pickCustomer() {
        _state.update { it.copy(customerQuery = "", message = null, unit = data.unitFilter.value) }
        onQuery("")
        viewModelScope.launch {
            val units = data.customerUnits().map { az.inci.zdroid.ui.common.UnitOption(it.code, it.name) }
            _state.update { it.copy(units = units, unit = data.unitFilter.value) }
        }
    }

    fun setUnit(unit: String?) {
        data.unitFilter.value = unit
        _state.update { it.copy(unit = unit) }
        onQuery(_state.value.customerQuery.orEmpty())
    }

    fun closePick() = _state.update { it.copy(customerQuery = null) }

    fun onQuery(q: String) {
        _state.update { it.copy(customerQuery = q) }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val found = data.searchCustomers(q)
            _state.update { it.copy(customers = found) }
        }
    }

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

    fun askDelete(r: PaymentSummaryRow) = _state.update {
        if (payments.canDelete(r.status, r.attempts)) it.copy(confirmDelete = r)
        else it.copy(message = UiText.Res(R.string.delete_not_allowed))
    }

    fun cancelDelete() = _state.update { it.copy(confirmDelete = null) }

    fun delete() {
        val r = _state.value.confirmDelete ?: return
        _state.update { it.copy(confirmDelete = null) }
        viewModelScope.launch {
            try {
                payments.delete(r.id)
            } catch (e: SalesException) {
                _state.update { it.copy(message = e.problem.toUiText()) }
            }
        }
    }
}

fun kindText(kind: PaymentKind) = when (kind) {
    PaymentKind.INVOICE -> R.string.kind_invoice
    PaymentKind.DEPOSIT -> R.string.kind_deposit
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaymentListScreen(
    vm: PaymentListViewModel,
    onCustomer: (code: String, salesUnit: String) -> Unit,
    onInfo: () -> Unit,
    onBack: () -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val rows by vm.rows.collectAsStateWithLifecycle()

    if (s.customerQuery != null) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.select_customer), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::closePick) { Text(stringResource(R.string.back)) }
            }
            if (s.units.size > 1) {
                az.inci.zdroid.ui.common.SalesUnitPicker(s.units, s.unit, allowAll = true, onChoose = vm::setUnit, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(s.customerQuery.orEmpty(), vm::onQuery, label = { Text(stringResource(R.string.search_by_name_or_code)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth()) {
                items(s.customers, key = { it.code + "|" + it.salesUnitCode }) { c ->
                    Column(Modifier.fillMaxWidth().clickable { vm.closePick(); onCustomer(c.code, c.salesUnitCode) }.padding(vertical = 8.dp)) {
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                        Text(listOfNotNull(c.code, c.salesUnitName ?: c.salesUnitCode).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.payments), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::pickCustomer, enabled = !s.busy) { Text(stringResource(R.string.new_doc)) }
            OutlinedButton(onClick = vm::sendAll, enabled = !s.busy) { Text(stringResource(R.string.send_all)) }
            if (s.busy) CircularProgressIndicator()
        }
        OutlinedButton(onClick = onInfo, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.payments_info)) }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        if (rows.isEmpty()) Text(stringResource(R.string.no_data))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(rows, key = { it.id }) { r ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onCustomer(r.customerCode, r.salesUnitCode) }, onLongClick = { vm.askDelete(r) })
                        .padding(vertical = 8.dp)
                ) {
                    Row {
                        Text(r.customerName, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.amount_azn, money(r.total?.let { BigDecimal.valueOf(it) } ?: BigDecimal.ZERO)))
                    }
                    Row {
                        Text("${stringResource(kindText(r.kind))} · ${r.date}", style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f))
                        Text(stringResource(statusText(r.status, r.attempts)), style = MaterialTheme.typography.labelMedium,
                            color = if (r.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                    }
                    if (r.status != DocStatus.SENT) r.errorMessage?.let {
                        Text(stringResource(R.string.error_value, it), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
                HorizontalDivider()
            }
        }
    }

    s.confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text(r.customerName) },
            text = { Text(stringResource(R.string.want_to_delete)) },
            confirmButton = { TextButton(onClick = vm::delete) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
