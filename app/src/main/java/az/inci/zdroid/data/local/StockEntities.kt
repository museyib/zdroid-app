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

/**
 * A stock count taken on this device (legacy "Fiziki inventarlaşma"). It goes through the
 * [DocStatus] states: counted as a DRAFT, saved READY, then SENT. Unlike a sales document, a READY
 * count can always be opened again: the upload replaces the earlier one, so sending a changed count
 * never doubles anything.
 */
@Entity(tableName = "stock_count", indices = [Index("userId"), Index("status")])
data class StockCountEntity(
    @PrimaryKey val trxNo: String,
    /** The user the count is assigned to; another user's counts are not shown or sent. */
    val userId: String,
    /** yyyy-MM-dd */
    val date: String?,
    val description: String?,
    val warehouseCode: String?,
    val blind: Boolean,
    val status: DocStatus = DocStatus.DRAFT,
    /** The JSON result, fixed on saving. */
    val payload: String? = null,
    val attempts: Int = 0,
    /** An upload was tried at least once: the ERP may hold a result, so deleting no longer gives the count back. */
    val uploadTried: Boolean = false,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val takenAt: Long = 0,
    val updatedAt: Long = 0,
    val sentAt: Long? = null,
)

@Entity(
    tableName = "stock_count_line",
    foreignKeys = [ForeignKey(entity = StockCountEntity::class, parentColumns = ["trxNo"], childColumns = ["trxNo"],
        onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["trxNo", "itemCode"], unique = true), Index(value = ["trxNo", "barcode"])],
)
data class StockCountLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trxNo: String,
    val itemCode: String,
    val itemName: String,
    val barcode: String?,
    /** What the ERP expects; null in a blind count and for items added on the device. */
    val expected: BigDecimal?,
    val counted: BigDecimal = BigDecimal.ZERO,
    /** On the count as the ERP sent it (false: added on the device, blind counts only). */
    val fromErp: Boolean = true,
    /** Last change; the most recently counted line comes first, as in legacy. */
    val updatedAt: Long = 0,
)

data class StockCountSummary(
    val trxNo: String,
    val date: String?,
    val description: String?,
    val warehouseCode: String?,
    val blind: Boolean,
    val status: DocStatus,
    val attempts: Int,
    val errorMessage: String?,
    val lineCount: Int,
    /** Lines with something counted. */
    val countedLines: Int,
)

@Dao
interface StockCountDao {
    @Insert suspend fun insert(c: StockCountEntity)
    @Update suspend fun update(c: StockCountEntity)
    @Query("DELETE FROM stock_count WHERE trxNo = :trxNo") suspend fun delete(trxNo: String)
    @Query("SELECT * FROM stock_count WHERE trxNo = :trxNo") suspend fun count(trxNo: String): StockCountEntity?
    @Query("SELECT * FROM stock_count WHERE trxNo = :trxNo") fun observeCount(trxNo: String): Flow<StockCountEntity?>

    @Insert suspend fun insertLines(lines: List<StockCountLineEntity>)
    @Insert suspend fun insertLine(line: StockCountLineEntity): Long
    @Update suspend fun updateLine(line: StockCountLineEntity)
    @Query("DELETE FROM stock_count_line WHERE id = :id") suspend fun deleteLine(id: Long)
    @Query("SELECT * FROM stock_count_line WHERE trxNo = :trxNo ORDER BY updatedAt DESC, itemName")
    suspend fun lines(trxNo: String): List<StockCountLineEntity>
    @Query("SELECT * FROM stock_count_line WHERE trxNo = :trxNo ORDER BY updatedAt DESC, itemName")
    fun observeLines(trxNo: String): Flow<List<StockCountLineEntity>>
    @Query("SELECT * FROM stock_count_line WHERE trxNo = :trxNo AND itemCode = :itemCode")
    suspend fun line(trxNo: String, itemCode: String): StockCountLineEntity?
    @Query("SELECT * FROM stock_count_line WHERE trxNo = :trxNo AND barcode = :barcode LIMIT 1")
    suspend fun lineByBarcode(trxNo: String, barcode: String): StockCountLineEntity?

    @Transaction
    suspend fun insertWithLines(c: StockCountEntity, lines: List<StockCountLineEntity>) {
        insert(c)
        insertLines(lines)
    }

    @Query(
        """
        SELECT c.trxNo, c.date, c.description, c.warehouseCode, c.blind, c.status, c.attempts, c.errorMessage,
               COUNT(l.id) AS lineCount,
               SUM(CASE WHEN CAST(l.counted AS REAL) > 0 THEN 1 ELSE 0 END) AS countedLines
        FROM stock_count c LEFT JOIN stock_count_line l ON l.trxNo = c.trxNo
        WHERE c.userId = :userId
        GROUP BY c.trxNo
        ORDER BY c.takenAt DESC
        """
    )
    fun observeSummaries(userId: String): Flow<List<StockCountSummary>>

    @Query("SELECT * FROM stock_count WHERE status = 'READY' AND userId = :userId ORDER BY takenAt")
    suspend fun ready(userId: String): List<StockCountEntity>

