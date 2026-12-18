package az.inci.zdroid.ui.approvals

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.RequestSummaryDto
import az.inci.zdroid.api.SaleOrderHeaderDto
import az.inci.zdroid.api.TransferOrderHeaderDto
import az.inci.zdroid.data.approvals.ApprovalKind
import az.inci.zdroid.data.approvals.ApprovalRepository
import az.inci.zdroid.data.approvals.ApprovalRules
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.toUiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private fun matches(q: String, vararg fields: String?) =
    q.isBlank() || fields.any { it?.contains(q.trim(), ignoreCase = true) == true }

private fun day(date: String?) = date?.replace('T', ' ')?.take(16).orEmpty()

// --- "Təsdiqləmələr": sale and transfer orders awaiting approval ---------------------------------

data class ApprovalListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    /** Legacy radios "Satış" / "Transfer". */
    val transfer: Boolean = false,
    val search: String = "",
    val saleOrders: List<SaleOrderHeaderDto> = emptyList(),
    val transferOrders: List<TransferOrderHeaderDto> = emptyList(),
    val loaded: Boolean = false,
) {
    val visibleSale get() = saleOrders.filter {
        matches(search, it.trxNo, it.date, it.customerName, it.salesUnitCode, it.salesUnitName, it.description)
    }
    val visibleTransfer get() = transferOrders.filter {
        matches(search, it.trxNo, it.date, it.sourceWarehouseCode, it.sourceWarehouseName, it.targetWarehouseCode,
            it.targetWarehouseName, it.description)
    }
}

class ApprovalListViewModel(private val repo: ApprovalRepository) : ViewModel() {
    private val _state = MutableStateFlow(ApprovalListState())
    val state: StateFlow<ApprovalListState> = _state

    /** Legacy reloaded on coming back into view and on switching between sale and transfer. */
    fun load() {
        if (_state.value.busy) return
        val transfer = _state.value.transfer
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                if (transfer) {
                    val list = repo.transferOrders()
                    _state.update { it.copy(busy = false, transferOrders = list, loaded = true) }
                } else {
                    val list = repo.saleOrders()
                    _state.update { it.copy(busy = false, saleOrders = list, loaded = true) }
                }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun setTransfer(v: Boolean) {
        if (_state.value.transfer == v) return
        _state.update { it.copy(transfer = v, loaded = false) }
        load()
    }

    fun setSearch(v: String) = _state.update { it.copy(search = v) }
}

@Composable
fun ApprovalListScreen(vm: ApprovalListViewModel, onOpen: (ApprovalKind, String) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }

