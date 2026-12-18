package az.inci.zdroid.ui.reports

import az.inci.zdroid.R
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferDocSummaryDto
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.data.local.StockCountEntity
import az.inci.zdroid.data.local.StockCountLineEntity
import az.inci.zdroid.ui.common.A4Print
import az.inci.zdroid.ui.common.UiText
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintTest {

    /** Resource ids stand for their texts; formats keep their argument. */
    private val text: (Int) -> String = { id -> if (id == R.string.p_count_title || id == R.string.p_transfer_title) "#$id %s" else "#$id" }

    @Test
    fun aReturnIsListedByTheInvoicesItComesFromWithItsTotals() {
        val doc = SalesDocEntity(id = 1, type = SalesDocType.RETURN, documentNo = "D1-20261217", date = "2026-12-17T10:00:00",
            customerCode = "C1", customerName = "Bravo", salesUnitCode = "S01", warehouseCode = "01")
        val lines = listOf(
            SalesLineEntity(docId = 1, itemCode = "b", itemName = "B", quantity = BigDecimal(2), price = BigDecimal(10), discount = BigDecimal(5),
                prevTrxId = 7, prevTrxNo = "SIN-2"),
            SalesLineEntity(docId = 1, itemCode = "a", itemName = "A", quantity = BigDecimal(1), price = BigDecimal(4), discount = BigDecimal.ZERO,
                prevTrxId = 3, prevTrxNo = "SIN-1"),
        )
        val s = DocumentPrint.saleReturn(doc, lines, text)
        assertEquals(listOf("SIN-1", "SIN-2"), s.rows.map { it.last() })
        assertEquals(listOf("a", "A", "1", "4.00", "0", "4.00", "SIN-1"), s.rows[0])
        assertEquals("19.00", s.rows[1][5])
        assertEquals(listOf("24.00", "1.00", "23.00"), s.totals.map { it.second })
    }

    @Test
    fun aBlindCountPrintsNoExpectedQuantities() {
        val c = StockCountEntity("SC1", "S091", "2026-12-17", null, "01", blind = true)
        val lines = listOf(StockCountLineEntity(trxNo = "SC1", itemCode = "a", itemName = "A", barcode = "476", expected = null, counted = BigDecimal(3)))
        val s = DocumentPrint.count(c, lines, text)
        assertEquals("#${R.string.p_count_title} SC1", s.title)
        assertEquals(4, s.columns.size)
        assertEquals(listOf("a", "A", "476", "3"), s.rows.single())

        val open = DocumentPrint.count(c.copy(blind = false),
            lines.map { it.copy(expected = BigDecimal(5)) }, text)
        assertEquals(listOf("a", "A", "476", "5", "3", "-2"), open.rows.single())
    }

    @Test
    fun aTransferShowsTheCountColumnOnlyWhenCounted() {
        val sum = TransferDocSummaryDto("WT1", "2026-12-17", null, null, "01", "Main", "02", "Shop", 0, null, null)
        val line = TransferDocLineDto(1, "a", "A", BigDecimal(5), null, null)
        assertEquals(3, DocumentPrint.transfer(sum, "WT1", listOf(line), text).columns.size)
        val counted = DocumentPrint.transfer(sum, "WT1", listOf(line.copy(pickedQuantity = BigDecimal(4))), text)
        assertEquals(listOf("a", "A", "5", "4"), counted.rows.single())
        assertEquals("01 - Main", counted.header.first().second)
    }

    @Test
    fun aReportPrintsWhatItWasAskedForItsRowsAndFooter() {
        val input = ReportInput.startingAt(LocalDate.of(2026, 12, 17)).copy(customer = Choice("C1", "Bravo"))
        val asked = ReportPrint.asked(ReportKind.CUSTOMER_TRANSACTIONS, input, text)
        assertEquals(listOf("#${R.string.p_customer}" to "C1 - Bravo", "#${R.string.p_period}" to "2026-12-01 – 2026-12-17"), asked)

        val columns = listOf(ReportColumn(R.string.p_document_no), ReportColumn(R.string.p_date), ReportColumn(R.string.p_amount, numeric = true),
            ReportColumn(R.string.c_no_category, numeric = true, title = "Tea & co"))
        val row = ReportRow(listOf("SIN-5", "2026-12-02\nlate", "10.00", "4.00"))
        val result = ReportResult(columns, listOf(row), totals = listOf(null, null, "10.00", "4.00"),
            notes = listOf(UiText.Res(R.string.amount_value, listOf("10.00"))))
        val s = DocumentPrint.report("Title", asked, result, result.rows, text) { "note" }
        assertEquals(listOf("#${R.string.p_document_no}", "#${R.string.p_date}", "#${R.string.p_amount}", "Tea & co"), s.columns.map { it.label })
        assertEquals(listOf("SIN-5", "2026-12-02\nlate", "10.00", "4.00"), s.rows.single())
        assertEquals("the totals under their columns", listOf("#${R.string.p_gross}", null, "10.00", "4.00"), s.sumRow)
        val html = A4Print.html(s)
        assertTrue("line breaks kept", html.contains("<td>2026-12-02<br>late</td>"))
        assertTrue(html.contains("<th>Tea &amp; co</th>"))
        assertTrue(html.contains("<td class=\"n\">10.00</td><td class=\"n\">4.00</td></tr>"))
        assertTrue(html.contains("<p>note</p>"))
        assertFalse("no empty header lines", html.contains("#${R.string.item}"))
    }
}
