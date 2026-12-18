package az.inci.zdroid.ui.home

import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.ReportEntryDto
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.ui.reports.MenuTarget
import az.inci.zdroid.ui.reports.ReportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMenuTest {
    private fun me(vararg permissions: String) = MeResponse("U1", "d1", null, permissions.toList(), emptyList())
    private fun keys(sections: List<HomeSection>) = sections.associate { it.title to it.entries.map { e -> e.key } }

    private val everyone = listOf(
        "sales-unit-turnover", "sales-targets-monthly", "sales-targets-yearly", "customer-balances",
        "customer-transactions", "order-status", "open-requests", "customer-sales", "transfer-status",
        "stock-movement", "customer-category-sales", "deleted-picks",
    ).map { ReportEntryDto(it, it) }

    @Test
    fun everyEntrySitsInTheSectionOfItsWork() {
        val s = keys(HomeMenu.sections(me(), vanSales = true, reports = everyone))
        assertEquals(listOf("order", "sale", "return", "payments", "customers", "order-status", "open-requests"), s[R.string.menu_sales])
        assertEquals(listOf("counts", "transfers", "transfer-status", "items", "price-check", "labels", "stock-movement", "deleted-picks"),
            s[R.string.menu_warehouse])
        assertEquals(listOf("sales-unit-turnover", "sales-targets-monthly", "sales-targets-yearly", "customer-balances",
            "customer-transactions", "customer-sales", "customer-category-sales"), s[R.string.menu_analysis])
        assertFalse("nothing to manage: no section", s.containsKey(R.string.menu_management))
    }

    @Test
    fun theServersListDecidesWhatAUserMayOpen() {
        val approver = everyone + listOf(
            ReportEntryDto("approvals", "x"), ReportEntryDto("exchange-items", "x"),
            ReportEntryDto("comparative-growth", "x", "https://report.example/growth"), ReportEntryDto("credit-limits", "x"),
        )
        val sections = HomeMenu.sections(me(), vanSales = false, reports = approver)
        val management = sections.single { it.title == R.string.menu_management }.entries
        assertEquals(listOf("approvals", "exchange-items", "credit-limits", "comparative-growth"), management.map { it.key })
        assertEquals(HomeAction.Web("https://report.example/growth"), management.last().action)
        assertEquals(HomeAction.Open(MenuTarget.Customers), management.single { it.key == "credit-limits" }.action)
        assertFalse("no van sales", keys(sections)[R.string.menu_sales]!!.contains("sale"))

        val trimmed = HomeMenu.sections(me("order-approver"), vanSales = false, reports = everyone.filter { it.key != "deleted-picks" })
        assertFalse(keys(trimmed)[R.string.menu_warehouse]!!.contains("deleted-picks"))
        assertFalse("the server's list wins over the profile", keys(trimmed).containsKey(R.string.menu_management))
    }

    @Test
    fun theSalesRatioReportOpensInTheAppWhenTheServerListsIt() {
        val analysis = HomeMenu.sections(me(), vanSales = false, reports = everyone + ReportEntryDto("sales-ratio", "x"))
            .single { it.title == R.string.menu_analysis }.entries
        assertEquals("sales-ratio", analysis.last().key)
        assertEquals(R.string.sales_ratio_report, analysis.last().label)
        assertEquals(HomeAction.Open(MenuTarget.SalesRatio), analysis.last().action)
        val offline = keys(HomeMenu.sections(me(), vanSales = false, reports = null))
        assertFalse("only the server knows who has units in it", offline[R.string.menu_analysis]!!.contains("sales-ratio"))
    }

    @Test
    fun withoutTheServersListTheProfileDecidesAndWebReportsWait() {
        val s = keys(HomeMenu.sections(me("order-approver", "credit-limit-editor"), vanSales = false, reports = null))
        assertEquals(listOf("approvals", "exchange-items", "credit-limits"), s[R.string.menu_management])
        assertTrue(s[R.string.menu_analysis]!!.contains("customer-balances"))

        val plain = keys(HomeMenu.sections(me(), vanSales = false, reports = null))
        assertFalse(plain.containsKey(R.string.menu_management))
    }

    @Test
    fun entriesOpenTheirScreens() {
        val all = HomeMenu.sections(me(), vanSales = true, reports = everyone).flatMap { it.entries }.associateBy { it.key }
        assertEquals(HomeAction.Sales(SalesDocType.SALE), all["sale"]!!.action)
        assertEquals(HomeAction.Open(MenuTarget.Report(ReportKind.TURNOVER)), all["sales-unit-turnover"]!!.action)
        assertEquals(HomeAction.Open(MenuTarget.TransferStatus), all["transfer-status"]!!.action)
        assertEquals(HomeAction.Open(MenuTarget.OpenRequests), all["open-requests"]!!.action)
    }
}