    ListFrame(R.string.approvals, s.busy, s.message, s.search, vm::setSearch, vm::load, onBack) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(false to R.string.sale, true to R.string.transfer).forEach { (transfer, label) ->
                Row(Modifier.selectable(selected = s.transfer == transfer, onClick = { vm.setTransfer(transfer) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = s.transfer == transfer, onClick = { vm.setTransfer(transfer) })
                    Text(stringResource(label))
                }
            }
        }
        if (s.transfer) {
            if (s.loaded && s.visibleTransfer.isEmpty()) Text(stringResource(R.string.no_documents))
            LazyColumn(Modifier.fillMaxWidth()) {
                items(s.visibleTransfer, key = { it.trxNo }) { o ->
                    DocRow(o.problem, onClick = { onOpen(ApprovalKind.TRANSFER_ORDER, o.trxNo) }) {
                        TitleRow(o.trxNo, o.date)
                        Text(stringResource(R.string.source_whs_value, ApprovalRules.warehouse(o.sourceWarehouseCode, o.sourceWarehouseName)))
                        Text(stringResource(R.string.target_whs_value, ApprovalRules.warehouse(o.targetWarehouseCode, o.targetWarehouseName)))
                        Text(stringResource(R.string.amount_value, money(o.amount)), style = MaterialTheme.typography.bodySmall)
                        o.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        } else {
            if (s.loaded && s.visibleSale.isEmpty()) Text(stringResource(R.string.no_documents))
            LazyColumn(Modifier.fillMaxWidth()) {
                items(s.visibleSale, key = { it.trxNo }) { o ->
                    DocRow(o.problem, onClick = { onOpen(ApprovalKind.SALE_ORDER, o.trxNo) }) {
                        TitleRow(o.trxNo, o.date)
                        Text(o.customerName.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.sbe_value, ApprovalRules.warehouse(o.salesUnitCode, o.salesUnitName)),
                            style = MaterialTheme.typography.bodySmall)
                        Row {
                            Text(stringResource(R.string.whs_value, o.warehouseCode.orEmpty()), style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f))
                            Text(stringResource(R.string.amount_value, money(o.amount)), style = MaterialTheme.typography.bodySmall)
                        }
                        o.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

// --- "Sorğu statistikası": open sale requests -----------------------------------------------------

data class RequestListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    val search: String = "",
    val requests: List<RequestSummaryDto> = emptyList(),
    val loaded: Boolean = false,
) {
    val visible get() = requests.filter {
        matches(search, it.trxNo, it.date, it.customerCode, it.customerName, it.salesUnitCode, it.salesUnitName, it.warehouseCode)
    }
}

class RequestListViewModel(private val repo: ApprovalRepository) : ViewModel() {
    private val _state = MutableStateFlow(RequestListState())
    val state: StateFlow<RequestListState> = _state

    fun load() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val list = repo.openRequests()
                _state.update { it.copy(busy = false, requests = list, loaded = true) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun setSearch(v: String) = _state.update { it.copy(search = v) }
}

@Composable
fun RequestListScreen(vm: RequestListViewModel, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }

    ListFrame(R.string.request_status, s.busy, s.message, s.search, vm::setSearch, vm::load, onBack) {
        val visible = s.visible
        if (s.loaded && visible.isEmpty()) Text(stringResource(R.string.no_documents))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(visible, key = { it.trxNo }) { r ->
                DocRow(problem = false, onClick = { onOpen(r.trxNo) }) {
                    TitleRow(r.trxNo, r.date)
                    Text(ApprovalRules.warehouse(r.customerCode, r.customerName), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.sbe_value, ApprovalRules.warehouse(r.salesUnitCode, r.salesUnitName)),
                        style = MaterialTheme.typography.bodySmall)
                    Row {
                        Text(stringResource(R.string.whs_value, ApprovalRules.warehouse(r.warehouseCode, r.warehouseName)),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.amount_value, money(r.amount)), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.balance_credit_left, money(r.customerBalance),
                        r.remainingCreditLimit?.let { money(it) } ?: stringResource(R.string.no_limit)),
                        style = MaterialTheme.typography.bodySmall)
                    if (r.fromWebShop) {
                        Text(stringResource(R.string.from_web_shop), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
    }
}

// --- shared parts ---------------------------------------------------------------------------------

@Composable
private fun ListFrame(
    title: Int,
    busy: Boolean,
    message: UiText?,
    search: String,
    onSearch: (String) -> Unit,
    onLoad: () -> Unit,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(search, onSearch, label = { Text(stringResource(R.string.search)) }, singleLine = true,
                modifier = Modifier.weight(1f))
            if (busy) CircularProgressIndicator()
            Button(onClick = onLoad, enabled = !busy) { Text(stringResource(R.string.load)) }
        }
        message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        content()
    }
}

/** A list row; documents flagged in the ERP are highlighted, as legacy showed them in red. */
@Composable
private fun DocRow(problem: Boolean, onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .then(if (problem) Modifier.background(MaterialTheme.colorScheme.errorContainer) else Modifier)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        content = content,
    )
    HorizontalDivider()
}

@Composable
private fun TitleRow(trxNo: String, date: String?) {
    Row {
        Text(trxNo, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(day(date), style = MaterialTheme.typography.bodySmall)
    }
}
