package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.ReturnableSaleDto
import az.inci.zdroid.api.SyncStatusDto
import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemQty
import az.inci.zdroid.data.local.MasterDataDao
import az.inci.zdroid.data.local.SalesDao
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocSummary
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.data.local.WarehouseEntity
import az.inci.zdroid.data.sync.Dataset
import com.google.gson.Gson
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow

/** Why a change to a document was refused; the screen turns it into a message. */
sealed interface SalesProblem {
    data object NoCustomer : SalesProblem
    data object NotEditable : SalesProblem
    data object CustomerFixed : SalesProblem
    data object Empty : SalesProblem
    data object NoWarehouse : SalesProblem
    data object NoPrice : SalesProblem
    data object BadQuantity : SalesProblem
    data object BadDiscount : SalesProblem
    /** Van stock left for this item, after the other documents on the device. */
    data class Stock(val available: BigDecimal) : SalesProblem
    /** Credit left for this document (may be negative already). */
    data class Credit(val left: BigDecimal) : SalesProblem
    data object ReturnSameLine : SalesProblem
    data object ReturnWrittenElsewhere : SalesProblem
    data object NothingToReturn : SalesProblem
    data object CannotDelete : SalesProblem
    /** Payments: the amount is empty, zero or negative. */
    data object BadAmount : SalesProblem
    /** Payments: more than the invoice has left open. */
    data class OverOpen(val max: BigDecimal) : SalesProblem
    /** Counts and transfers: the code matches no item (on the count, or on the device). */
    data object ItemNotFound : SalesProblem
    /** Transfers: the user has no own warehouse (PARAM_WHS). */
    data object NoOwnWarehouse : SalesProblem
    /** Counts: nothing counted yet. */
    data object NothingCounted : SalesProblem
    /** A send was tried and its outcome is unknown: the item is locked. */
    data object Waiting : SalesProblem
    /** Counted on arrival more than was shipped. */
    data object OverShipped : SalesProblem
    data class Api(val error: ApiError) : SalesProblem
}

class SalesException(val problem: SalesProblem) : Exception(problem.toString())

/** An item as offered to a document: the customer's price and, for van sales, the stock left. */
data class ItemOffer(
    val item: ItemEntity,
    val price: BigDecimal,
    val maxDiscount: BigDecimal,
    /** Null when the document type does not check stock. */
    val available: BigDecimal?,
    /** The item's M01 price, for M%; null when it has none. */
    val unitCost: BigDecimal? = null,
)

