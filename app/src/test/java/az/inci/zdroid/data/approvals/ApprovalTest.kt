package az.inci.zdroid.data.approvals

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemPriceEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.approvals.ApprovalViewModel
import az.inci.zdroid.ui.common.UiText
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApprovalTest {

    private fun d(s: String) = BigDecimal(s)

    private fun me(vararg permissions: String, branchManagerParam: Boolean = false) = MeResponse("S091", null,
        UserScope("1000", null, "S01", "S017", "01", null, null, branchManagerParam, null, null), permissions.toList(), null)

    // --- who may do what --------------------------------------------------------------------------

    @Test
    fun approversApproveAndCancelOrders() {
        val approver = me(ApprovalRules.ORDER_APPROVER)
        assertEquals(listOf(ApprovalAction.APPROVE, ApprovalAction.CANCEL), ApprovalRules.actions(ApprovalKind.SALE_ORDER, approver))
        assertEquals(listOf(ApprovalAction.APPROVE, ApprovalAction.CANCEL), ApprovalRules.actions(ApprovalKind.TRANSFER_ORDER, approver))
        assertTrue(ApprovalRules.actions(ApprovalKind.SALE_ORDER, me()).isEmpty())
        assertFalse(ApprovalRules.canChangeLines(ApprovalKind.SALE_ORDER, me()))
    }

    @Test
    fun branchManagersCancelRequestsOrTurnThemIntoOrdersAndAnyoneChangesTheirLines() {
        assertEquals(listOf(ApprovalAction.TO_ORDER, ApprovalAction.CANCEL),
            ApprovalRules.actions(ApprovalKind.SALE_REQUEST, me(ApprovalRules.BRANCH_MANAGER)))
        assertEquals("the ERP setting alone counts too", 2,
            ApprovalRules.actions(ApprovalKind.SALE_REQUEST, me(branchManagerParam = true)).size)
        assertTrue(ApprovalRules.actions(ApprovalKind.SALE_REQUEST, me(ApprovalRules.ORDER_APPROVER)).isEmpty())
        assertTrue(ApprovalRules.canChangeLines(ApprovalKind.SALE_REQUEST, me()))
    }

    @Test
    fun aLineNeedsAQuantityAboveZeroAndADiscountBelowAHundred() {
        fun problem(q: String?, disc: String?, priced: Boolean = true) =
            try { ApprovalRules.checkLine(q?.let(::BigDecimal), disc?.let(::BigDecimal), priced); null } catch (e: SalesException) { e.problem }
        assertNull(problem("2", "0"))
        assertNull(problem("2", "99.999"))
        assertEquals(SalesProblem.BadQuantity, problem("0", "5"))
        assertEquals("the ERP procedures take DECIMAL(5,3)", SalesProblem.BadDiscount, problem("2", "100"))
        assertEquals(SalesProblem.BadDiscount, problem("2", null))
        assertNull("a transfer order line has no discount", problem("2", null, priced = false))
    }

    @Test
    fun totalsAreTheAmountAfterDiscountsTheDiscountShareAndTax() {
        val t = ApprovalRules.totals(listOf(
            ApprovalLine(1, "A1", "Tea", d("2"), price = d("10"), discountAmount = d("2"), taxAmount = d("3")),
            ApprovalLine(2, "B2", "Coffee", d("1"), price = d("30"), discountAmount = d("3"), taxAmount = d("4.5")),
        ))
        assertEquals(0, d("45").compareTo(t.amount))
        assertEquals(0, d("10").compareTo(t.discountPercent))
        assertEquals(0, d("7.5").compareTo(t.tax))
        assertTrue(ApprovalRules.overMaxDiscount(ApprovalLine(1, "A1", "Tea", d("1"), discount = d("12"), maxDiscount = d("10"))))
    }

    @Test
    fun aLineAmountIsTheQuantityAtTheDiscountedPrice() {
        assertEquals(0, d("18").compareTo(ApprovalRules.lineAmount(ApprovalLine(1, "A1", "Tea", d("2"), price = d("10"), discountAmount = d("2")))))
        assertEquals("without a discount amount, from the percent as legacy",
            0, d("18").compareTo(ApprovalRules.lineAmount(ApprovalLine(1, "A1", "Tea", d("2"), price = d("10"), discount = d("10")))))
        assertEquals("a transfer line has no price", null, ApprovalRules.lineAmount(ApprovalLine(1, "A1", "Tea", d("2"))))
    }

    // --- with the server --------------------------------------------------------------------------

    private val server = MockWebServer()
    private lateinit var repo: ApprovalRepository

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        repo = ApprovalRepository(ApiClient(session, appVersion = 1) {})
    }

    @After
    fun stop() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse(code = code, headers = Headers.headersOf("Content-Type", "application/json"), body = body)

    private fun next(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request")

    private val requestLine = """{"lineId":5,"itemCode":"A1","itemName":"Tea","quantity":2,"price":10,"discount":5,
        "discountAmount":1,"taxAmount":3,"taxCode":"VAT18"}"""

    @Test
    fun aRequestShowsTheBalanceFromTheListAndItsLines() = runTest {
        server.enqueue(json(200, """[{"trxNo":"SRQ1","customerCode":"C1","customerBalance":120.5,
            "remainingCreditLimit":null,"fromWebShop":true}]"""))
        server.enqueue(json(200, """{"request":{"trxNo":"SRQ1","date":"2026-12-16","customerCode":"C1","customerName":"Bravo",
            "recStatus":3},"lines":[$requestLine]}"""))

        repo.openRequests()
        val doc = repo.load(ApprovalKind.SALE_REQUEST, "SRQ1")

        assertEquals("/api/v1/sale-requests/open", next().url.encodedPath)
        assertEquals("/api/v1/sale-requests/SRQ1", next().url.encodedPath)
        assertTrue(doc.open)
        assertEquals(0, d("120.5").compareTo(doc.customerBalance))
        assertEquals("VAT18", doc.lines.single().taxCode)
    }

    @Test
    fun aChangedLineSendsQuantityAndDiscountOrForATransferOrderOnlyTheQuantity() = runTest {
        server.enqueue(json(200, "[$requestLine]"))
        server.enqueue(json(200, """[{"lineId":9,"itemCode":"B2","quantity":3,"targetWarehouseQuantity":7}]"""))

        repo.changeLine(ApprovalKind.SALE_ORDER, "SOR 1", 5, d("2"), d("5"))
        val lines = repo.changeLine(ApprovalKind.TRANSFER_ORDER, "IRO1", 9, d("3"), null)

        val first = next()
        assertEquals("PUT", first.method)
        assertEquals("/api/v1/sale-orders/SOR%201/lines/5", first.url.encodedPath)
        assertEquals("""{"quantity":2,"discount":5}""", first.body!!.utf8())
        val second = next()
        assertEquals("/api/v1/transfer-orders/IRO1/lines/9", second.url.encodedPath)
        assertEquals("""{"quantity":3}""", second.body!!.utf8())
        assertEquals(0, d("7").compareTo(lines.single().targetQuantity))

        val p = try { repo.changeLine(ApprovalKind.SALE_REQUEST, "SRQ1", 5, d("0"), d("5")); null } catch (e: SalesException) { e.problem }
        assertEquals(SalesProblem.BadQuantity, p)
        assertEquals("a bad line is not sent", 2, server.requestCount)
    }

    @Test
    fun eachActionGoesToItsDocument() = runTest {
        repeat(3) { server.enqueue(json(200, """{"trxNo":"X","status":"OK"}""")) }
        repo.run(ApprovalKind.SALE_ORDER, "SOR1", ApprovalAction.APPROVE)
        repo.run(ApprovalKind.TRANSFER_ORDER, "IRO1", ApprovalAction.CANCEL)
        repo.run(ApprovalKind.SALE_REQUEST, "SRQ1", ApprovalAction.TO_ORDER)
        assertEquals("/api/v1/sale-orders/SOR1/approve", next().url.encodedPath)
        assertEquals("/api/v1/transfer-orders/IRO1/cancel", next().url.encodedPath)
        assertEquals("/api/v1/sale-requests/SRQ1/convert-to-order", next().url.encodedPath)
    }

    @Test
    fun deletingTheLastLineIsRefusedWithTheServersReason() = runTest {
        server.enqueue(json(409, """{"status":409,"code":"last_line"}"""))
        val p = try { repo.deleteLine(ApprovalKind.SALE_ORDER, "SOR1", 5); null } catch (e: SalesException) { e.problem }
        assertEquals("DELETE", next().method)
        assertEquals("last_line", (p as SalesProblem.Api).error.code)
    }

    // --- the screen's lock ------------------------------------------------------------------------

    private fun await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) error("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    @Test
    fun anOpenRequestIsLockedWhileOnScreenAndGivenBackOnLeaving() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, """{"request":{"trxNo":"SRQ1","recStatus":3},"lines":[$requestLine]}"""))
            server.enqueue(json(200, """{"trxNo":"SRQ1","locked":true,"mine":true}"""))
            server.enqueue(json(200, """{"trxNo":"SRQ1","locked":false,"mine":false}"""))
            val vm = ApprovalViewModel(ApprovalKind.SALE_REQUEST, "SRQ1", repo, { me() }, CoroutineScope(SupervisorJob() + Dispatchers.IO))

            vm.onStart()
            next()
            assertEquals("/api/v1/sale-requests/SRQ1/lock", next().url.encodedPath)
            await("the lock") { vm.state.value.locked }
            assertTrue(vm.state.value.writable)
            assertTrue("a plain user has no buttons", vm.state.value.actions.isEmpty())

            vm.onStop()
            val unlock = next()
            assertEquals("DELETE", unlock.method)
            assertEquals("/api/v1/sale-requests/SRQ1/lock", unlock.url.encodedPath)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // --- adding items to a request ("Mallar") --------------------------------------------------

    @Test
    fun anAddedItemSendsNoPriceAndADiscountTheErpCanStore() = runTest {
        server.enqueue(json(200, "[$requestLine]"))
        repo.addRequestLine("SRQ 1", "C3", d("2"), d("5"))
        val r = next()
        assertEquals("POST", r.method)
        assertEquals("/api/v1/sale-requests/SRQ%201/lines", r.url.encodedPath)
        assertEquals("""{"itemCode":"C3","quantity":2,"discount":5}""", r.body!!.utf8())

        val p = try { repo.addRequestLine("SRQ1", "C3", d("1"), d("100")); null } catch (e: SalesException) { e.problem }
        assertEquals("DECIMAL(5,3) in the ERP procedure", SalesProblem.BadDiscount, p)
        assertEquals(1, server.requestCount)
    }

    private val catalog = object : ItemCatalog {
        val tea = ItemEntity("A1", null, "Tea", null, d("10"), null, false)
        val cocoa = ItemEntity("C3", null, "Cocoa", null, d("4"), null, false)
        override suspend fun search(text: String) = listOf(tea, cocoa)
        override suspend fun byScan(code: String) = if (code == "4760001") cocoa else null
        override suspend fun price(itemCode: String, priceCode: String) =
            if (itemCode == "C3" && priceCode == "VP4") ItemPriceEntity("C3", "VP4", d("8"), d("10")) else null
    }

    @Test
    fun aScannedItemOpensWithTheRequestsPriceListAndComesBackAsTheMarkedLine() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, """{"request":{"trxNo":"SRQ1","recStatus":3,"priceCode":"VP4"},"lines":[$requestLine]}"""))
            server.enqueue(json(200, """{"trxNo":"SRQ1","locked":true,"mine":true}"""))
            server.enqueue(json(200, """[$requestLine,{"lineId":6,"itemCode":"C3","itemName":"Cocoa","quantity":3,"price":8,"discount":10}]"""))
            server.enqueue(json(200, """{"trxNo":"SRQ1","locked":false,"mine":false}"""))
            val vm = ApprovalViewModel(ApprovalKind.SALE_REQUEST, "SRQ1", repo, { me() },
                CoroutineScope(SupervisorJob() + Dispatchers.IO), catalog)

            vm.onStart()
            next(); next()
            await("the lock") { vm.state.value.locked }
            assertTrue(vm.state.value.canAddItems)

            vm.pickItem()
            vm.chooseItem(catalog.tea)
            await("the refusal") { vm.state.value.message != null }
            assertNull("A1 is already on the request", vm.state.value.edit)
            assertTrue("the list stays open", vm.state.value.pick != null)

            vm.onScan("4760001")
            await("the dialog") { vm.state.value.edit != null }
            val e = vm.state.value.edit!!
            assertTrue(e.isNew)
            assertEquals("the discount starts at the maximum, as in legacy", "10", e.discount)
            assertEquals("7.2", e.netPrice)

            vm.onQuantity("3")
            vm.confirmEdit()
            val add = next()
            assertEquals("/api/v1/sale-requests/SRQ1/lines", add.url.encodedPath)
            assertEquals("""{"itemCode":"C3","quantity":3,"discount":10}""", add.body!!.utf8())
            await("the lines") { vm.state.value.edit == null && !vm.state.value.busy }
            assertEquals(6L, vm.state.value.lastLineId)
            assertTrue("the list stays open for the next item", vm.state.value.pick != null)
            assertEquals(UiText.Res(R.string.item_added, listOf(e.line.itemName)), vm.state.value.added)
            vm.closePick()
            assertNull(vm.state.value.pick)
            assertNull(vm.state.value.added)
            assertEquals(2, vm.state.value.doc!!.lines.size)

            vm.onStop()
            assertEquals("DELETE", next().method)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun anOrderNoLongerAwaitingApprovalIsOnlyShown() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, """{"order":{"trxNo":"SOR1","recStatus":3,"problem":false},"lines":[]}"""))
            val vm = ApprovalViewModel(ApprovalKind.SALE_ORDER, "SOR1", repo, { me(ApprovalRules.ORDER_APPROVER) },
                CoroutineScope(SupervisorJob() + Dispatchers.IO))

            vm.onStart()
            next()
            await("loading") { vm.state.value.doc != null && !vm.state.value.busy }
            vm.onStop()
            Thread.sleep(200)
            assertEquals("no lock taken or given back", 1, server.requestCount)
            assertFalse(vm.state.value.writable)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
