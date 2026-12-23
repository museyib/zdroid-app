package az.inci.zdroid.ui.sales

import az.inci.zdroid.R
import az.inci.zdroid.api.SalesLevel
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.sales.LineLevel
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.common.UiText
import java.math.BigDecimal
import java.math.RoundingMode

fun SalesProblem.toUiText(): UiText = when (this) {
    SalesProblem.NoCustomer -> UiText.Res(R.string.select_customer)
    SalesProblem.NotEditable -> UiText.Res(R.string.doc_changes_not_allowed)
    SalesProblem.CustomerFixed -> UiText.Res(R.string.customer_fixed)
    SalesProblem.Empty -> UiText.Res(R.string.document_is_empty)
    SalesProblem.NoWarehouse -> UiText.Res(R.string.no_warehouse)
    SalesProblem.NoPrice -> UiText.Res(R.string.no_price)
    SalesProblem.BadQuantity -> UiText.Res(R.string.quantity_not_valid)
    SalesProblem.BadDiscount -> UiText.Res(R.string.discount_not_valid)
    is SalesProblem.Stock -> UiText.Res(R.string.stock_exceeded, listOf(qty(available)))
    is SalesProblem.Credit -> UiText.Res(R.string.credit_exceeded, listOf(money(left)))
    SalesProblem.ReturnSameLine -> UiText.Res(R.string.same_item_twice)
    SalesProblem.ReturnWrittenElsewhere -> UiText.Res(R.string.return_written)
    SalesProblem.NothingToReturn -> UiText.Res(R.string.no_sales_for_item)
    SalesProblem.CannotDelete -> UiText.Res(R.string.delete_not_allowed)
    SalesProblem.BadAmount -> UiText.Res(R.string.amount_not_valid)
    is SalesProblem.OverOpen -> UiText.Res(R.string.amount_over_open, listOf(money(max)))
    SalesProblem.ItemNotFound -> UiText.Res(R.string.item_not_found)
    SalesProblem.NoOwnWarehouse -> UiText.Res(R.string.no_own_warehouse)
    SalesProblem.NothingCounted -> UiText.Res(R.string.nothing_counted)
    SalesProblem.Waiting -> UiText.Res(R.string.doc_locked_waiting)
    SalesProblem.OverShipped -> UiText.Res(R.string.picked_over_shipped)
    is SalesProblem.Api -> UiText.Error(error)
}

/** A sales level's name, or why there is none. */
fun levelText(l: LineLevel): UiText = UiText.Res(when (l.level) {
    SalesLevel.BRAND -> R.string.level_brand
    SalesLevel.ASSORTMENT -> R.string.level_assortment
    SalesLevel.NON_ASSORTMENT -> if (l.ratio == null) R.string.level_no_cost else R.string.level_non_assortment
    null -> if (l.ratio != null) R.string.level_undecided else R.string.level_none
})

fun singularTitle(type: SalesDocType) = when (type) {
    SalesDocType.ORDER -> R.string.sales_order
    SalesDocType.SALE, SalesDocType.SALE_OVER_DISCOUNT -> R.string.sales_invoice
    SalesDocType.RETURN -> R.string.sales_return
}

fun pluralTitle(type: SalesDocType) = when (type) {
    SalesDocType.ORDER -> R.string.sales_orders
    SalesDocType.SALE, SalesDocType.SALE_OVER_DISCOUNT -> R.string.sales_invoices
    SalesDocType.RETURN -> R.string.sales_returns
}

fun statusText(status: DocStatus, attempts: Int) = when (status) {
    DocStatus.DRAFT -> R.string.status_draft
    DocStatus.READY -> if (attempts > 0) R.string.status_waiting else R.string.status_ready
    DocStatus.SENT -> R.string.status_sent
    DocStatus.REJECTED -> R.string.status_rejected
}

fun payMethodText(code: String?) = when (code) {
    "CSH" -> R.string.cash
    "BANK" -> R.string.bank
    else -> null
}

/** "1,5" or "1.5" from the keyboard; null when it is not a number. */
fun parseNumber(s: String): BigDecimal? = s.trim().replace(',', '.').takeIf { it.isNotEmpty() }
    ?.let { runCatching { BigDecimal(it) }.getOrNull() }

fun qty(v: BigDecimal?): String = v?.stripTrailingZeros()?.toPlainString() ?: "-"
fun money(v: BigDecimal?): String = v?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "-"
