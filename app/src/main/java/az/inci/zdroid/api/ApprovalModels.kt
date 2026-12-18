package az.inci.zdroid.api

import java.math.BigDecimal

// Approvals ("Təsdiqləmələr") and open sale requests ("Sorğu Statistikası").

/** A sale order awaiting approval. [problem]: flagged in the ERP (legacy showed the row in red). */
data class SaleOrderHeaderDto(
    val trxNo: String,
    val date: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val warehouseCode: String?,
    val amount: BigDecimal?,
    val description: String?,
    val recStatus: Int,
    val problem: Boolean,
)

data class SaleOrderDetailDto(val order: SaleOrderHeaderDto, val lines: List<DocumentLineDto>?)

/** A transfer order awaiting approval. */
data class TransferOrderHeaderDto(
    val trxNo: String,
    val date: String?,
    val sourceWarehouseCode: String?,
    val sourceWarehouseName: String?,
    val targetWarehouseCode: String?,
    val targetWarehouseName: String?,
    val amount: BigDecimal?,
    val description: String?,
    val recStatus: Int,
    val problem: Boolean,
)

data class TransferOrderDetailDto(val order: TransferOrderHeaderDto, val lines: List<TransferDocLineDto>?)

/**
 * An open sale request of the user's warehouse or sales units.
 *
 * @param remainingCreditLimit null when the customer has no limit
 * @param fromWebShop          the request came from the web shop
 */
data class RequestSummaryDto(
    val trxNo: String,
    val date: String?,
    val amount: BigDecimal?,
    val warehouseCode: String?,
    val warehouseName: String?,
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val customerBalance: BigDecimal?,
    val remainingCreditLimit: BigDecimal?,
    val fromWebShop: Boolean,
)

/** [recStatus]: 3 open, 5 cancelled. */
data class RequestHeaderDto(
    val trxNo: String,
    val date: String?,
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val warehouseCode: String?,
    val amount: BigDecimal?,
    val recStatus: Int,
    /** The price list new lines are priced from on the server; null if the ERP names none. */
    val priceCode: String? = null,
)

data class SaleRequestDetailDto(val request: RequestHeaderDto, val lines: List<DocumentLineDto>?)

/**
 * A line of a sale order or request.
 *
 * @param discount       ratio in percent
 * @param discountAmount in the document currency
 * @param maxDiscount    the most the P01 price list allows; null without a P01 price
 */
data class DocumentLineDto(
    val lineId: Long,
    val itemCode: String,
    val itemName: String?,
    val quantity: BigDecimal?,
    val price: BigDecimal?,
    val discount: BigDecimal?,
    val discountAmount: BigDecimal?,
    val taxAmount: BigDecimal?,
    val taxCode: String?,
    val maxDiscount: BigDecimal?,
    val lastSalePrice: BigDecimal?,
    val lastPurchasePrice: BigDecimal?,
)

data class LineChange(val quantity: BigDecimal, val discount: BigDecimal)

data class QuantityChange(val quantity: BigDecimal)

/** An item added to a sale request; the server prices it from the request's price list. */
data class NewLine(val itemCode: String, val quantity: BigDecimal, val discount: BigDecimal)
