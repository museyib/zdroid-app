package az.inci.zdroid.scan

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Where a barcode came from. */
enum class ScanSource { UROVO, KEYBOARD, MANUAL, CAMERA }

data class Scan(val barcode: String, val source: ScanSource)

/**
 * Every barcode read on the device, whatever the reader: the screen in front collects [scans].
 * Scanners only call [publish].
 */
class ScanHub {
    private val flow = MutableSharedFlow<Scan>(extraBufferCapacity = 16)
    val scans: SharedFlow<Scan> = flow.asSharedFlow()

    fun publish(barcode: String, source: ScanSource) {
        val code = barcode.trim()
        if (code.isNotEmpty()) {
            flow.tryEmit(Scan(code, source))
        }
    }
}

/**
 * Scanners set to "keyboard output" type the barcode and press Enter, much faster than a person.
 * A burst of at least [minLength] characters, each within [maxGapMillis] of the previous, ended by
 * Enter, is taken as a scan. Pure logic, fed with key events by the activity.
 */
class KeyboardWedge(private val maxGapMillis: Long = 60, private val minLength: Int = 3) {
    private val buffer = StringBuilder()
    private var last = 0L

    fun onChar(c: Char, at: Long) {
        if (buffer.isNotEmpty() && at - last > maxGapMillis) {
            buffer.clear()   // too slow: a person typing, start over
        }
        buffer.append(c)
        last = at
    }

    /** The scanned barcode if Enter ends a scanner burst, otherwise null (the Enter is a person's). */
    fun onEnter(at: Long): String? {
        val code = buffer.toString()
        val burst = code.length >= minLength && at - last <= maxGapMillis
        buffer.clear()
        return if (burst) code else null
    }
}
