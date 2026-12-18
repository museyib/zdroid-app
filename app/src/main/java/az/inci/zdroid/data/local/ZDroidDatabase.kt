package az.inci.zdroid.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import az.inci.zdroid.data.payments.PaymentOutbox
import az.inci.zdroid.data.sales.Outbox
import java.math.BigDecimal

/** Amounts and quantities are stored as text, so no precision is lost. */
class Converters {
    @TypeConverter fun fromDecimal(v: BigDecimal?): String? = v?.toPlainString()
    @TypeConverter fun toDecimal(v: String?): BigDecimal? = v?.let(::BigDecimal)
}

@Database(
    entities = [
        ItemEntity::class, ItemPriceEntity::class, BarcodeEntity::class, CustomerEntity::class,
        OpenInvoiceEntity::class, WarehouseEntity::class, SyncMetaEntity::class, OwnerEntity::class,
        SalesDocEntity::class, SalesLineEntity::class, PaymentEntity::class, PaymentInvoiceEntity::class,
        StockCountEntity::class, StockCountLineEntity::class, TransferEntity::class, TransferLineEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class ZDroidDatabase : RoomDatabase() {
    abstract fun masterData(): MasterDataDao
    abstract fun sales(): SalesDao
    abstract fun payments(): PaymentDao
    abstract fun stockCounts(): StockCountDao
    abstract fun transfers(): TransferDao

    companion object {
        /**
         * Unsent documents live here, so every schema change needs a migration (schemas are kept
         * in app/schemas). There is deliberately no destructive fallback: a missing migration must
         * fail in testing, not wipe a user's documents.
         */
        fun create(context: Context): ZDroidDatabase =
            Room.databaseBuilder(context, ZDroidDatabase::class.java, "zdroid.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()

        /** Version 5: the unit a document or payment is booked to, when not the customer's. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_4_5_SQL.forEach(db::execSQL)
            }
        }

        internal val MIGRATION_4_5_SQL = listOf(
            "ALTER TABLE `sales_doc` ADD COLUMN `bookUnitCode` TEXT",
            "ALTER TABLE `sales_doc` ADD COLUMN `bookUnitName` TEXT",
            "ALTER TABLE `payment` ADD COLUMN `bookUnitCode` TEXT",
            "ALTER TABLE `payment` ADD COLUMN `bookUnitName` TEXT",
        )

        /** Version 4: stock counts and warehouse transfers. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_3_4_SQL.forEach(db::execSQL)
            }
        }

        // Copied from app/schemas/.../4.json
        internal val MIGRATION_3_4_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `stock_count` (`trxNo` TEXT NOT NULL, `userId` TEXT NOT NULL, `date` TEXT, `description` TEXT, `warehouseCode` TEXT, `blind` INTEGER NOT NULL, `status` TEXT NOT NULL, `payload` TEXT, `attempts` INTEGER NOT NULL, `uploadTried` INTEGER NOT NULL, `errorCode` TEXT, `errorMessage` TEXT, `takenAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `sentAt` INTEGER, PRIMARY KEY(`trxNo`))",
            "CREATE INDEX IF NOT EXISTS `index_stock_count_userId` ON `stock_count` (`userId`)",
            "CREATE INDEX IF NOT EXISTS `index_stock_count_status` ON `stock_count` (`status`)",
            "CREATE TABLE IF NOT EXISTS `stock_count_line` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trxNo` TEXT NOT NULL, `itemCode` TEXT NOT NULL, `itemName` TEXT NOT NULL, `barcode` TEXT, `expected` TEXT, `counted` TEXT NOT NULL, `fromErp` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, FOREIGN KEY(`trxNo`) REFERENCES `stock_count`(`trxNo`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_stock_count_line_trxNo_itemCode` ON `stock_count_line` (`trxNo`, `itemCode`)",
            "CREATE INDEX IF NOT EXISTS `index_stock_count_line_trxNo_barcode` ON `stock_count_line` (`trxNo`, `barcode`)",
            "CREATE TABLE IF NOT EXISTS `whs_transfer` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `documentNo` TEXT NOT NULL, `date` TEXT NOT NULL, `fromWarehouse` TEXT NOT NULL, `toWarehouse` TEXT NOT NULL, `status` TEXT NOT NULL, `payload` TEXT, `idempotencyKey` TEXT, `attempts` INTEGER NOT NULL, `errorCode` TEXT, `errorMessage` TEXT, `updatedAt` INTEGER NOT NULL, `sentAt` INTEGER)",
            "CREATE INDEX IF NOT EXISTS `index_whs_transfer_status` ON `whs_transfer` (`status`)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_whs_transfer_documentNo` ON `whs_transfer` (`documentNo`)",
            "CREATE TABLE IF NOT EXISTS `whs_transfer_line` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `transferId` INTEGER NOT NULL, `itemCode` TEXT NOT NULL, `itemName` TEXT NOT NULL, `quantity` TEXT NOT NULL, FOREIGN KEY(`transferId`) REFERENCES `whs_transfer`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_whs_transfer_line_transferId_itemCode` ON `whs_transfer_line` (`transferId`, `itemCode`)",
            "CREATE INDEX IF NOT EXISTS `index_whs_transfer_line_itemCode` ON `whs_transfer_line` (`itemCode`)",
        )

        /** Version 2: sales documents. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_1_2_SQL.forEach(db::execSQL)
            }
        }

        /** Version 3: payments. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_2_3_SQL.forEach(db::execSQL)
            }
        }

        // Copied from app/schemas/.../3.json
        internal val MIGRATION_2_3_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `payment` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `customerCode` TEXT NOT NULL, `customerName` TEXT NOT NULL, `salesUnitCode` TEXT NOT NULL, `salesUnitName` TEXT, `date` TEXT NOT NULL, `currency` TEXT NOT NULL, `exchangeRate` TEXT NOT NULL, `exchangeRateCode` TEXT NOT NULL, `amount` TEXT, `status` TEXT NOT NULL, `payload` TEXT, `idempotencyKey` TEXT, `attempts` INTEGER NOT NULL, `errorCode` TEXT, `errorMessage` TEXT, `updatedAt` INTEGER NOT NULL, `sentAt` INTEGER)",
            "CREATE INDEX IF NOT EXISTS `index_payment_status` ON `payment` (`status`)",
            "CREATE INDEX IF NOT EXISTS `index_payment_customerCode_salesUnitCode` ON `payment` (`customerCode`, `salesUnitCode`)",
            "CREATE TABLE IF NOT EXISTS `payment_invoice` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `paymentId` INTEGER NOT NULL, `trxId` INTEGER NOT NULL, `trxNo` TEXT NOT NULL, `trxDate` TEXT NOT NULL, `trxTypeId` INTEGER NOT NULL, `openAmount` TEXT NOT NULL, `currency` TEXT NOT NULL, `exchangeRate` TEXT NOT NULL, `exchangeRateCode` TEXT NOT NULL, `amount` TEXT NOT NULL, FOREIGN KEY(`paymentId`) REFERENCES `payment`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_payment_invoice_paymentId_trxId` ON `payment_invoice` (`paymentId`, `trxId`)",
            "CREATE INDEX IF NOT EXISTS `index_payment_invoice_trxId` ON `payment_invoice` (`trxId`)",
        )

        // Copied from app/schemas/.../2.json (Room checks the result against it on opening).
        internal val MIGRATION_1_2_SQL = listOf(
            "CREATE TABLE IF NOT EXISTS `sales_doc` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` TEXT NOT NULL, `documentNo` TEXT NOT NULL, `date` TEXT NOT NULL, `customerCode` TEXT, `customerName` TEXT, `salesUnitCode` TEXT, `salesUnitName` TEXT, `warehouseCode` TEXT, `note` TEXT, `payMethod` TEXT, `taxCode` TEXT NOT NULL, `status` TEXT NOT NULL, `payload` TEXT, `idempotencyKey` TEXT, `attempts` INTEGER NOT NULL, `errorCode` TEXT, `errorMessage` TEXT, `resultType` TEXT, `overDiscountItems` TEXT, `updatedAt` INTEGER NOT NULL, `sentAt` INTEGER)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_sales_doc_documentNo` ON `sales_doc` (`documentNo`)",
            "CREATE INDEX IF NOT EXISTS `index_sales_doc_status` ON `sales_doc` (`status`)",
            "CREATE TABLE IF NOT EXISTS `sales_line` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `docId` INTEGER NOT NULL, `itemCode` TEXT NOT NULL, `itemName` TEXT NOT NULL, `quantity` TEXT NOT NULL, `price` TEXT NOT NULL, `discount` TEXT NOT NULL, `maxDiscount` TEXT, `prevTrxId` INTEGER, `prevTrxNo` TEXT, FOREIGN KEY(`docId`) REFERENCES `sales_doc`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_sales_line_docId` ON `sales_line` (`docId`)",
            "CREATE INDEX IF NOT EXISTS `index_sales_line_prevTrxId` ON `sales_line` (`prevTrxId`)",
        )
    }
}

class RoomOutbox(private val dao: SalesDao) : Outbox {
    override suspend fun ready() = dao.ready()
    override suspend fun update(doc: SalesDocEntity) = dao.updateDoc(doc)
}

class RoomPaymentOutbox(private val dao: PaymentDao) : PaymentOutbox {
    override suspend fun ready() = dao.ready()
    override suspend fun update(p: PaymentEntity) = dao.update(p)
}
