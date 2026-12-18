package az.inci.zdroid.api

import java.math.BigDecimal

/** POST /api/v1/payments body: an invoice payment gives [invoices] and no [amount]; a deposit the reverse. */
data class PaymentRequest(
    val kind: String,
    val customerCode: String,
    val salesUnitCode: String,
    /** yyyy-MM-dd */
    val date: String,
    val currency: String,
    val exchangeRate: BigDecimal,
    val exchangeRateCode: String,
    val amount: BigDecimal?,
    val invoices: List<InvoiceAllocation>?,
)

/** The device's copy of the open invoice, and the amount of the payment applied to it. */
data class InvoiceAllocation(
    val trxId: Long,
    val trxNo: String,
    val trxDate: String,
    val trxTypeId: Int,
    val openAmount: BigDecimal,
    val currency: String,
    val exchangeRate: BigDecimal,
    val exchangeRateCode: String,
    val amount: BigDecimal,
)

data class PaymentResult(val kind: String?, val customerCode: String?, val amount: BigDecimal?, val currency: String?, val status: String?)

/** "Ödəniş məlumatları": what the user collected per customer, kind and currency. */
data class PaymentSummaryDto(
    val customerCode: String,
    val customerName: String?,
    val kind: String?,
    val amount: BigDecimal?,
    val currency: String,
)

data class PaymentDetailDto(
    val kind: String?,
    val amount: BigDecimal?,
    val currency: String?,
    val receivedAt: String?,
    /** The ERP cash document created for the payment. */
    val cashDocumentNo: String?,
)
