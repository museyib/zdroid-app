package az.inci.zdroid.api

import java.math.BigDecimal

/** POST /api/v1/sales-documents body. Field names as the API expects them. */
data class SalesDocumentRequest(
    val type: String,
    val documentNo: String,
    /** Local date-time, yyyy-MM-ddTHH:mm:ss. */
    val date: String,
    val customerCode: String,
    val salesUnitCode: String,
    val warehouseCode: String,
    val note: String?,
    val payMethod: String?,
    val taxCode: String,
    val lines: List<SalesDocumentLine>,
)

data class SalesDocumentLine(
    val itemCode: String,
    val quantity: BigDecimal,
    val price: BigDecimal,
    val discount: BigDecimal,
    val prevTrxId: Long?,
    val prevTrxNo: String?,
)

data class SalesDocumentResult(
    val documentNo: String?,
    val type: String?,
    val status: String?,
    val overDiscountItems: List<String>?,
)

/** A past sale a return can refer to; [quantityTotal] is the running total up to this sale. */
data class ReturnableSaleDto(
    val trxNo: String,
    val trxId: Long,
    val date: String?,
    val quantity: BigDecimal,
    val price: BigDecimal?,
    val discount: BigDecimal?,
    val salesUnitCode: String?,
    val quantityTotal: BigDecimal,
)

data class SyncStatusDto(val pricesChanged: Boolean, val stockAdjusted: Boolean, val reloadRequired: Boolean)

/** POST /api/v1/sales-levels body, at most 500 codes. */
data class SalesLevelRequest(val itemCodes: List<String>)

/** Brend, Çeşid, Qeyri Çeşid. */
enum class SalesLevel { BRAND, ASSORTMENT, NON_ASSORTMENT }

/**
 * What an item's level is judged by. [low] null: it has no level. [high] null: it is never BRAND (Alınma).
 * [atLow]: the level exactly at [low], null when not decided.
 */
data class LevelLimitsDto(
    val itemCode: String,
    val unitCost: BigDecimal?,
    val low: BigDecimal?,
    val high: BigDecimal?,
    val atLow: SalesLevel?,
)
