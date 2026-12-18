package az.inci.zdroid.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface MasterDataDao {

    // --- replacing a dataset (one transaction each) --------------------------------------------

    @Query("DELETE FROM item") suspend fun deleteItems()
    @Query("DELETE FROM item_price") suspend fun deletePrices()
    @Query("DELETE FROM barcode") suspend fun deleteBarcodes()
    @Query("DELETE FROM customer") suspend fun deleteCustomers()
    @Query("DELETE FROM open_invoice") suspend fun deleteOpenInvoices()
    @Query("DELETE FROM warehouse") suspend fun deleteWarehouses()
    @Query("DELETE FROM sync_meta") suspend fun deleteMeta()
    @Query("DELETE FROM owner") suspend fun deleteOwner()

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertItems(rows: List<ItemEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertPrices(rows: List<ItemPriceEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertBarcodes(rows: List<BarcodeEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertCustomers(rows: List<CustomerEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertOpenInvoices(rows: List<OpenInvoiceEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertWarehouses(rows: List<WarehouseEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertMeta(meta: SyncMetaEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun setOwner(owner: OwnerEntity)

    @Transaction
    suspend fun replaceCatalog(items: List<ItemEntity>, prices: List<ItemPriceEntity>, meta: SyncMetaEntity) {
        deletePrices()
        deleteItems()
        insertItems(items)
        insertPrices(prices)
        upsertMeta(meta)
    }

    @Transaction
    suspend fun replaceBarcodes(rows: List<BarcodeEntity>, meta: SyncMetaEntity) {
        deleteBarcodes(); insertBarcodes(rows); upsertMeta(meta)
    }

    @Transaction
    suspend fun replaceCustomers(rows: List<CustomerEntity>, meta: SyncMetaEntity) {
        deleteCustomers(); insertCustomers(rows); upsertMeta(meta)
    }

    @Transaction
    suspend fun replaceOpenInvoices(rows: List<OpenInvoiceEntity>, meta: SyncMetaEntity) {
        deleteOpenInvoices(); insertOpenInvoices(rows); upsertMeta(meta)
    }

    @Transaction
    suspend fun replaceWarehouses(rows: List<WarehouseEntity>, meta: SyncMetaEntity) {
        deleteWarehouses(); insertWarehouses(rows); upsertMeta(meta)
    }

    @Transaction
    suspend fun clearAll(newOwner: String) {
        deletePrices(); deleteItems(); deleteBarcodes(); deleteCustomers()
        deleteOpenInvoices(); deleteWarehouses(); deleteMeta(); deleteOwner()
        setOwner(OwnerEntity(userId = newOwner))
    }

    // --- sync state ------------------------------------------------------------------------------

    @Query("SELECT userId FROM owner WHERE id = 0") suspend fun owner(): String?
    @Query("SELECT * FROM sync_meta WHERE dataset = :dataset") suspend fun meta(dataset: String): SyncMetaEntity?
    @Query("UPDATE sync_meta SET checkedAt = :at WHERE dataset = :dataset") suspend fun markChecked(dataset: String, at: Long)
    @Query("SELECT * FROM sync_meta ORDER BY dataset") fun observeMeta(): Flow<List<SyncMetaEntity>>

    // --- lookups for the screens -----------------------------------------------------------------

    /** The item a scanned code stands for: an extra barcode, the item's main barcode, or its code. */
    @Query(
        """
        SELECT * FROM item WHERE code IN (SELECT itemCode FROM barcode WHERE barcode = :code)
        UNION SELECT * FROM item WHERE barcode = :code
        UNION SELECT * FROM item WHERE code = :code COLLATE NOCASE
        LIMIT 1
        """
    )
    suspend fun itemByScan(code: String): ItemEntity?

    /**
     * Items whose name, code or brand contains [text], or that [text] is a barcode of (legacy GoodsActivity search).
     * [sort] is an [az.inci.zdroid.data.ItemSort] name; stock sorts highest first, as legacy "Saya görə" did.
     */
    @Query(
        """
        SELECT * FROM item
        WHERE (:text = '' OR name LIKE '%' || :text || '%' OR code LIKE '%' || :text || '%' OR brand LIKE '%' || :text || '%'
           OR barcode = :text OR code IN (SELECT itemCode FROM barcode WHERE barcode = :text))
          AND (:inStockOnly = 0 OR CAST(quantity AS REAL) > 0)
        ORDER BY
           CASE WHEN :sort = 'CODE' AND :reverse = 0 THEN code END ASC,
           CASE WHEN :sort = 'CODE' AND :reverse = 1 THEN code END DESC,
           CASE WHEN :sort = 'STOCK' AND :reverse = 0 THEN CAST(quantity AS REAL) END DESC,
           CASE WHEN :sort = 'STOCK' AND :reverse = 1 THEN CAST(quantity AS REAL) END ASC,
           CASE WHEN :sort = 'NAME' AND :reverse = 1 THEN name END DESC,
           name ASC
        LIMIT :limit
        """
    )
    suspend fun searchItems(text: String, sort: String = "NAME", reverse: Boolean = false, inStockOnly: Boolean = false, limit: Int = 200): List<ItemEntity>

    @Query("SELECT * FROM item_price WHERE priceCode = :priceCode AND itemCode IN (:itemCodes)")
    suspend fun pricesOf(itemCodes: List<String>, priceCode: String): List<ItemPriceEntity>

    @Query("SELECT * FROM item_price WHERE itemCode = :itemCode ORDER BY priceCode")
    suspend fun prices(itemCode: String): List<ItemPriceEntity>

    @Query("SELECT barcode FROM barcode WHERE itemCode = :itemCode ORDER BY barcode")
    suspend fun barcodesOf(itemCode: String): List<String>

    @Query(
        """
        SELECT * FROM customer
        WHERE (name LIKE '%' || :text || '%' OR code LIKE :text || '%')
          AND (:unit IS NULL OR salesUnitCode = :unit)
        ORDER BY name, salesUnitCode LIMIT :limit
        """
    )
    suspend fun searchCustomers(text: String, unit: String? = null, limit: Int = 300): List<CustomerEntity>

    /** The sales units the device's customers belong to: the user's units and their subunits that have customers. */
    @Query("SELECT salesUnitCode AS code, MAX(salesUnitName) AS name FROM customer GROUP BY salesUnitCode ORDER BY name, code")
    suspend fun customerSalesUnits(): List<SalesUnitRow>

    @Query("SELECT * FROM open_invoice WHERE customerCode = :customerCode ORDER BY trxDate, trxNo")
    suspend fun openInvoicesOf(customerCode: String): List<OpenInvoiceEntity>

    @Query("SELECT * FROM item WHERE code = :code") suspend fun item(code: String): ItemEntity?

    @Query("SELECT * FROM item_price WHERE itemCode = :itemCode AND priceCode = :priceCode")
    suspend fun price(itemCode: String, priceCode: String): ItemPriceEntity?

    @Query("SELECT * FROM customer WHERE code = :code AND salesUnitCode = :salesUnitCode")
    suspend fun customer(code: String, salesUnitCode: String): CustomerEntity?

    @Query("SELECT * FROM warehouse ORDER BY code") suspend fun warehouses(): List<WarehouseEntity>
}

data class SalesUnitRow(val code: String, val name: String?)
