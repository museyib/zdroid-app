package az.inci.zdroid.data.sales

import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.LevelLimitsDto
import az.inci.zdroid.api.SalesLevel
import az.inci.zdroid.data.MemorySessionStore
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.sales.DocState
import az.inci.zdroid.ui.sales.LineEdit
import az.inci.zdroid.ui.sales.levelText
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SalesLevelsTest {

    private fun d(s: String) = BigDecimal(s)

    // --- the calculation ------------------------------------------------------------------------

    private val office = LevelLimitsDto("A1", d("1"), d("1.35"), d("1.55"), SalesLevel.ASSORTMENT)
    private val purchase = LevelLimitsDto("A1", d("2"), d("1.3"), null, SalesLevel.ASSORTMENT)

    private fun at(i: LevelLimitsDto, price: String, discount: String = "0", tax: String = "V0") =
        LevelLimits(mapOf("A1" to i)).level("a1", d(price), d(discount), tax)!!

    @Test
    fun theLimitsBelongToTheMiddleLevel() {
        assertEquals(SalesLevel.NON_ASSORTMENT, at(office, "1.3499").level)
        assertEquals(SalesLevel.ASSORTMENT, at(office, "1.35").level)
        assertEquals(SalesLevel.ASSORTMENT, at(office, "1.55").level)
        assertEquals(SalesLevel.BRAND, at(office, "1.5501").level)
    }

    @Test
    fun alinmaIsNeverBrandAndItsLimitIsWhatTheServerSays() {
        assertEquals(SalesLevel.NON_ASSORTMENT, at(purchase, "2.5999").level)
        assertEquals(SalesLevel.ASSORTMENT, at(purchase, "2.6").level)
        assertEquals(SalesLevel.ASSORTMENT, at(purchase, "50").level)
        assertEquals("not decided", LineLevel(null, d("1.3000")), at(purchase.copy(atLow = null), "2.6"))
    }

    @Test
    fun discountLowersAndVatRaisesTheRatio() {
        assertEquals(LineLevel(SalesLevel.BRAND, d("2.0000")), at(office, "2"))
        assertEquals(LineLevel(SalesLevel.ASSORTMENT, d("1.4000")), at(office, "2", "30"))
        assertEquals(LineLevel(SalesLevel.NON_ASSORTMENT, d("1.2000")), at(office, "1.2"))
        assertEquals(LineLevel(SalesLevel.ASSORTMENT, d("1.4160")), at(office, "1.2", tax = "V18"))
    }

    @Test
    fun withoutCostOrLimits() {
        assertEquals(LineLevel(SalesLevel.NON_ASSORTMENT, null), at(office.copy(unitCost = null), "5"))
        assertEquals(LineLevel(SalesLevel.NON_ASSORTMENT, null), at(office.copy(unitCost = d("0.0")), "5"))
        assertEquals(LineLevel(null, null), at(LevelLimitsDto("A1", null, null, null, null), "5"))
        assertNull("not asked yet", LevelLimits().level("A1", d("5"), d("0"), "V0"))
    }

    @Test
    fun levelTexts() {
        assertEquals(UiText.Res(R.string.level_brand), levelText(LineLevel(SalesLevel.BRAND, d("1.6200"))))
        assertEquals(UiText.Res(R.string.level_assortment), levelText(LineLevel(SalesLevel.ASSORTMENT, d("1.4"))))
        assertEquals(UiText.Res(R.string.level_non_assortment), levelText(LineLevel(SalesLevel.NON_ASSORTMENT, d("1.2"))))
        assertEquals(UiText.Res(R.string.level_no_cost), levelText(LineLevel(SalesLevel.NON_ASSORTMENT, null)))
        assertEquals(UiText.Res(R.string.level_undecided), levelText(LineLevel(null, d("1.3"))))
        assertEquals(UiText.Res(R.string.level_none), levelText(LineLevel(null, null)))
    }

    // --- asking the server ------------------------------------------------------------------------

    private val server = MockWebServer()
    private lateinit var levels: SalesLevels

    @Before
    fun start() {
        server.start()
        val session = MemorySessionStore(server.url("/").toString())
        session.saveTokens("U1", "access", "refresh")
        levels = SalesLevels(ApiClient(session, appVersion = 1) {})
    }

    @After
    fun stop() = server.close()

    private fun answer(code: Int, body: String) = server.enqueue(MockResponse(code = code,
        headers = Headers.headersOf("Content-Type", "application/json"), body = body))

    private fun body() = server.takeRequest(5, TimeUnit.SECONDS)!!.also { assertEquals("/api/v1/sales-levels", it.url.encodedPath) }.body!!.utf8()

    /** Emits each need once the one before it has been answered. */
    private fun oneByOne(answered: () -> Int, vararg needs: Pair<LevelNeeds, Int>) = flow {
        for ((n, answersBefore) in needs) {
            while (answered() < answersBefore) delay(5)
            emit(n)
        }
    }

    @Test
    fun eachItemIsAskedForOnce() = runBlocking {
        answer(200, """[{"itemCode":"A1","unitCost":1.0,"low":1.35,"high":1.55,"atLow":"ASSORTMENT"}]""")
        answer(200, """[{"itemCode":"B2","unitCost":2.0,"low":1.3,"high":null,"atLow":null}]""")
        val seen = mutableListOf<LevelLimits>()
        levels.follow(oneByOne({ seen.size },
            LevelNeeds(setOf("A1"), "A1") to 0,
            LevelNeeds(setOf("A1")) to 1,
            LevelNeeds(setOf("A1", "B2"), "B2") to 1,
            LevelNeeds(setOf("A1", "B2"), "A1") to 2)) { seen += it }
        assertEquals("""{"itemCodes":["A1"]}""", body())
        assertEquals("""{"itemCodes":["B2"]}""", body())
        assertEquals(2, server.requestCount)
        assertEquals(setOf("A1", "B2"), seen.last().items.keys)
        assertEquals(SalesLevel.ASSORTMENT, seen.last().items.getValue("A1").atLow)
        assertNull(seen.last().items.getValue("B2").high)
    }

    @Test
    fun aFailureIsReportedAndOpeningTheDialogAsksAgain() = runBlocking {
        answer(500, "{}")
        answer(200, """[{"itemCode":"A1","unitCost":1.0,"low":1.35,"high":1.55,"atLow":"ASSORTMENT"}]""")
        val seen = mutableListOf<LevelLimits>()
        levels.follow(oneByOne({ seen.size }, LevelNeeds(setOf("A1")) to 0, LevelNeeds(setOf("A1"), "A1") to 1)) { seen += it }
        assertEquals(listOf(true, false, false), seen.map { it.failed })
        assertEquals(setOf("A1"), seen.last().items.keys)
    }

    @Test
    fun nothingNeededAsksNothing() = runBlocking {
        levels.follow(flowOf(LevelNeeds())) { error("nothing to tell") }
        assertEquals(0, server.requestCount)
    }

    // --- the document screen ----------------------------------------------------------------------

    private val doc = SalesDocEntity(id = 1, type = SalesDocType.ORDER, documentNo = "D1", date = "2026-12-22T10:00:00")
    private val line = SalesLineEntity(id = 1, docId = 1, itemCode = "a1", itemName = "Dəftər", quantity = d("2"), price = d("2"),
        discount = d("30"), maxDiscount = null)
    private val offer = ItemOffer(ItemEntity("B2", null, "Qələm", null, null, null, false), d("3"), d("25"), null)

    @Test
    fun typingAsksNothingNewButChangesTheLevel() {
        val s = DocState(doc = doc, lines = listOf(line), lineEdit = LineEdit(offer, discount = "10,5"),
            levelLimits = LevelLimits(mapOf("A1" to office, "B2" to office)))
        assertEquals(LevelNeeds(setOf("A1", "B2"), "B2"), s.levelNeeds)
        assertEquals(SalesLevel.BRAND, s.editLevel?.level)
        val typed = s.copy(lineEdit = LineEdit(offer, discount = "60"))
        assertEquals(s.levelNeeds, typed.levelNeeds)
        assertEquals(SalesLevel.NON_ASSORTMENT, typed.editLevel?.level)
        assertNull("a half-typed discount", s.copy(lineEdit = LineEdit(offer, discount = "")).editLevel)
        assertEquals(SalesLevel.ASSORTMENT, s.lineLevel(line)?.level)
        assertEquals("ƏDV-li", SalesLevel.BRAND, s.copy(doc = doc.copy(taxCode = "V18")).lineLevel(line)?.level)
    }

    @Test
    fun noLevelsForReturnsOrSavedDocuments() {
        assertEquals(LevelNeeds(), DocState(doc = doc.copy(type = SalesDocType.RETURN), lines = listOf(line)).levelNeeds)
        assertFalse(DocState(doc = doc.copy(status = DocStatus.SENT), lines = listOf(line)).showsLevels)
        assertTrue(DocState(doc = doc, lines = listOf(line)).showsLevels)
    }
}