    @Query("SELECT COUNT(*) FROM stock_count WHERE status IN ('READY', 'REJECTED') AND userId = :userId")
    fun observeUnsentCount(userId: String): Flow<Int>

    @Query("DELETE FROM stock_count WHERE status = 'SENT' AND sentAt < :before") suspend fun purgeSent(before: Long)
}

/**
 * A request to move goods between the user's own warehouse and another one (legacy "Anbar
 * transferləri"). Same states and sending rules as a sales document: fixed request and
 * Idempotency-Key once saved, locked while the outcome of a send is unknown.
 */
@Entity(tableName = "whs_transfer", indices = [Index("status"), Index(value = ["documentNo"], unique = true)])
data class TransferEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Device id + yyyyMMddHHmmss, as the legacy app numbered transfers. */
    val documentNo: String,
    /** Local date-time of creation, yyyy-MM-ddTHH:mm:ss. */
    val date: String,
    val fromWarehouse: String,
    val toWarehouse: String,
    val status: DocStatus = DocStatus.DRAFT,
    val payload: String? = null,
    val idempotencyKey: String? = null,
    val attempts: Int = 0,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val updatedAt: Long = 0,
    val sentAt: Long? = null,
)

@Entity(
    tableName = "whs_transfer_line",
    foreignKeys = [ForeignKey(entity = TransferEntity::class, parentColumns = ["id"], childColumns = ["transferId"],
        onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["transferId", "itemCode"], unique = true), Index("itemCode")],
)
data class TransferLineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transferId: Long,
    val itemCode: String,
    val itemName: String,
    val quantity: BigDecimal,
)

data class TransferSummary(
    val id: Long,
    val documentNo: String,
    val date: String,
    val fromWarehouse: String,
    val toWarehouse: String,
    val status: DocStatus,
    val attempts: Int,
    val errorMessage: String?,
    val lineCount: Int,
    val quantity: Double?,
)

@Dao
interface TransferDao {
    @Insert suspend fun insert(t: TransferEntity): Long
    @Update suspend fun update(t: TransferEntity)
    @Query("DELETE FROM whs_transfer WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM whs_transfer WHERE id = :id") suspend fun transfer(id: Long): TransferEntity?
    @Query("SELECT * FROM whs_transfer WHERE id = :id") fun observeTransfer(id: Long): Flow<TransferEntity?>
    @Query("SELECT COUNT(*) FROM whs_transfer WHERE documentNo = :no") suspend fun countNo(no: String): Int

    /** The open transfer of a warehouse pair: legacy kept one per pair. */
    @Query(
        """
        SELECT * FROM whs_transfer WHERE status = 'DRAFT'
          AND fromWarehouse = :from COLLATE NOCASE AND toWarehouse = :to COLLATE NOCASE
        ORDER BY id LIMIT 1
        """
    )
    suspend fun draft(from: String, to: String): TransferEntity?

    @Insert suspend fun insertLine(l: TransferLineEntity): Long
    @Update suspend fun updateLine(l: TransferLineEntity)
    @Query("DELETE FROM whs_transfer_line WHERE id = :id") suspend fun deleteLine(id: Long)
    @Query("SELECT * FROM whs_transfer_line WHERE transferId = :transferId ORDER BY id")
    suspend fun lines(transferId: Long): List<TransferLineEntity>
    @Query("SELECT * FROM whs_transfer_line WHERE transferId = :transferId ORDER BY id")
    fun observeLines(transferId: Long): Flow<List<TransferLineEntity>>

    @Query(
        """
        SELECT t.id, t.documentNo, t.date, t.fromWarehouse, t.toWarehouse, t.status, t.attempts, t.errorMessage,
               COUNT(l.id) AS lineCount, SUM(CAST(l.quantity AS REAL)) AS quantity
        FROM whs_transfer t LEFT JOIN whs_transfer_line l ON l.transferId = t.id
        GROUP BY t.id
        ORDER BY t.date DESC, t.id DESC
        """
    )
    fun observeSummaries(): Flow<List<TransferSummary>>

    @Query("SELECT * FROM whs_transfer WHERE status = 'READY' ORDER BY date, id") suspend fun ready(): List<TransferEntity>
    @Query("SELECT COUNT(*) FROM whs_transfer WHERE status IN ('READY', 'REJECTED')") fun observeUnsentCount(): Flow<Int>

    /**
     * Quantities that transfers on this device not yet accepted by the ERP take out of [warehouse].
     * A transfer request moves no stock once accepted (the ERP ships it later), so sent ones don't count.
     */
    @Query(
        """
        SELECT l.itemCode AS itemCode, SUM(CAST(l.quantity AS REAL)) AS quantity
        FROM whs_transfer_line l JOIN whs_transfer t ON t.id = l.transferId
        WHERE t.fromWarehouse = :warehouse COLLATE NOCASE AND t.status != 'SENT' AND t.id != :exceptTransfer
        GROUP BY l.itemCode
        """
    )
    suspend fun heldOut(warehouse: String, exceptTransfer: Long): List<ItemQty>

    @Query("DELETE FROM whs_transfer WHERE status = 'SENT' AND sentAt < :before") suspend fun purgeSent(before: Long)
}
