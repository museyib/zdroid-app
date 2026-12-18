package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ReturnableSaleDto
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import com.google.gson.Gson
import java.math.BigDecimal
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SalesRulesTest {

    private fun d(s: String) = BigDecimal(s)

    @Test
    fun documentNumberIsDeviceAndTimeWithinThirtyCharacters() {
        val at = LocalDateTime.of(2026, 12, 16, 9, 5, 7)
        assertEquals("a1b2c3d4e5f6a7b820261216090507", SalesRules.documentNo("a1b2c3d4e5f6a7b8", at))
        val long = SalesRules.documentNo("x".repeat(40) + "/:", at)
        assertEquals(30, long.length)
        assertTrue(long.matches(Regex("[A-Za-z0-9_-]+")))
        assertTrue(long.endsWith("20261216090507"))
    }

    @Test
    fun discountAndDiscountedPriceFollowEachOther() {
        assertEquals(0, d("9").compareTo(SalesRules.netPrice(d("10"), d("10"))))
        assertEquals(0, d("10").compareTo(SalesRules.discountFor(d("10"), d("9"))))
        assertEquals(0, BigDecimal.ZERO.compareTo(SalesRules.discountFor(d("10"), d("12"))))
    }

    @Test
    fun amountsAndCredit() {
        val l = SalesLineEntity(docId = 1, itemCode = "A", itemName = "A", quantity = d("3"), price = d("2.50"), discount = d("10"))
        assertEquals(d("6.75"), SalesRules.lineAmount(l))
        assertEquals(0, d("400").compareTo(SalesRules.availableCredit(d("1000"), d("600"))))
        assertEquals(0, BigDecimal.ZERO.compareTo(SalesRules.availableCredit(d("1000"), d("1500"))))
        assertTrue(SalesRules.overMaxDiscount(l.copy(maxDiscount = d("5"))))
        assertFalse(SalesRules.overMaxDiscount(l.copy(maxDiscount = d("10"))))
    }

    @Test
    fun profitPercentIsWhatIsLeftAfterTheUnitCostAsLegacyMPercent() {
        // 3 × 2.25 (2.50 less 10%) = 6.75; cost 3 × 1.80 = 5.40; (6.75 - 5.40) / 6.75 = 20%
        val l = SalesLineEntity(docId = 1, itemCode = "A", itemName = "A", quantity = d("3"), price = d("2.50"), discount = d("10"))
        assertEquals(0, d("20").compareTo(SalesRules.profitPercent(l, d("1.80"))))
        assertEquals("no M01 price: no M%, not legacy's 100", null, SalesRules.profitPercent(l, null))
        assertEquals("nothing sold", null, SalesRules.profitPercent(BigDecimal.ZERO, d("1")))

        // with B: 1 × 10 = 10 at cost 9; the document: (16.75 - 14.40) / 16.75; C has no cost and is left out
        val b = l.copy(itemCode = "B", quantity = d("1"), price = d("10"), discount = BigDecimal.ZERO)
        val c = l.copy(itemCode = "C")
        assertEquals(d("14.0299"), SalesRules.profitPercent(listOf(l, b, c), mapOf("A" to d("1.80"), "B" to d("9"))))
        assertEquals(null, SalesRules.profitPercent(listOf(c), mapOf("A" to d("1.80"))))
        assertFalse(SalesRules.showsProfit(SalesDocType.RETURN))
        assertTrue(SalesRules.showsProfit(SalesDocType.SALE))
    }

    @Test
    fun ordersListTheOrderWarehousesItemsAndVanSalesOnlyStock() {
        fun item(code: String, qty: String) = az.inci.zdroid.data.local.ItemEntity(code, null, code, null, d(qty), null, false)
        val found = listOf(item("a1", "9"), item("B2", "0"), item("C3", "5"))
        val stock = mapOf("A1" to d("2"), "C3" to d("40"))
        assertEquals("only what the warehouse holds, codes matched in any case",
            listOf("a1", "C3"), SalesRules.itemsHeld(found, stock, byStock = false, reverse = false).map { it.code })
        assertEquals("by the warehouse's stock, highest first",
            listOf("C3", "a1"), SalesRules.itemsHeld(found, stock, byStock = true, reverse = false).map { it.code })
        assertEquals(listOf("a1", "C3"), SalesRules.itemsHeld(found, stock, byStock = true, reverse = true).map { it.code })
        assertTrue(SalesRules.listsOnlyStock(SalesDocType.SALE))
        assertTrue(SalesRules.listsOnlyStock(SalesDocType.SALE_OVER_DISCOUNT))
        assertFalse(SalesRules.listsOnlyStock(SalesDocType.ORDER))
        assertFalse(SalesRules.listsOnlyStock(SalesDocType.RETURN))
    }

    private fun sale(no: String, qty: String, total: String) =
        ReturnableSaleDto(no, no.hashCode().toLong(), "2026-12-01", d(qty), d("2"), d("5"), "48", d(total))

    @Test
    fun returnIsSplitOverPastSales() {
        val sales = listOf(sale("SIN1", "4", "4"), sale("SIN2", "10", "14"))
        val split = SalesRules.splitReturn(sales, d("6"))
        assertEquals(listOf("SIN1" to d("4"), "SIN2" to d("2")), split.parts.map { it.first.trxNo to it.second })
        assertEquals(0, BigDecimal.ZERO.compareTo(split.excess))
    }

    @Test
    fun returnAboveWhatWasSoldIsCapped() {
        val split = SalesRules.splitReturn(listOf(sale("SIN1", "4", "4")), d("7"))
        assertEquals(listOf(d("4")), split.parts.map { it.second })
        assertEquals(0, d("4").compareTo(split.returnable))
        assertEquals(0, d("3").compareTo(split.excess))
    }

    @Test
    fun requestCarriesPlainNumbers() {
        val doc = SalesDocEntity(id = 1, type = SalesDocType.SALE, documentNo = "DEV20261216090507", date = "2026-12-16T09:05:07",
            customerCode = "C1", salesUnitCode = "48", warehouseCode = "V01", payMethod = "CSH", taxCode = "V0")
        val line = SalesLineEntity(docId = 1, itemCode = "A", itemName = "A", quantity = d("10"), price = d("1.5"), discount = d("0"))
        val json = Gson().toJson(SalesRules.request(doc, listOf(line)))
        assertTrue(json, json.contains("\"quantity\":10,"))
        assertTrue(json, json.contains("\"type\":\"SALE\""))
        assertFalse(json, json.contains("E+"))
    }

    @Test
    fun aDocumentIsBookedToTheChosenUnitOrElseTheCustomers() {
        val doc = SalesDocEntity(id = 1, type = SalesDocType.ORDER, documentNo = "D1", date = "2026-12-17T10:00:00",
            customerCode = "C1", salesUnitCode = "48", warehouseCode = "01")
        assertEquals("48", SalesRules.request(doc, emptyList()).salesUnitCode)
        assertEquals("SM11", SalesRules.request(doc.copy(bookUnitCode = "SM11"), emptyList()).salesUnitCode)
    }

    @Test
    fun vanSalesAreNeverDeletedOtherDocumentsOnlyBeforeTheErpHasThem() {
        for (t in listOf(SalesDocType.SALE, SalesDocType.SALE_OVER_DISCOUNT)) {
            assertFalse(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.DRAFT, 0))
        }
        for (t in listOf(SalesDocType.ORDER, SalesDocType.RETURN)) {
            assertTrue(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.DRAFT, 0))
            assertTrue(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.REJECTED, 3))
            assertTrue(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.READY, 0))
            assertFalse(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.READY, 1))
            assertFalse(SalesRules.canDelete(t, az.inci.zdroid.data.local.DocStatus.SENT, 1))
        }
    }
}