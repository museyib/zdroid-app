package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferHeaderDto
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.transfers.TransferStatusViewModel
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
class TransferStatusTest {

    private fun d(s: String) = BigDecimal(s)

    private fun me(whs: String?, orderWhs: String? = "01") =
        MeResponse("S091", null, UserScope("1000", null, null, whs, orderWhs, null, null, false, null, null), null, null)

    private fun header(stage: String, from: String, to: String, recStatus: Int = 3) =
        TransferHeaderDto("T1", stage, from, to, recStatus)

    private fun line(id: Long, code: String, q: String, picked: String = "0", vararg barcodes: String) =
        TransferDocLineDto(id, code, code, d(q), d(picked), barcodes.toList())

    // --- who may do what --------------------------------------------------------------------------

    @Test
    fun eachStepBelongsToOneSideOfTheTransfer() {
        val van = me("S017")
        assertEquals(TransferStep.RECEIVE, TransferStatusRules.step(header("SHIPMENT", "01", "s017"), van))
        assertEquals(TransferStep.TO_ORDER, TransferStatusRules.step(header("REQUEST", "S017", "01"), van))
        assertEquals(TransferStep.SHIP, TransferStatusRules.step(header("ORDER", "S017", "01"), van))
        assertNull("a request for another warehouse's stock", TransferStatusRules.step(header("REQUEST", "01", "S017"), van))
        assertNull("an order to my warehouse", TransferStatusRules.step(header("ORDER", "01", "S017"), van))
        assertNull("not approved yet", TransferStatusRules.step(header("ORDER", "S017", "01", recStatus = 2), van))
    }

    @Test
    fun stepsNeedAWarehouseOfOnesOwnButCountingDoesNot() {
        val orderWarehouseUser = me("01", orderWhs = "01")
        val shipment = header("SHIPMENT", "S017", "01")
        assertFalse(TransferStatusRules.hasSeparateWarehouse(orderWarehouseUser))
        assertNull(TransferStatusRules.step(shipment, orderWarehouseUser))
        assertTrue(TransferStatusRules.canCount(shipment, orderWarehouseUser))
        assertTrue(TransferStatusRules.needsLock(shipment, orderWarehouseUser))
        assertFalse(TransferStatusRules.canCount(header("SHIPMENT", "01", "S017"), orderWarehouseUser))
        assertFalse(TransferStatusRules.hasSeparateWarehouse(me(null)))
    }

    @Test
    fun aTransferTheUserCanOnlyLookAtIsNotLocked() {
        assertFalse(TransferStatusRules.needsLock(header("ORDER", "01", "S017"), me("S017")))
        assertFalse(TransferStatusRules.needsLock(header("SHIPMENT", "S017", "01"), me("S017")))
    }

    @Test
    fun theArrivalCountIsZeroUpToTheShippedQuantity() {
        val l = line(1, "A1", "5")
        fun problem(q: String?) = try { TransferStatusRules.checkPicked(q?.let(::BigDecimal), l); null } catch (e: SalesException) { e.problem }
        assertNull(problem("0"))
        assertNull(problem("5"))
        assertEquals(SalesProblem.OverShipped, problem("5.01"))
        assertEquals(SalesProblem.BadQuantity, problem("-1"))
        assertEquals(SalesProblem.BadQuantity, problem(null))
    }

    @Test
    fun aScanFindsTheLineByItsBarcodesItsCodeOrTheDevicesBarcodeList() = runTest {
        val lines = listOf(line(1, "A1", "5", "0", "4760001", "4760002"), line(2, "B2", "3"))
        assertEquals(1L, TransferStatusRules.line(lines, "4760002")?.lineId)
        assertEquals(2L, TransferStatusRules.line(lines, " b2 ")?.lineId)
        assertNull(TransferStatusRules.line(lines, "999"))
        val repo = TransferStatusRepository(client) { if (it == "4769999") ItemEntity("B2", null, "Coffee", null, null, null, false) else null }
        assertEquals(2L, repo.findLine(lines, "4769999")?.lineId)
        assertNull(repo.findLine(lines, "0000"))
        assertEquals(1, TransferStatusRules.shortLines(listOf(line(1, "A1", "5", "5"), line(2, "B2", "3", "1"))))
    }

    // --- with the server --------------------------------------------------------------------------

