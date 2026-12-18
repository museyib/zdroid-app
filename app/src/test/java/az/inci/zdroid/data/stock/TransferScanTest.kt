package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemQty
import az.inci.zdroid.data.local.MasterDataDao
import az.inci.zdroid.data.local.SalesDao
import az.inci.zdroid.data.local.TransferDao
import az.inci.zdroid.data.local.TransferEntity
import az.inci.zdroid.data.local.TransferLineEntity
import az.inci.zdroid.data.local.TransferSummary
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.math.BigDecimal
import java.time.LocalDateTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Legacy WhsTransferActivity's scan on the transfer list, into the transfer of the chosen warehouse pair. */
class TransferScanTest {

    private fun d(s: String) = BigDecimal(s)

    /** The transfer tables in memory, enough for opening transfers and adding lines. */
    private class MemoryTransfers : TransferDao {
        val transfers = mutableMapOf<Long, TransferEntity>()
        val lines = mutableMapOf<Long, TransferLineEntity>()
        private var nextId = 1L

        override suspend fun insert(t: TransferEntity): Long = nextId++.also { transfers[it] = t.copy(id = it) }
        override suspend fun update(t: TransferEntity) { transfers[t.id] = t }
        override suspend fun delete(id: Long) { transfers.remove(id); lines.values.removeAll { it.transferId == id } }
        override suspend fun transfer(id: Long) = transfers[id]
        override fun observeTransfer(id: Long): Flow<TransferEntity?> = emptyFlow()
        override suspend fun countNo(no: String) = transfers.values.count { it.documentNo == no }
        override suspend fun draft(from: String, to: String) = transfers.values.sortedBy { it.id }.firstOrNull {
            it.status == DocStatus.DRAFT && it.fromWarehouse.equals(from, true) && it.toWarehouse.equals(to, true)
        }
        override suspend fun insertLine(l: TransferLineEntity): Long = nextId++.also { lines[it] = l.copy(id = it) }
        override suspend fun updateLine(l: TransferLineEntity) { lines[l.id] = l }
        override suspend fun deleteLine(id: Long) { lines.remove(id) }
        override suspend fun lines(transferId: Long) = lines.values.filter { it.transferId == transferId }.sortedBy { it.id }
        override fun observeLines(transferId: Long): Flow<List<TransferLineEntity>> = emptyFlow()
        override fun observeSummaries(): Flow<List<TransferSummary>> = emptyFlow()
        override suspend fun ready() = transfers.values.filter { it.status == DocStatus.READY }
        override fun observeUnsentCount(): Flow<Int> = emptyFlow()
        override suspend fun heldOut(warehouse: String, exceptTransfer: Long): List<ItemQty> = emptyList()
        override suspend fun purgeSent(before: Long) {}
    }

    /** A DAO the tested path must not touch. */
    private inline fun <reified T> untouched(): T = java.lang.reflect.Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ -> error("unexpected call: ${m.name}") } as T

    private val server = MockWebServer()
    private val dao = MemoryTransfers()
    private lateinit var repo: TransferRepository
    private val me = MeResponse("S091", null, UserScope(null, null, null, "S017", "01", null, null, false, null, null), null, null)
    private val tea = ItemEntity("A1", null, "Tea", null, d("50"), null, false)

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("S091", "access", "refresh")
        val client = ApiClient(session, appVersion = 1) {}
        repo = TransferRepository(dao, untouched<SalesDao>(), untouched<MasterDataDao>(), client, "dev1",
            now = { LocalDateTime.of(2026, 12, 17, 10, 0, 0) })
    }

    @After
    fun stop() = server.close()

    private fun stock(body: String) = server.enqueue(MockResponse.Builder().code(200)
        .headers(Headers.headersOf("Content-Type", "application/json")).body(body).build())

    private suspend fun problem(block: suspend () -> Unit): SalesProblem? = try { block(); null } catch (e: SalesException) { e.problem }

    @Test
    fun scansGoIntoTheOpenTransferOfThePairHeldToTheSourcesStock() = runTest {
        stock("""[{"warehouseCode":"01","itemCode":"a1","quantity":5}]""")
        val id = repo.addScanned(me, "01", incoming = true, tea, d("2"))
        val t = dao.transfers.getValue(id)
        assertEquals("from the chosen warehouse into the own one", "01" to "S017", t.fromWarehouse to t.toWarehouse)
        server.takeRequest().url.let { assertEquals("/api/v1/stock?warehouse=01", it.encodedPath + "?" + it.encodedQuery) }

        stock("""[{"warehouseCode":"01","itemCode":"A1","quantity":5}]""")
        assertEquals("the same pair's transfer again", id, repo.addScanned(me, "01", incoming = true, tea, d("2")))
        assertEquals("the same item adds to its line", listOf(d("4")), dao.lines(id).map { it.quantity })

        stock("""[{"warehouseCode":"01","itemCode":"A1","quantity":5}]""")
        assertEquals("only 1 left", SalesProblem.Stock(d("1")), problem { repo.addScanned(me, "01", incoming = true, tea, d("2")) })
        assertEquals("the transfer that was there stays", listOf(d("4")), dao.lines(id).map { it.quantity })
    }

    @Test
    fun aTransferOpenedForAnItemThatDoesNotFitIsRemovedAgain() = runTest {
        stock("[]")
        assertEquals(SalesProblem.Stock(BigDecimal.ZERO), problem { repo.addScanned(me, "02", incoming = true, tea, d("1")) })
        assertEquals(emptyMap<Long, TransferEntity>(), dao.transfers)
        assertEquals(SalesProblem.BadQuantity, problem { repo.addScanned(me, "02", incoming = true, tea, null) })
        assertNull(dao.draft("02", "S017"))
    }

}
