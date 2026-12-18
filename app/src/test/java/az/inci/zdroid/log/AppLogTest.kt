package az.inci.zdroid.log

import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogTest {
    private val dir: File = Files.createTempDirectory("zdroid-log").toFile().also { it.deleteOnExit() }
    private var now = at(2026, 12, 17, 9, 30)
    private val log = AppLog(dir, { now }, ZoneOffset.UTC, keepDays = 3)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) = LocalDateTime.of(y, m, d, h, min).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun linesGoToTheDaysFileWithStackTraces() {
        log.warn("API", "GET /api/v1/catalog -> 409 open_documents")
        log.error("Crash", "main: boom", IllegalStateException("boom"))

        val f = log.files().single()
        assertEquals("zdroid-2026-12-17.log", f.name)
        val text = log.read(f)
        assertTrue(text.startsWith("09:30:00 W API: GET /api/v1/catalog -> 409 open_documents\n"))
        assertTrue(text.contains("09:30:00 E Crash: main: boom\njava.lang.IllegalStateException: boom\n\tat "))
    }

    @Test
    fun onlyTheLastDaysAreKeptNewestFirst() {
        for (day in 10..17) {
            now = at(2026, 12, day, 8, 0)
            log.info("Test", "day $day")
        }
        assertEquals(listOf("zdroid-2026-12-17.log", "zdroid-2026-12-16.log", "zdroid-2026-12-15.log"), log.files().map { it.name })
    }

    @Test
    fun longFilesAreReadFromTheEndAndClearEmptiesTheLog() {
        repeat(50) { log.info("Test", "line $it") }
        val tail = log.read(log.files().single(), maxChars = 40)
        assertTrue(tail.startsWith("…\n"))
        assertTrue(tail.endsWith("line 49\n"))

        log.clear()
        assertTrue(log.files().isEmpty())
    }
}