/** Sales documents on the device: written offline, saved, then sent by [OutboxSender]. */
class SalesRepository(
    private val sales: SalesDao,
    private val master: MasterDataDao,
    private val client: ApiClient,
    private val deviceId: String,
    /** Quantities that unsent warehouse transfers take out of a warehouse. */
    private val heldByTransfers: suspend (warehouse: String) -> List<ItemQty> = { emptyList() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    private val gson = Gson()

    fun observeList(type: SalesDocType): Flow<List<SalesDocSummary>> = sales.observeSummaries(listTypes(type))
    fun observeDoc(id: Long): Flow<SalesDocEntity?> = sales.observeDoc(id)
    suspend fun doc(id: Long): SalesDocEntity? = sales.doc(id)
    fun observeLines(id: Long): Flow<List<SalesLineEntity>> = sales.observeLines(id)
    val unsentCount: Flow<Int> = sales.observeUnsentCount()

    /** Van sales over the discount limit are listed with van sales, as in the legacy app. */
    private fun listTypes(type: SalesDocType) =
        if (type == SalesDocType.SALE) listOf(SalesDocType.SALE, SalesDocType.SALE_OVER_DISCOUNT) else listOf(type)

    // --- creating and the header ------------------------------------------------------------

    suspend fun create(type: SalesDocType, profile: MeResponse?): Long {
        val at = now()
        var no = SalesRules.documentNo(deviceId, at)
        var shift = 1L
        while (sales.countNo(no) > 0) {   // two documents in the same second
            no = SalesRules.documentNo(deviceId, at.plusSeconds(shift++))
        }
        val scope = profile?.scope
        val warehouse = when (type) {
            SalesDocType.SALE, SalesDocType.SALE_OVER_DISCOUNT -> scope?.warehouse
            SalesDocType.ORDER -> scope?.orderWarehouse ?: warehouseChoices(type, profile).firstOrNull()?.code
            SalesDocType.RETURN -> scope?.warehouse?.takeIf { it.isNotBlank() } ?: scope?.orderWarehouse
        }?.trim()?.takeIf { it.isNotEmpty() }
        return sales.insertDoc(
            SalesDocEntity(type = type, documentNo = no, date = SalesRules.DOC_DATE.format(at),
                warehouseCode = warehouse, updatedAt = clock())
        )
    }

    /**
     * Warehouses an order or return may use: the user's warehouse list from the ERP (legacy
     * PARAM_ORDER 13) and the order warehouse; returns may also go to the user's own warehouse.
     */
    suspend fun warehouseChoices(type: SalesDocType, profile: MeResponse?): List<WarehouseEntity> {
        val scope = profile?.scope
        val codes = buildList {
            scope?.orderWarehouse?.let { add(it) }
            scope?.warehouseList?.split(',')?.let { addAll(it) }
            if (type == SalesDocType.RETURN) scope?.warehouse?.let { add(it) }
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.uppercase() }
        val names = master.warehouses().associateBy { it.code.uppercase() }
        return codes.map { names[it.uppercase()] ?: WarehouseEntity(it, null) }
    }

    private suspend fun editable(id: Long): SalesDocEntity {
        val d = sales.doc(id) ?: throw SalesException(SalesProblem.NotEditable)
        if (d.status != DocStatus.DRAFT) throw SalesException(SalesProblem.NotEditable)
        return d
    }

    private suspend fun touch(d: SalesDocEntity) = sales.updateDoc(d.copy(updatedAt = clock()))

    /** The customer row carries its sales unit. Fixed once the document has lines: prices depend on it. */
    suspend fun setCustomer(id: Long, c: CustomerEntity) {
        val d = editable(id)
        if (d.customerCode != null && sales.lines(id).isNotEmpty() &&
            (d.customerCode != c.code || d.salesUnitCode != c.salesUnitCode)) {
            throw SalesException(SalesProblem.CustomerFixed)
        }
        val same = d.customerCode == c.code && d.salesUnitCode == c.salesUnitCode
        touch(d.copy(customerCode = c.code, customerName = c.name, salesUnitCode = c.salesUnitCode,
            salesUnitName = c.salesUnitName, taxCode = if (c.taxCode.equals("V18", true)) "V18" else "V0",
            bookUnitCode = if (same) d.bookUnitCode else null, bookUnitName = if (same) d.bookUnitName else null))
    }

    /**
     * Books the document to [code] (the manager's own unit) instead of the customer's; the customer's
     * unit or null books it to the customer's again. Balance, limit and prices stay the customer's.
     */
    suspend fun setBookUnit(id: Long, code: String?, name: String?) {
        val d = editable(id)
        val own = code?.takeIf { it != d.salesUnitCode }
        touch(d.copy(bookUnitCode = own, bookUnitName = own?.let { name }))
    }

    suspend fun setWarehouse(id: Long, code: String) = editable(id).let { touch(it.copy(warehouseCode = code)) }
    suspend fun setTaxed(id: Long, taxed: Boolean) = editable(id).let { touch(it.copy(taxCode = if (taxed) "V18" else "V0")) }
    suspend fun setNote(id: Long, note: String) = editable(id).let { touch(it.copy(note = note.trim().ifEmpty { null })) }

    // --- lines --------------------------------------------------------------------------------

    private suspend fun customerOf(d: SalesDocEntity): CustomerEntity {
        val code = d.customerCode ?: throw SalesException(SalesProblem.NoCustomer)
        return master.customer(code, d.salesUnitCode.orEmpty()) ?: throw SalesException(SalesProblem.NoCustomer)
    }

    /** The price list the document sells at: the customer's, else the user's (as [offer] uses). */
    suspend fun priceCode(id: Long, profile: MeResponse?): String? {
        val d = sales.doc(id) ?: return null
        val c = d.customerCode?.let { master.customer(it, d.salesUnitCode.orEmpty()) }
        return c?.priceCode?.takeIf { it.isNotBlank() } ?: profile?.scope?.priceCode?.takeIf { it.isNotBlank() }
    }

    /** Price, maximum discount and (van sales) stock left of an item for this document. */
    suspend fun offer(id: Long, item: ItemEntity, profile: MeResponse?, exceptLine: Long? = null): ItemOffer {
        val d = sales.doc(id) ?: throw SalesException(SalesProblem.NotEditable)
        val c = customerOf(d)
        val priceCode = c.priceCode?.takeIf { it.isNotBlank() } ?: profile?.scope?.priceCode.orEmpty()
        val p = master.price(item.code, priceCode)
        // Legacy: price code "*" sells at price 0.
        val price = if (priceCode == "*") BigDecimal.ZERO else p?.price
        val available = if (SalesRules.checksStock(d.type)) stockLeft(d, item, exceptLine) else null
        if (price == null && d.type != SalesDocType.RETURN) throw SalesException(SalesProblem.NoPrice)
        val cost = master.price(item.code, SalesRules.COST_PRICE_CODE)?.price
        return ItemOffer(item, price ?: BigDecimal.ZERO, p?.discount ?: BigDecimal.ZERO, available, cost)
    }

    /**
     * Free stock of every item in [warehouse] (legacy's synced WHS_LIST_QTY), keyed by upper-case item code;
     * null when the server cannot be reached.
     */
    suspend fun warehouseStock(warehouse: String): Map<String, BigDecimal>? = try {
        client.api().stock(listOf(warehouse)).associate { it.itemCode.uppercase() to (it.quantity ?: BigDecimal.ZERO) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Unit costs (M01 prices) of these items, for M%; items without one are left out. */
    suspend fun unitCosts(itemCodes: Collection<String>): Map<String, BigDecimal> =
        itemCodes.distinct().chunked(500).flatMap { master.pricesOf(it, SalesRules.COST_PRICE_CODE) }
            .mapNotNull { p -> p.price?.let { p.itemCode to it } }.toMap()

    private suspend fun stockLeft(d: SalesDocEntity, item: ItemEntity, exceptLine: Long?): BigDecimal {
        val catalogAt = master.meta(Dataset.CATALOG.name)?.updatedAt ?: 0L
        val held = (sales.heldVanQuantities(catalogAt, d.id).firstOrNull { it.itemCode == item.code }?.quantity ?: BigDecimal.ZERO) +
            d.warehouseCode.orEmpty().let { whs -> if (whs.isBlank()) emptyList() else heldByTransfers(whs) }
                .filter { it.itemCode.equals(item.code, ignoreCase = true) }.fold(BigDecimal.ZERO) { s, r -> s + r.quantity }
        val inDoc = sales.lines(d.id).filter { it.itemCode == item.code && it.id != exceptLine }
            .fold(BigDecimal.ZERO) { s, l -> s + l.quantity }
        return ((item.quantity ?: BigDecimal.ZERO) - held - inDoc).max(BigDecimal.ZERO)
    }

    /**
     * The document after the change ([after]) must fit the customer's credit. The message tells the
     * credit left before the change ([before]), as the legacy app did.
     */
    private suspend fun checkCredit(d: SalesDocEntity, before: List<SalesLineEntity>, after: List<SalesLineEntity>) {
        if (!SalesRules.checksCredit(d.type)) return
        val c = customerOf(d)
        val available = SalesRules.availableCredit(c.creditLimit, c.balance)
        if (SalesRules.total(after) > available) {
            throw SalesException(SalesProblem.Credit(available - SalesRules.total(before)))
        }
    }

    private fun checkNumbers(quantity: BigDecimal, discount: BigDecimal) {
        if (quantity.signum() <= 0) throw SalesException(SalesProblem.BadQuantity)
        if (discount.signum() < 0 || discount >= BigDecimal(100)) throw SalesException(SalesProblem.BadDiscount)
    }

    /**
     * Adds an item to an order or van sale. The same item again adds to its line (the new discount
     * replaces the old), unless [asNewLine] (legacy "Yeni sətir kimi əlavə et").
     */
    suspend fun addItem(id: Long, offer: ItemOffer, quantity: BigDecimal, discount: BigDecimal, asNewLine: Boolean) {
        val d = editable(id)
        checkNumbers(quantity, discount)
        if (offer.available != null && quantity > offer.available) throw SalesException(SalesProblem.Stock(offer.available))
        val lines = sales.lines(id)
        val same = if (asNewLine) null else lines.lastOrNull { it.itemCode == offer.item.code && it.prevTrxId == null }
        val line = same?.copy(quantity = same.quantity + quantity, discount = discount)
            ?: SalesLineEntity(docId = id, itemCode = offer.item.code, itemName = offer.item.name, quantity = quantity,
                price = offer.price, discount = discount, maxDiscount = offer.maxDiscount)
        checkCredit(d, lines, lines.filter { it.id != same?.id } + line)
        if (same != null) sales.updateLine(line) else sales.insertLine(line)
        touch(d)
    }

    suspend fun updateLine(id: Long, lineId: Long, quantity: BigDecimal, discount: BigDecimal, profile: MeResponse?) {
        val d = editable(id)
        checkNumbers(quantity, discount)
        val lines = sales.lines(id)
        val old = lines.firstOrNull { it.id == lineId } ?: return
        if (SalesRules.checksStock(d.type)) {
            val item = master.item(old.itemCode)
            if (item != null) {
                val left = offer(id, item, profile, exceptLine = lineId).available
                if (left != null && quantity > left) throw SalesException(SalesProblem.Stock(left))
            }
        }
        val line = old.copy(quantity = quantity, discount = discount)
        checkCredit(d, lines, lines.map { if (it.id == lineId) line else it })
        sales.updateLine(line)
        touch(d)
    }

    suspend fun deleteLine(id: Long, lineId: Long) {
        val d = editable(id)
        sales.deleteLine(lineId)
        touch(d)
    }

    /** Legacy "Ümumi endirim": one discount for every line; not held to the maximum. */
    suspend fun discountAll(id: Long, discount: BigDecimal) {
        val d = editable(id)
        if (d.type == SalesDocType.RETURN) return
        checkNumbers(BigDecimal.ONE, discount)
        sales.replaceLines(id, sales.lines(id).map { it.copy(id = 0, discount = discount) })
        touch(d)
    }

    // --- returns ------------------------------------------------------------------------------

    /** The customer's past sales of the item a return of [quantity] can refer to. Needs the server. */
    suspend fun returnableSales(id: Long, itemCode: String, quantity: BigDecimal): List<ReturnableSaleDto> {
        val d = editable(id)
        val customer = d.customerCode ?: throw SalesException(SalesProblem.NoCustomer)
        if (quantity.signum() <= 0) throw SalesException(SalesProblem.BadQuantity)
        return try {
            client.api().returnableSales(customer, itemCode, quantity.toPlainString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw SalesException(SalesProblem.Api(ApiError.from(e)))
        }
    }

    /** One return line per past sale, with that sale's price and discount. */
    suspend fun addReturn(id: Long, item: ItemEntity, split: SalesRules.ReturnSplit) {
        val d = editable(id)
        if (split.parts.isEmpty()) throw SalesException(SalesProblem.NothingToReturn)
        val lines = sales.lines(id)
        for ((sale, _) in split.parts) {
            if (lines.any { it.prevTrxId == sale.trxId }) throw SalesException(SalesProblem.ReturnSameLine)
            if (sales.returnsOf(sale.trxId, id) > 0) throw SalesException(SalesProblem.ReturnWrittenElsewhere)
        }
        sales.insertLines(split.parts.map { (sale, qty) ->
            SalesLineEntity(docId = id, itemCode = item.code, itemName = item.name, quantity = qty,
                price = sale.price ?: BigDecimal.ZERO, discount = sale.discount ?: BigDecimal.ZERO,
                prevTrxId = sale.trxId, prevTrxNo = sale.trxNo)
        })
        touch(d)
    }

    // --- saving, editing again, deleting ------------------------------------------------------

    /** Fixes the request and its Idempotency-Key and queues the document for sending. */
    suspend fun save(id: Long, payMethod: String) {
        val d = editable(id)
        if (d.customerCode == null || d.salesUnitCode == null) throw SalesException(SalesProblem.NoCustomer)
        if (d.warehouseCode.isNullOrBlank()) throw SalesException(SalesProblem.NoWarehouse)
        val lines = sales.lines(id)
        if (lines.isEmpty()) throw SalesException(SalesProblem.Empty)
        checkCredit(d, emptyList(), lines)
        val ready = d.copy(payMethod = payMethod)
        sales.updateDoc(
            ready.copy(
                status = DocStatus.READY,
                payload = gson.toJson(SalesRules.request(ready, lines)),
                idempotencyKey = UUID.randomUUID().toString(),
                attempts = 0, errorCode = null, errorMessage = null, updatedAt = clock(),
            )
        )
    }

    /** True when a saved or refused document can be opened for changes again. */
    fun canReopen(d: SalesDocEntity) =
        d.status == DocStatus.REJECTED || (d.status == DocStatus.READY && d.attempts == 0)

    /** Back to draft. The next save gets a new key, so the changed request is a new document. */
    suspend fun reopen(id: Long) {
        val d = sales.doc(id) ?: return
        if (!canReopen(d)) throw SalesException(SalesProblem.NotEditable)
        sales.updateDoc(d.copy(status = DocStatus.DRAFT, payload = null, idempotencyKey = null, attempts = 0, updatedAt = clock()))
    }

    /** Documents the ERP may already have (sent, or a try with unknown outcome) cannot be deleted. */
    fun canDelete(d: SalesDocEntity) = SalesRules.canDelete(d.type, d.status, d.attempts)

    suspend fun delete(id: Long) {
        val d = sales.doc(id) ?: return
        if (!canDelete(d)) throw SalesException(SalesProblem.CannotDelete)
        sales.deleteDoc(id)
    }

    /** Sent documents stay [days] days for the user to look back. */
    suspend fun purgeSent(days: Int = 30) = sales.purgeSent(clock() - days * 24L * 3600 * 1000)

    /**
     * Legacy checkPriceChanges: before a new order or van sale, ask whether prices or the van's
     * stock changed since the catalog was downloaded. Null when it cannot be asked (offline, or
     * no catalog yet); work then goes on with the data on the device.
     *
     * Prices need reloading at most once a day: when the catalog was synced today, a price change
     * since then does not block until the day ends.
     */
    suspend fun catalogStatus(): SyncStatusDto? {
        val meta = master.meta(Dataset.CATALOG.name) ?: return null
        val since = meta.serverTime ?: return null
        val syncedToday = Instant.ofEpochMilli(meta.checkedAt).atZone(ZoneId.systemDefault()).toLocalDate() ==
            now().toLocalDate()
        return try {
            val status = client.api().syncStatus(since)
            if (syncedToday) status.copy(pricesChanged = false) else status
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}