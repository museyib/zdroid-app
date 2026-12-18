package az.inci.zdroid.ui.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import androidx.compose.ui.unit.dp
import az.inci.zdroid.scan.Scan
import az.inci.zdroid.scan.ScanHub
import az.inci.zdroid.scan.ScanSource

/** Shows every barcode read, to check the device's scanner before real work. */
@Composable
fun ScanTestScreen(hub: ScanHub, scannerName: String, onBack: () -> Unit) {
    val scans = remember { mutableStateListOf<Scan>() }
    var manual by remember { mutableStateOf("") }

    LaunchedEffect(hub) {
        hub.scans.collect { scans.add(0, it) }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.scanner_test), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            az.inci.zdroid.scan.CameraScanButton(hub)
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        Text(stringResource(R.string.scanner_test_hint, scannerName))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(manual, { manual = it }, label = { Text(stringResource(R.string.barcode)) }, singleLine = true,
                modifier = Modifier.weight(1f))
            Button(onClick = { hub.publish(manual, ScanSource.MANUAL); manual = "" }, enabled = manual.isNotBlank()) {
                Text(stringResource(R.string.add))
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth()) {
            items(scans) { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(s.barcode, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(stringResource(when (s.source) {
                        ScanSource.UROVO -> R.string.source_urovo
                        ScanSource.KEYBOARD -> R.string.source_keyboard
                        ScanSource.MANUAL -> R.string.source_manual
            ScanSource.CAMERA -> R.string.source_camera
                    }), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
