package az.inci.zdroid.ui.customers

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.reports.Choice
import az.inci.zdroid.ui.reports.DocumentReportViewModel
import az.inci.zdroid.ui.reports.MenuTarget
import az.inci.zdroid.ui.reports.ReportRunner
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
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
class CustomerAccountTest {

    private fun me(branchManager: Boolean = false) = MeResponse("S091", null,
        UserScope("1000", null, "S01", "01", null, null, null, branchManager, null, null), emptyList(), null)

    // --- rules ----------------------------------------------------------------------------------

    @Test
    fun amountsAreWhatTheServerTakes() {
        assertEquals(BigDecimal("1500.5"), AccountRules.amount(" 1500,5 "))
        assertEquals(BigDecimal("0"), AccountRules.amount("0"))
        assertNull(AccountRules.amount("-1"))
        assertNull("three decimals", AccountRules.amount("1.005"))
        assertNull("fourteen digits", AccountRules.amount("10000000000000"))
        assertNull(AccountRules.amount("abc"))
    }

    @Test
    fun creditLimitsForEditorsAndTargetsForBranchManagers() {
        assertTrue(AccountRules.canChange(AccountValue.CREDIT_LIMIT, true, me()))
        assertFalse(AccountRules.canChange(AccountValue.CREDIT_LIMIT, false, me(branchManager = true)))
        assertTrue(AccountRules.canChange(AccountValue.SALE_TARGET, false, me(branchManager = true)))
        assertFalse(AccountRules.canChange(AccountValue.PAYMENT_TARGET, true, me()))
    }

    @Test
    fun aLocationIsNoneWhenBlankOrZero() {
        assertNull(AccountRules.coordinates(null, "49.8"))
        assertNull(AccountRules.coordinates("0", "0.0"))
        assertEquals(Coordinates(BigDecimal("40.4093"), BigDecimal("49.8671")), AccountRules.coordinates("40,4093", " 49.8671"))
    }

    @Test
    fun aDeviceReadingIsKeptToSevenDecimals() {
        assertEquals(Coordinates(BigDecimal("40.4093123"), BigDecimal("49.8671")), Coordinates.of(40.40931234567891, 49.86710000000004))
        assertEquals(BigDecimal("-12"), Coordinates.of(-12.0, 1.5).latitude)
    }

    @Test
    fun theEInvoiceIsForUntaxedSalesInvoicesPaidByBank() {
        assertTrue(AccountRules.canRequestEInvoice("SIN26-1", "BANK", false))
        assertFalse(AccountRules.canRequestEInvoice("SIN26-1", "BANK", true))
        assertFalse(AccountRules.canRequestEInvoice("SIN26-1", "CASH", false))
        assertFalse(AccountRules.canRequestEInvoice("SCM26-1", "BANK", false))
    }

    @Test
    fun theCreditLimitMenuEntryOpensTheCustomers() {
        assertEquals(MenuTarget.Customers, MenuTarget.of("credit-limits"))
    }

    // --- with the server ------------------------------------------------------------------------

    private val server = MockWebServer()
    private lateinit var client: ApiClient

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        client = ApiClient(session, appVersion = 1) {}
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

    private fun pathAndQuery(r: RecordedRequest) = r.url.encodedPath + (r.url.encodedQuery?.let { "?$it" } ?: "")

