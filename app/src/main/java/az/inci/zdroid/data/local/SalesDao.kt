package az.inci.zdroid.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow

/** A document with its amount, for lists. */
data class SalesDocSummary(
    val id: Long,
    val type: SalesDocType,
    val documentNo: String,
    val date: String,
    val customerName: String?,
    val payMethod: String?,
    val taxCode: String,
    val status: DocStatus,
    val attempts: Int,
    val errorMessage: String?,
    val resultType: SalesDocType?,
    val lineCount: Int,
    /** Sum of quantity × price × (100 − discount) / 100, as the legacy list showed. */
    val amount: Double?,
)

/** Quantity of an item held by documents the catalog's stock does not yet reflect. */
data class ItemQty(val itemCode: String, val quantity: BigDecimal)

@Dao
interface SalesDao {

    @Insert suspend fun insertDoc(doc: SalesDocEntity): Long
    @Update suspend fun updateDoc(doc: SalesDocEntity)
    @Query("DELETE FROM sales_doc WHERE id = :id") suspend fun deleteDoc(id: Long)

    @Insert suspend fun insertLine(line: SalesLineEntity): Long
    @Insert suspend fun insertLines(lines: List<SalesLineEntity>)
    @Update suspend fun updateLine(line: SalesLineEntity)
    @Query("DELETE FROM sales_line WHERE id = :id") suspend fun deleteLine(id: Long)
    @Query("DELETE FROM sales_line WHERE docId = :docId") suspend fun deleteLines(docId: Long)

    @Query("SELECT * FROM sales_doc WHERE id = :id") suspend fun doc(id: Long): SalesDocEntity?
    @Query("SELECT * FROM sales_doc WHERE id = :id") fun observeDoc(id: Long): Flow<SalesDocEntity?>
    @Query("SELECT * FROM sales_line WHERE docId = :docId ORDER BY id") suspend fun lines(docId: Long): List<SalesLineEntity>
    @Query("SELECT * FROM sales_line WHERE docId = :docId ORDER BY id") fun observeLines(docId: Long): Flow<List<SalesLineEntity>>
    @Query("SELECT COUNT(*) FROM sales_doc WHERE documentNo = :no") suspend fun countNo(no: String): Int

    @Query(
        """
        SELECT d.id, d.type, d.documentNo, d.date, d.customerName, d.payMethod, d.taxCode, d.status,
               d.attempts, d.errorMessage, d.resultType,
               COUNT(l.id) AS lineCount,
               SUM(CAST(l.quantity AS REAL) * CAST(l.price AS REAL) * (100 - CAST(l.discount AS REAL)) / 100) AS amount
        FROM sales_doc d LEFT JOIN sales_line l ON l.docId = d.id
        WHERE d.type IN (:types)
        GROUP BY d.id
        ORDER BY d.date DESC, d.id DESC
        """
    )
    fun observeSummaries(types: List<SalesDocType>): Flow<List<SalesDocSummary>>

    @Query("SELECT * FROM sales_doc WHERE status = 'READY' ORDER BY date, id")
    suspend fun ready(): List<SalesDocEntity>

    @Query("SELECT COUNT(*) FROM sales_doc WHERE status IN ('READY', 'REJECTED')")
    fun observeUnsentCount(): Flow<Int>

    /**
     * Van-sale quantities not yet in the downloaded stock: documents not sent, and documents sent
     * after the catalog was downloaded ([catalogAt], epoch millis).
     */
    @Query(
        """
        SELECT l.itemCode AS itemCode, SUM(CAST(l.quantity AS REAL)) AS quantity
        FROM sales_line l JOIN sales_doc d ON d.id = l.docId
        WHERE d.type IN ('SALE', 'SALE_OVER_DISCOUNT') AND d.id != :exceptDoc
          AND (d.status != 'SENT' OR d.sentAt > :catalogAt)
        GROUP BY l.itemCode
        """
    )
    suspend fun heldVanQuantities(catalogAt: Long, exceptDoc: Long): List<ItemQty>

    /** Return lines already written on this device for an invoice line, in other documents not yet sent. */
    @Query(
        """
        SELECT COUNT(*) FROM sales_line l JOIN sales_doc d ON d.id = l.docId
        WHERE l.prevTrxId = :prevTrxId AND d.id != :exceptDoc AND d.status != 'SENT'
        """
    )
    suspend fun returnsOf(prevTrxId: Long, exceptDoc: Long): Int

    /** Sent documents are kept a while for the user to look back, then dropped. */
    @Query("DELETE FROM sales_doc WHERE status = 'SENT' AND sentAt < :before")
    suspend fun purgeSent(before: Long)

    @Transaction
    suspend fun replaceLines(docId: Long, lines: List<SalesLineEntity>) {
        deleteLines(docId)
        insertLines(lines)
    }
}
