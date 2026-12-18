package az.inci.zdroid.ui.store

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import az.inci.zdroid.R
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.ui.common.asString

@Composable
fun PriceCheckScreen(vm: PriceCheckViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.check_price), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text(stringResource(R.string.price_code) + ": " + (s.priceCode ?: "-"), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(s.barcode, vm::onBarcode, label = { Text(stringResource(R.string.barcode)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        s.itemName?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        OutlinedTextField(s.price, vm::onPrice, label = { Text(stringResource(R.string.price)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = s.clearPrice, onCheckedChange = vm::onClearPrice)
            Text(stringResource(R.string.reset_price))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::check, enabled = !s.busy) { Text(stringResource(R.string.check_price)) }
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        s.outcome?.let { o ->
            val colors = if (o.matches) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            else CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            Card(Modifier.fillMaxWidth(), colors = colors) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(if (o.matches) R.string.price_matches else R.string.price_differs), style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(o.barcode, o.itemName).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.price) + ": " + o.price.toPlainString(), style = MaterialTheme.typography.bodySmall)
                    o.message?.takeIf { it.isNotBlank() }?.let { Text(it) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LabelListScreen(vm: LabelListViewModel, scans: ScanHub, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(scans) { scans.scans.collect { vm.onScan(it.barcode) } }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.barcode_price_print), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            az.inci.zdroid.scan.CameraScanButton(scans)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text(stringResource(R.string.labels_hint), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::send, enabled = !s.busy && s.rows.isNotEmpty()) { Text(stringResource(R.string.send)) }
            Text(stringResource(R.string.labels_total, s.rows.size, s.rows.sumOf { it.quantity }), style = MaterialTheme.typography.bodySmall)
            if (s.busy) CircularProgressIndicator()
        }
        s.message?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(s.rows, key = { it.barcode }) { r ->
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (r.unknown) Modifier.background(MaterialTheme.colorScheme.errorContainer) else Modifier)
                        .combinedClickable(onClick = { vm.startEdit(r.barcode) }, onLongClick = { vm.startEdit(r.barcode) })
                        .padding(vertical = 8.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(r.barcode, style = MaterialTheme.typography.bodyLarge)
                        r.itemName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text(r.quantity.toString(), style = MaterialTheme.typography.titleMedium)
                }
                HorizontalDivider()
            }
        }
    }
    var removing by remember { mutableStateOf<String?>(null) }
    removing?.let { barcode ->
        // Legacy asked before deleting a label.
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.want_to_delete)) },
            text = { Text(barcode) },
            confirmButton = { TextButton(onClick = { vm.remove(barcode); removing = null }) { Text(stringResource(R.string.yes)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.no)) } },
        )
    }
    s.edit?.takeIf { removing == null }?.let { e ->
        AlertDialog(
            onDismissRequest = vm::closeEdit,
            title = { Text(stringResource(R.string.change_print_count)) },
            text = {
                Column {
                    Text(e.barcode, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(e.text, vm::onEditText, label = { Text(stringResource(R.string.quantity)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = e.error != null)
                    e.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirmEdit) { Text(stringResource(R.string.ok)) } },
            dismissButton = {
                Row {
                    TextButton(onClick = { removing = e.barcode }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = vm::closeEdit) { Text(stringResource(R.string.cancel)) }
                }
            },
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
