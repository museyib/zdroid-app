package az.inci.zdroid.api

import java.math.BigDecimal

/** Stock counts and warehouse transfers of zdroid-api (milestone 5), field names as the API sends them. */

/** NOT_STARTED, IN_PROGRESS (taken by a device) or CLOSED (the ERP has moved on). */
data class StockCountSummaryDto(
    val trxNo: String,
    val date: String?,
    val description: String?,
    val warehouseCode: String?,
    /** The counter must not see the quantities the ERP expects. */
    val blind: Boolean,
    val status: String?,
)

data class StockCountDto(
    val trxNo: String,
    val date: String?,
    val description: String?,
    val warehouseCode: String?,
    val blind: Boolean,
    val status: String?,
    val lines: List<StockCountLineDto>?,
)

data class StockCountLineDto(
    val itemCode: String,
    val itemName: String?,
    val barcode: String?,
    /** What the ERP has on stock; null for a blind count. */
    val expectedQuantity: BigDecimal?,
    /** Quantity already posted for the item in the ERP. */
    val countedQuantity: BigDecimal?,
)

data class CountStatusDto(val status: String?)

/** PUT /stock-counts/{trxNo}/result: replaces whatever was uploaded for the count before. */
data class StockCountResultRequest(val lines: List<CountedItem>)

data class CountedItem(val itemCode: String, val quantity: BigDecimal)

data class StockCountResultDto(val trxNo: String?, val lineCount: Int?, val status: String?)

/** POST /warehouse-transfers: one warehouse pair, one side being the user's own warehouse. */
data class WarehouseTransferRequest(
    val fromWarehouse: String,
    val toWarehouse: String,
    val lines: List<TransferLine>,
)

data class TransferLine(val itemCode: String, val quantity: BigDecimal)

data class WarehouseTransferResult(val fromWarehouse: String?, val toWarehouse: String?, val lineCount: Int?, val status: String?)

/** Legacy "Anbar dəyəri": the value of goods the user's warehouse may hold, and how much is still free. */
data class AmountLimitDto(val warehouseCode: String?, val maxAmount: BigDecimal?, val remainingAmount: BigDecimal?)

/** Free stock of an item in a warehouse. */
data class StockLineDto(val warehouseCode: String?, val itemCode: String, val itemName: String?, val quantity: BigDecimal?)

data class WarehouseStockDto(val warehouseCode: String?, val warehouseName: String?, val quantity: BigDecimal?)
