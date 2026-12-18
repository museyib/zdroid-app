package az.inci.zdroid.ui.reports

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.time.LocalDate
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
class ReportTest {

    private val today = LocalDate.of(2026, 12, 17)

    private fun me(units: String? = "S01,S02") = MeResponse("S091", null,
        UserScope("1000", null, units, "01", "V1", null, null, false, "02, 01", null), emptyList(), null)

    // --- rules ----------------------------------------------------------------------------------

    @Test
    fun theMenuOpensReportsHereAndScreensTheAppAlreadyHas() {
        assertEquals(MenuTarget.Report(ReportKind.TURNOVER), MenuTarget.of("sales-unit-turnover"))
        assertEquals(MenuTarget.OpenRequests, MenuTarget.of("open-requests"))
        assertEquals(MenuTarget.TransferStatus, MenuTarget.of("transfer-status"))
        assertEquals(MenuTarget.Approvals, MenuTarget.of("approvals"))
        assertEquals("credit limits: choose the customer first", MenuTarget.Customers, MenuTarget.of("credit-limits"))
        assertNull("not a menu entry", MenuTarget.of("customer-documents"))
        assertEquals("a page from the API, opened here", MenuTarget.SalesRatio, MenuTarget.of("sales-ratio"))
    }

    @Test
    fun theSalesRatioPageMayAskOnlyForItsProductDetails() {
        val page = SalesRatioViewModel.pageUrl("http://server:8080")
        assertEquals("http://server:8080/api/v1/reports/sales-ratio", page)
        assertEquals("R30", SalesRatioViewModel.productCode("$page/products/R30", page))
        assertEquals("ST 01", SalesRatioViewModel.productCode("$page/products/ST%2001?x=1", page))
        assertNull(SalesRatioViewModel.productCode("$page/products/", page))
        assertNull(SalesRatioViewModel.productCode("$page/products/a%2Fb", page))
        assertNull("anything else is refused", SalesRatioViewModel.productCode("http://server:8080/api/v1/me", page))
        assertNull(SalesRatioViewModel.productCode("https://elsewhere.example/sales-ratio/products/R30", page))
    }

    @Test
    fun choicesComeFromTheUsersSettings() {
        assertEquals(listOf("S01", "S02"), ReportRules.salesUnits(me()))
        assertEquals("own, order warehouse, then the list without repeats", listOf("01", "V1", "02"), ReportRules.warehouses(me()))
        assertEquals(ReportInput(from = LocalDate.of(2026, 12, 1), to = today), ReportInput.startingAt(today))
    }

    @Test
    fun aPeriodIsCheckedBeforeAsking() {
        fun code(from: LocalDate, to: LocalDate) =
            try { ReportRules.checkPeriod(from, to); null } catch (e: SalesException) { (e.problem as SalesProblem.Api).error.code }
        assertNull(code(today.minusDays(366), today))
        assertEquals("period_too_long", code(today.minusDays(367), today))
        assertEquals("invalid_period", code(today, today.minusDays(1)))
    }

    // --- with the server ------------------------------------------------------------------------

