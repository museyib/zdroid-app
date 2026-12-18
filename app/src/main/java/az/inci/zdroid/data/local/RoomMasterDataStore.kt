package az.inci.zdroid.data.local

import az.inci.zdroid.api.BarcodeDto
import az.inci.zdroid.api.CatalogDto
import az.inci.zdroid.api.CustomerDto
import az.inci.zdroid.api.OpenInvoiceDto
import az.inci.zdroid.api.WarehouseDto
import az.inci.zdroid.data.sync.Dataset
import az.inci.zdroid.data.sync.MasterDataStore

class RoomMasterDataStore(private val dao: MasterDataDao) : MasterDataStore {

    override suspend fun owner() = dao.owner()
    override suspend fun clearFor(userId: String) = dao.clearAll(userId)
    override suspend fun etag(dataset: Dataset) = dao.meta(dataset.name)?.etag
    override suspend fun markChecked(dataset: Dataset, at: Long) = dao.markChecked(dataset.name, at)

    private fun meta(d: Dataset, etag: String?, at: Long, rows: Int, serverTime: String? = null) =
        SyncMetaEntity(d.name, etag, serverTime, updatedAt = at, checkedAt = at, rows = rows)

    override suspend fun saveCatalog(c: CatalogDto, etag: String?, at: Long): Int {
        val items = c.items.orEmpty()
        dao.replaceCatalog(
            items.map { ItemEntity(it.code, it.barcode, it.name ?: it.code, it.brand, it.quantity, it.notes, it.hasImage) },
            items.flatMap { i -> i.prices.orEmpty().map { ItemPriceEntity(i.code, it.priceCode, it.price, it.discount) } }
                .distinctBy { it.itemCode to it.priceCode },
            meta(Dataset.CATALOG, etag, at, items.size, c.syncedAt),
        )
        return items.size
    }

    override suspend fun saveBarcodes(rows: List<BarcodeDto>, etag: String?, at: Long): Int {
        val entities = rows.map { BarcodeEntity(it.barcode.trim(), it.itemCode) }.distinct()
        dao.replaceBarcodes(entities, meta(Dataset.BARCODES, etag, at, entities.size))
        return entities.size
    }

    override suspend fun saveCustomers(rows: List<CustomerDto>, etag: String?, at: Long): Int {
        val entities = rows.map {
            CustomerEntity(it.code, it.salesUnitCode.orEmpty(), it.name ?: it.code, it.salesUnitName, it.taxCode,
                it.priceCode, it.balance, it.creditLimit)
        }.distinctBy { it.code to it.salesUnitCode }
        dao.replaceCustomers(entities, meta(Dataset.CUSTOMERS, etag, at, entities.size))
        return entities.size
    }

    override suspend fun saveOpenInvoices(rows: List<OpenInvoiceDto>, etag: String?, at: Long): Int {
        val entities = rows.map {
            OpenInvoiceEntity(it.trxId, it.trxNo, it.trxTypeId, it.trxDate, it.openAmount, it.currency,
                it.exchangeRate, it.exchangeRateCode, it.customerCode)
        }.distinctBy { it.trxId }
        dao.replaceOpenInvoices(entities, meta(Dataset.OPEN_INVOICES, etag, at, entities.size))
        return entities.size
    }

    override suspend fun saveWarehouses(rows: List<WarehouseDto>, etag: String?, at: Long): Int {
        val entities = rows.map { WarehouseEntity(it.code, it.name) }.distinctBy { it.code }
        dao.replaceWarehouses(entities, meta(Dataset.WAREHOUSES, etag, at, entities.size))
        return entities.size
    }
}
