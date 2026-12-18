package az.inci.zdroid.log

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The app's log on the device (legacy LogViewActivity read the same kind of file): one file per day,
 * `zdroid-yyyy-MM-dd.log`, kept for [keepDays] days. Only what helps support: crashes, failed API calls
 * and failed sends, never request bodies, passwords or tokens.
 */
class AppLog(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val keepDays: Long = 7,
) {
    private val time = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun error(tag: String, message: String, t: Throwable? = null) = write("E", tag, message, t)
    fun warn(tag: String, message: String) = write("W", tag, message, null)
    fun info(tag: String, message: String) = write("I", tag, message, null)

    @Synchronized
    private fun write(level: String, tag: String, message: String, t: Throwable?) {
        try {
            dir.mkdirs()
            val now = Instant.ofEpochMilli(clock()).atZone(zone)
            val line = buildString {
                append(time.format(now)).append(' ').append(level).append(' ').append(tag).append(": ").append(message)
                if (t != null) append('\n').append(StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().replace("\r\n", "\n").trimEnd())
                append('\n')
            }
            File(dir, name(now.toLocalDate())).appendText(line)
            purge(now.toLocalDate())
        } catch (_: Exception) {
            // A log that cannot be written must never break the app.
        }
    }

    /** The log files, newest first. */
    fun files(): List<File> = dir.listFiles { f -> f.isFile && FILE.matches(f.name) }.orEmpty().sortedByDescending { it.name }

    /** A file's text; only its end when it is long, newest lines last as written. */
    fun read(file: File, maxChars: Int = 200_000): String {
        val text = runCatching { file.readText() }.getOrDefault("")
        return if (text.length <= maxChars) text else "…\n" + text.substring(text.length - maxChars)
    }

    @Synchronized
    fun clear() = files().forEach { it.delete() }

    private fun purge(today: LocalDate) {
        val oldest = name(today.minusDays(keepDays - 1))
        files().filter { it.name < oldest }.forEach { it.delete() }
    }

    private fun name(d: LocalDate) = "zdroid-$d.log"

    private companion object {
        val FILE = Regex("""zdroid-\d{4}-\d{2}-\d{2}\.log""")
    }
}