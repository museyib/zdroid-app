package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.StockCountDto
import az.inci.zdroid.api.StockCountLineDto
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.StockCountDao
import az.inci.zdroid.data.local.StockCountEntity
import az.inci.zdroid.data.local.StockCountLineEntity
import az.inci.zdroid.data.local.StockCountSummary
import az.inci.zdroid.data.sales.QueueSender
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class StockCountTest {

    private fun d(s: String) = BigDecimal(s)

    // --- rules ------------------------------------------------------------------------------------

    @Test
    fun uploadSendsEachCountedItemOnceAndLeavesOutZeros() {
        val lines = listOf(
            line("A1", counted = "2"), line("B2", counted = "0"), line("a1", counted = "1.5"), line("C3", counted = "4"),
        )
        val r = CountRules.request(lines)
        assertEquals(listOf("A1", "C3"), r.lines.map { it.itemCode })
        assertEquals(0, d("3.5").compareTo(r.lines[0].quantity))
    }

    @Test
    fun blindCountKeepsNoExpectedQuantitiesAndOneLinePerItem() {
        val dto = StockCountDto("CNT1", "2026-12-16", "Van", "S017", blind = true, status = "IN_PROGRESS", lines = listOf(
            StockCountLineDto("A1", "Tea", "4760001", d("10"), d("0")),
            StockCountLineDto("A1", "Tea", "4760002", d("10"), d("0")),
            StockCountLineDto("B2", null, " ", d("3"), null),
        ))
        val lines = CountRules.linesFrom(dto)
        assertEquals(listOf("A1", "B2"), lines.map { it.itemCode })
        assertTrue(lines.all { it.expected == null && it.counted.signum() == 0 && it.fromErp })
        assertEquals("B2", lines[1].itemName)
        assertNull("blank barcode", lines[1].barcode)
        assertEquals(0, d("10").compareTo(CountRules.linesFrom(dto.copy(blind = false))[0].expected))
    }

    @Test
    fun countedQuantityMayBeZeroButNotNegativeOrHuge() {
        fun ok(q: String?) = try { CountRules.checkQuantity(q?.let(::BigDecimal)); true } catch (_: SalesException) { false }
        assertTrue(ok("0"))
        assertTrue(ok("12.5"))
        assertFalse(ok("-1"))
        assertFalse(ok(null))
        assertFalse(ok("1000000000"))
    }

    // --- counting on the device -------------------------------------------------------------------

    private val tea = ItemEntity("A1", "4760001", "Tea", null, d("10"), null, false)
    private val coffee = ItemEntity("C3", "4760003", "Coffee", null, d("5"), null, false)
    private val catalog = mapOf("4760001" to tea, "4769999" to tea, "4760003" to coffee, "C3" to coffee, "A1" to tea)

    private val dao = FakeCountDao()
    private val server = MockWebServer()
    private lateinit var client: ApiClient
    private lateinit var repo: StockCountRepository

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        client = ApiClient(session, appVersion = 1) {}
        repo = StockCountRepository(dao, { catalog[it] }, client, { "S091" }, clock = { 1000L })
    }

    @After
    fun stop() = server.close()

    private fun line(code: String, counted: String = "0", barcode: String? = null, trxNo: String = "CNT1") =
        StockCountLineEntity(trxNo = trxNo, itemCode = code, itemName = code, barcode = barcode, expected = d("10"), counted = d(counted))

    private suspend fun givenCount(blind: Boolean, vararg lines: StockCountLineEntity) =
        dao.insertWithLines(StockCountEntity("CNT1", "S091", "2026-12-16", null, "S017", blind), lines.toList())

    private fun problem(block: suspend () -> Unit): SalesProblem? = try {
        kotlinx.coroutines.runBlocking { block() }
        null
    } catch (e: SalesException) {
        e.problem
    }

    @Test
    fun aScanAddsOneByTheLineBarcodeOrAnyBarcodeOfTheItem() = runTest {
        givenCount(blind = false, line("A1", barcode = "4760001"))
        repo.scan("CNT1", "4760001")
        val r = repo.scan("CNT1", "4769999")   // the item's second barcode, from the device's barcode list
        assertFalse(r.added)
        assertEquals(0, d("2").compareTo(dao.line("CNT1", "A1")!!.counted))
    }

    @Test
    fun aNormalCountRefusesItemsNotOnIt() = runTest {
        givenCount(blind = false, line("A1", barcode = "4760001"))
        assertEquals(SalesProblem.ItemNotFound, problem { repo.scan("CNT1", "4760003") })
        assertEquals(SalesProblem.ItemNotFound, problem { repo.scan("CNT1", "0000") })
        assertNull(dao.line("CNT1", "C3"))
    }

    @Test
    fun aBlindCountTakesItemsFromTheCatalog() = runTest {
        givenCount(blind = true)
        val r = repo.scan("CNT1", "4760003")
        assertTrue(r.added)
        val l = dao.line("CNT1", "C3")!!
        assertFalse(l.fromErp)
        assertNull(l.expected)
        repo.addItem("CNT1", coffee)
        assertEquals(0, d("2").compareTo(dao.line("CNT1", "C3")!!.counted))
        assertEquals(SalesProblem.ItemNotFound, problem { repo.scan("CNT1", "0000") })
    }

    @Test
    fun onlyBlindCountsLetALineBeDeleted() = runTest {
        givenCount(blind = false, line("A1"))
        assertEquals(SalesProblem.CannotDelete, problem { repo.deleteLine("CNT1", dao.line("CNT1", "A1")!!) })
    }

    @Test
    fun savingFixesTheResultAndASavedCountCanBeChangedAgain() = runTest {
        givenCount(blind = false, line("A1"), line("C3"))
        assertEquals(SalesProblem.NothingCounted, problem { repo.save("CNT1") })
        repo.scan("CNT1", "A1")
        repo.save("CNT1")
        val saved = dao.count("CNT1")!!
        assertEquals(DocStatus.READY, saved.status)
        assertEquals("""{"lines":[{"itemCode":"A1","quantity":1}]}""", saved.payload)
        assertEquals(SalesProblem.NotEditable, problem { repo.scan("CNT1", "A1") })
        // Unlike a sales document, even after a send was tried: the next upload replaces the first.
        dao.update(saved.copy(attempts = 2, uploadTried = true))
        repo.reopen("CNT1")
        assertEquals(DocStatus.DRAFT, dao.count("CNT1")!!.status)
        assertNull(dao.count("CNT1")!!.payload)
    }

    // --- with the server --------------------------------------------------------------------------

    private fun json(code: Int, body: String) =
        MockResponse(code = code, headers = Headers.headersOf("Content-Type", "application/json"), body = body)

    @Test
    fun takingACountMarksItInProgressAndStoresItsLines() = runTest {
        server.enqueue(json(200, """{"trxNo":"CNT 7","date":"2026-12-16","description":"Van","warehouseCode":"S017",
            "blind":false,"status":"NOT_STARTED","lines":[{"itemCode":"A1","itemName":"Tea","barcode":"4760001",
            "expectedQuantity":10,"countedQuantity":3}]}"""))
        server.enqueue(json(200, """{"status":"IN_PROGRESS"}"""))

        repo.take("CNT 7")

        assertEquals("/api/v1/stock-counts/CNT%207", server.takeRequest().url.encodedPath)
        val start = server.takeRequest()
        assertEquals("POST", start.method)
        assertEquals("/api/v1/stock-counts/CNT%207/start", start.url.encodedPath)
        val c = dao.count("CNT 7")!!
        assertEquals("S091", c.userId)
        assertEquals(DocStatus.DRAFT, c.status)
        val l = dao.line("CNT 7", "A1")!!
        assertEquals(0, d("10").compareTo(l.expected))
        assertEquals("counting starts at 0, as in legacy", 0, l.counted.signum())

        repo.take("CNT 7")   // already on the device: kept, no call
        assertEquals(2, server.requestCount)
    }

    @Test
    fun aClosedCountIsNotTaken() = runTest {
        server.enqueue(json(200, """{"trxNo":"CNT1","blind":false,"status":"CLOSED","lines":[]}"""))
        val p = problem { repo.take("CNT1") }
        assertEquals("stock_count_closed", (p as SalesProblem.Api).error.code)
        assertNull(dao.count("CNT1"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun deletingGivesTheCountBackUnlessAResultMayBeInTheErp() = runTest {
        givenCount(blind = false, line("A1"))
        server.enqueue(json(200, """{"status":"NOT_STARTED"}"""))
        repo.delete("CNT1")
        assertEquals("/api/v1/stock-counts/CNT1/release", server.takeRequest().url.encodedPath)
        assertNull(dao.count("CNT1"))

        givenCount(blind = false, line("A1"))
        dao.update(dao.count("CNT1")!!.copy(status = DocStatus.REJECTED, uploadTried = true))
        repo.delete("CNT1")
        assertNull(dao.count("CNT1"))
        assertEquals("no release after an upload", 1, server.requestCount)
    }

    @Test
    fun deletingWithoutTheServerKeepsTheCount() = runTest {
        givenCount(blind = false, line("A1"))
        server.close()
        val p = problem { repo.delete("CNT1") }
        assertTrue((p as SalesProblem.Api).error.isNetwork)
        assertTrue(dao.count("CNT1") != null)
    }

    @Test
    fun aCountClosedInTheErpIsDeletedWithoutGivingItBack() = runTest {
        givenCount(blind = false, line("A1"))
        server.enqueue(json(409, """{"status":409,"code":"stock_count_closed"}"""))
        repo.delete("CNT1")
        assertNull(dao.count("CNT1"))
    }

    @Test
    fun aCountWaitingForTheOutcomeOfASendCannotBeDeleted() = runTest {
        givenCount(blind = false, line("A1"))
        dao.update(dao.count("CNT1")!!.copy(status = DocStatus.READY, attempts = 1, uploadTried = true))
        assertEquals(SalesProblem.Waiting, problem { repo.delete("CNT1") })
    }

    @Test
    fun sendingUploadsTheFixedResultAndKeepsRefusedCounts() = runTest {
        givenCount(blind = false, line("A1", counted = "3"))
        repo.save("CNT1")
        dao.insertWithLines(StockCountEntity("CNT2", "S091", null, null, "S017", false, status = DocStatus.READY,
            payload = """{"lines":[{"itemCode":"B2","quantity":1}]}""", takenAt = 5), emptyList())
        dao.insertWithLines(StockCountEntity("CNT9", "OTHER", null, null, "S017", false, status = DocStatus.READY,
            payload = "{}", takenAt = 6), emptyList())
        server.enqueue(json(200, """{"trxNo":"CNT1","lineCount":1,"status":"SUBMITTED"}"""))
        server.enqueue(json(409, """{"status":409,"code":"stock_count_closed"}"""))

        val report = QueueSender({ client.api() }, repo.queue()).sendAll()

        val first = server.takeRequest()
        assertEquals("PUT", first.method)
        assertEquals("/api/v1/stock-counts/CNT1/result", first.url.encodedPath)
        assertEquals("""{"lines":[{"itemCode":"A1","quantity":3}]}""", first.body!!.utf8())
        assertEquals(1, report.sent)
        assertEquals(1, report.rejected)
        assertEquals("another user's count is not sent", 2, server.requestCount)
        assertEquals(DocStatus.SENT, dao.count("CNT1")!!.status)
        assertTrue(dao.count("CNT1")!!.uploadTried)
        assertEquals(DocStatus.REJECTED, dao.count("CNT2")!!.status)
        assertEquals("stock_count_closed", dao.count("CNT2")!!.errorCode)
    }

    @Test
    fun withoutAConnectionTheCountStaysQueued() = runTest {
        givenCount(blind = false, line("A1", counted = "3"))
        repo.save("CNT1")
        server.close()

        val report = QueueSender({ client.api() }, repo.queue()).sendAll()

        assertEquals(1, report.waiting)
        assertTrue(report.stopsOthers)
        val c = dao.count("CNT1")!!
        assertEquals(DocStatus.READY, c.status)
        assertEquals(1, c.attempts)
        if (!c.uploadTried) fail("a try with unknown outcome counts as an upload")
    }
}

/** In-memory [StockCountDao] with the query semantics the repository relies on. */
private class FakeCountDao : StockCountDao {
    val counts = linkedMapOf<String, StockCountEntity>()
    val lines = mutableListOf<StockCountLineEntity>()
    private var nextId = 1L

    override suspend fun insert(c: StockCountEntity) {
        check(c.trxNo !in counts) { "duplicate count" }
        counts[c.trxNo] = c
    }
    override suspend fun update(c: StockCountEntity) { counts[c.trxNo] = c }
    override suspend fun delete(trxNo: String) {
        counts.remove(trxNo)
        lines.removeAll { it.trxNo == trxNo }
    }
    override suspend fun count(trxNo: String) = counts[trxNo]
    override fun observeCount(trxNo: String): Flow<StockCountEntity?> = flowOf(counts[trxNo])

    override suspend fun insertLines(lines: List<StockCountLineEntity>) { lines.forEach { insertLine(it) } }
    override suspend fun insertLine(line: StockCountLineEntity): Long {
        check(lines.none { it.trxNo == line.trxNo && it.itemCode == line.itemCode }) { "duplicate line" }
        val id = nextId++
        lines += line.copy(id = id)
        return id
    }
    override suspend fun updateLine(line: StockCountLineEntity) {
        lines.replaceAll { if (it.id == line.id) line else it }
    }
    override suspend fun deleteLine(id: Long) { lines.removeAll { it.id == id } }
    override suspend fun lines(trxNo: String) = lines.filter { it.trxNo == trxNo }.sortedByDescending { it.updatedAt }
    override fun observeLines(trxNo: String): Flow<List<StockCountLineEntity>> = flowOf(lines.filter { it.trxNo == trxNo })
    override suspend fun line(trxNo: String, itemCode: String) = lines.firstOrNull { it.trxNo == trxNo && it.itemCode == itemCode }
    override suspend fun lineByBarcode(trxNo: String, barcode: String) =
        lines.firstOrNull { it.trxNo == trxNo && it.barcode == barcode }

    override fun observeSummaries(userId: String): Flow<List<StockCountSummary>> = flowOf(emptyList())
    override suspend fun ready(userId: String) =
        counts.values.filter { it.status == DocStatus.READY && it.userId == userId }.sortedBy { it.takenAt }
    override fun observeUnsentCount(userId: String): Flow<Int> = flowOf(0)
    override suspend fun purgeSent(before: Long) {
        counts.values.filter { it.status == DocStatus.SENT && (it.sentAt ?: 0) < before }.map { it.trxNo }.forEach { delete(it) }
    }
}
