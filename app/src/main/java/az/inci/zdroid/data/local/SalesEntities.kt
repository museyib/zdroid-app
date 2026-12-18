package az.inci.zdroid.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

/** Kinds of sales document made on the device, as the API names them. */
enum class SalesDocType { ORDER, SALE, RETURN, SALE_OVER_DISCOUNT }

/**
 * Where a document is on its way to the ERP.
 * - DRAFT: being written; freely changed.
 * - READY: saved and queued. Its request ([SalesDocEntity.payload]) and Idempotency-Key are fixed,
 *   so a retry can never create a second document. Changeable only while no sending was tried.
 * - SENT: the ERP accepted it.
 * - REJECTED: the API or the ERP refused it ([SalesDocEntity.errorMessage]); it can be corrected
 *   and saved again, which gives it a new key.
 */
enum class DocStatus { DRAFT, READY, SENT, REJECTED }

@Entity(
    tableName = "sales_doc",
    indices = [Index(value = ["documentNo"], unique = true), Index("status")],
)
data class SalesDocEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: SalesDocType,
    /** Device id + yyyyMMddHHmmss, as the legacy app numbered documents (SYSTEM_NO in the ERP). */
    val documentNo: String,
    /** Local date-time of creation, ISO yyyy-MM-ddTHH:mm:ss. */
    val date: String,
    val customerCode: String? = null,
    val customerName: String? = null,
    /** The customer row's unit (SBE_BP): its balance, credit limit and price list. */
    val salesUnitCode: String? = null,
    val salesUnitName: String? = null,
    val warehouseCode: String? = null,
    /**
     * The unit the document is booked to when not the customer's: the manager's own unit (legacy's
     * sales-unit spinner). Null books it to [salesUnitCode]. Cleared when the customer changes.
     */
    val bookUnitCode: String? = null,
    val bookUnitName: String? = null,
    val note: String? = null,
    /** CSH or BANK, chosen on saving. */
    val payMethod: String? = null,
    /** V18 when "ƏDV-li" is ticked, otherwise V0. */
    val taxCode: String = "V0",
    val status: DocStatus = DocStatus.DRAFT,
    /** The JSON request, fixed on saving and sent unchanged on every retry. */
    val payload: String? = null,
    val idempotencyKey: String? = null,
    /** Sending tries since the last save; a try with an unknown outcome locks the document. */
    val attempts: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    /** The type the ERP created (a van sale may become SALE_OVER_DISCOUNT). */
    val resultType: SalesDocType? = null,
    /** Items the server found above the allowed discount, comma separated. */
    val overDiscountItems: String? = null,
    val updatedAt: Long = 0,
    val sentAt: Long? = null,
)

@Entity(
    tableName = "sales_line",
    foreignKeys = [ForeignKey(
        entity = SalesDocEntity::class, parentColumns = ["id"], childColumns = ["docId"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index("docId"), Index("prevTrxId")],
)
data class SalesLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val docId: Long,
    val itemCode: String,
    val itemName: String,
    val quantity: BigDecimal,
    /** Unit price before discount. */
    val price: BigDecimal,
    /** Line discount in percent. */
    val discount: BigDecimal,
    /** The price list's maximum discount when the line was added, for the warning. */
    val maxDiscount: BigDecimal? = null,
    /** Returns: the sales invoice line and invoice being returned. */
    val prevTrxId: Long? = null,
    val prevTrxNo: String? = null,
)

/** The unit a document is booked to: the chosen one, else the customer's. */
val SalesDocEntity.bookedUnitCode: String? get() = bookUnitCode ?: salesUnitCode
val SalesDocEntity.bookedUnitName: String? get() = if (bookUnitCode != null) bookUnitName else salesUnitName
