package az.inci.zdroid.data.stock

import az.inci.zdroid.api.AmountLimitDto
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.TransferLine
import az.inci.zdroid.api.WarehouseTransferRequest
import az.inci.zdroid.api.ZDroidApi
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemQty
import az.inci.zdroid.data.local.MasterDataDao
import az.inci.zdroid.data.local.SalesDao
import az.inci.zdroid.data.local.TransferDao
import az.inci.zdroid.data.local.TransferEntity
import az.inci.zdroid.data.local.TransferLineEntity
import az.inci.zdroid.data.local.TransferSummary
import az.inci.zdroid.data.local.WarehouseEntity
import az.inci.zdroid.data.sales.QueueSender
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.data.sales.SalesRules
import az.inci.zdroid.data.sales.SendQueue
import az.inci.zdroid.data.sync.Dataset
import com.google.gson.Gson
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response

/** Transfer rules as plain functions, for tests. */
object TransferRules {
    private val MAX_QUANTITY = BigDecimal("999999999")

    fun checkQuantity(q: BigDecimal?) {
        if (q == null || q.signum() <= 0 || q > MAX_QUANTITY) throw SalesException(SalesProblem.BadQuantity)
    }

    /** The user's own warehouse (PARAM_WHS); one side of every transfer. */
    fun ownWarehouse(profile: MeResponse?): String? = profile?.scope?.warehouse?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Stock left for a line: what the source warehouse has, less what transfers and van sales on
     * this device already take out of it and what the rest of this transfer holds. Null: not known.
     */
    fun left(stock: BigDecimal?, held: BigDecimal, inThisTransfer: BigDecimal): BigDecimal? =
        stock?.let { (it - held - inThisTransfer).max(BigDecimal.ZERO) }

    fun request(t: TransferEntity, lines: List<TransferLineEntity>) =
        WarehouseTransferRequest(t.fromWarehouse, t.toWarehouse, lines.map { TransferLine(it.itemCode, it.quantity) })

    fun sum(rows: List<ItemQty>, itemCode: String): BigDecimal =
        rows.filter { it.itemCode.equals(itemCode, ignoreCase = true) }.fold(BigDecimal.ZERO) { s, r -> s + r.quantity }
}

/** An item as offered to a transfer, with the stock left in the source warehouse when it is known. */
data class TransferOffer(val item: ItemEntity, val available: BigDecimal?)

/**
 * Warehouse transfer requests (legacy "Anbar transferləri"): goods from the user's own warehouse to
 * another one, or from another one to it. Written offline, one open transfer per warehouse pair as
 * in legacy, then sent with a fixed request and Idempotency-Key.
 */
