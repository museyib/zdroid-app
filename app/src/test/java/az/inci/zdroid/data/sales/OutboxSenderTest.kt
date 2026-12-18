package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class OutboxSenderTest {

    private class FakeOutbox(docs: List<SalesDocEntity>) : Outbox {
        val docs = docs.associateBy { it.id }.toMutableMap()
        override suspend fun ready() = docs.values.filter { it.status == DocStatus.READY }.sortedBy { it.id }
        override suspend fun update(doc: SalesDocEntity) { docs[doc.id] = doc }
    }

    private val server = MockWebServer()
    private lateinit var client: ApiClient

    private fun doc(id: Long) = SalesDocEntity(
        id = id, type = SalesDocType.SALE, documentNo = "DEV$id", date = "2026-12-16T09:00:00",
        status = DocStatus.READY, payload = """{"documentNo":"DEV$id","lines":[]}""", idempotencyKey = "key-$id",
    )

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        client = ApiClient(session, appVersion = 1) {}
    }

    @After
    fun stop() = server.close()

    private fun created(type: String, over: String = "[]") = MockResponse(
        code = 201, headers = Headers.headersOf("Content-Type", "application/json"),
        body = """{"documentNo":"x","type":"$type","status":"SUBMITTED","overDiscountItems":$over}""",
    )

    @Test
    fun sendsTheStoredRequestWithItsKey() = runTest {
        server.enqueue(created("SALE_OVER_DISCOUNT", """["A1","B2"]"""))
        val outbox = FakeOutbox(listOf(doc(1)))

        val report = OutboxSender({ client.api() }, outbox).sendAll()

        val request = server.takeRequest()
        assertEquals("/api/v1/sales-documents", request.url.encodedPath)
        assertEquals("key-1", request.headers["Idempotency-Key"])
        assertEquals("""{"documentNo":"DEV1","lines":[]}""", request.body!!.utf8())
        assertEquals(1, report.sent)
        val d = outbox.docs[1]!!
        assertEquals(DocStatus.SENT, d.status)
        assertEquals(SalesDocType.SALE_OVER_DISCOUNT, d.resultType)
        assertEquals("A1, B2", d.overDiscountItems)
    }

    @Test
    fun erpRefusalRejectsTheDocumentWithItsMessage() = runTest {
        server.enqueue(MockResponse(code = 422, body = """{"status":422,"code":"erp_rejected","detail":"Müştərinin limiti bitib"}"""))
        server.enqueue(created("SALE"))
        val outbox = FakeOutbox(listOf(doc(1), doc(2)))

        val report = OutboxSender({ client.api() }, outbox).sendAll()

        assertEquals(1, report.rejected)
        assertEquals(1, report.sent)
        assertEquals(DocStatus.REJECTED, outbox.docs[1]!!.status)
        assertEquals("erp_rejected", outbox.docs[1]!!.errorCode)
        assertEquals("Müştərinin limiti bitib", outbox.docs[1]!!.errorMessage)
        assertEquals(DocStatus.SENT, outbox.docs[2]!!.status)
    }

    @Test
    fun busyServerKeepsTheDocumentForLaterAndLocksIt() = runTest {
        server.enqueue(MockResponse(code = 503, body = """{"status":503,"code":"upload_in_progress"}"""))
        server.enqueue(created("SALE"))
        val outbox = FakeOutbox(listOf(doc(1), doc(2)))

        val report = OutboxSender({ client.api() }, outbox).sendAll()

        assertEquals(1, report.waiting)
        val d = outbox.docs[1]!!
        assertEquals(DocStatus.READY, d.status)
        assertEquals(1, d.attempts)
        assertEquals(DocStatus.SENT, outbox.docs[2]!!.status)
    }

    @Test
    fun withoutConnectionNothingChangesButTheTries() = runTest {
        server.close()
        val outbox = FakeOutbox(listOf(doc(1), doc(2)))

        val report = OutboxSender({ client.api() }, outbox).sendAll()

        assertEquals(2, report.waiting)
        assertEquals(DocStatus.READY, outbox.docs[1]!!.status)
        assertEquals(1, outbox.docs[1]!!.attempts)
        assertEquals("stops after the first: the rest would fail the same way", 0, outbox.docs[2]!!.attempts)
    }

    @Test
    fun retryOfAnAcceptedDocumentIsSentAgainUnchanged() = runTest {
        server.enqueue(MockResponse(code = 500))
        server.enqueue(created("SALE"))
        val outbox = FakeOutbox(listOf(doc(1)))
        val sender = OutboxSender({ client.api() }, outbox)

        sender.sendAll()
        sender.sendAll()

        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(first.headers["Idempotency-Key"], second.headers["Idempotency-Key"])
        assertEquals(first.body!!.utf8(), second.body!!.utf8())
        assertEquals(DocStatus.SENT, outbox.docs[1]!!.status)
        assertNull(outbox.docs[1]!!.errorCode)
    }
}
