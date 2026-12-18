package az.inci.zdroid.data.payments

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.OpenInvoiceEntity
import az.inci.zdroid.data.local.PaymentEntity
import az.inci.zdroid.data.local.PaymentInvoiceEntity
import az.inci.zdroid.data.local.PaymentKind
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import com.google.gson.Gson
import java.math.BigDecimal
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class PaymentTest {

    private fun d(s: String) = BigDecimal(s)

    private val payment = PaymentEntity(id = 1, kind = PaymentKind.INVOICE, customerCode = "C1", customerName = "Shop",
        salesUnitCode = "48", salesUnitName = null, date = "2026-12-17")
    private val invoice = PaymentInvoiceEntity(paymentId = 1, trxId = 7, trxNo = "SIN1", trxDate = "2026-12-01", trxTypeId = 17,
        openAmount = d("100"), currency = "AZN", exchangeRate = BigDecimal.ONE, exchangeRateCode = "STD", amount = d("40"))

    @Test
    fun invoicePaymentGivesAmountsPerInvoiceOnly() {
        val json = Gson().toJson(PaymentRules.request(payment, listOf(invoice)))
        assertTrue(json, json.contains("\"kind\":\"INVOICE\""))
        assertTrue(json, json.contains("\"invoices\":[{\"trxId\":7"))
        assertTrue(json, json.contains("\"currency\":\"AZN\",\"exchangeRate\":1,\"exchangeRateCode\":\"STD\""))
        val top = com.google.gson.JsonParser.parseString(json).asJsonObject
        assertFalse("no total amount for invoice payments", top.has("amount"))
    }

    @Test
    fun aPaymentIsBookedToTheChosenUnitOrElseTheCustomers() {
        fun unit(p: PaymentEntity) = PaymentRules.request(p, listOf(invoice)).salesUnitCode
        assertEquals("48", unit(payment))
        assertEquals("SM11", unit(payment.copy(bookUnitCode = "SM11")))
    }

    @Test
    fun depositGivesAmountAndNoInvoices() {
        val json = Gson().toJson(PaymentRules.request(payment.copy(kind = PaymentKind.DEPOSIT, amount = d("25.5")), listOf(invoice)))
        assertTrue(json, json.contains("\"amount\":25.5"))
        assertFalse(json, json.contains("invoices"))
    }

    @Test
    fun amountMustBePositiveAndWithinWhatIsOpen() {
        fun problem(amount: BigDecimal?, max: BigDecimal?): SalesProblem? =
            try { PaymentRules.checkAmount(amount, max); null } catch (e: SalesException) { e.problem }
        assertEquals(SalesProblem.BadAmount, problem(null, null))
        assertEquals(SalesProblem.BadAmount, problem(d("0"), null))
        assertEquals(SalesProblem.BadAmount, problem(d("-5"), null))
        assertEquals(SalesProblem.OverOpen(d("60")), problem(d("60.01"), d("60")))
        assertEquals(null, problem(d("60"), d("60")))
        assertEquals(null, problem(d("1000000"), null))
    }

    @Test
    fun invoiceRowSubtractsWhatOtherPaymentsHold() {
        val inv = OpenInvoiceEntity(7, "SIN1", 17, "2026-12-01", d("100"), "AZN", BigDecimal.ONE, "STD", "C1")
        val row = InvoiceRow(inv, heldElsewhere = d("30"), entered = d("50"))
        assertEquals(0, d("70").compareTo(row.max))
        assertEquals(0, d("20").compareTo(row.left))
        assertEquals(0, BigDecimal.ZERO.compareTo(InvoiceRow(inv, d("150"), BigDecimal.ZERO).max))
    }

    // --- sending ------------------------------------------------------------------------------

    private class FakeOutbox(list: List<PaymentEntity>) : PaymentOutbox {
        val items = list.associateBy { it.id }.toMutableMap()
        override suspend fun ready() = items.values.filter { it.status == DocStatus.READY }.sortedBy { it.id }
        override suspend fun update(p: PaymentEntity) { items[p.id] = p }
    }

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

    private fun ready(id: Long) = payment.copy(id = id, status = DocStatus.READY, payload = """{"kind":"DEPOSIT","n":$id}""",
        idempotencyKey = "pay-$id")

    @Test
    fun sendsStoredPaymentsAndKeepsRefusedOnes() = runTest {
        server.enqueue(MockResponse(code = 201, headers = Headers.headersOf("Content-Type", "application/json"),
            body = """{"kind":"DEPOSIT","customerCode":"C1","amount":10,"currency":"AZN","status":"SUBMITTED"}"""))
        server.enqueue(MockResponse(code = 403, body = """{"status":403,"code":"customer_not_allowed"}"""))
        val outbox = FakeOutbox(listOf(ready(1), ready(2)))

        val report = PaymentSender({ client.api() }, outbox).sendAll()

        val first = server.takeRequest()
        assertEquals("/api/v1/payments", first.url.encodedPath)
        assertEquals("pay-1", first.headers["Idempotency-Key"])
        assertEquals("""{"kind":"DEPOSIT","n":1}""", first.body!!.utf8())
        assertEquals(1, report.sent)
        assertEquals(1, report.rejected)
        assertEquals(DocStatus.SENT, outbox.items[1]!!.status)
        assertEquals(DocStatus.REJECTED, outbox.items[2]!!.status)
        assertEquals("customer_not_allowed", outbox.items[2]!!.errorCode)
    }

    @Test
    fun noConnectionKeepsMoneyQueued() = runTest {
        server.close()
        val outbox = FakeOutbox(listOf(ready(1), ready(2)))

        val report = PaymentSender({ client.api() }, outbox).sendAll()

        assertEquals(2, report.waiting)
        assertTrue(report.stopsOthers)
        assertEquals(DocStatus.READY, outbox.items[1]!!.status)
        assertEquals(1, outbox.items[1]!!.attempts)
        if (outbox.items[2]!!.attempts != 0) fail("the rest is not tried without a connection")
    }
}