    private fun await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) error("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private val account = """{"accounts":[{"customerCode":"C1","customerName":"Bravo","salesUnitCode":"S01","salesUnitName":"Baku",
        "openingBalance":100,"credit":20,"debit":50,"closingBalance":130,"creditLimit":500,"saleTarget":1000,"paymentTarget":800}],
        "canEditCreditLimit":true}"""

    private fun enqueueLoad(location: String = """{"customerCode":"C1","latitude":null,"longitude":null}""") {
        server.enqueue(json(200, account))
        server.enqueue(json(200, """[{"trxNo":"SCM-R1","date":"2026-12-10","salesUnitCode":"S01","warehouseCode":"01","amount":12}]"""))
        server.enqueue(json(200, location))
    }

    private fun takeLoad() = listOf(next(), next(), next()).map(::pathAndQuery)

    private val today = LocalDate.of(2026, 12, 17)

    private fun vm(me: MeResponse = me(), at: Coordinates? = Coordinates(BigDecimal("40.41"), BigDecimal("49.87"))) =
        CustomerAccountViewModel(Choice("C1", "Bravo"), CustomerAccounts(client), { me }, { at }, today)

    @Test
    fun theAccountShowsEachUnitWithTheRemainingLimitCreditMemosAndLocation() {
        enqueueLoad("""{"customerCode":"C1","latitude":"40.4093","longitude":"49.8671"}""")
        val vm = vm()
        vm.load()
        assertEquals(listOf(
            "/api/v1/reports/customers/C1/account?from=2026-11-17&to=2026-12-17",
            "/api/v1/reports/customers/C1/open-credit-memo-requests",
            "/api/v1/customers/C1/location",
        ), takeLoad())
        await("loading") { !vm.state.value.busy && vm.state.value.location != null }
        val s = vm.state.value
        assertEquals(BigDecimal(370), AccountRules.remaining(s.accounts.single()))
        assertEquals("SCM-R1", s.creditMemos.single().trxNo)
        assertTrue(vm.canChange(AccountValue.CREDIT_LIMIT))
        assertFalse("not a branch manager", vm.canChange(AccountValue.SALE_TARGET))
    }

    @Test
    fun aChangedCreditLimitIsSentForTheUnitAndTheAccountReloaded() {
        enqueueLoad()
        val vm = vm()
        vm.load()
        takeLoad()
        await("loading") { !vm.state.value.busy && vm.state.value.accounts.isNotEmpty() }

        vm.startEdit("S01", AccountValue.CREDIT_LIMIT)
        vm.onEditText("12,345")
        vm.confirmEdit()
        assertEquals("a third decimal is refused here", UiText.Res(R.string.amount_not_valid), vm.state.value.edit?.error)
        assertEquals(0, server.requestCount - 3)

        server.enqueue(json(200, """{"customerCode":"C1","salesUnitCode":"S01","value":750}"""))
        enqueueLoad()
        vm.onEditText("750")
        vm.confirmEdit()
        val put = next()
        assertEquals("PUT", put.method)
        assertEquals("/api/v1/customers/C1/accounts/S01/credit-limit", put.url.encodedPath)
        assertEquals("""{"amount":750}""", put.body?.utf8())
        takeLoad()
        await("the change") { vm.state.value.notice == UiText.Res(R.string.value_changed) && vm.state.value.edit == null }
    }

    @Test
    fun aRefusedTargetChangeStaysInTheDialogWithTheReason() {
        enqueueLoad()
        val vm = vm(me(branchManager = true))
        vm.load()
        takeLoad()
        await("loading") { !vm.state.value.busy && vm.state.value.accounts.isNotEmpty() }
        server.enqueue(json(403, """{"status":403,"code":"sales_unit_not_allowed","detail":"no"}"""))
        vm.startEdit("S01", AccountValue.PAYMENT_TARGET)
        vm.onEditText("800")
        vm.confirmEdit()
        assertEquals("/api/v1/customers/C1/accounts/S01/payment-target", next().url.encodedPath)
        await("the refusal") { vm.state.value.edit?.error is UiText.Error }
        assertEquals("sales_unit_not_allowed", (vm.state.value.edit?.error as UiText.Error).error.code)
    }

    @Test
    fun theDevicesPositionIsSavedOnlyOnceConfirmedAndTheAccountReloaded() {
        enqueueLoad()
        val vm = vm()
        vm.load()
        takeLoad()
        await("loading") { !vm.state.value.busy && vm.state.value.accounts.isNotEmpty() }

        vm.locate()
        await("the fix") { vm.state.value.fix != null }
        assertEquals(3, server.requestCount)

        server.enqueue(json(200, """{"customerCode":"C1","latitude":40.41,"longitude":49.87}"""))
        enqueueLoad()
        vm.saveFix()
        val put = next()
        assertEquals("/api/v1/customers/C1/location", put.url.encodedPath)
        assertEquals("""{"latitude":40.41,"longitude":49.87}""", put.body?.utf8())
        takeLoad()
        await("saved") { vm.state.value.notice == UiText.Res(R.string.location_saved) }
    }

    @Test
    fun noPositionIsOfferedWhenTheDeviceHasNone() {
        val vm = vm(at = null)
        vm.locate()
        await("the answer") { !vm.state.value.locating }
        assertNull(vm.state.value.fix)
        assertEquals(UiText.Res(R.string.err_location_unavailable), vm.state.value.message)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun anInvoicePaidByBankAsksForTheEInvoiceOnce() = runBlocking {
        server.enqueue(json(200, """{"kind":"INVOICE","header":{"trxNo":"SIN26-5","trxType":17,"status":3,"payMethod":"BANK","taxed":false},"lines":[]}"""))
        server.enqueue(json(200, """{"invoiceNo":"SIN26-5","requestNo":"REQ-9","created":false}"""))
        val vm = DocumentReportViewModel("SIN26-5", refused = false, ReportRunner(client), CoroutineScope(SupervisorJob() + Dispatchers.IO),
            CustomerAccounts(client)::requestEInvoice)
        vm.onStart()
        next()
        await("loading") { vm.state.value.doc != null && !vm.state.value.busy }
        assertTrue(vm.state.value.canRequestEInvoice)

        vm.askEInvoice()
        vm.requestEInvoice()
        val post = next()
        assertEquals("POST", post.method)
        assertEquals("/api/v1/invoices/SIN26-5/e-invoice-request", post.url.encodedPath)
        await("the answer") { vm.state.value.eInvoice != null }
        assertEquals(UiText.Res(R.string.einvoice_exists, listOf("REQ-9")), vm.state.value.eInvoice)
        vm.onStop()
    }
}
