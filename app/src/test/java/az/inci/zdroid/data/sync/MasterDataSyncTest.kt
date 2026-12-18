package az.inci.zdroid.data.sync

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.BarcodeDto
import az.inci.zdroid.api.CatalogDto
import az.inci.zdroid.api.CustomerDto
import az.inci.zdroid.api.OpenInvoiceDto
import az.inci.zdroid.api.WarehouseDto
import az.inci.zdroid.data.MemorySessionStore
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MasterDataSyncTest {

    /** Stores what it is given, in memory. */
    private class FakeStore : MasterDataStore {
        var owner: String? = null
        val etags = mutableMapOf<Dataset, String?>()
        val rows = mutableMapOf<Dataset, Int>()
        val checked = mutableMapOf<Dataset, Long>()
        var catalog: CatalogDto? = null
        var clears = 0

        override suspend fun owner() = owner
        override suspend fun clearFor(userId: String) {
            owner = userId; etags.clear(); rows.clear(); catalog = null; clears++
        }
        override suspend fun etag(dataset: Dataset) = etags[dataset]
        override suspend fun markChecked(dataset: Dataset, at: Long) { checked[dataset] = at }
        private fun save(d: Dataset, n: Int, etag: String?): Int { rows[d] = n; etags[d] = etag; return n }
        override suspend fun saveCatalog(c: CatalogDto, etag: String?, at: Long): Int { catalog = c; return save(Dataset.CATALOG, c.items.orEmpty().size, etag) }
        override suspend fun saveBarcodes(rows: List<BarcodeDto>, etag: String?, at: Long) = save(Dataset.BARCODES, rows.size, etag)
        override suspend fun saveCustomers(rows: List<CustomerDto>, etag: String?, at: Long) = save(Dataset.CUSTOMERS, rows.size, etag)
        override suspend fun saveOpenInvoices(rows: List<OpenInvoiceDto>, etag: String?, at: Long) = save(Dataset.OPEN_INVOICES, rows.size, etag)
        override suspend fun saveWarehouses(rows: List<WarehouseDto>, etag: String?, at: Long) = save(Dataset.WAREHOUSES, rows.size, etag)
    }

    private val server = MockWebServer()
    private val store = FakeStore()
    private lateinit var sync: MasterDataSync

    /** What the server answers per path; requests carrying the current ETag get 304. */
    private val bodies = mutableMapOf(
        "/api/v1/warehouses" to """[{"code":"01","name":"Main"},{"code":"02","name":"Second"}]""",
        "/api/v1/catalog" to """{"warehouse":"01","syncedAt":"2026-12-16T10:00:00","priceCodes":["P01"],
            "items":[{"code":"a1","barcode":"476","name":"Tea","brand":"B","quantity":5,"notes":null,"hasImage":false,
                      "prices":[{"priceCode":"P01","price":1.25,"discount":10}]}]}""",
        "/api/v1/barcodes" to """[{"itemCode":"a1","barcode":"476"},{"itemCode":"a1","barcode":"477"}]""",
        "/api/v1/customers" to """[{"code":"C1","name":"Shop","salesUnitCode":"48","salesUnitName":"Baku 4","taxCode":"V0",
            "priceCode":"P01","balance":12.5,"creditLimit":50000}]""",
        "/api/v1/open-invoices" to """[]""",
    )
    private val errors = mutableMapOf<String, MockResponse>()
    private val etagSent = mutableMapOf<String, String?>()

    @Before
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                etagSent[path] = request.headers["If-None-Match"]
                errors[path]?.let { return it }
                val body = bodies[path] ?: return MockResponse(code = 404)
                val etag = "\"" + body.hashCode() + "\""
                if (request.headers["If-None-Match"] == etag) return MockResponse(code = 304)
                return MockResponse(code = 200, headers = Headers.headersOf("ETag", etag), body = body)
            }
        }
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        val client = ApiClient(session, appVersion = 1) {}
        sync = MasterDataSync({ client.api() }, store, clock = { 1000L })
    }

    @After
    fun stop() = server.close()

    @Test
    fun firstSyncDownloadsEverything() = runTest {
        val report = sync.syncAll("S091")

        assertTrue(report.failures.isEmpty())
        assertEquals(SyncOutcome.Updated(2), report.outcomes[Dataset.WAREHOUSES])
        assertEquals(SyncOutcome.Updated(1), report.outcomes[Dataset.CATALOG])
        assertEquals(SyncOutcome.Updated(2), report.outcomes[Dataset.BARCODES])
        assertEquals(SyncOutcome.Updated(1), report.outcomes[Dataset.CUSTOMERS])
        assertEquals(SyncOutcome.Updated(0), report.outcomes[Dataset.OPEN_INVOICES])
        assertEquals("S091", store.owner)
        assertEquals("1.25", store.catalog!!.items!!.single().prices!!.single().price!!.toPlainString())
        assertNull("nothing stored yet, so no ETag sent", etagSent["/api/v1/catalog"])
    }

    @Test
    fun unchangedDataIsNotRewritten() = runTest {
        sync.syncAll("S091")
        val firstCatalog = store.catalog

        val report = sync.syncAll("S091")

        Dataset.entries.forEach { assertEquals(SyncOutcome.Unchanged, report.outcomes[it]) }
        assertTrue("stored ETag sent back", etagSent["/api/v1/catalog"]!!.isNotBlank())
        assertTrue(firstCatalog === store.catalog)
        assertEquals(1000L, store.checked[Dataset.CATALOG])
    }

    @Test
    fun changedDatasetIsDownloadedAgain() = runTest {
        sync.syncAll("S091")
        bodies["/api/v1/open-invoices"] = """[{"trxId":7,"trxNo":"SIN1","trxTypeId":17,"trxDate":"2026-12-15","openAmount":10,
            "currency":"AZN","exchangeRate":1,"exchangeRateCode":"STD","customerCode":"C1"}]"""

        val report = sync.syncAll("S091")

        assertEquals(SyncOutcome.Updated(1), report.outcomes[Dataset.OPEN_INVOICES])
        assertEquals(SyncOutcome.Unchanged, report.outcomes[Dataset.CATALOG])
    }

    @Test
    fun openDocumentsBlockOnlyTheCatalogAndKeepItsOldCopy() = runTest {
        sync.syncAll("S091")
        val old = store.catalog
        bodies["/api/v1/catalog"] = bodies["/api/v1/catalog"] + " "   // changed, but blocked:
        errors["/api/v1/catalog"] = MockResponse(code = 409, body = """{"title":"Conflict","status":409,
            "detail":"Finish or close the listed documents before reloading goods.","code":"open_documents",
            "documents":[{"type":"SALE","trxNo":"SIN260000001","date":"2026-12-16","otherWarehouse":null}]}""")

        val report = sync.syncAll("S091")

        val error = report.failures[Dataset.CATALOG]!!
        assertEquals("open_documents", error.code)
        assertEquals(listOf("SIN260000001"), error.documents)
        assertTrue(old === store.catalog)
        assertEquals(SyncOutcome.Unchanged, report.outcomes[Dataset.CUSTOMERS])
    }

    @Test
    fun onlyTheChosenDatasetsAreAskedFor() = runTest {
        sync.syncAll("S091")
        etagSent.clear()

        val report = sync.syncAll("S091", setOf(Dataset.CUSTOMERS, Dataset.BARCODES))

        assertEquals(setOf(Dataset.BARCODES, Dataset.CUSTOMERS), report.outcomes.keys)
        assertEquals(setOf("/api/v1/barcodes", "/api/v1/customers"), etagSent.keys)
    }

    @Test
    fun anotherUsersDataIsDroppedFirst() = runTest {
        sync.syncAll("S091")
        sync.syncAll("RET017")

        assertEquals("RET017", store.owner)
        assertEquals(2, store.clears)
        assertNull("the new user starts without ETags", etagSent["/api/v1/catalog"])
    }

    @Test
    fun unreachableServerFailsEveryDatasetWithoutThrowing() = runTest {
        server.close()
        val report = sync.syncAll("S091")
        assertEquals(Dataset.entries.toSet(), report.failures.keys)
        assertTrue(report.failures.values.all { it.isNetwork })
    }
}