    private val server = MockWebServer()
    private lateinit var runner: ReportRunner

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        runner = ReportRunner(ApiClient(session, appVersion = 1) {})
    }

    @After
    fun stop() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse(code = code, headers = Headers.headersOf("Content-Type", "application/json"), body = body)

    private fun next(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS) ?: error("no request")

    private fun pathAndQuery(r: RecordedRequest) = r.url.encodedPath + (r.url.encodedQuery?.let { "?$it" } ?: "")

    private val input = ReportInput.startingAt(today)

    @Test
    fun turnoverByProducerOrBrandGroupsEachUnitUnderItsTotal() = runTest {
        val body = """[
            {"salesUnitCode":"S01","salesUnitName":"One","producerCode":"P1","producerName":"Ada","brand":"Tea","amount":10},
            {"salesUnitCode":"S01","salesUnitName":"One","producerCode":"P2","producerName":"Bon","brand":"Tea","amount":5},
            {"salesUnitCode":"S01","salesUnitName":"One","producerCode":"P1","producerName":"Ada","brand":"Cup","amount":1},
            {"salesUnitCode":"S02","salesUnitName":"Two","producerCode":"P2","producerName":"Bon","brand":null,"amount":30}]"""
        server.enqueue(json(200, body))
        val p = runner.run(ReportKind.TURNOVER, input.copy(salesUnit = "S01", view = TurnoverView.PRODUCER))
        assertEquals("/api/v1/reports/sales-unit-turnover/by-brand?salesUnit=S01&from=2026-12-01&to=2026-12-17", pathAndQuery(next()))
        assertEquals(listOf(
            listOf("S01 - One", null, "16.00"), listOf(null, "P1 - Ada", "11.00"), listOf(null, "P2 - Bon", "5.00"),
            listOf("S02 - Two", null, "30.00"), listOf(null, "P2 - Bon", "30.00")), p.rows.map { it.cells })
        assertEquals(listOf(true, false, false, true, false), p.rows.map { it.heading })
        assertEquals(listOf(null, null, "46.00"), p.totals)

        val sorted = ReportRules.sorted(p.rows, p.columns, p.defaultOrder)
        assertEquals("units by their totals, members under them",
            listOf("S02 - Two", "P2 - Bon", "S01 - One", "P1 - Ada", "P2 - Bon"), sorted.map { it.cells[0] ?: it.cells[1] })
        assertEquals("a member match keeps its heading",
            listOf("S01 - One", "P1 - Ada"), ReportRules.filtered(p.rows, "ada").map { it.cells[0] ?: it.cells[1] })
        assertEquals("a heading match keeps the group", 2, ReportRules.filtered(p.rows, "two").size)

        server.enqueue(json(200, body))
        val b = runner.run(ReportKind.TURNOVER, input.copy(salesUnit = "S01", view = TurnoverView.BRAND))
        next()
        assertEquals("brands across producers, as legacy summed them",
            listOf(listOf(null, "Tea", "15.00"), listOf(null, "Cup", "1.00"), listOf(null, "-", "30.00")),
            b.rows.filterNot { it.heading }.map { it.cells })
        assertEquals(R.string.p_brand, b.columns[1].label)
        assertEquals("cards by unit total, largest first, with the total in the title",
            listOf("S02 - Two" to "30.00", "S01 - One" to "16.00"), b.cards!!.cards.map { it.title to it.total })
        assertEquals(listOf("Tea" to "15.00", "Cup" to "1.00"), b.cards!!.cards[1].lines)
        assertEquals(listOf(R.string.p_gross to "46.00"), b.cards!!.footer)
    }

    @Test
    fun documentLinesShowTheDiscountedPriceAndDiscountAsLegacy() {
        val r = ReportRules.documentLines(listOf(
            az.inci.zdroid.api.DocumentReportLineDto(1, "I1", "Tea", null, null, null, null, java.math.BigDecimal("3"),
                java.math.BigDecimal("2.50"), java.math.BigDecimal("12.5"), java.math.BigDecimal("0.94"), java.math.BigDecimal("6.56"), null),
            az.inci.zdroid.api.DocumentReportLineDto(2, "I2", "Cup", null, null, null, null, java.math.BigDecimal("1"),
                java.math.BigDecimal("4"), null, null, java.math.BigDecimal("4"), null)))
        assertEquals(listOf(R.string.p_code, R.string.p_name, R.string.c_quantity, R.string.price, R.string.p_discount_percent,
            R.string.discount_price, R.string.discount_amount, R.string.p_amount), r.columns.map { it.label })
        assertEquals(listOf("I1", "Tea", "3", "2.50", "12.5", "2.1875", "0.94", "6.56"), r.rows[0].cells)
        assertEquals("4.0000", r.rows[1].cells[5])
        assertEquals(listOf(null, null, null, null, null, null, "0.94", "10.56"), r.totals)
    }

    @Test
    fun turnoverShowsEachUnitWithItsCategoriesAndTheTotals() = runTest {
        server.enqueue(json(200, """{"salesUnit":"S01","salesUnits":[{"salesUnitCode":"S01","salesUnitName":"Baku","cash":10,"bank":5,
            "sales":100,"discount":3,"profit":12,"profitPercent":12,"categories":[{"category":"Tea","sales":60,"discount":2},
            {"category":null,"sales":40,"discount":1}]}],"totals":{"cash":10,"bank":5,"sales":100,"discount":3,"profit":12,"profitPercent":12}}"""))

        val r = runner.run(ReportKind.TURNOVER, input.copy(salesUnit = "S01"))

        assertEquals("/api/v1/reports/sales-unit-turnover?salesUnit=S01&from=2026-12-01&to=2026-12-17", pathAndQuery(next()))
        assertEquals("a column per category, the one without a name too", listOf("Tea", null), r.columns.drop(7).map { it.title })
        assertEquals(R.string.c_no_category, r.columns.last().label)
        assertEquals(listOf("S01 - Baku", "10.00", "5.00", "100.00", "3.00", "12.00", "12", "60.00", "40.00"), r.rows.single().cells)
        assertEquals(listOf(null, "10.00", "5.00", "100.00", "3.00", "12.00", "12", "60.00", "40.00"), r.totals)

        val card = r.cards!!.cards.single()
        assertEquals("legacy's card: the unit, its figures two by two, then its categories", "S01 - Baku", card.title)
        assertEquals(listOf(R.string.c_cash, R.string.c_bank, R.string.c_sales, R.string.p_discount, R.string.c_profit, R.string.c_profit_percent),
            card.fields.map { it.first })
        assertEquals(listOf("Tea" to "60.00", "-" to "40.00"), card.lines)
        assertEquals("12", r.cards!!.footer.last().second)
        assertEquals("a line match keeps only that line", listOf("Tea" to "60.00"), card.filtered("tea")!!.lines)
        assertNull(card.filtered("nothing"))
    }

    @Test
    fun allUnitsSendNoUnitAndTargetsShowTheShareCollected() = runTest {
        server.enqueue(json(200, """[{"month":3,"collected":50,"target":200}]"""))
        val r = runner.run(ReportKind.YEARLY_TARGETS, input.copy(year = 2026))
        assertEquals("/api/v1/reports/sales-targets/yearly?year=2026", pathAndQuery(next()))
        val row = r.rows.single()
        assertEquals(listOf("50.00", "200.00", "25"), row.cells.drop(1))
        assertEquals(Progress(java.math.BigDecimal("25.0"), Band.RED), row.progress[3])
        assertTrue(row.alertCells.isEmpty())
        assertEquals(listOf(null, "50.00", "200.00", "25"), r.totals)
    }

    @Test
    fun targetsAreColouredAsLegacysBars() {
        fun p(collected: String?, target: String?) = ReportRules.progress(collected?.toBigDecimal(), target?.toBigDecimal())
        assertEquals(Band.RED, p("49.9", "100").band)
        assertEquals(Band.YELLOW, p("50", "100").band)
        assertEquals(Band.YELLOW, p("89.9", "100").band)
        assertEquals(Band.GREEN, p("90", "100").band)
        assertEquals(Band.GREEN, p("100", "100").band)
        assertEquals(Band.BLUE, p("100.1", "100").band)
        assertEquals("no target, something collected", Progress(java.math.BigDecimal(100), Band.GREY), p("5", "0"))
        assertEquals("no target, nothing collected", Progress(java.math.BigDecimal.ZERO, Band.GREY), p(null, null))
        assertEquals(java.math.BigDecimal("33.3"), p("1", "3").percent)
    }

    @Test
    fun orderStatusLeadsToTheCustomersDocumentsAndARefusedOrderStandsOut() = runTest {
        server.enqueue(json(200, """[{"customerCode":"C1","customerName":"Bravo","salesUnitCode":"S01","warehouseCode":"01","orders":2,
            "byStatus":{"open":1,"pending":0,"awaitingApproval":1,"approved":0},"deliveries":0,"lines":5,
            "linesByPickStatus":{"notPicked":3,"toPick":0,"inProgress":0,"assigned":0,"partlyPicked":0,"picked":1,"cancelled":1}}]"""))
        server.enqueue(json(200, """[{"trxNo":"SOR1","date":"2026-12-16","trxType":3,"status":3,"amount":80,"warehouseCode":"01",
            "pickStatus":"Ləğv/İmtina edilib","refused":true},{"trxNo":"SOR2","trxType":3,"status":3,"pickStatus":"Yığılmayıb","refused":false}]"""))

        val status = runner.run(ReportKind.ORDER_STATUS, input).rows.single()
        assertEquals("/api/v1/reports/order-status", pathAndQuery(next()))
        assertTrue("a cancelled line in picking", status.highlight)
        val link = status.link as ReportLink.CustomerDocuments
        assertEquals(Choice("C1", "Bravo"), link.customer)
        assertFalse(link.deliveries)

        val docs = runner.run(ReportKind.CUSTOMER_DOCUMENTS, input.copy(customer = link.customer)).rows
        assertEquals("/api/v1/reports/customers/C1/open-orders", next().url.encodedPath)
        assertEquals(ReportLink.Document("SOR1", refused = true), docs[0].link)
        assertTrue(docs[0].highlight)
        assertEquals(ReportLink.Document("SOR2", refused = false), docs[1].link)
        assertFalse(docs[1].highlight)
    }

    @Test
    fun aCustomerReportNeedsTheCustomerAndSendsTheItemFilter() = runTest {
        suspend fun refused(i: ReportInput) = try { runner.run(ReportKind.CUSTOMER_TRANSACTIONS, i); null } catch (e: SalesException) {
            (e.problem as SalesProblem.Api).error.code
        }
        assertEquals("legacy: Müştəri və ya mal seçilməyib!", "filter_required", refused(input))
        assertEquals("invalid_types", refused(input.copy(types = "17, x")))
        assertEquals("invalid_types", refused(input.copy(types = (1..21).joinToString(","))))
        assertEquals(0, server.requestCount)

        server.enqueue(json(200, """[{"trxNo":"SIN-5","trxId":1,"date":"2026-12-02","amount":10,"balance":30,"trxType":17,"taxed":false},
            {"trxNo":"CSH-1","trxId":2,"amount":-10,"balance":20,"trxType":8,"taxed":false}]"""))
        val rows = runner.run(ReportKind.CUSTOMER_TRANSACTIONS, input.copy(customer = Choice("C 1", null), itemFilter = " tea ")).rows
        assertEquals("/api/v1/reports/customers/C%201/transactions?from=2026-12-01&to=2026-12-17&item=tea", pathAndQuery(next()))
        assertEquals("an invoice opens", ReportLink.Document("SIN-5"), rows[0].link)
        assertNull("a cash document has no document report", rows[1].link)
    }

    @Test
    fun withoutACustomerEveryCustomersEntriesComeByItemOrType() = runTest {
        assertEquals(listOf(17, 19), ReportRules.types(" 17, 19;17 "))
        assertEquals(emptyList<Int>(), ReportRules.types(""))
        assertNull(ReportRules.types("0"))

        server.enqueue(json(200, """[{"trxNo":"SIN-5","trxId":1,"date":"2026-12-02","customerCode":"C1","customerName":"Alfa",
            "amount":10,"balance":30,"trxType":17,"taxed":false},{"trxNo":"SIN-6","trxId":2,"customerCode":"C2","amount":5,"trxType":17,"taxed":false}]"""))
        val r = runner.run(ReportKind.CUSTOMER_TRANSACTIONS, input.copy(item = Choice("I 1", "Tea"), itemFilter = "ignored", types = "17,19"))
        assertEquals("a chosen item wins over the keyword",
            "/api/v1/reports/customer-transactions?from=2026-12-01&to=2026-12-17&item=I%201&type=17&type=19", pathAndQuery(next()))
        assertEquals("a customer column, no running balance",
            listOf(R.string.p_document_no, R.string.p_date, R.string.p_customer, R.string.p_sales_unit, R.string.p_amount,
                R.string.p_pay_method, R.string.p_invoice_number), r.columns.map { it.label })
        assertEquals("C1 - Alfa", r.rows[0].cells[2])
        assertEquals(listOf(null, null, null, null, "15.00", null, null), r.totals)

        server.enqueue(json(200, "[]"))
        runner.run(ReportKind.CUSTOMER_TRANSACTIONS, input.copy(customer = Choice("C1", null), types = "19"))
        assertEquals("/api/v1/reports/customers/C1/transactions?from=2026-12-01&to=2026-12-17&type=19", pathAndQuery(next()))
    }

    private val balancesBody = """[
        {"customerCode":"C1","customerName":"Alfa","salesUnitCode":"S01","openingBalance":10,"debit":5,"credit":2,"closingBalance":13,
         "saleTarget":100,"paymentTarget":50,"openCreditMemoRequests":0},
        {"customerCode":"C2","customerName":"Beta","salesUnitCode":"S02","openingBalance":-4,"debit":0,"credit":1,"closingBalance":-5,
         "saleTarget":0,"paymentTarget":0,"openCreditMemoRequests":7.5},
        {"customerCode":"C3","customerName":"Qamma","salesUnitCode":"S01","openingBalance":40,"debit":0,"credit":0,"closingBalance":40}]"""

    @Test
    fun aBalanceRowLeadsWhereLegacysDidAndTheTotalsAreBelow() = runTest {
        server.enqueue(json(200, balancesBody))
        val r = runner.run(ReportKind.CUSTOMER_BALANCES, input)
        assertEquals("/api/v1/reports/customer-balances?from=2026-12-01&to=2026-12-17", pathAndQuery(next()))

        val alfa = r.rows[0]
        assertEquals("tap: the transactions over the same period",
            ReportLink.CustomerTransactions(Choice("C1", "Alfa"), input.from, input.to), alfa.link)
        assertEquals("long press: the credit limit", ReportLink.CustomerAccount(Choice("C1", "Alfa")), alfa.longLink)
        assertTrue("no open credit memos, nothing to list", alfa.cellLinks.isEmpty())
        assertEquals("the open credit-memo cell lists them", mapOf(9 to ReportLink.CreditMemos(Choice("C2", "Beta"), "S02")), r.rows[1].cellLinks)

        assertEquals(listOf(null, null, null, "46.00", "5.00", "3.00", "48.00", "100.00", "50.00", "7.50"), r.totals)
        assertEquals(R.string.turnover_closing, r.columns[6].label)
        assertEquals("legacy opened on the closing balance, highest first", ReportOrder(6, descending = true), r.defaultOrder)
        assertEquals(listOf("C3", "C1", "C2"), ReportRules.sorted(r.rows, r.columns, r.defaultOrder).map { it.cells[0] })
        assertEquals(listOf("C1", "C2", "C3"), ReportRules.sorted(r.rows, r.columns, ReportOrder(0, false)).map { it.cells[0] })
        assertEquals("numbers sort as numbers", listOf("C2", "C1", "C3"),
            ReportRules.sorted(r.rows, r.columns, ReportOrder(3, false)).map { it.cells[0] })
    }

    @Test
    fun theUserSortsByAColumnAndTapsItAgainToReverse() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, balancesBody))
            val vm = ReportViewModel(ReportKind.CUSTOMER_BALANCES, runner, { me() }, { emptyList() }, null, today)
            vm.show()
            await("the report") { vm.state.value.result != null }
            fun codes() = vm.state.value.rows.map { it.cells[0] }
            assertEquals(listOf("C3", "C1", "C2"), codes())

            vm.sortBy(1)   // by name, keeping the direction
            assertEquals(listOf("C3", "C2", "C1"), codes())
            vm.sortBy(1)   // the same column again
            assertEquals(listOf("C1", "C2", "C3"), codes())
            vm.setFilter("a")
            assertEquals("the search still applies", listOf("C1", "C2", "C3"), codes())
            vm.setFilter("qam")
            assertEquals("any cell matches", listOf("C3"), codes())
            vm.setFilter("Be")
            assertEquals(listOf("C2"), codes())
            vm.setFilter("")

            server.enqueue(json(200, balancesBody))
            vm.show()
            await("the reload") { server.requestCount == 2 && !vm.state.value.busy }
            assertEquals("a reload keeps the chosen order", ReportOrder(1, false), vm.state.value.order)

            server.enqueue(json(200, """[{"trxNo":"CM-1","date":"2026-12-10","salesUnitCode":"S02","warehouseCode":"01","amount":7.5}]"""))
            vm.showCreditMemos(ReportLink.CreditMemos(Choice("C2", "Beta"), "S02"))
            server.takeRequest(5, TimeUnit.SECONDS); server.takeRequest(5, TimeUnit.SECONDS)
            assertEquals("/api/v1/reports/customers/C2/open-credit-memo-requests?salesUnit=S02", pathAndQuery(next()))
            await("the memos") { vm.state.value.memos?.rows != null }
            assertEquals("CM-1", vm.state.value.memos!!.rows!!.single().trxNo)
            vm.closeCreditMemos()
            assertNull(vm.state.value.memos)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // --- the screens ----------------------------------------------------------------------------

    @Test
    fun turnoverStartsOnTheFirstUnitAndCustomerReportsWaitForACustomer() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val turnover = ReportViewModel(ReportKind.TURNOVER, runner, { me() }, { emptyList() }, null, today)
            assertEquals("one unit is needed", "S01", turnover.state.value.input.salesUnit)
            val balances = ReportViewModel(ReportKind.CUSTOMER_BALANCES, runner, { me() }, { emptyList() }, null, today)
            assertNull("all units", balances.state.value.input.salesUnit)
            assertTrue(ReportKind.EXCHANGE_ITEMS.runsAtOnce)
            assertFalse(ReportKind.CUSTOMER_SALES.runsAtOnce)
            assertFalse(ReportKind.STOCK_MOVEMENT.runsAtOnce)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun theUnitChoiceOffersEverySubunitFromTheServer() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, """[{"code":"S01","name":"Baku"},{"code":"S01-1","name":"Baku 1"},{"code":"S02","name":"Ganja"}]"""))
            val vm = ReportViewModel(ReportKind.CUSTOMER_BALANCES, runner, { me() }, { emptyList() }, null, today,
                unitHierarchy = runner::salesUnits)
            assertEquals("/api/v1/sales-units", next().url.encodedPath)
            await("the units") { vm.state.value.unitOptions.isNotEmpty() }
            assertEquals(listOf("S01", "S01-1", "S02"), vm.state.value.unitOptions.map { it.code })
            assertEquals("S01-1 - Baku 1", vm.state.value.unitOptions[1].label)

            vm.setSalesUnit("S01-1")
            assertEquals("S01-1", vm.state.value.input.salesUnit)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun aUnitPickedWhileTheReportRunsIsShownWhenItEnds() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, balancesBody).newBuilder().headersDelay(500, TimeUnit.MILLISECONDS).build())
            server.enqueue(json(200, "[]"))
            val vm = ReportViewModel(ReportKind.CUSTOMER_BALANCES, runner, { me() }, { emptyList() }, null, today)
            vm.show()
            vm.setSalesUnit("S02")
            vm.show()   // ignored: still busy
            await("both runs") { server.requestCount == 2 && !vm.state.value.busy }
            assertFalse(next().url.encodedQuery.orEmpty().contains("salesUnit"))
            assertEquals("S02", next().url.queryParameter("salesUnit"))
            assertEquals("S02", vm.state.value.ranWith?.salesUnit)
            assertTrue(vm.state.value.rows.isEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun withoutTheServerTheChoiceKeepsTheUsersOwnUnits() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val vm = ReportViewModel(ReportKind.CUSTOMER_BALANCES, runner, { me() }, { emptyList() }, null, today,
                unitHierarchy = { error("offline") })
            assertTrue(vm.state.value.unitOptions.isEmpty())
            assertEquals(listOf("S01", "S02"), vm.state.value.salesUnits)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun await(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) error("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private val documentBody = """{"kind":"SALE_ORDER","header":{"trxNo":"SOR1","trxType":3,"status":3,"taxed":false},"lines":[]}"""

    @Test
    fun aRefusedOrderIsLockedCancelledAndGivenBack() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, documentBody))
            server.enqueue(json(200, """{"trxNo":"SOR1","locked":true,"mine":true}"""))
            server.enqueue(json(200, """{"trxNo":"SOR1","status":"CANCELLED"}"""))
            server.enqueue(json(200, """{"trxNo":"SOR1","locked":false,"mine":false}"""))
            val vm = DocumentReportViewModel("SOR1", refused = true, runner, CoroutineScope(SupervisorJob() + Dispatchers.IO))

            vm.onStart()
            assertEquals("/api/v1/reports/documents/SOR1", next().url.encodedPath)
            assertEquals("/api/v1/refused-orders/SOR1/lock", next().url.encodedPath)
            await("the lock") { vm.state.value.locked }

            vm.askCancel()
            vm.cancel()
            assertEquals("/api/v1/refused-orders/SOR1/cancel", next().url.encodedPath)
            await("the cancel") { vm.state.value.done }

            vm.onStop()
            val unlock = next()
            assertEquals("DELETE", unlock.method)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun anyOtherDocumentIsOnlyShown() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            server.enqueue(json(200, documentBody))
            val vm = DocumentReportViewModel("SOR1", refused = false, runner, CoroutineScope(SupervisorJob() + Dispatchers.IO))
            vm.onStart()
            next()
            await("loading") { vm.state.value.doc != null && !vm.state.value.busy }
            vm.askCancel()
            vm.onStop()
            Thread.sleep(200)
            assertFalse(vm.state.value.confirm)
            assertEquals("no lock taken or given back", 1, server.requestCount)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun theA4PageHasLegacysColumnsTotalsAndEscapedText() {
        val doc = com.google.gson.Gson().fromJson("""{"kind":"INVOICE","header":{"trxNo":"SIN26-5","date":"2026-12-16","trxType":17,"status":3,
            "customerCode":"C1","customerName":"A & B <MMC>","salesUnitCode":"S01","warehouseCode":"01","taxed":false},
            "lines":[{"lineId":1,"itemCode":"a000001","itemName":"Çay","barcode":"476","brand":"X","unit":"ədəd","quantity":2,"price":1.5,
            "discountAmount":0.15,"amount":2.85}],"totals":{"gross":3,"discount":0.15,"net":2.85,"tax":0,"total":2.85}}""",
            az.inci.zdroid.api.DocumentReportDto::class.java)
        val page = DocumentPrint.html(doc) { id -> "#$id" }
        assertTrue(page.contains("<h1>SIN26-5</h1>"))
        assertTrue("customer escaped", page.contains("<b>C1 - A &amp; B &lt;MMC&gt;</b>"))
        assertTrue(page.contains("<td>a000001</td><td>476</td><td>Çay</td><td>X</td><td>ədəd</td><td class=\"n\">2</td><td class=\"n\">1.50</td><td class=\"n\">0.15</td><td class=\"n\">2.85</td>"))
        assertEquals("gross, discount, net, tax, total", 5, Regex("<tr class=\"sum\">").findAll(page).count())
        assertTrue(page.contains("<td colspan=\"8\">#${R.string.p_total}</td><td class=\"n\">2.85</td>"))
    }
}