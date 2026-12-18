package az.inci.zdroid.ui.common

import android.content.Context
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** A column of a printed table; numbers are right-aligned. */
data class PrintColumn(val label: String, val numeric: Boolean = false)

/**
 * One A4 page as legacy printed them: a title, a few "label: value" lines, a table and its totals.
 * Text may hold line breaks; everything is escaped.
 */
data class PrintSheet(
    val title: String,
    val header: List<Pair<String, String?>> = emptyList(),
    val columns: List<PrintColumn> = emptyList(),
    val rows: List<List<String?>> = emptyList(),
    /** Under the last column, labelled across the others. */
    val totals: List<Pair<String, String>> = emptyList(),
    /** A totals row with a cell under each column. */
    val sumRow: List<String?>? = null,
    /** Lines after the table. */
    val notes: List<String> = emptyList(),
    /** Header values shown in bold, by label. */
    val bold: Set<String> = emptySet(),
    /** Rows shown in bold, by index: group headings. */
    val boldRows: Set<Int> = emptySet(),
)

object A4Print {

    fun html(s: PrintSheet): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"><style>")
        sb.append("body{font-family:sans-serif;font-size:11px;margin:16px}h1{font-size:18px;margin:0 0 8px}")
        sb.append("table{border-collapse:collapse;width:100%}.head td{padding:2px 8px 2px 0}")
        sb.append(".lines{margin-top:10px}.lines th,.lines td{border:1px solid #444;padding:2px 4px;vertical-align:top}")
        sb.append(".lines th{background:#ddd}.n{text-align:right;white-space:nowrap}.sum td{font-weight:bold;text-align:right}")
        sb.append("p{margin:4px 0}</style></head><body>")
        sb.append("<h1>").append(esc(s.title)).append("</h1>")
        val header = s.header.filter { !it.second.isNullOrBlank() }
        if (header.isNotEmpty()) {
            sb.append("<table class=\"head\">")
            header.forEach { (label, value) ->
                val v = esc(value)
                sb.append("<tr><td>").append(esc(label)).append("</td><td>").append(if (label in s.bold) "<b>$v</b>" else v).append("</td></tr>")
            }
            sb.append("</table>")
        }
        if (s.columns.isNotEmpty()) {
            sb.append("<table class=\"lines\"><thead><tr>")
            s.columns.forEach { sb.append("<th>").append(esc(it.label)).append("</th>") }
            sb.append("</tr></thead><tbody>")
            s.rows.forEachIndexed { index, row ->
                sb.append(if (index in s.boldRows) "<tr style=\"font-weight:bold;background:#eee\">" else "<tr>")
                s.columns.forEachIndexed { i, c ->
                    sb.append(if (c.numeric) "<td class=\"n\">" else "<td>").append(esc(row.getOrNull(i))).append("</td>")
                }
                sb.append("</tr>")
            }
            s.sumRow?.let { sum ->
                sb.append("<tr class=\"sum\">")
                s.columns.forEachIndexed { i, c ->
                    sb.append(if (c.numeric) "<td class=\"n\">" else "<td style=\"text-align:left\">").append(esc(sum.getOrNull(i))).append("</td>")
                }
                sb.append("</tr>")
            }
            s.totals.forEach { (label, value) ->
                sb.append("<tr class=\"sum\"><td colspan=\"").append(s.columns.size - 1).append("\">").append(esc(label))
                    .append("</td><td class=\"n\">").append(esc(value)).append("</td></tr>")
            }
            sb.append("</tbody></table>")
        }
        s.notes.forEach { sb.append("<p>").append(esc(it)).append("</p>") }
        sb.append("</body></html>")
        return sb.toString()
    }

    fun esc(s: String?): String = s.orEmpty().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("\n", "<br>")

    /**
     * Hands the page to the device's print service (a printer or a PDF). The WebView must live until
     * the page is laid out, so the caller keeps it ([keep]), as legacy kept it in a field.
     */
    fun print(context: Context, jobName: String, sheet: PrintSheet, keep: (WebView) -> Unit) {
        val web = WebView(context)
        keep(web)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val pm = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
                pm.print(jobName, view.createPrintDocumentAdapter(jobName),
                    PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
            }
        }
        web.loadDataWithBaseURL(null, html(sheet), "text/html", "utf-8", null)
    }
}

/** For a screen's print button: `printer(jobName) { sheet(it) }`, where `it` resolves string resources. */
@Composable
fun rememberA4Printer(): (String, ((Int) -> String) -> PrintSheet) -> Unit {
    val context = LocalContext.current
    val kept = remember { mutableStateOf<WebView?>(null) }
    return remember(context) {
        { job, build -> A4Print.print(context, job, build { context.getString(it) }) { kept.value = it } }
    }
}
