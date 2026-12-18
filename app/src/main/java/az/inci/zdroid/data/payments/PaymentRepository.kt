package az.inci.zdroid.data.payments

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.InvoiceAllocation
import az.inci.zdroid.api.PaymentDetailDto
import az.inci.zdroid.api.PaymentRequest
import az.inci.zdroid.api.PaymentSummaryDto
import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.MasterDataDao
import az.inci.zdroid.data.local.OpenInvoiceEntity
import az.inci.zdroid.data.local.PaymentDao
import az.inci.zdroid.data.local.PaymentEntity
import az.inci.zdroid.data.local.PaymentInvoiceEntity
import az.inci.zdroid.data.local.PaymentKind
import az.inci.zdroid.data.local.PaymentSummaryRow
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.data.sync.Dataset
import com.google.gson.Gson
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow

/** An open invoice as the payment screen shows it. */
data class InvoiceRow(
    val invoice: OpenInvoiceEntity,
    /** Applied by other payments on the device that the downloaded open amount does not reflect yet. */
    val heldElsewhere: BigDecimal,
    /** Entered in this customer's open payment. */
    val entered: BigDecimal,
) {
    /** The most that can still be applied to it. */
    val max: BigDecimal get() = ((invoice.openAmount ?: BigDecimal.ZERO) - heldElsewhere).max(BigDecimal.ZERO)
    val left: BigDecimal get() = (max - entered).max(BigDecimal.ZERO)
}

/** Payment rules as plain functions, for tests. */
object PaymentRules {
    fun checkAmount(amount: BigDecimal?, max: BigDecimal?) {
        if (amount == null || amount.signum() <= 0) throw SalesException(SalesProblem.BadAmount)
        if (max != null && amount > max) throw SalesException(SalesProblem.OverOpen(max))
    }

    fun request(p: PaymentEntity, invoices: List<PaymentInvoiceEntity>): PaymentRequest = PaymentRequest(
        kind = p.kind.name,
        customerCode = p.customerCode,
        salesUnitCode = p.bookUnitCode ?: p.salesUnitCode,
        date = p.date,
        currency = p.currency,
        exchangeRate = p.exchangeRate,
        exchangeRateCode = p.exchangeRateCode,
        amount = if (p.kind == PaymentKind.DEPOSIT) p.amount else null,
        invoices = if (p.kind == PaymentKind.INVOICE) invoices.map {
            InvoiceAllocation(it.trxId, it.trxNo, it.trxDate, it.trxTypeId, it.openAmount, it.currency,
                it.exchangeRate, it.exchangeRateCode, it.amount)
        } else null,
    )
}

/**
 * Payments on the device. Each customer (and sales unit) has at most one open invoice payment and
 * one open deposit, as in the legacy app; entering an amount again replaces it. Saving queues them
 * for [PaymentSender] with a fixed request and Idempotency-Key.
 */
