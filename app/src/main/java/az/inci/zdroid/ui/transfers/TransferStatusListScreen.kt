package az.inci.zdroid.ui.transfers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import az.inci.zdroid.api.ItemCountsDto
import az.inci.zdroid.api.TransferDocSummaryDto
import az.inci.zdroid.api.TransferStageCode
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.stock.TransferStatusRepository
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.toUiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TransferStatusListState(
    val busy: Boolean = false,
    val message: UiText? = null,
    /** Legacy "Giriş" (into my warehouse) / "Çıxış" (out of it). */
    val incoming: Boolean = true,
    val search: String = "",
    val rows: List<TransferDocSummaryDto> = emptyList(),
    val loaded: Boolean = false,
) {
    val visible: List<TransferDocSummaryDto>
        get() {
            val q = search.trim()
            return rows.filter { (it.direction == "IN") == incoming }.filter { t ->
                q.isEmpty() || listOfNotNull(t.trxNo, otherCode(t), otherName(t)).any { it.contains(q, ignoreCase = true) }
            }
        }

    fun otherCode(t: TransferDocSummaryDto) = if (t.direction == "IN") t.sourceWarehouseCode else t.targetWarehouseCode
    fun otherName(t: TransferDocSummaryDto) = if (t.direction == "IN") t.sourceWarehouseName else t.targetWarehouseName
}

class TransferStatusListViewModel(private val repo: TransferStatusRepository) : ViewModel() {
    private val _state = MutableStateFlow(TransferStatusListState())
    val state: StateFlow<TransferStatusListState> = _state

    /** Legacy reloaded each time the screen came back into view. */
    fun load() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val rows = repo.list()
                _state.update { it.copy(busy = false, rows = rows, loaded = true) }
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun setIncoming(v: Boolean) = _state.update { it.copy(incoming = v) }
    fun setSearch(v: String) = _state.update { it.copy(search = v) }
}

@Composable
fun TransferStatusListScreen(vm: TransferStatusListViewModel, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.load() }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.transfer_status), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(true to R.string.enter, false to R.string.exit).forEach { (incoming, label) ->
                Row(Modifier.selectable(selected = s.incoming == incoming, onClick = { vm.setIncoming(incoming) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = s.incoming == incoming, onClick = { vm.setIncoming(incoming) })
                    Text(stringResource(label))
                }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (s.busy) CircularProgressIndicator(Modifier.padding(end = 8.dp))
                Button(onClick = vm::load, enabled = !s.busy) { Text(stringResource(R.string.load)) }
            }
        }
        OutlinedTextField(s.search, vm::setSearch, label = { Text(stringResource(R.string.search)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        val visible = s.visible
        if (s.loaded && visible.isEmpty()) Text(stringResource(R.string.no_documents))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(visible, key = { "${it.stage}|${it.trxNo}" }) { t ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(t.trxNo) }.padding(vertical = 8.dp)) {
                    Row {
                        Text(t.trxNo, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(t.date?.replace('T', ' ')?.take(16).orEmpty(), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(if (s.incoming) R.string.source_whs_value else R.string.target_whs_value,
                        listOfNotNull(s.otherCode(t), s.otherName(t)).joinToString(" - ")), style = MaterialTheme.typography.bodyLarge)
                    Row {
                        Text(stringResource(stageText(t.stage)), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
                        if (t.recStatus == 2) {
                            Text(stringResource(R.string.awaiting_approval), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                    if (t.stage == TransferStageCode.SHIPMENT && t.shipStatus != null) {
                        Text(stringResource(R.string.ship_status_value, t.shipStatus), style = MaterialTheme.typography.bodySmall)
                    }
                    t.itemCounts?.let { Text(countsText(it), style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider()
            }
        }
    }
}

/** Legacy column labels: "Sorğuda", "Sifarişdə", "Məxaricdə". */
fun stageText(stage: String?) = when (stage) {
    TransferStageCode.REQUEST -> R.string.in_request
    TransferStageCode.ORDER -> R.string.in_order
    else -> R.string.out_doc
}

/** An order's picking progress, legacy labels; states with no lines are left out. */
@Composable
private fun countsText(c: ItemCountsDto): String {
    val parts = listOf(
        R.string.not_picked to c.notPicked, R.string.to_pick to c.toPick, R.string.in_process to c.inProcess,
        R.string.picked_partly to c.partlyPicked, R.string.picked to c.picked, R.string.cancelled_lines to c.cancelled,
    ).filter { it.second > 0 }.map { (label, n) -> "${stringResource(label)}: $n" }
    return (listOf(stringResource(R.string.item_count, c.total)) + parts).joinToString(" · ")
}
