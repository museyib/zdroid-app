package az.inci.zdroid.ui.items

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.TerminalParam
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.api.WarehouseStockDto
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ItemInfoTest {

    private fun scope(warehouse: String? = "01", orderWarehouse: String? = null, list: String? = null) =
        UserScope("1000", null, "S01", warehouse, orderWarehouse, null, null, false, list, "RT1")

    private fun me(scope: UserScope? = scope(), qtyVisible: String? = null) = MeResponse("RET01", null, scope, emptyList(),
        qtyVisible?.let { listOf(TerminalParam("PARAM_QTY_VISIBLE", null, it, false, null, false)) })

    @Test
    fun sayAsksAboutOwnOrderAndListedWarehousesOnce() {
        assertEquals(listOf("01", "OW", "05", "07"), ItemInfoRules.warehouses(scope("01", "ow", " 05, 01;07 ,,")))
        assertEquals(listOf("05"), ItemInfoRules.warehouses(scope(null, " ", "05")))
        assertEquals(emptyList<String>(), ItemInfoRules.warehouses(null))
        assertEquals("the API takes at most 30", 30,
            ItemInfoRules.warehouses(scope(null, null, (1..40).joinToString(",") { "W$it" })).size)
    }

    @Test
    fun stockIsShownOnListsOnlyWhenTheTerminalSaysSo() {
        assertTrue(ItemInfoRules.showsStock(me(qtyVisible = " 1")))
        assertFalse(ItemInfoRules.showsStock(me(qtyVisible = "0")))
        assertFalse("legacy default is hidden", ItemInfoRules.showsStock(me()))
        assertFalse(ItemInfoRules.showsStock(null))
    }

    @Test
    fun onlyWarehousesHoldingSomeAreListed() {
        val lines = listOf(
            WarehouseStockDto("01", "Mərkəz", BigDecimal("3")),
            WarehouseStockDto("05", "Filial", BigDecimal.ZERO),
            WarehouseStockDto("07", "Qaytarma", null),
        )
        assertEquals(listOf("01"), ItemInfoRules.inStock(lines).map { it.warehouseCode })
    }

    private val server = MockWebServer()
    private var profile: MeResponse? = me(scope("01", null, "05"))
    private lateinit var source: ItemInfoSource

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("RET01", "access", "refresh")
        source = ItemInfoSource(ApiClient(session, appVersion = 1) {}, { profile })

    }

    @After
    fun stop() = server.close()

    @Test
    fun sayAsksTheApiForTheItemInTheUsersWarehouses() = runBlocking {
        server.enqueue(MockResponse(code = 200, headers = Headers.headersOf("Content-Type", "application/json"),
            body = """[{"warehouseCode":"01","warehouseName":"Mərkəz","quantity":4.5}]"""))
        val lines = source.stock("A-1/2")!!
        val r = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("GET", r.method)
        assertEquals("/api/v1/items/A-1%2F2/stock?warehouse=01&warehouse=05", r.url.encodedPath + "?" + r.url.encodedQuery)
        assertEquals("Bearer access", r.headers["Authorization"])
        assertEquals(BigDecimal("4.5"), lines.single().quantity)
    }

    @Test
    fun withoutWarehousesNothingIsAsked() = runBlocking {
        profile = me(scope(null, null, null))
        assertNull(source.stock("A1"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun anItemsPhotosAreListedAndAskedForByNumber() = runBlocking {
        server.enqueue(MockResponse(code = 200, headers = Headers.headersOf("Content-Type", "application/json"), body = "[0,1,3]"))
        assertEquals(listOf(0, 1, 3), source.images("A1"))
        assertEquals("/api/v1/items/A1/images", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)

        repeat(2) { server.enqueue(MockResponse(code = 200, body = "x")) }
        source.image("A1", 0)
        source.image("A1", 3)
        assertNull("the main photo has no number", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedQuery)
        assertEquals("number=3", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedQuery)
    }

    @Test
    fun aPhotoIsDownloadedOnceForItsPageAndThumbnailAndAFailureIsTriedAgain() = runBlocking {
        val asked = mutableListOf<Int>()
        val cache = PhotoCache { n ->
            asked += n
            delay(20)
            if (n == 2 && asked.count { it == 2 } == 1) error("offline")
            byteArrayOf(n.toByte())
        }
        val both = listOf(async { cache.get(1) }, async { cache.get(1) }).awaitAll()
        assertArrayEquals(both[0], both[1])
        assertEquals(listOf(1), asked)
        assertTrue(runCatching { cache.get(2) }.isFailure)
        assertArrayEquals(byteArrayOf(2), cache.get(2))
    }

    @Test
    fun thePhotoComesAsBytesAndAMissingOneIsTheApisError() = runBlocking {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").body(Buffer().write(jpeg)).build())
        assertArrayEquals(jpeg, source.image("A1"))
        assertEquals("/api/v1/items/A1/image", server.takeRequest(5, TimeUnit.SECONDS)!!.url.encodedPath)

        server.enqueue(MockResponse(code = 404, headers = Headers.headersOf("Content-Type", "application/problem+json"),
            body = """{"status":404,"code":"image_not_found","detail":"This item has no photo."}"""))
        try {
            source.image("A2")
            fail("expected the API's error")
        } catch (e: SalesException) {
            assertEquals("image_not_found", (e.problem as SalesProblem.Api).error.code)
        }
    }
}
