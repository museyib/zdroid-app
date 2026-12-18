package az.inci.zdroid.api

import java.math.BigDecimal

// Reports of the legacy "Hesabatlar" menu (API milestone 9). Dates are ISO strings.

/** An entry of the report menu; [key] says which screen opens it. */
/** [url]: a web report (legacy "Müqayisəli artım faizi") opened in the browser instead of in the app. */
data class ReportEntryDto(val key: String, val title: String?, val url: String? = null)

data class CategoryTurnoverDto(val category: String?, val sales: BigDecimal?, val discount: BigDecimal?)

data class SalesUnitTurnoverDto(
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val cash: BigDecimal?,
    val bank: BigDecimal?,
    val sales: BigDecimal?,
    val discount: BigDecimal?,
    val profit: BigDecimal?,
    val profitPercent: BigDecimal?,
    val categories: List<CategoryTurnoverDto>?,
)

data class TurnoverTotalsDto(
    val cash: BigDecimal?,
    val bank: BigDecimal?,
    val sales: BigDecimal?,
    val discount: BigDecimal?,
    val profit: BigDecimal?,
    val profitPercent: BigDecimal?,
)

data class TurnoverReportDto(val salesUnit: String?, val salesUnits: List<SalesUnitTurnoverDto>?, val totals: TurnoverTotalsDto?)

data class BrandTurnoverDto(
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val producerCode: String?,
    val producerName: String?,
    val brand: String?,
    val amount: BigDecimal?,
)

data class MonthlyTargetDto(val salesUnitCode: String?, val salesUnitName: String?, val collected: BigDecimal?, val target: BigDecimal?)

data class YearlyTargetDto(val month: Int, val collected: BigDecimal?, val target: BigDecimal?)

data class DeletedPickDto(
    val trxNo: String?,
    val date: String?,
    val itemCode: String?,
    val itemName: String?,
    val brand: String?,
    val orderedQuantity: BigDecimal?,
    val deletedQuantity: BigDecimal?,
    val pickStatus: String?,
    val warehouseCode: String?,
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val target: String?,
    val reason: String?,
)

data class CustomerBalanceDto(
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val openingBalance: BigDecimal?,
    val credit: BigDecimal?,
    val debit: BigDecimal?,
    val closingBalance: BigDecimal?,
    val saleTarget: BigDecimal?,
    val paymentTarget: BigDecimal?,
    val openCreditMemoRequests: BigDecimal?,
)

data class OrderStatusByStatusDto(val open: Int, val pending: Int, val awaitingApproval: Int, val approved: Int)

data class LinesByPickStatusDto(
    val notPicked: Int,
    val toPick: Int,
    val inProgress: Int,
    val assigned: Int,
    val partlyPicked: Int,
    val picked: Int,
    val cancelled: Int,
)

data class OrderStatusDto(
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val warehouseCode: String?,
    val orders: Int,
    val byStatus: OrderStatusByStatusDto?,
    val deliveries: Int,
    val lines: Int,
    val linesByPickStatus: LinesByPickStatusDto?,
)

data class DeliveryStatusDto(
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val warehouseCode: String?,
    val documents: Int,
)

data class ExchangeItemDto(
    val customerCode: String?,
    val customerName: String?,
    val itemCode: String?,
    val itemName: String?,
    val quantity: BigDecimal?,
    val validDays: Int?,
)

data class CustomerTransactionDto(
    val trxNo: String?,
    val trxId: Long,
    val date: String?,
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val amount: BigDecimal?,
    val balance: BigDecimal?,
    val trxType: Int,
    val payMethod: String?,
    val invoiceNumber: String?,
    val taxed: Boolean,
)

data class CategorySalesRowDto(val categoryId: String?, val categoryName: String?, val amount: BigDecimal?)

data class CategorySalesReportDto(val categories: List<CategorySalesRowDto>?, val profitPercent: BigDecimal?)

data class CustomerItemSalesDto(val itemCode: String?, val itemName: String?, val quantity: BigDecimal?, val amount: BigDecimal?)

data class CustomerDocumentDto(
    val trxNo: String,
    val date: String?,
    val trxType: Int,
    val status: Int,
    val statusText: String?,
    val amount: BigDecimal?,
    val warehouseCode: String?,
    val warehouseName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val pickStatus: String?,
    val shipStatus: String?,
    val driver: String?,
    /** A sale order refused in picking: the order-status screen may cancel it. */
    val refused: Boolean = false,
)

data class StockMovementDto(
    val date: String?,
    val documentNo: String?,
    val quantityBefore: BigDecimal?,
    val quantity: BigDecimal?,
    val quantityAfter: BigDecimal?,
    val counterpartCode: String?,
    val counterpartName: String?,
)

data class DocumentReportHeaderDto(
    val trxNo: String,
    val date: String?,
    val trxType: Int,
    val status: Int,
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val warehouseCode: String?,
    val payMethod: String?,
    val invoiceNumber: String?,
    val taxed: Boolean,
    val amount: BigDecimal?,
    val warehouseName: String? = null,
)

data class DocumentReportLineDto(
    val lineId: Long,
    val itemCode: String?,
    val itemName: String?,
    val barcode: String?,
    val brand: String?,
    val warehouseCode: String?,
    val unit: String?,
    val quantity: BigDecimal?,
    val price: BigDecimal?,
    val discountPercent: BigDecimal?,
    val discountAmount: BigDecimal?,
    val amount: BigDecimal?,
    val tax: BigDecimal?,
    val open: Boolean = true,
)

data class DocumentTotalsDto(val gross: BigDecimal?, val discount: BigDecimal?, val net: BigDecimal?, val tax: BigDecimal?, val total: BigDecimal?)

/** [kind]: SALE_REQUEST, SALE_ORDER, INVOICE, CREDIT_MEMO or DELIVERY. */
data class DocumentReportDto(
    val kind: String?,
    val header: DocumentReportHeaderDto,
    val lines: List<DocumentReportLineDto>?,
    val totals: DocumentTotalsDto?,
)
