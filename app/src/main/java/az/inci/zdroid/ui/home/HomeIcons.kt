package az.inci.zdroid.ui.home

import androidx.compose.ui.graphics.vector.ImageVector
import az.inci.zdroid.ui.common.ZIcons

/** Each main-menu entry's tile icon, by [HomeEntry.key]. */
object HomeIcons {
    fun of(key: String): ImageVector = with(ZIcons) {
        when (key) {
            "order" -> ShoppingCart
            "sale" -> LocalShipping
            "return" -> AssignmentReturn
            "payments" -> Payments
            "customers" -> People
            "counts" -> Inventory
            "transfers" -> SwapHoriz
            "items" -> Category
            "price-check" -> PriceCheck
            "labels" -> Print
            "sales-unit-turnover" -> Assessment
            "sales-targets-monthly" -> CalendarMonth
            "sales-targets-yearly" -> Flag
            "customer-balances" -> AccountBalanceWallet
            "customer-transactions" -> ReceiptLong
            "order-status" -> PendingActions
            "open-requests" -> ListAlt
            "customer-sales" -> TrendingUp
            "transfer-status" -> FactCheck
            "stock-movement" -> SwapVert
            "customer-category-sales" -> PieChart
            "deleted-picks" -> RemoveShoppingCart
            "approvals" -> TaskAlt
            "exchange-items" -> Cached
            "comparative-growth" -> OpenInBrowser
            "sales-ratio" -> PieChart
            "credit-limits" -> CreditScore
            else -> Assessment
        }
    }
}