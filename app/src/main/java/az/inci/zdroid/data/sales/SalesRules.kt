package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ReturnableSaleDto
import az.inci.zdroid.api.SalesDocumentLine
import az.inci.zdroid.api.SalesDocumentRequest
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** The legacy app's sales rules, kept free of Android so they can be tested directly. */
object SalesRules {

    private val HUNDRED = BigDecimal(100)
    private val NUMBER_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    val DOC_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /** The API accepts at most 30 characters of [A-Za-z0-9_-]. */
    private const val MAX_NO = 30

    /** Legacy numbering: device id + yyyyMMddHHmmss. */
    fun documentNo(deviceId: String, at: LocalDateTime): String {
        val time = NUMBER_TIME.format(at)
        val device = deviceId.filter { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' }
        return device.take(MAX_NO - time.length) + time
    }

    /** Price after the line discount. */
    fun netPrice(price: BigDecimal, discount: BigDecimal): BigDecimal =
        price.multiply(HUNDRED - discount).divide(HUNDRED, 4, RoundingMode.HALF_UP)

    /** The discount that gives [netPrice] from [price], for the "Endirimli qiymət" field. */
    fun discountFor(price: BigDecimal, netPrice: BigDecimal): BigDecimal =
        if (price.signum() == 0) BigDecimal.ZERO
        else (HUNDRED - netPrice.multiply(HUNDRED).divide(price, 4, RoundingMode.HALF_UP)).max(BigDecimal.ZERO).min(HUNDRED)

    fun lineAmount(l: SalesLineEntity): BigDecimal =
        l.quantity.multiply(l.price).multiply(HUNDRED - l.discount).divide(HUNDRED, 2, RoundingMode.HALF_UP)

    fun total(lines: List<SalesLineEntity>): BigDecimal = lines.fold(BigDecimal.ZERO) { s, l -> s + lineAmount(l) }

    /** The price list legacy read the unit cost from ("Maya dəyəri"); the server takes the cost from it too. */
    const val COST_PRICE_CODE = "M01"

    /**
     * Whether a document still on the device may be deleted: not yet with the ERP (draft, refused, or queued and
     * never tried), and not a van sale. Legacy refused to delete van sales ("Silmək olmaz"), so a sale made on the
     * road cannot be dropped; it can still be changed and sent.
     */
    fun canDelete(type: SalesDocType, status: DocStatus, attempts: Int): Boolean =
        type != SalesDocType.SALE && type != SalesDocType.SALE_OVER_DISCOUNT &&
            (status == DocStatus.DRAFT || status == DocStatus.REJECTED || (status == DocStatus.READY && attempts == 0))

    /** Legacy van sales listed only items in stock; orders and returns listed every item. */
    fun listsOnlyStock(type: SalesDocType) = type == SalesDocType.SALE || type == SalesDocType.SALE_OVER_DISCOUNT

    /**
     * Legacy orders and transfers out of another warehouse listed only the items that warehouse holds, with its
     * quantity, sorted by it when sorting by stock. [found] is already filtered by the search text.
     */
    fun itemsHeld(found: List<az.inci.zdroid.data.local.ItemEntity>, stock: Map<String, BigDecimal>, byStock: Boolean,
                  reverse: Boolean, limit: Int = 200): List<az.inci.zdroid.data.local.ItemEntity> {
        val held = found.filter { stock.containsKey(it.code.uppercase()) }
        val sorted = if (!byStock) held else held.sortedBy { stock.getValue(it.code.uppercase()) }.let { if (reverse) it else it.reversed() }
        return sorted.take(limit)
    }

    /** Legacy showed M% everywhere but in returns. */
    fun showsProfit(type: SalesDocType) = type != SalesDocType.RETURN

    /**
     * Legacy M%: what is left of the amount after the cost, as a share of the amount. Null when the cost is unknown
     * (legacy counted a missing cost as 0 and showed 100) or nothing is sold.
     */
    fun profitPercent(amount: BigDecimal, cost: BigDecimal?): BigDecimal? {
        if (cost == null || amount.signum() == 0) return null
        return (amount - cost).multiply(HUNDRED).divide(amount, 4, RoundingMode.HALF_UP)
    }

    /** A line's M% at its quantity, price and discount, from the item's unit cost. */
    fun profitPercent(l: SalesLineEntity, unitCost: BigDecimal?): BigDecimal? =
        profitPercent(l.quantity.multiply(netPrice(l.price, l.discount)), unitCost?.let { l.quantity.multiply(it) })

    /** The document's M% (legacy's footer), over the lines whose item has a unit cost. */
    fun profitPercent(lines: List<SalesLineEntity>, unitCosts: Map<String, BigDecimal>): BigDecimal? {
        val known = lines.filter { unitCosts[it.itemCode] != null }
        if (known.isEmpty()) return null
        val amount = known.fold(BigDecimal.ZERO) { s, l -> s + l.quantity.multiply(netPrice(l.price, l.discount)) }
        val cost = known.fold(BigDecimal.ZERO) { s, l -> s + l.quantity.multiply(unitCosts.getValue(l.itemCode)) }
        return profitPercent(amount, cost)
    }

    /** Credit the customer has left: limit minus what they owe, never below zero. */
    fun availableCredit(creditLimit: BigDecimal?, balance: BigDecimal?): BigDecimal =
        ((creditLimit ?: BigDecimal.ZERO) - (balance ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)

    /** Orders and van sales are held to the customer's credit; returns are not. */
    fun checksCredit(type: SalesDocType) = type != SalesDocType.RETURN

    /** Van sales are held to the van's stock. */
    fun checksStock(type: SalesDocType) = type == SalesDocType.SALE || type == SalesDocType.SALE_OVER_DISCOUNT

    /** True when the line's discount is above what the price list allows (van sales need approval then). */
    fun overMaxDiscount(l: SalesLineEntity): Boolean =
        l.maxDiscount != null && l.discount > l.maxDiscount

    /** A return split over past sales, as the legacy app did it. */
    data class ReturnSplit(
        val parts: List<Pair<ReturnableSaleDto, BigDecimal>>,
        /** The most that can be returned (the last running total). */
        val returnable: BigDecimal,
        /** What was asked for beyond [returnable]; zero when all fits. */
        val excess: BigDecimal,
    )

    /**
     * Fills [quantity] sale by sale, in the order the ERP lists them. More than the customer was
     * sold is capped (legacy "Artıq qaytarma").
     */
    fun splitReturn(sales: List<ReturnableSaleDto>, quantity: BigDecimal): ReturnSplit {
        val returnable = sales.lastOrNull()?.quantityTotal ?: BigDecimal.ZERO
        var left = quantity.min(returnable)
        val parts = mutableListOf<Pair<ReturnableSaleDto, BigDecimal>>()
        for (s in sales) {
            if (left.signum() <= 0) break
            val take = left.min(s.quantity)
            if (take.signum() > 0) {
                parts += s to take
                left -= take
            }
        }
        return ReturnSplit(parts, returnable, (quantity - returnable).max(BigDecimal.ZERO))
    }

    /** The request sent for a document. Built once, on saving. */
    fun request(doc: SalesDocEntity, lines: List<SalesLineEntity>): SalesDocumentRequest = SalesDocumentRequest(
        type = doc.type.name,
        documentNo = doc.documentNo,
        date = doc.date,
        customerCode = requireNotNull(doc.customerCode),
        salesUnitCode = requireNotNull(doc.bookUnitCode ?: doc.salesUnitCode),
        warehouseCode = requireNotNull(doc.warehouseCode),
        note = doc.note?.takeIf { it.isNotBlank() },
        payMethod = doc.payMethod,
        taxCode = doc.taxCode,
        lines = lines.map {
            // Plain numbers only: stripTrailingZeros would turn 10 into 1E+1.
            SalesDocumentLine(it.itemCode, it.quantity, it.price, it.discount, it.prevTrxId, it.prevTrxNo)
        },
    )
}
