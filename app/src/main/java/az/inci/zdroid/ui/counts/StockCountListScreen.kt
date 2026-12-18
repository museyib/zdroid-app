package az.inci.zdroid.ui.counts

import android.app.DatePickerDialog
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.StockCountSummaryDto
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.StockCountSummary
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.stock.StockCountRepository
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import az.inci.zdroid.ui.sales.statusText
import az.inci.zdroid.ui.sales.toUiText
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Legacy "Fiziki inventarlaşma sənədini seçin": the counts assigned to the user on the server. */
data class ServerCounts(
    val from: LocalDate,
    val to: LocalDate,
    val search: String = "",
    val loading: Boolean = false,
    val rows: List<StockCountSummaryDto>? = null,
)

data class CountListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    val server: ServerCounts? = null,
    /** Set when a count was taken: the screen opens it. */
    val opened: String? = null,
    val confirmDelete: StockCountSummary? = null,
)

class StockCountListViewModel(
    private val counts: StockCountRepository,
    private val outbox: Uploader,
) : ViewModel() {
    val list: StateFlow<List<StockCountSummary>> =
        counts.observeList().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _state = MutableStateFlow(CountListState())
    val state: StateFlow<CountListState> = _state

    init {
        viewModelScope.launch { counts.purgeSent() }
    }

    fun opened() = _state.update { it.copy(opened = null) }

    // --- taking a count from the server -----------------------------------------------------------

    fun openServer() {
        val (from, to) = counts.defaultRange()
        _state.update { it.copy(server = ServerCounts(from, to), message = null) }
        loadServer()
    }

    fun closeServer() = _state.update { it.copy(server = null) }
    fun setFrom(d: LocalDate) = _state.update { s -> s.copy(server = s.server?.copy(from = d)) }
    fun setTo(d: LocalDate) = _state.update { s -> s.copy(server = s.server?.copy(to = d)) }
    fun setSearch(v: String) = _state.update { s -> s.copy(server = s.server?.copy(search = v)) }

    fun loadServer() {
        val srv = _state.value.server ?: return
        _state.update { it.copy(server = srv.copy(loading = true), message = null) }
        viewModelScope.launch {
            try {
                val rows = counts.assigned(srv.from, srv.to, srv.search)
                _state.update { s -> s.copy(server = s.server?.copy(loading = false, rows = rows)) }
            } catch (e: SalesException) {
                _state.update { s -> s.copy(server = s.server?.copy(loading = false), message = e.problem.toUiText()) }
            }
        }
    }

    /** Legacy: choosing a count takes it onto the device and marks it in progress in the ERP. */
    fun take(row: StockCountSummaryDto) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                counts.take(row.trxNo)
                _state.update { it.copy(busy = false, server = null, opened = row.trxNo) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    // --- the device's counts ----------------------------------------------------------------------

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

    fun askDelete(c: StockCountSummary) = _state.update {
        if (c.status == DocStatus.READY && c.attempts > 0) it.copy(message = UiText.Res(R.string.doc_locked_waiting))
        else it.copy(confirmDelete = c)
    }

    fun cancelDelete() = _state.update { it.copy(confirmDelete = null) }

    fun delete() {
        val c = _state.value.confirmDelete ?: return
        _state.update { it.copy(confirmDelete = null, busy = true, message = null) }
        viewModelScope.launch {
            try {
                counts.delete(c.trxNo)
                _state.update { it.copy(busy = false) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    /** Whether deleting gives the count back to the ERP, or only removes it from the device. */
    suspend fun releasesOnDelete(trxNo: String): Boolean =
        counts.count(trxNo)?.let { it.status != DocStatus.SENT && !it.uploadTried } ?: false
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StockCountListScreen(vm: StockCountListViewModel, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val list by vm.list.collectAsStateWithLifecycle()
    LaunchedEffect(s.opened) { s.opened?.let { vm.opened(); onOpen(it) } }

    s.server?.let { srv ->
        ServerList(vm, srv, s, onDevice = list.map { it.trxNo }.toSet())
        return
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.stock_counts), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::openServer, enabled = !s.busy) { Text(stringResource(R.string.load_from_server)) }
            OutlinedButton(onClick = vm::sendAll, enabled = !s.busy) { Text(stringResource(R.string.send_all)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.primary) }
        if (list.isEmpty()) Text(stringResource(R.string.no_counts))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(list, key = { it.trxNo }) { c ->
                Column(
                    Modifier.fillMaxWidth()
                        .combinedClickable(onClick = { onOpen(c.trxNo) }, onLongClick = { vm.askDelete(c) })
                        .padding(vertical = 8.dp)
                ) {
                    Row {
                        Text(c.trxNo, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(c.date.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(listOfNotNull(c.warehouseCode, c.description, if (c.blind) stringResource(R.string.blind_tag) else null)
                        .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Row {
                        Text(stringResource(R.string.count_lines_summary, c.lineCount, c.countedLines),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(stringResource(statusText(c.status, c.attempts)), style = MaterialTheme.typography.labelMedium,
                            color = if (c.status == DocStatus.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                    }
                    if (c.status == DocStatus.REJECTED && c.errorMessage != null) {
                        Text(stringResource(R.string.error_value, c.errorMessage), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider()
            }
        }
    }

    s.confirmDelete?.let { c ->
        var release by remember(c.trxNo) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(c.trxNo) { release = vm.releasesOnDelete(c.trxNo) }
        AlertDialog(
            onDismissRequest = vm::cancelDelete,
            title = { Text(c.trxNo) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.want_to_delete))
                    release?.let { Text(stringResource(if (it) R.string.count_delete_release else R.string.count_delete_local),
                        style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = vm::delete) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = vm::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun ServerList(vm: StockCountListViewModel, srv: ServerCounts, s: CountListState, onDevice: Set<String>) {
    val context = LocalContext.current
    fun pick(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.select_inventorization), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::closeServer) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pick(srv.from, vm::setFrom) }) { Text(stringResource(R.string.from_date, srv.from.toString())) }
            OutlinedButton(onClick = { pick(srv.to, vm::setTo) }) { Text(stringResource(R.string.to_date, srv.to.toString())) }
        }
        OutlinedTextField(srv.search, vm::setSearch, label = { Text(stringResource(R.string.search)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::loadServer, enabled = !srv.loading && !s.busy) { Text(stringResource(R.string.load)) }
            if (srv.loading || s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (srv.rows?.isEmpty() == true) Text(stringResource(R.string.no_data))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(srv.rows.orEmpty(), key = { it.trxNo }) { r ->
                Column(Modifier.fillMaxWidth().clickable(enabled = !s.busy) { vm.take(r) }.padding(vertical = 8.dp)) {
                    Row {
                        Text(r.trxNo, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(r.date.orEmpty().take(10), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(listOfNotNull(r.warehouseCode, r.description, if (r.blind) stringResource(R.string.blind_tag) else null)
                        .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text(
                        listOfNotNull(
                            when (r.status) {
                                "NOT_STARTED" -> stringResource(R.string.count_status_not_started)
                                "IN_PROGRESS" -> stringResource(R.string.count_status_in_progress)
                                else -> null
                            },
                            if (r.trxNo in onDevice) stringResource(R.string.on_device) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary,
                    )
                }
                HorizontalDivider()
            }
        }
    }
}
