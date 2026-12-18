package az.inci.zdroid.api

import java.math.BigDecimal

/** Master data downloads of zdroid-api (milestone 2), field names as the API sends them. */

data class CatalogDto(
    val warehouse: String?,
    /** Server time of this snapshot. */
    val syncedAt: String?,
    val priceCodes: List<String>?,
    val items: List<CatalogItemDto>?,
)

data class CatalogItemDto(
    val code: String,
    val barcode: String?,
    val name: String?,
    val brand: String?,
    /** Free stock in the user's warehouse. */
    val quantity: BigDecimal?,
    val notes: String?,
    val hasImage: Boolean,
    val prices: List<PriceDto>?,
)

data class PriceDto(val priceCode: String, val price: BigDecimal?, val discount: BigDecimal?)

data class BarcodeDto(val itemCode: String, val barcode: String)

data class CustomerDto(
    val code: String,
    val name: String?,
    val salesUnitCode: String?,
    val salesUnitName: String?,
    val taxCode: String?,
    val priceCode: String?,
    val balance: BigDecimal?,
    val creditLimit: BigDecimal?,
)

data class OpenInvoiceDto(
    val trxId: Long,
    val trxNo: String,
    val trxTypeId: Int,
    val trxDate: String?,
    val openAmount: BigDecimal?,
    val currency: String?,
    val exchangeRate: BigDecimal?,
    val exchangeRateCode: String?,
    val customerCode: String?,
)

data class WarehouseDto(val code: String, val name: String?)