    private val server = MockWebServer()
    private lateinit var client: ApiClient

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        client = ApiClient(session, appVersion = 1) {}
    }

    @After
    fun stop() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse(code = code, headers = Headers.headersOf("Content-Type", "application/json"), body = body)

    private fun next(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request")

    @Test
    fun theArrivalCountGoesToItsLineAndTooMuchIsNotSent() = runTest {
        val repo = TransferStatusRepository(client) { null }
        server.enqueue(json(200, """[{"lineId":7,"itemCode":"A1","quantity":5,"pickedQuantity":2,"barcodes":[]}]"""))

        val lines = repo.setPicked("ITO 1", line(7, "A1", "5"), d("2"))

        val r = next()
        assertEquals("PUT", r.method)
        assertEquals("/api/v1/transfers/ITO%201/lines/7/picked", r.url.encodedPath)
        assertEquals("""{"pickedQuantity":2}""", r.body!!.utf8())
        assertEquals(0, d("2").compareTo(lines.single().pickedQuantity))
        val p = try { repo.setPicked("ITO 1", line(7, "A1", "5"), d("6")); null } catch (e: SalesException) { e.problem }
        assertEquals(SalesProblem.OverShipped, p)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aStepRefusedByTheErpShowsTheErpsMessage() = runTest {
        val repo = TransferStatusRepository(client) { null }
        server.enqueue(json(422, """{"status":422,"code":"erp_rejected","detail":"Anbarda kifayət qədər mal yoxdur"}"""))
        val p = try { repo.run("IRO1", TransferStep.SHIP); null } catch (e: SalesException) { e.problem }
        assertEquals("/api/v1/transfers/IRO1/ship", next().url.encodedPath)
        assertEquals("Anbarda kifayət qədər mal yoxdur", (p as SalesProblem.Api).error.message)
    }

    @Test
    fun aLockedDocumentNamesWhoHasItOpen() = runTest {
        val repo = TransferStatusRepository(client) { null }
        server.enqueue(json(409, """{"status":409,"code":"document_locked","lockedBy":"ANAR","lockedByName":"Anar",
            "lockedAt":"2026-12-17T09:30:00"}"""))
        val p = try { repo.lock("ITO1"); null } catch (e: SalesException) { e.problem }
        val e = (p as SalesProblem.Api).error
        assertEquals("document_locked", e.code)
        assertEquals("ANAR", e.lockedBy)
        assertEquals("2026-12-17T09:30:00", e.lockedAt)
    }

    // --- the screen's lock ------------------------------------------------------------------------

    private val shipmentToMe = """{"transfer":{"trxNo":"ITO1","stage":"SHIPMENT","sourceWarehouseCode":"01",
        "targetWarehouseCode":"S017","recStatus":3},"lines":[{"lineId":1,"itemCode":"A1","quantity":5,"pickedQuantity":0}]}"""

    private fun awaitState(vm: TransferStatusViewModel, what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) error("timed out waiting for $what: ${vm.state.value}")
            Thread.sleep(10)
        }
    }

    @Test
    fun theLockIsTakenOnOpeningAndGivenBackOnLeaving() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val repo = TransferStatusRepository(client) { null }
            val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            server.enqueue(json(200, shipmentToMe))
            server.enqueue(json(200, """{"trxNo":"ITO1","locked":true,"mine":true}"""))
            server.enqueue(json(200, """{"trxNo":"ITO1","locked":false,"mine":false}"""))
            val vm = TransferStatusViewModel("ITO1", repo, { me("S017") }, background)

            vm.onStart()
            assertEquals("GET", next().method)
            val lock = next()
            assertEquals("POST", lock.method)
            assertEquals("/api/v1/transfers/ITO1/lock", lock.url.encodedPath)
            awaitState(vm, "the lock") { vm.state.value.locked }
            assertTrue(vm.state.value.canEdit)
            assertEquals(TransferStep.RECEIVE, vm.state.value.step)

            vm.onStop()
            val unlock = next()
            assertEquals("DELETE", unlock.method)
            assertEquals("/api/v1/transfers/ITO1/lock", unlock.url.encodedPath)
            assertFalse(vm.state.value.canEdit)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun someoneElsesLockLeavesTheTransferReadOnlyAndNothingToGiveBack() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val repo = TransferStatusRepository(client) { null }
            server.enqueue(json(200, shipmentToMe))
            server.enqueue(json(409, """{"status":409,"code":"document_locked","lockedBy":"ANAR","lockedAt":"2026-12-17T09:30:00"}"""))
            val vm = TransferStatusViewModel("ITO1", repo, { me("S017") }, CoroutineScope(SupervisorJob() + Dispatchers.IO))

            vm.onStart()
            next(); next()
            awaitState(vm, "the refusal") { vm.state.value.message != null && !vm.state.value.busy }
            assertFalse(vm.state.value.canEdit)
            assertEquals(1, vm.state.value.lines.size)

            vm.onStop()
            Thread.sleep(200)
            assertEquals("no unlock of a lock we never had", 2, server.requestCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aTransferToLookAtIsOpenedWithoutTheLock() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val repo = TransferStatusRepository(client) { null }
            server.enqueue(json(200, """{"transfer":{"trxNo":"IRO1","stage":"ORDER","sourceWarehouseCode":"01",
                "targetWarehouseCode":"S017","recStatus":3},"lines":[]}"""))
            val vm = TransferStatusViewModel("IRO1", repo, { me("S017") }, CoroutineScope(SupervisorJob() + Dispatchers.IO))

            vm.onStart()
            next()
            awaitState(vm, "loading") { vm.state.value.header != null && !vm.state.value.busy }
            vm.onStop()
            Thread.sleep(200)
            assertEquals(1, server.requestCount)
            assertNull(vm.state.value.step)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
