package az.inci.zdroid.api

import java.math.BigDecimal

// A customer's account per sales unit, what may be changed on it, and its delivery point (milestones 9 and 10).

data class CustomerAccountDto(
    val customerCode: String?,
    val customerName: String?,
    val salesUnitCode: String,
    val salesUnitName: String?,
    val openingBalance: BigDecimal?,
    val credit: BigDecimal?,
    val debit: BigDecimal?,
    val closingBalance: BigDecimal?,
    val creditLimit: BigDecimal?,
    val saleTarget: BigDecimal?,
    val paymentTarget: BigDecimal?,
)

/** [canEditCreditLimit]: the user is a credit-limit editor (legacy isChangeable). */
data class AccountReportDto(val accounts: List<CustomerAccountDto>?, val canEditCreditLimit: Boolean)

data class CreditMemoRequestDto(val trxNo: String?, val date: String?, val salesUnitCode: String?, val warehouseCode: String?, val amount: BigDecimal?)

/** Coordinates as the ERP keeps them, as text; nulls when none were recorded. */
data class CustomerLocationDto(val customerCode: String?, val latitude: String?, val longitude: String?)

data class LocationBody(val latitude: BigDecimal, val longitude: BigDecimal)

data class AmountBody(val amount: BigDecimal)

data class AccountValueDto(val customerCode: String?, val salesUnitCode: String?, val value: BigDecimal?)

/** [created] false: the invoice already had an open request, which is returned. */
data class EInvoiceRequestDto(val invoiceNo: String?, val requestNo: String?, val created: Boolean)
// --- store tools ------------------------------------------------------------------------------

data class PriceCheckBody(val barcode: String, val price: BigDecimal)

/** [message]: the ERP's explanation when the shelf price is not the list's, in Azerbaijani. */
data class PriceCheckResultDto(val matches: Boolean, val message: String?)

data class LabelDto(val barcode: String, val quantity: Int)

data class LabelPrintResultDto(val added: Int, val unknownBarcodes: List<String>?)