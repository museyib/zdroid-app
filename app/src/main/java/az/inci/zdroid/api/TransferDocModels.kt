package az.inci.zdroid.api

import java.math.BigDecimal

// Transfer status ("Transfer Statistikası"): the ERP's transfer documents of the user's own warehouse.

/** Stages of a transfer in the ERP: request (ITR) → order (IRO) → shipment (ITO). */
object TransferStageCode {
    const val REQUEST = "REQUEST"
    const val ORDER = "ORDER"
    const val SHIPMENT = "SHIPMENT"
}

/**
 * A row of `GET /transfers`.
 *
 * @param direction  IN when the user's warehouse is the target, OUT when it is the source
 * @param recStatus  2 awaiting approval, 3 approved/open
 * @param shipStatus loading status (shipments only)
 * @param itemCounts picking progress (orders only)
 */
data class TransferDocSummaryDto(
    val trxNo: String,
    val date: String?,
    val stage: String?,
    val direction: String?,
    val sourceWarehouseCode: String?,
    val sourceWarehouseName: String?,
    val targetWarehouseCode: String?,
    val targetWarehouseName: String?,
    val recStatus: Int,
    val shipStatus: String?,
    val itemCounts: ItemCountsDto?,
)

/** Lines of an order per picking state. */
data class ItemCountsDto(
    val total: Int,
    val notPicked: Int,
    val toPick: Int,
    val inProcess: Int,
    val partlyPicked: Int,
    val picked: Int,
    val cancelled: Int,
)

data class TransferHeaderDto(
    val trxNo: String,
    val stage: String?,
    val sourceWarehouseCode: String?,
    val targetWarehouseCode: String?,
    val recStatus: Int,
)

/**
 * @param quantity       open quantity of the line
 * @param pickedQuantity for a shipment, what the receiving warehouse counted
 */
data class TransferDocLineDto(
    val lineId: Long,
    val itemCode: String,
    val itemName: String?,
    val quantity: BigDecimal?,
    val pickedQuantity: BigDecimal?,
    val barcodes: List<String>?,
    /** Stock, sales and transfers of the item in the target warehouse (legacy "Giriş anbar qalığı" …). */
    val targetWarehouseQuantity: BigDecimal? = null,
    val targetWarehouseSales: BigDecimal? = null,
    val targetWarehouseTransfers: BigDecimal? = null,
)

data class TransferDetailDto(val transfer: TransferHeaderDto, val lines: List<TransferDocLineDto>?)

/** Who has an ERP document open (shared with the desktop ERP). */
data class LockStatusDto(
    val trxNo: String?,
    val locked: Boolean,
    val mine: Boolean,
    val lockedBy: String?,
    val lockedByName: String?,
    val lockedAt: String?,
)

data class PickedChange(val pickedQuantity: BigDecimal)

data class DocumentResultDto(val trxNo: String?, val status: String?)
