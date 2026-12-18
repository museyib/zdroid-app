package az.inci.zdroid.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

/** Master data kept on the device for offline work. Every table belongs to [OwnerEntity]'s user. */

@Entity(tableName = "item", indices = [Index("barcode"), Index("name")])
data class ItemEntity(
    @PrimaryKey val code: String,
    val barcode: String?,
    val name: String,
    val brand: String?,
    /** Free stock in the user's warehouse at download time. */
    val quantity: BigDecimal?,
    val notes: String?,
    val hasImage: Boolean,
)

@Entity(tableName = "item_price", primaryKeys = ["itemCode", "priceCode"])
data class ItemPriceEntity(
    val itemCode: String,
    val priceCode: String,
    val price: BigDecimal?,
    /** The largest discount allowed, in percent. */
    val discount: BigDecimal?,
)

@Entity(tableName = "barcode", primaryKeys = ["barcode", "itemCode"], indices = [Index("itemCode")])
data class BarcodeEntity(val barcode: String, val itemCode: String)

/** One row per customer and sales unit, as the API sends them. */
@Entity(tableName = "customer", primaryKeys = ["code", "salesUnitCode"], indices = [Index("name")])
data class CustomerEntity(
    val code: String,
    val salesUnitCode: String,
    val name: String,
    val salesUnitName: String?,
    val taxCode: String?,
    val priceCode: String?,
    val balance: BigDecimal?,
    val creditLimit: BigDecimal?,
)

@Entity(tableName = "open_invoice", indices = [Index("customerCode")])
data class OpenInvoiceEntity(
    @PrimaryKey val trxId: Long,
    val trxNo: String,
    val trxTypeId: Int,
    val trxDate: String?,
    val openAmount: BigDecimal?,
    val currency: String?,
    val exchangeRate: BigDecimal?,
    val exchangeRateCode: String?,
    val customerCode: String?,
)

@Entity(tableName = "warehouse")
data class WarehouseEntity(@PrimaryKey val code: String, val name: String?)

/** State of one downloaded dataset. */
@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val dataset: String,
    /** The API's ETag of what is stored, sent back as If-None-Match. */
    val etag: String?,
    /** Server time of the stored snapshot, where the API gives one (catalog). */
    val serverTime: String?,
    /** When the data last changed on the device (epoch millis). */
    val updatedAt: Long,
    /** When the server was last asked, changed or not (epoch millis). */
    val checkedAt: Long,
    val rows: Int,
)

/** The user the stored data belongs to: another user's sign-in clears it. */
@Entity(tableName = "owner")
data class OwnerEntity(@PrimaryKey val id: Int = 0, val userId: String)
