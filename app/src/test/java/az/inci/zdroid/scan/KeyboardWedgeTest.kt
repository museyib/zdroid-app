package az.inci.zdroid.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyboardWedgeTest {

    private fun type(w: KeyboardWedge, text: String, start: Long, gap: Long): Long {
        var t = start
        text.forEach { w.onChar(it, t); t += gap }
        return t - gap
    }

    @Test
    fun fastBurstEndedByEnterIsAScan() {
        val w = KeyboardWedge()
        val last = type(w, "4760001234567", 1000, 5)
        assertEquals("4760001234567", w.onEnter(last + 5))
    }

    @Test
    fun slowTypingIsNotAScan() {
        val w = KeyboardWedge()
        val last = type(w, "12345", 1000, 300)
        assertNull(w.onEnter(last + 300))
    }

    @Test
    fun aPauseStartsOver() {
        val w = KeyboardWedge()
        val t = type(w, "ab", 1000, 300)              // a person types
        val last = type(w, "8690000000017", t + 2000, 5)  // then a scan
        assertEquals("8690000000017", w.onEnter(last + 5))
    }

    @Test
    fun tooShortIsNotAScanAndBufferIsCleared() {
        val w = KeyboardWedge()
        val last = type(w, "12", 1000, 5)
        assertNull(w.onEnter(last + 5))
        assertNull(w.onEnter(last + 10))
    }
}
