package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.api.ZDroidApi
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemQty
import az.inci.zdroid.data.local.TransferEntity
import az.inci.zdroid.data.local.TransferLineEntity
import az.inci.zdroid.data.sales.QueueSender
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.data.sales.SendQueue
import com.google.gson.Gson
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

class TransferTest {

    private fun d(s: String) = BigDecimal(s)

    @Test
    fun stockLeftIsWhatTheSourceHasLessWhatIsAlreadyTakenOutOfIt() {
        assertEquals(0, d("6").compareTo(TransferRules.left(d("10"), held = d("3"), inThisTransfer = d("1"))))
        assertEquals("never below zero", 0, BigDecimal.ZERO.compareTo(TransferRules.left(d("2"), d("3"), BigDecimal.ZERO)))
        assertNull("unknown source stock: no limit", TransferRules.left(null, d("3"), d("1")))
    }

    @Test
    fun heldQuantitiesAreAddedUpPerItemWhateverTheCase() {
        val rows = listOf(ItemQty("A1", d("2")), ItemQty("a1", d("1.5")), ItemQty("B2", d("9")))
        assertEquals(0, d("3.5").compareTo(TransferRules.sum(rows, "A1")))
        assertEquals(0, BigDecimal.ZERO.compareTo(TransferRules.sum(rows, "C3")))
    }

    @Test
    fun quantityMustBeAboveZero() {
        fun ok(q: String?) = try { TransferRules.checkQuantity(q?.let(::BigDecimal)); true } catch (e: SalesException) {
            assertEquals(SalesProblem.BadQuantity, e.problem); false
        }
        assertTrue(ok("0.5"))
        assertFalse(ok("0"))
        assertFalse(ok("-2"))
        assertFalse(ok(null))
    }

    @Test
    fun ownWarehouseIsTheUsersParamWhs() {
        fun me(whs: String?) = MeResponse("S091", null, UserScope(null, null, null, whs, "01", null, null, false, null, null), null, null)
        assertEquals("S017", TransferRules.ownWarehouse(me(" S017 ")))
        assertNull(TransferRules.ownWarehouse(me(" ")))
        assertNull(TransferRules.ownWarehouse(null))
    }

    @Test
    fun requestNamesBothWarehousesAndEachLine() {
        val t = TransferEntity(id = 1, documentNo = "dev20261217", date = "2026-12-17T10:00:00", fromWarehouse = "01", toWarehouse = "S017")
        val json = Gson().toJson(TransferRules.request(t, listOf(
            TransferLineEntity(transferId = 1, itemCode = "A1", itemName = "Tea", quantity = d("2.5")),
        )))
        assertEquals("""{"fromWarehouse":"01","toWarehouse":"S017","lines":[{"itemCode":"A1","quantity":2.5}]}""", json)
    }

    // --- sending ----------------------------------------------------------------------------------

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

    /** The states a queue records, as the transfer queue does in Room. */
    private class FakeQueue(list: List<TransferEntity>) : SendQueue<TransferEntity> {
        val items = list.associateBy { it.id }.toMutableMap()
        override suspend fun ready() = items.values.filter { it.status == DocStatus.READY }.sortedBy { it.id }
        override suspend fun tried(item: TransferEntity) = item.copy(attempts = item.attempts + 1).also { items[it.id] = it }
        override suspend fun sent(item: TransferEntity) { items[item.id] = item.copy(status = DocStatus.SENT) }
        override suspend fun waiting(item: TransferEntity, error: ApiError) { items[item.id] = item.copy(errorCode = error.code) }
        override suspend fun rejected(item: TransferEntity, error: ApiError) {
            items[item.id] = item.copy(status = DocStatus.REJECTED, errorCode = error.code, errorMessage = error.message)
        }
        override suspend fun submit(api: ZDroidApi, item: TransferEntity): Response<*> =
            api.submitWarehouseTransfer(item.idempotencyKey!!, item.payload!!.toRequestBody(QueueSender.JSON))
    }

    private fun ready(id: Long) = TransferEntity(id = id, documentNo = "doc$id", date = "2026-12-17T10:00:00",
        fromWarehouse = "S017", toWarehouse = "01", status = DocStatus.READY, payload = """{"n":$id}""", idempotencyKey = "trf-$id")

    @Test
    fun sendsTheStoredRequestWithItsKeyAndKeepsRefusedOnes() = runTest {
        server.enqueue(MockResponse(code = 201, headers = Headers.headersOf("Content-Type", "application/json"),
            body = """{"fromWarehouse":"S017","toWarehouse":"01","lineCount":1,"status":"SUBMITTED"}"""))
        server.enqueue(MockResponse(code = 422, body = """{"status":422,"code":"erp_rejected","detail":"Limit aşılıb"}"""))
        server.enqueue(MockResponse(code = 503, body = """{"status":503,"code":"upload_in_progress"}"""))
        val queue = FakeQueue(listOf(ready(1), ready(2), ready(3)))

        val report = QueueSender({ client.api() }, queue).sendAll()

        val first = server.takeRequest()
        assertEquals("/api/v1/warehouse-transfers", first.url.encodedPath)
        assertEquals("trf-1", first.headers["Idempotency-Key"])
        assertEquals("""{"n":1}""", first.body!!.utf8())
        assertEquals(1, report.sent)
        assertEquals(1, report.rejected)
        assertEquals(1, report.waiting)
        assertEquals(DocStatus.SENT, queue.items[1]!!.status)
        assertEquals(DocStatus.REJECTED, queue.items[2]!!.status)
        assertEquals("Limit aşılıb", queue.items[2]!!.errorMessage)
        assertEquals("busy server: stays queued, locked", DocStatus.READY, queue.items[3]!!.status)
        assertEquals(1, queue.items[3]!!.attempts)
    }

    @Test
    fun noConnectionStopsTheQueue() = runTest {
        server.close()
        val queue = FakeQueue(listOf(ready(1), ready(2)))

        val report = QueueSender({ client.api() }, queue).sendAll()

        assertEquals(2, report.waiting)
        assertTrue(report.stopsOthers)
        assertEquals(1, queue.items[1]!!.attempts)
        assertEquals("the rest is not tried", 0, queue.items[2]!!.attempts)
    }
}
