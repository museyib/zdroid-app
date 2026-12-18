package az.inci.zdroid.scan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.device.ScanManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * The built-in reader of Urovo devices, as the legacy app used it: opened while a screen is in
 * front, a decode started by the side scan keys (key codes 520-522), the result delivered as a
 * broadcast. On other devices [available] is false and every call does nothing.
 */
class UrovoScanner(private val context: Context, private val hub: ScanHub) {

    val available: Boolean = try {
        Class.forName("android.device.ScanManager")
        true
    } catch (_: Throwable) {
        false
    }

    private var manager: ScanManager? = null
    private var decoding = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val data = intent.getByteArrayExtra(ScanManager.DECODE_DATA_TAG) ?: return
            val length = intent.getIntExtra(ScanManager.BARCODE_LENGTH_TAG, data.size).coerceIn(0, data.size)
            decoding = false
            hub.publish(String(data, 0, length, Charsets.UTF_8), ScanSource.UROVO)
        }
    }

    fun open() {
        if (!available || manager != null) return
        try {
            val m = ScanManager()
            m.openScanner()
            ContextCompat.registerReceiver(context, receiver, IntentFilter(ScanManager.ACTION_DECODE),
                ContextCompat.RECEIVER_EXPORTED)   // sent by the system scan service
            manager = m
        } catch (e: Throwable) {
            Log.w(TAG, "Cannot open the Urovo scanner", e)
        }
    }

    /** A scan key press: start reading, or stop if a read is running. */
    fun toggle() {
        val m = manager ?: return
        try {
            if (decoding) m.stopDecode() else m.startDecode()
            decoding = !decoding
        } catch (e: Throwable) {
            Log.w(TAG, "Scan failed", e)
            decoding = false
        }
    }

    fun close() {
        val m = manager ?: return
        manager = null
        decoding = false
        try {
            context.unregisterReceiver(receiver)
            m.stopDecode()
            m.closeScanner()
        } catch (e: Throwable) {
            Log.w(TAG, "Cannot close the Urovo scanner", e)
        }
    }

    companion object {
        private const val TAG = "UrovoScanner"
        val SCAN_KEYS = setOf(520, 521, 522)
    }
}
