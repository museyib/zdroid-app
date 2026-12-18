package az.inci.zdroid.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow

/** Legacy "Qaimə ilə ödəniş" (against open invoices) and "Deposit" (advance, no invoice). */
enum class PaymentKind { INVOICE, DEPOSIT }

/**
 * Money collected from one customer (and sales unit). Goes through the same states as a sales
 * document ([DocStatus]): written as a DRAFT, saved READY with a fixed request and key, then SENT.
 * As in the legacy app the payment is in AZN at rate 1 (STD).
 */
@Entity(tableName = "payment", indices = [Index("status"), Index(value = ["customerCode", "salesUnitCode"])])
data class PaymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: PaymentKind,
    val customerCode: String,
    val customerName: String,
    /** The customer row's unit (SBE_BP); with the customer, the key of the open payment. */
    val salesUnitCode: String,
    val salesUnitName: String?,
    /** The day the money was received, yyyy-MM-dd. */
    val date: String,
    val currency: String = "AZN",
    val exchangeRate: BigDecimal = BigDecimal.ONE,
    val exchangeRateCode: String = "STD",
    /** Deposits only; an invoice payment is the sum of its invoices. */
    val amount: BigDecimal? = null,
    val status: DocStatus = DocStatus.DRAFT,
    val payload: String? = null,
    val idempotencyKey: String? = null,
    val attempts: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val updatedAt: Long = 0,
    val sentAt: Long? = null,
    /** The unit the payment is booked to when not the customer's (the manager's own); null: [salesUnitCode]. */
    val bookUnitCode: String? = null,
    val bookUnitName: String? = null,
)

/** Part of an invoice payment applied to one open invoice, with the device's copy of the invoice. */
@Entity(
    tableName = "payment_invoice",
    foreignKeys = [ForeignKey(entity = PaymentEntity::class, parentColumns = ["id"], childColumns = ["paymentId"],
        onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["paymentId", "trxId"], unique = true), Index("trxId")],
)
data class PaymentInvoiceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val paymentId: Long,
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

/** A payment with its total, for lists. */
data class PaymentSummaryRow(
    val id: Long,
    val kind: PaymentKind,
    val customerCode: String,
    val customerName: String,
    val salesUnitCode: String,
    val date: String,
    val status: DocStatus,
    val attempts: Int,
    val errorMessage: String?,
    val total: Double?,
)

data class InvoiceHeld(val trxId: Long, val amount: BigDecimal)

@Dao
interface PaymentDao {
    @Insert suspend fun insert(p: PaymentEntity): Long
    @Update suspend fun update(p: PaymentEntity)
    @Query("DELETE FROM payment WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM payment WHERE id = :id") suspend fun payment(id: Long): PaymentEntity?

    @Query(
        """
        SELECT * FROM payment WHERE kind = :kind AND customerCode = :customer AND salesUnitCode = :unit
          AND status = 'DRAFT' ORDER BY id LIMIT 1
        """
    )
    suspend fun draft(kind: PaymentKind, customer: String, unit: String): PaymentEntity?

    @Query(
        """
        SELECT * FROM payment WHERE customerCode = :customer AND salesUnitCode = :unit
          AND status IN ('DRAFT', 'REJECTED') ORDER BY id
        """
    )
    fun observeOpen(customer: String, unit: String): Flow<List<PaymentEntity>>

    @Insert suspend fun insertInvoice(i: PaymentInvoiceEntity): Long
    @Query("DELETE FROM payment_invoice WHERE paymentId = :paymentId AND trxId = :trxId")
    suspend fun deleteInvoice(paymentId: Long, trxId: Long)
    @Query("DELETE FROM payment_invoice WHERE paymentId = :paymentId") suspend fun deleteInvoices(paymentId: Long)
    @Query("SELECT * FROM payment_invoice WHERE paymentId = :paymentId ORDER BY trxDate, trxNo")
    suspend fun invoices(paymentId: Long): List<PaymentInvoiceEntity>
    @Query("SELECT * FROM payment_invoice WHERE paymentId IN (:paymentIds)")
    fun observeInvoices(paymentIds: List<Long>): Flow<List<PaymentInvoiceEntity>>

    @Transaction
    suspend fun setInvoice(paymentId: Long, invoice: PaymentInvoiceEntity) {
        deleteInvoice(paymentId, invoice.trxId)
        insertInvoice(invoice)
    }

    @Query(
        """
        SELECT p.id, p.kind, p.customerCode, p.customerName, p.salesUnitCode, p.date, p.status, p.attempts,
               p.errorMessage,
               CASE WHEN p.kind = 'DEPOSIT' THEN CAST(p.amount AS REAL)
                    ELSE (SELECT SUM(CAST(i.amount AS REAL)) FROM payment_invoice i WHERE i.paymentId = p.id) END AS total
        FROM payment p
        ORDER BY p.date DESC, p.id DESC
        """
    )
    fun observeSummaries(): Flow<List<PaymentSummaryRow>>

    @Query("SELECT * FROM payment WHERE status = 'READY' ORDER BY id") suspend fun ready(): List<PaymentEntity>
    @Query("SELECT COUNT(*) FROM payment WHERE status IN ('READY', 'REJECTED')") fun observeUnsentCount(): Flow<Int>

    /**
     * What other payments on the device already apply to each invoice, not yet in the downloaded
     * open amounts: payments not sent, and payments sent after the download ([downloadedAt]).
     */
    @Query(
        """
        SELECT i.trxId AS trxId, SUM(CAST(i.amount AS REAL)) AS amount
        FROM payment_invoice i JOIN payment p ON p.id = i.paymentId
        WHERE p.id != :exceptPayment AND (p.status != 'SENT' OR p.sentAt > :downloadedAt)
        GROUP BY i.trxId
        """
    )
    suspend fun heldOnInvoices(downloadedAt: Long, exceptPayment: Long): List<InvoiceHeld>

    @Query("DELETE FROM payment WHERE status = 'SENT' AND sentAt < :before") suspend fun purgeSent(before: Long)
}
