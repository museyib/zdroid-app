package az.inci.zdroid.ui.customers

import android.Manifest
import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import az.inci.zdroid.R
import az.inci.zdroid.api.CustomerAccountDto
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.reports.Choice
import az.inci.zdroid.ui.sales.money
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** The device's position from GPS, or the network when GPS is off; one fix, at most 30 seconds. */
class DeviceLocation(context: Context) : LocationSource {
    private val app = context.applicationContext

    @SuppressLint("MissingPermission")
    override suspend fun current(): Coordinates? {
        val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) return null
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        val loc = withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine<android.location.Location?> { cont ->
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                LocationManagerCompat.getCurrentLocation(lm, provider, cancel, ContextCompat.getMainExecutor(app)) { cont.resume(it) }
            }
        } ?: return null
        return Coordinates.of(loc.latitude, loc.longitude)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomerAccountScreen(
    vm: CustomerAccountViewModel,
    onTransactions: (Choice) -> Unit,
    onDocuments: (Choice, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(vm) { if (s.accounts.isEmpty()) vm.load() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) vm.locate() else vm.onLocationDenied()
    }
    fun pickDate(d: LocalDate, onPicked: (LocalDate) -> Unit) =
        DatePickerDialog(context, { _, y, m, day -> onPicked(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    val small = MaterialTheme.typography.bodySmall

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(vm.customer.name ?: vm.customer.code, style = MaterialTheme.typography.titleLarge)
                Text(vm.customer.code, style = small)
            }
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = { pickDate(s.from, vm::setFrom) }) { Text(stringResource(R.string.from_date, s.from.toString())) }
            OutlinedButton(onClick = { pickDate(s.to, vm::setTo) }) { Text(stringResource(R.string.to_date, s.to.toString())) }
            Button(onClick = vm::load, enabled = !s.busy) { Text(stringResource(R.string.load)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(s.accounts, key = { it.salesUnitCode }) { a -> AccountCard(vm, a) }
            item {
                Text(stringResource(R.string.open_credit_memo), style = MaterialTheme.typography.titleSmall)
                if (s.creditMemos.isEmpty()) Text(stringResource(R.string.no_rows), style = small)
                s.creditMemos.forEach { m ->
                    Text(listOfNotNull(m.trxNo, m.date, m.salesUnitCode, m.warehouseCode, money(m.amount)).joinToString(" · "), style = small)
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text(s.location?.let { stringResource(R.string.location_value, it.latitude.toPlainString(), it.longitude.toPlainString()) }
                    ?: stringResource(R.string.location_not_defined), style = small)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !s.locating && !s.busy, onClick = {
                        permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }) { Text(stringResource(R.string.add_location)) }
                    if (s.locating) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.locating), style = small)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onTransactions(vm.customer) }) { Text(stringResource(R.string.r_customer_transactions)) }
                    OutlinedButton(onClick = { onDocuments(vm.customer, false) }) { Text(stringResource(R.string.orders)) }
                    OutlinedButton(onClick = { onDocuments(vm.customer, true) }) { Text(stringResource(R.string.deliveries)) }
                }
            }
        }
    }

    s.edit?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(stringResource(e.value.title)) },
            text = {
                Column {
                    Text(e.salesUnit, style = small)
                    OutlinedTextField(e.text, vm::onEditText, label = { Text(stringResource(e.value.newTitle)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = e.error != null)
                    e.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error, style = small) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmEdit, enabled = !s.busy) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) } },
        )
    }
    s.fix?.let { at ->
        AlertDialog(
            onDismissRequest = vm::closeFix,
            title = { Text(stringResource(R.string.add_location)) },
            text = { Text(stringResource(R.string.ask_save_location, at.latitude.toPlainString(), at.longitude.toPlainString())) },
            confirmButton = { TextButton(onClick = vm::saveFix) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = vm::closeFix) { Text(stringResource(R.string.no)) } },
        )
    }
    s.notice?.let { n ->
        AlertDialog(
            onDismissRequest = vm::dismissNotice,
            text = { Text(n.asString()) },
            confirmButton = { TextButton(onClick = vm::dismissNotice) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountCard(vm: CustomerAccountViewModel, a: CustomerAccountDto) {
    val small = MaterialTheme.typography.bodySmall
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(Choice(a.salesUnitCode, a.salesUnitName).label, style = MaterialTheme.typography.titleSmall)
            Value(R.string.turnover_opening, a.openingBalance)
            Value(R.string.debt_amount, a.debit)
            Value(R.string.credit_amount, a.credit)
            Value(R.string.turnover_closing, a.closingBalance)
            Value(R.string.credit_limit, a.creditLimit)
            Value(R.string.credit_limit_remaining, AccountRules.remaining(a))
            Value(R.string.sale_target, a.saleTarget)
            Value(R.string.payment_target, a.paymentTarget)
            val changes = AccountValue.entries.filter(vm::canChange)
            if (changes.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    changes.forEach { v -> OutlinedButton(onClick = { vm.startEdit(a.salesUnitCode, v) }) { Text(stringResource(v.title), style = small) } }
                }
            }
        }
    }
}

@Composable
private fun Value(label: Int, v: BigDecimal?) {
    Row {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(money(v), style = MaterialTheme.typography.bodyMedium)
    }
}
