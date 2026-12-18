package az.inci.zdroid.ui.sales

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
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocSummary
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesRepository
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DocListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    /** Set when a new document was made: the screen opens it. */
    val opened: Long? = null,
    val confirmDelete: SalesDocSummary? = null,
)

class DocumentListViewModel(
    val type: SalesDocType,
    private val sales: SalesRepository,
    private val outbox: Uploader,
    private val profile: () -> MeResponse?,
) : ViewModel() {
    val docs: StateFlow<List<SalesDocSummary>> =
        sales.observeList(type).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _state = MutableStateFlow(DocListState())
    val state: StateFlow<DocListState> = _state

    init {
        viewModelScope.launch { sales.purgeSent() }
    }

    fun newDocument() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            // As legacy: no new order or sale on prices or stock that changed since the download.
            if (type != SalesDocType.RETURN) {
                val status = sales.catalogStatus()
                val block = when {
                    status == null -> null
                    status.pricesChanged || status.reloadRequired -> R.string.prices_changed
                    status.stockAdjusted && type != SalesDocType.ORDER -> R.string.stock_adjusted
                    else -> null
                }
                if (block != null) {
                    _state.update { it.copy(busy = false, message = UiText.Res(block)) }
                    return@launch
                }
            }
            val id = sales.create(type, profile())
            _state.update { it.copy(busy = false, opened = id) }
        }
    }

    fun opened() = _state.update { it.copy(opened = null) }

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

    fun askDelete(d: SalesDocSummary) {
        val deletable = az.inci.zdroid.data.sales.SalesRules.canDelete(d.type, d.status, d.attempts)
        _state.update {
            if (deletable) it.copy(confirmDelete = d) else it.copy(message = UiText.Res(R.string.delete_not_allowed))
        }
    }

    fun cancelDelete() = _state.update { it.copy(confirmDelete = null) }

    fun delete() {
        val d = _state.value.confirmDelete ?: return
        _state.update { it.copy(confirmDelete = null) }
        viewModelScope.launch {
            try {
                sales.delete(d.id)
            } catch (e: SalesException) {
                _state.update { it.copy(message = e.problem.toUiText()) }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentListScreen(vm: DocumentListViewModel, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val docs by vm.docs.collectAsStateWithLifecycle()
    LaunchedEffect(s.opened) { s.opened?.let { vm.opened(); onOpen(it) } }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(pluralTitle(vm.type)), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::newDocument, enabled = !s.busy) { Text(stringResource(R.string.new_doc)) }
            OutlinedButton(onClick = vm::sendAll, enabled = !s.busy) { Text(stringResource(R.string.send_all)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        if (docs.isEmpty()) Text(stringResource(R.string.no_documents))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(docs, key = { it.id }) { d ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(d.id) }, onLongClick = { vm.askDelete(d) })
                        .padding(vertical = 8.dp)
                ) {
                    Row {
                        Text(d.documentNo, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(d.date.replace('T', ' ').take(16), style = MaterialTheme.typography.bodySmall)
                    }
                    Row {
                        Text(d.customerName ?: stringResource(R.string.select_customer), style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.amount_azn, money(d.amount?.let { BigDecimal.valueOf(it) } ?: BigDecimal.ZERO)))
                    }
                    val info = listOfNotNull(payMethodText(d.payMethod)?.let { stringResource(it) }, d.taxCode).joinToString("; ")
                    Row {
                        Text(info, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        val over = d.resultType == SalesDocType.SALE_OVER_DISCOUNT
                        Text(
                            stringResource(statusText(d.status, d.attempts)) +
                                (if (over) " · " + stringResource(R.string.status_over_discount) else ""),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (d.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }

    s.confirmDelete?.let { d ->
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text(d.documentNo) },
            text = { Text(stringResource(R.string.want_to_delete)) },
            confirmButton = { TextButton(onClick = vm::delete) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
