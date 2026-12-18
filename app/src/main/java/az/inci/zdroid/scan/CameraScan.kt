package az.inci.zdroid.scan

import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Legacy "Skan (kamera)": reads one barcode with the camera and hands it to the screen like any scan.
 * Google's code scanner runs in Play services, so the app needs no camera permission; on first use Play
 * services may still be downloading it, and the user is told to try again shortly.
 */
@Composable
fun CameraScanButton(hub: ScanHub) {
    val context = LocalContext.current
    TextButton(onClick = {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { b -> b.rawValue?.let { hub.publish(it, ScanSource.CAMERA) } }
            .addOnFailureListener {
                Toast.makeText(context, R.string.camera_scan_unavailable, Toast.LENGTH_LONG).show()
            }
    }) { Text(stringResource(R.string.scan_cam)) }
}