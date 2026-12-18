package az.inci.zdroid

import android.annotation.SuppressLint
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import az.inci.zdroid.ui.items.LocalItemInfo
import androidx.lifecycle.lifecycleScope
import az.inci.zdroid.scan.KeyboardWedge
import az.inci.zdroid.scan.ScanSource
import az.inci.zdroid.scan.UrovoScanner
import az.inci.zdroid.ui.ZDroidNavHost
import az.inci.zdroid.ui.theme.ZDroidTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val container by lazy { (application as ZDroidApp).container }
    private lateinit var urovo: UrovoScanner
    private val wedge = KeyboardWedge()
    private var beeper: ToneGenerator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        urovo = UrovoScanner(this, container.scans)
        lifecycleScope.launch {
            container.scans.scans.collect { beep() }
        }
        setContent {
            ZDroidTheme {
                CompositionLocalProvider(LocalItemInfo provides container.itemInfo) {
                    ZDroidNavHost(container, scannerName = getString(if (urovo.available) R.string.scanner_urovo else R.string.scanner_keyboard))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        urovo.open()
    }

    override fun onPause() {
        urovo.close()
        super.onPause()
    }

    override fun onDestroy() {
        beeper?.release()
        beeper = null
        super.onDestroy()
    }

    // Activity.dispatchKeyEvent is public API; lint confuses it with androidx.core's restricted copy.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode in UrovoScanner.SCAN_KEYS) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                urovo.toggle()
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
                val code = wedge.onEnter(event.eventTime)
                if (code != null) {
                    container.scans.publish(code, ScanSource.KEYBOARD)
                    return true
                }
            } else {
                val c = event.unicodeChar
                if (c > 0 && !Character.isISOControl(c)) {
                    wedge.onChar(c.toChar(), event.eventTime)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun beep() {
        try {
            val b = beeper ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).also { beeper = it }
            b.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        } catch (_: RuntimeException) {
            // no audio available: scanning still works
        }
    }
}
