package az.inci.zdroid.ui.payments

import android.app.DatePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.PaymentDetailDto
import az.inci.zdroid.api.PaymentSummaryDto
import az.inci.zdroid.data.local.PaymentKind
import az.inci.zdroid.data.payments.PaymentRepository
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.toUiText
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PaymentInfoState(
    val from: LocalDate,
    val to: LocalDate,
    val loading: Boolean = false,
    val rows: List<PaymentSummaryDto>? = null,
    /** The opened row and its payments. */
    val open: PaymentSummaryDto? = null,
    val details: List<PaymentDetailDto> = emptyList(),
    val message: UiText? = null,
)

/** What the user collected, from the server (legacy getPaymentInfo / getPaymentInfoDetail). */
class PaymentInfoViewModel(private val payments: PaymentRepository) : ViewModel() {
    private val _state = MutableStateFlow(LocalDate.now().let { PaymentInfoState(it, it) })
    val state: StateFlow<PaymentInfoState> = _state

    init {
        load()
    }

    fun setFrom(d: LocalDate) = _state.update { it.copy(from = d) }
    fun setTo(d: LocalDate) = _state.update { it.copy(to = d) }

    fun load() {
        val s = _state.value
        _state.update { it.copy(loading = true, message = null, open = null, details = emptyList()) }
        viewModelScope.launch {
            try {
                val rows = payments.summary(s.from, s.to)
                _state.update { it.copy(loading = false, rows = rows) }
            } catch (e: SalesException) {
                _state.update { it.copy(loading = false, message = e.problem.toUiText()) }
            }
        }
    }

    fun toggle(row: PaymentSummaryDto) {
        if (_state.value.open == row) {
            _state.update { it.copy(open = null, details = emptyList()) }
            return
        }
        val s = _state.value
        _state.update { it.copy(open = row, details = emptyList(), loading = true) }
        viewModelScope.launch {
            try {
                val details = payments.details(s.from, s.to, row.customerCode, row.currency)
                    .filter { row.kind == null || it.kind == null || it.kind == row.kind }
                _state.update { it.copy(loading = false, details = details) }
            } catch (e: SalesException) {
                _state.update { it.copy(loading = false, message = e.problem.toUiText()) }
            }
        }
    }
}

@Composable
fun PaymentInfoScreen(vm: PaymentInfoViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun pick(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(context, { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.payments_info), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pick(s.from, vm::setFrom) }) { Text(stringResource(R.string.from_date, s.from.toString())) }
            OutlinedButton(onClick = { pick(s.to, vm::setTo) }) { Text(stringResource(R.string.to_date, s.to.toString())) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::load, enabled = !s.loading) { Text(stringResource(R.string.search)) }
            if (s.loading) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        if (s.rows?.isEmpty() == true) Text(stringResource(R.string.no_data))
        LazyColumn(Modifier.fillMaxWidth()) {
            items(s.rows.orEmpty()) { r ->
                Column(Modifier.fillMaxWidth().clickable { vm.toggle(r) }.padding(vertical = 8.dp)) {
                    Row {
                        Text(r.customerName ?: r.customerCode, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(stringResource(R.string.amount_currency, money(r.amount), r.currency))
                    }
                    Text(listOfNotNull(r.customerCode, r.kind?.let { k -> PaymentKind.entries.firstOrNull { it.name == k } }
                        ?.let { stringResource(kindText(it)) }).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    if (s.open == r) {
                        s.details.forEach { d ->
                            Row(Modifier.padding(start = 12.dp, top = 4.dp)) {
                                Text(listOfNotNull(d.receivedAt?.replace('T', ' ')?.take(16),
                                    d.cashDocumentNo?.let { stringResource(R.string.cash_document, it) }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                Text(stringResource(R.string.amount_currency, money(d.amount), d.currency.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
