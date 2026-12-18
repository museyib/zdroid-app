package az.inci.zdroid.ui.home

import androidx.annotation.StringRes
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.ReportEntryDto
import az.inci.zdroid.data.approvals.ApprovalRules
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.ui.reports.MenuTarget

/** What a main-menu entry opens. */
sealed interface HomeAction {
    data class Sales(val type: SalesDocType) : HomeAction
    data object Payments : HomeAction
    data object Counts : HomeAction
    data object Transfers : HomeAction
    data object Items : HomeAction
    data object PriceCheck : HomeAction
    data object Labels : HomeAction
    /** An entry of the server's report menu (legacy "Hesabatlar"), placed where it belongs. */
    data class Open(val target: MenuTarget) : HomeAction
    /** A web report, opened in the browser. */
    data class Web(val url: String) : HomeAction
}

data class HomeEntry(val key: String, @param:StringRes val label: Int, val action: HomeAction)

data class HomeSection(@param:StringRes val title: Int, val entries: List<HomeEntry>)

/**
 * The main menu. Legacy kept the reports in a separate, server-built "Hesabatlar" list; here every entry sits
 * in the section of its work: sales, warehouse, analysis, management. The server still decides which of its
 * report entries a user may open (`GET /reports`). Until that list arrives, or offline, the profile's
 * permissions decide, as the server does; a web report needs the server's address, so it waits for the list.
 */
object HomeMenu {
    private val EVERYONE = setOf(
        "sales-unit-turnover", "sales-targets-monthly", "sales-targets-yearly", "customer-balances",
        "customer-transactions", "order-status", "open-requests", "customer-sales", "transfer-status",
        "stock-movement", "customer-category-sales", "deleted-picks",
    )
    private val APPROVERS = setOf("approvals", "exchange-items")
    const val CREDIT_LIMIT_EDITOR = "credit-limit-editor"
    const val COMPARATIVE_GROWTH = "comparative-growth"

    private val LABELS = mapOf(
        "sales-unit-turnover" to R.string.r_turnover,
        "sales-targets-monthly" to R.string.r_monthly_targets,
        "sales-targets-yearly" to R.string.r_yearly_targets,
        "customer-balances" to R.string.r_customer_balances,
        "customer-transactions" to R.string.r_customer_transactions,
        "order-status" to R.string.r_order_status,
        "open-requests" to R.string.request_status,
        "customer-sales" to R.string.r_customer_sales,
        "transfer-status" to R.string.transfer_status,
        "stock-movement" to R.string.r_stock_movement,
        "customer-category-sales" to R.string.r_customer_category_sales,
        "deleted-picks" to R.string.r_deleted_picks,
        "approvals" to R.string.approvals,
        "exchange-items" to R.string.r_exchange_items,
        "credit-limits" to R.string.set_credit_limit,
        COMPARATIVE_GROWTH to R.string.comparative_growth,
        "sales-ratio" to R.string.sales_ratio_report,
    )

    fun sections(me: MeResponse?, vanSales: Boolean, reports: List<ReportEntryDto>?): List<HomeSection> {
        val serverKeys = reports?.map { it.key }?.toSet()
        fun allowed(key: String): Boolean = serverKeys?.contains(key) ?: when (key) {
            in EVERYONE -> true
            in APPROVERS -> ApprovalRules.isOrderApprover(me)
            "credit-limits" -> me?.permissions.orEmpty().contains(CREDIT_LIMIT_EDITOR)
            else -> false
        }
        fun report(key: String): HomeEntry? {
            if (!allowed(key)) return null
            val label = LABELS[key] ?: return null
            if (key == COMPARATIVE_GROWTH) {
                val url = reports?.firstOrNull { it.key == key }?.url
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
                return HomeEntry(key, label, HomeAction.Web(url))
            }
            return MenuTarget.of(key)?.let { HomeEntry(key, label, HomeAction.Open(it)) }
        }

        val sales = listOfNotNull(
            HomeEntry("order", R.string.sales_order, HomeAction.Sales(SalesDocType.ORDER)),
            if (vanSales) HomeEntry("sale", R.string.sales_invoice, HomeAction.Sales(SalesDocType.SALE)) else null,
            HomeEntry("return", R.string.sales_return, HomeAction.Sales(SalesDocType.RETURN)),
            HomeEntry("payments", R.string.payments, HomeAction.Payments),
            HomeEntry("customers", R.string.customers, HomeAction.Open(MenuTarget.Customers)),
            report("order-status"),
            report("open-requests"),
        )
        val warehouse = listOfNotNull(
            HomeEntry("counts", R.string.stock_count, HomeAction.Counts),
            HomeEntry("transfers", R.string.warehouse_transfers, HomeAction.Transfers),
            report("transfer-status"),
            HomeEntry("items", R.string.goods, HomeAction.Items),
            HomeEntry("price-check", R.string.check_price, HomeAction.PriceCheck),
            HomeEntry("labels", R.string.barcode_price_print, HomeAction.Labels),
            report("stock-movement"),
            report("deleted-picks"),
        )
        val analysis = listOf(
            "sales-unit-turnover", "sales-targets-monthly", "sales-targets-yearly", "customer-balances",
            "customer-transactions", "customer-sales", "customer-category-sales", "sales-ratio",
        ).mapNotNull(::report)
        val management = listOf("approvals", "exchange-items", "credit-limits", COMPARATIVE_GROWTH).mapNotNull(::report)

        return listOf(
            HomeSection(R.string.menu_sales, sales),
            HomeSection(R.string.menu_warehouse, warehouse),
            HomeSection(R.string.menu_analysis, analysis),
            HomeSection(R.string.menu_management, management),
        ).filter { it.entries.isNotEmpty() }
    }
}