package az.inci.zdroid.ui.store

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.ui.common.UiText
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class StoreToolsTest {

    private fun me(priceCode: String? = "RT1") = MeResponse("RET01", null,
        UserScope("1000", null, "S01", "01", null, null, null, false, null, priceCode), emptyList(), null)

    @Test
    fun pricesAndLabelCountsAreWhatTheServerTakes() {
        assertEquals(BigDecimal("1.2345"), StoreRules.price(" 1,2345 "))
        assertNull("five decimals", StoreRules.price("1.23456"))
        assertNull(StoreRules.price("-1"))
        assertEquals(1000, StoreRules.labelQuantity("1000"))
        assertNull(StoreRules.labelQuantity("0"))
        assertNull(StoreRules.labelQuantity("1001"))
        assertNull("longer than the ERP's barcode", StoreRules.labelBarcode("1".repeat(31)))
    }

    private val server = MockWebServer()
    private lateinit var tools: StoreTools

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("RET01", "access", "refresh")
        tools = StoreTools(ApiClient(session, appVersion = 1) {})
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun stop() {
        Dispatchers.resetMain()
        server.close()
    }

    private fun json(code: Int, body: String) =
        MockResponse(code = code, headers = Headers.headersOf("Content-Type", "application/json"), body = body)

    private fun next(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request")

    private fun await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) error("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    @Test
    fun aPriceIsCheckedOnlyWhenAskedAndTheErpsAnswerShown() {
        var sounds = 0
        val vm = PriceCheckViewModel(tools, { me() }) { sounds++ }
        vm.onScan("4760000000001")
        vm.onPrice("2,5")
        assertEquals(0, server.requestCount)

        server.enqueue(json(200, """{"matches":false,"message":"Sistem qiyməti: 2.70"}"""))
        vm.check()
        val post = next()
        assertEquals("/api/v1/price-checks", post.url.encodedPath)
        assertEquals("""{"barcode":"4760000000001","price":2.5}""", post.body?.utf8())
        await("the answer") { vm.state.value.outcome != null }
        val o = vm.state.value.outcome!!
        assertFalse(o.matches)
        assertEquals("Sistem qiyməti: 2.70", o.message)
        assertEquals("a wrong price stays to be corrected", "2,5", vm.state.value.price)
        assertEquals("legacy's error sound", 1, sounds)
    }

    @Test
    fun aRightPriceIsClearedWhenAskedTo() {
        var sounds = 0
        val vm = PriceCheckViewModel(tools, { me() }) { sounds++ }
        vm.onBarcode("4760000000001")
        vm.onPrice("2.70")
        vm.onClearPrice(true)
        server.enqueue(json(200, """{"matches":true,"message":null}"""))
        vm.check()
        next()
        await("the answer") { vm.state.value.outcome != null }
        assertTrue(vm.state.value.outcome!!.matches)
        assertEquals("", vm.state.value.price)
        assertEquals(0, sounds)
    }

    @Test
    fun nothingIsSentWithoutAPriceCodeBarcodeOrValidPrice() {
        val noCode = PriceCheckViewModel(tools, { me(priceCode = " ") })
        noCode.onBarcode("1"); noCode.onPrice("1")
        noCode.check()
        assertEquals(UiText.Res(R.string.err_no_price_code_configured), noCode.state.value.message)

        val vm = PriceCheckViewModel(tools, { me() })
        vm.onPrice("1")
        vm.check()
        assertEquals(UiText.Res(R.string.err_no_barcode), vm.state.value.message)
        vm.onBarcode("1"); vm.onPrice("abc")
        vm.check()
        assertEquals(UiText.Res(R.string.err_price_format), vm.state.value.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun scansAddUpAndAFullSendEmptiesTheList() {
        val vm = LabelListViewModel(tools)
        vm.onScan("111"); vm.onScan("222"); vm.onScan("111")
        assertEquals(listOf(LabelRow("111", 2), LabelRow("222", 1)), vm.state.value.rows)

        vm.startEdit("222"); vm.onEditText("0"); vm.confirmEdit()
        assertEquals(UiText.Res(R.string.err_label_quantity, listOf(1000)), vm.state.value.edit?.error)
        vm.onEditText("5"); vm.confirmEdit()
        assertEquals(5, vm.state.value.rows[1].quantity)

        server.enqueue(json(200, """{"added":2,"unknownBarcodes":[]}"""))
        vm.send()
        val put = next()
        assertEquals("PUT", put.method)
        assertEquals("/api/v1/label-print-list", put.url.encodedPath)
        assertEquals("""[{"barcode":"111","quantity":2},{"barcode":"222","quantity":5}]""", put.body?.utf8())
        await("the send") { vm.state.value.notice != null }
        assertTrue(vm.state.value.rows.isEmpty())
    }

    @Test
    fun unknownBarcodesAreMarkedAndTheWholeListKeptForTheNextSend() {
        var sounds = 0
        val vm = LabelListViewModel(tools) { sounds++ }
        vm.onScan("111"); vm.onScan("999")
        server.enqueue(json(200, """{"added":1,"unknownBarcodes":["999"]}"""))
        vm.send()
        next()
        await("the send") { !vm.state.value.busy && vm.state.value.message != null }
        assertEquals(listOf(LabelRow("111", 1), LabelRow("999", 1, unknown = true)), vm.state.value.rows)
        assertEquals(UiText.Res(R.string.err_unknown_barcodes, listOf("999")), vm.state.value.message)
        assertEquals(1, sounds)

        vm.remove("999")
        server.enqueue(json(200, """{"added":1,"unknownBarcodes":[]}"""))
        vm.send()
        assertEquals("the known label goes again: the list is replaced", """[{"barcode":"111","quantity":1}]""", next().body?.utf8())
    }
}