class PaymentRepository(
    private val payments: PaymentDao,
    private val master: MasterDataDao,
    private val client: ApiClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
) {
    private val gson = Gson()

    fun observeList(): Flow<List<PaymentSummaryRow>> = payments.observeSummaries()
    fun observeOpen(c: CustomerEntity): Flow<List<PaymentEntity>> = payments.observeOpen(c.code, c.salesUnitCode)
    fun observeInvoices(paymentIds: List<Long>): Flow<List<PaymentInvoiceEntity>> = payments.observeInvoices(paymentIds)
    val unsentCount: Flow<Int> = payments.observeUnsentCount()

    suspend fun customer(code: String, unit: String): CustomerEntity? = master.customer(code, unit)

    /** The customer's open invoices with what is already applied to them. */
    suspend fun invoiceRows(c: CustomerEntity, entered: Map<Long, BigDecimal>): List<InvoiceRow> {
        val downloadedAt = master.meta(Dataset.OPEN_INVOICES.name)?.updatedAt ?: 0L
        val draft = payments.draft(PaymentKind.INVOICE, c.code, c.salesUnitCode)?.id ?: 0L
        val held = payments.heldOnInvoices(downloadedAt, draft).associate { it.trxId to it.amount }
        return master.openInvoicesOf(c.code).map {
            InvoiceRow(it, held[it.trxId] ?: BigDecimal.ZERO, entered[it.trxId] ?: BigDecimal.ZERO)
        }
    }

    /** The open (draft) payment of this kind, making one if needed. Refused ones are reopened with [reopen]. */
    private suspend fun draftFor(kind: PaymentKind, c: CustomerEntity): PaymentEntity {
        payments.draft(kind, c.code, c.salesUnitCode)?.let { return it }
        val id = payments.insert(
            PaymentEntity(kind = kind, customerCode = c.code, customerName = c.name, salesUnitCode = c.salesUnitCode,
                salesUnitName = c.salesUnitName, date = today().toString(), updatedAt = clock())
        )
        return payments.payment(id)!!
    }

    /** Applies [amount] to an invoice, replacing what was entered for it before. */
    suspend fun setInvoiceAmount(c: CustomerEntity, row: InvoiceRow, amount: BigDecimal?) {
        PaymentRules.checkAmount(amount, row.max)
        val p = draftFor(PaymentKind.INVOICE, c)
        val inv = row.invoice
        payments.setInvoice(p.id, PaymentInvoiceEntity(
            paymentId = p.id, trxId = inv.trxId, trxNo = inv.trxNo, trxDate = inv.trxDate.orEmpty().take(10),
            trxTypeId = inv.trxTypeId, openAmount = inv.openAmount ?: BigDecimal.ZERO,
            currency = inv.currency ?: "AZN", exchangeRate = inv.exchangeRate ?: BigDecimal.ONE,
            exchangeRateCode = inv.exchangeRateCode ?: "STD", amount = amount!!,
        ))
        payments.update(p.copy(updatedAt = clock()))
    }

    suspend fun clearInvoice(c: CustomerEntity, trxId: Long) {
        val p = payments.draft(PaymentKind.INVOICE, c.code, c.salesUnitCode) ?: return
        payments.deleteInvoice(p.id, trxId)
    }

    /** Legacy "Ödənişi sıfırla": this customer's invoice amounts. */
    suspend fun clearInvoices(c: CustomerEntity) {
        payments.draft(PaymentKind.INVOICE, c.code, c.salesUnitCode)?.let { payments.delete(it.id) }
    }

    /** Legacy "Ödəniş et": the customer's deposit, replacing the one entered before. */
    suspend fun setDeposit(c: CustomerEntity, amount: BigDecimal?) {
        PaymentRules.checkAmount(amount, null)
        val p = draftFor(PaymentKind.DEPOSIT, c)
        payments.update(p.copy(amount = amount, updatedAt = clock()))
    }

    /** Legacy "Depoziti sıfırla", but only this customer's (legacy cleared every customer's). */
    suspend fun clearDeposit(c: CustomerEntity) {
        payments.draft(PaymentKind.DEPOSIT, c.code, c.salesUnitCode)?.let { payments.delete(it.id) }
    }

    /** The unit the customer's open payments are booked to when not the customer's (null: the customer's). */
    suspend fun bookUnit(c: CustomerEntity): String? =
        PaymentKind.entries.firstNotNullOfOrNull { payments.draft(it, c.code, c.salesUnitCode)?.bookUnitCode }

    /**
     * Queues the customer's open payments for sending, booked to [book] (code to name) when given,
     * else to the customer's unit. Returns how many were queued.
     */
    suspend fun save(c: CustomerEntity, book: Pair<String, String?>? = null): Int {
        var queued = 0
        for (kind in PaymentKind.entries) {
            val p = payments.draft(kind, c.code, c.salesUnitCode) ?: continue
            val invoices = payments.invoices(p.id)
            val empty = if (kind == PaymentKind.INVOICE) invoices.isEmpty() else (p.amount?.signum() ?: 0) <= 0
            if (empty) {
                payments.delete(p.id)
                continue
            }
            val bookCode = book?.first?.takeIf { it != c.salesUnitCode }
            val ready = p.copy(date = today().toString(), bookUnitCode = bookCode, bookUnitName = bookCode?.let { book.second })
            payments.update(ready.copy(
                status = DocStatus.READY, payload = gson.toJson(PaymentRules.request(ready, invoices)),
                idempotencyKey = UUID.randomUUID().toString(), attempts = 0, errorCode = null, errorMessage = null,
                updatedAt = clock(),
            ))
            queued++
        }
        if (queued == 0) throw SalesException(SalesProblem.Empty)
        return queued
    }

    fun canDelete(status: DocStatus, attempts: Int) =
        status == DocStatus.DRAFT || status == DocStatus.REJECTED || (status == DocStatus.READY && attempts == 0)

    suspend fun delete(id: Long) {
        val p = payments.payment(id) ?: return
        if (!canDelete(p.status, p.attempts)) throw SalesException(SalesProblem.CannotDelete)
        payments.delete(id)
    }

    /** A refused payment back to the customer's open payment, to correct it and save again. */
    suspend fun reopen(id: Long) {
        val p = payments.payment(id) ?: return
        if (p.status != DocStatus.REJECTED) throw SalesException(SalesProblem.NotEditable)
        // At most one open payment per kind and customer: a draft entered since wins.
        if (payments.draft(p.kind, p.customerCode, p.salesUnitCode) != null) {
            payments.delete(id)
            return
        }
        payments.update(p.copy(status = DocStatus.DRAFT, payload = null, idempotencyKey = null, attempts = 0, updatedAt = clock()))
    }

    suspend fun purgeSent(days: Int = 30) = payments.purgeSent(clock() - days * 24L * 3600 * 1000)

    // --- "Ödəniş məlumatları" (online) --------------------------------------------------------

    suspend fun summary(from: LocalDate, to: LocalDate): List<PaymentSummaryDto> =
        online { client.api().paymentSummary(from.toString(), to.toString()) }

    suspend fun details(from: LocalDate, to: LocalDate, customer: String, currency: String): List<PaymentDetailDto> =
        online { client.api().paymentDetails(from.toString(), to.toString(), customer, currency) }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }
}
