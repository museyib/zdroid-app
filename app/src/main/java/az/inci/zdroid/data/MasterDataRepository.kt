package az.inci.zdroid.data

import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemPriceEntity
import az.inci.zdroid.data.local.MasterDataDao
import az.inci.zdroid.data.local.OpenInvoiceEntity
import az.inci.zdroid.data.local.SyncMetaEntity
import az.inci.zdroid.data.sync.MasterDataSync
import az.inci.zdroid.data.sync.SyncReport
import java.math.BigDecimal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

data class ItemDetails(val item: ItemEntity, val prices: List<ItemPriceEntity>, val barcodes: List<String>)

/** Legacy GoodsActivity "Sırala": by code, name or stock, and the reverse button. */
enum class ItemSort { NAME, CODE, STOCK }

data class ItemOrder(val sort: ItemSort = ItemSort.NAME, val reverse: Boolean = false)

data class CustomerDetails(val customer: CustomerEntity, val openInvoices: List<OpenInvoiceEntity>)

/** What the screens read from the device's master data, and the way to refresh it. */
class MasterDataRepository(
    private val dao: MasterDataDao,
    private val sync: MasterDataSync,
    private val session: SessionStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val syncState: Flow<List<SyncMetaEntity>> = dao.observeMeta()

    /** The item lists' order, shared by every item list while the app runs. */
    val order = MutableStateFlow(ItemOrder())

    suspend fun refresh(only: Set<az.inci.zdroid.data.sync.Dataset> = az.inci.zdroid.data.sync.Dataset.entries.toSet()): SyncReport =
        sync.syncAll(session.userId ?: error("not signed in"), only)

    /** True when some dataset was never downloaded or not checked for [maxAgeMillis]. */
    suspend fun isStale(maxAgeMillis: Long): Boolean {
        if (dao.owner() != session.userId) return true
        val now = clock()
        return az.inci.zdroid.data.sync.Dataset.entries.any { d ->
            val m = dao.meta(d.name)
            m == null || now - m.checkedAt > maxAgeMillis
        }
    }

    suspend fun itemByScan(code: String): ItemDetails? = dao.itemByScan(code.trim())?.let { details(it) }

    /** Item search in the order the user chose last in any item list ([order]). */
    /** [inStockOnly]: only items the device's warehouse holds (legacy van sales hid the others). */
    suspend fun searchItems(text: String, inStockOnly: Boolean = false, limit: Int = 200): List<ItemEntity> =
        order.value.let { dao.searchItems(text.trim(), it.sort.name, it.reverse, inStockOnly, limit) }

    /** Each item's price in [priceCode]; items without one are left out. Price code "*" sells at 0, as in documents. */
    suspend fun pricesOf(items: List<ItemEntity>, priceCode: String?): Map<String, BigDecimal> {
        if (priceCode.isNullOrBlank() || items.isEmpty()) return emptyMap()
        if (priceCode == "*") return items.associate { it.code to BigDecimal.ZERO }
        return items.chunked(500).flatMap { dao.pricesOf(it.map(ItemEntity::code), priceCode) }
            .mapNotNull { p -> p.price?.let { p.itemCode to it } }.toMap()
    }

    suspend fun item(code: String): ItemDetails? = dao.item(code)?.let { details(it) }

    suspend fun details(item: ItemEntity) = ItemDetails(item, dao.prices(item.code), dao.barcodesOf(item.code))

    /**
     * The sales unit the customer lists are narrowed to, null for all (legacy's unit choice on documents and
     * payments). One choice for sales, payments and customers, so a manager working for one subunit picks it once.
     */
    val unitFilter = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    suspend fun searchCustomers(text: String, unit: String? = unitFilter.value): List<CustomerEntity> =
        dao.searchCustomers(text.trim(), unit)

    /** The units the device's customers belong to; a filter on a unit no longer among them is dropped. */
    suspend fun customerUnits(): List<az.inci.zdroid.data.local.SalesUnitRow> = dao.customerSalesUnits().also { units ->
        val f = unitFilter.value
        if (f != null && units.none { it.code == f }) unitFilter.value = null
    }

    suspend fun customerDetails(c: CustomerEntity) = CustomerDetails(c, dao.openInvoicesOf(c.code))
}