class TransferRepository(
    private val transfers: TransferDao,
    private val sales: SalesDao,
    private val master: MasterDataDao,
    private val client: ApiClient,
    private val deviceId: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val now: () -> LocalDateTime = LocalDateTime::now,
) {
    private val gson = Gson()

    fun observeList(): Flow<List<TransferSummary>> = transfers.observeSummaries()
    fun observeTransfer(id: Long): Flow<TransferEntity?> = transfers.observeTransfer(id)
    fun observeLines(id: Long): Flow<List<TransferLineEntity>> = transfers.observeLines(id)
    val unsentCount: Flow<Int> = transfers.observeUnsentCount()
    suspend fun transfer(id: Long): TransferEntity? = transfers.transfer(id)

    /**
     * The other warehouses to choose from: the user's warehouse list from the ERP (legacy PARAM_ORDER
     * 13), or every warehouse downloaded to the device ([all], legacy "Bütün anbarlar").
     */
    suspend fun otherWarehouses(profile: MeResponse?, all: Boolean): List<WarehouseEntity> {
        val own = TransferRules.ownWarehouse(profile)
        val names = master.warehouses()
        val choices = if (all) names else {
            val byCode = names.associateBy { it.code.uppercase() }
            profile?.scope?.warehouseList.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                .map { byCode[it.uppercase()] ?: WarehouseEntity(it, null) }
        }
        return choices.filter { !it.code.trim().equals(own, ignoreCase = true) }.distinctBy { it.code.trim().uppercase() }
    }

    /**
     * Opens the transfer between the user's warehouse and [other]: [incoming] brings goods from
     * [other] into the user's warehouse. An open transfer of the same pair is reused, as in legacy.
     */
    suspend fun open(profile: MeResponse?, other: String, incoming: Boolean): Long {
        val own = TransferRules.ownWarehouse(profile) ?: throw SalesException(SalesProblem.NoOwnWarehouse)
        val from = if (incoming) other.trim() else own
        val to = if (incoming) own else other.trim()
        transfers.draft(from, to)?.let { return it.id }
        val at = now()
        var no = SalesRules.documentNo(deviceId, at)
        var shift = 1L
        while (transfers.countNo(no) > 0) no = SalesRules.documentNo(deviceId, at.plusSeconds(shift++))
        return transfers.insert(TransferEntity(documentNo = no, date = SalesRules.DOC_DATE.format(at),
            fromWarehouse = from, toWarehouse = to, updatedAt = clock()))
    }

    // --- stock ------------------------------------------------------------------------------------

    /** Free stock of every item in [warehouse], from the server. */
    suspend fun warehouseStock(warehouse: String): Map<String, BigDecimal> = online {
        client.api().stock(listOf(warehouse)).associate { it.itemCode.uppercase() to (it.quantity ?: BigDecimal.ZERO) }
    }

    /**
     * Stock left for an item in the transfer's source warehouse. Out of the user's own warehouse it
     * is the device's catalog stock less unsent van sales and transfers; out of another warehouse it
     * is that warehouse's stock from the server ([sourceStock]), unknown when that could not be loaded.
     */
    suspend fun offer(id: Long, item: ItemEntity, profile: MeResponse?, sourceStock: Map<String, BigDecimal>?,
                      exceptLine: Long? = null): TransferOffer {
        val t = transfers.transfer(id) ?: throw SalesException(SalesProblem.NotEditable)
        val outOfOwn = t.fromWarehouse.equals(TransferRules.ownWarehouse(profile), ignoreCase = true)
        val stock = if (outOfOwn) item.quantity else sourceStock?.let { it[item.code.uppercase()] ?: BigDecimal.ZERO }
        var held = TransferRules.sum(transfers.heldOut(t.fromWarehouse, id), item.code)
        if (outOfOwn) {
            val catalogAt = master.meta(Dataset.CATALOG.name)?.updatedAt ?: 0L
            held += TransferRules.sum(sales.heldVanQuantities(catalogAt, -1), item.code)
        }
        val inThis = transfers.lines(id).filter { it.itemCode.equals(item.code, true) && it.id != exceptLine }
            .fold(BigDecimal.ZERO) { s, l -> s + l.quantity }
        return TransferOffer(item, TransferRules.left(stock, held, inThis))
    }

    // --- lines ------------------------------------------------------------------------------------

    private suspend fun editable(id: Long): TransferEntity {
        val t = transfers.transfer(id) ?: throw SalesException(SalesProblem.NotEditable)
        if (t.status != DocStatus.DRAFT) throw SalesException(SalesProblem.NotEditable)
        return t
    }

    private suspend fun touch(t: TransferEntity) = transfers.update(t.copy(updatedAt = clock()))

    /** The same item again adds to its line, as in legacy; the total must fit the stock left. */
    suspend fun addItem(id: Long, offer: TransferOffer, quantity: BigDecimal?) {
        val t = editable(id)
        TransferRules.checkQuantity(quantity)
        // offer.available already leaves out what this transfer holds of the item.
        if (offer.available != null && quantity!! > offer.available) throw SalesException(SalesProblem.Stock(offer.available))
        val same = transfers.lines(id).firstOrNull { it.itemCode.equals(offer.item.code, true) }
        if (same != null) transfers.updateLine(same.copy(quantity = same.quantity + quantity!!))
        else transfers.insertLine(TransferLineEntity(transferId = id, itemCode = offer.item.code, itemName = offer.item.name,
            quantity = quantity!!))
        touch(t)
    }

    /**
     * Legacy WhsTransferActivity's scan on the list: adds [quantity] of [item] to the open transfer between the user's
     * warehouse and [other] ([incoming] as in [open]), opening one if there is none. Out of another warehouse the
     * quantity is held to that warehouse's stock when the server can be reached. A transfer opened only for this item
     * is removed again when the item does not fit. Returns the transfer's id.
     */
    suspend fun addScanned(profile: MeResponse?, other: String, incoming: Boolean, item: ItemEntity, quantity: BigDecimal?): Long {
        val own = TransferRules.ownWarehouse(profile) ?: throw SalesException(SalesProblem.NoOwnWarehouse)
        TransferRules.checkQuantity(quantity)
        val from = if (incoming) other.trim() else own
        val to = if (incoming) own else other.trim()
        val existed = transfers.draft(from, to) != null
        val sourceStock = if (from.equals(own, ignoreCase = true)) null
        else try { warehouseStock(from) } catch (_: SalesException) { null }
        val id = open(profile, other, incoming)
        try {
            addItem(id, offer(id, item, profile, sourceStock), quantity)
        } catch (e: SalesException) {
            if (!existed) transfers.delete(id)
            throw e
        }
        return id
    }

    /** [offer] made with exceptLine = this line, so its available quantity is what the line may hold. */
    suspend fun updateLine(id: Long, line: TransferLineEntity, offer: TransferOffer, quantity: BigDecimal?) {
        val t = editable(id)
        TransferRules.checkQuantity(quantity)
        if (offer.available != null && quantity!! > offer.available) throw SalesException(SalesProblem.Stock(offer.available))
        transfers.updateLine(line.copy(quantity = quantity!!))
        touch(t)
    }

    suspend fun deleteLine(id: Long, lineId: Long) {
        val t = editable(id)
        transfers.deleteLine(lineId)
        touch(t)
    }

    // --- saving, editing again, deleting ----------------------------------------------------------

    suspend fun save(id: Long) {
        val t = editable(id)
        val lines = transfers.lines(id)
        if (lines.isEmpty()) throw SalesException(SalesProblem.Empty)
        transfers.update(t.copy(status = DocStatus.READY, payload = gson.toJson(TransferRules.request(t, lines)),
            idempotencyKey = UUID.randomUUID().toString(), attempts = 0, errorCode = null, errorMessage = null,
            updatedAt = clock()))
    }

    /** As sales documents: not once a send was tried with an unknown outcome, because the ERP may have it. */
    fun canReopen(t: TransferEntity) = t.status == DocStatus.REJECTED || (t.status == DocStatus.READY && t.attempts == 0)
    fun canDelete(status: DocStatus, attempts: Int) =
        status == DocStatus.DRAFT || status == DocStatus.REJECTED || (status == DocStatus.READY && attempts == 0)

    suspend fun reopen(id: Long) {
        val t = transfers.transfer(id) ?: return
        if (!canReopen(t)) throw SalesException(SalesProblem.NotEditable)
        // At most one open transfer per pair: the saved one joins a draft written since, if any.
        val draft = transfers.draft(t.fromWarehouse, t.toWarehouse)
        if (draft != null) {
            for (l in transfers.lines(id)) {
                val same = transfers.lines(draft.id).firstOrNull { it.itemCode.equals(l.itemCode, true) }
                if (same != null) transfers.updateLine(same.copy(quantity = same.quantity + l.quantity))
                else transfers.insertLine(l.copy(id = 0, transferId = draft.id))
            }
            transfers.delete(id)
            return
        }
        transfers.update(t.copy(status = DocStatus.DRAFT, payload = null, idempotencyKey = null, attempts = 0, updatedAt = clock()))
    }

    suspend fun delete(id: Long) {
        val t = transfers.transfer(id) ?: return
        if (!canDelete(t.status, t.attempts)) throw SalesException(SalesProblem.CannotDelete)
        transfers.delete(id)
    }

    suspend fun purgeSent(days: Int = 30) = transfers.purgeSent(clock() - days * 24L * 3600 * 1000)

    /** Legacy "Anbar dəyəri" (online). */
    suspend fun amountLimit(): AmountLimitDto = online { client.api().warehouseAmountLimit() }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }

    /** Saved transfers, for [QueueSender]. */
    fun queue(): SendQueue<TransferEntity> = object : SendQueue<TransferEntity> {
        override suspend fun ready() = transfers.ready()

        override suspend fun tried(item: TransferEntity) =
            item.copy(attempts = item.attempts + 1, updatedAt = clock()).also { transfers.update(it) }

        override suspend fun sent(item: TransferEntity) =
            transfers.update(item.copy(status = DocStatus.SENT, sentAt = clock(), errorCode = null, errorMessage = null))

        override suspend fun waiting(item: TransferEntity, error: ApiError) =
            transfers.update(item.copy(errorCode = error.code, errorMessage = error.message))

        override suspend fun rejected(item: TransferEntity, error: ApiError) =
            transfers.update(item.copy(status = DocStatus.REJECTED, errorCode = error.code, errorMessage = error.message))

        override suspend fun submit(api: ZDroidApi, item: TransferEntity): Response<*> {
            val payload = item.payload ?: throw ApiError(null, "no_payload", "Transfer has no request")
            val key = item.idempotencyKey ?: throw ApiError(null, "no_key", "Transfer has no key")
            return api.submitWarehouseTransfer(key, payload.toRequestBody(QueueSender.JSON))
        }
    }
}
