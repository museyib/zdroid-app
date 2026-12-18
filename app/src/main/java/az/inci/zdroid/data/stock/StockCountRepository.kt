package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.CountedItem
import az.inci.zdroid.api.StockCountDto
import az.inci.zdroid.api.StockCountResultRequest
import az.inci.zdroid.api.StockCountSummaryDto
import az.inci.zdroid.api.ZDroidApi
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.StockCountDao
import az.inci.zdroid.data.local.StockCountEntity
import az.inci.zdroid.data.local.StockCountLineEntity
import az.inci.zdroid.data.local.StockCountSummary
import az.inci.zdroid.data.sales.QueueSender
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.data.sales.SendQueue
import com.google.gson.Gson
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.Response

/** Count rules as plain functions, for tests. */
object CountRules {
    /** The API's limit for one counted quantity. */
    val MAX_QUANTITY = BigDecimal("999999999")

    fun checkQuantity(q: BigDecimal?) {
        if (q == null || q.signum() < 0 || q > MAX_QUANTITY) throw SalesException(SalesProblem.BadQuantity)
    }

    /**
     * The upload: every item counted above zero, once. As in legacy, items left at zero are not
     * sent. The API takes each item once, so lines of the same item (in any letter case) are added up.
     */
    fun request(lines: List<StockCountLineEntity>): StockCountResultRequest {
        val byItem = LinkedHashMap<String, CountedItem>()
        lines.filter { it.counted.signum() > 0 }.forEach { l ->
            val key = l.itemCode.uppercase()
            val prev = byItem[key]
            byItem[key] = CountedItem(prev?.itemCode ?: l.itemCode, (prev?.quantity ?: BigDecimal.ZERO) + l.counted)
        }
        return StockCountResultRequest(byItem.values.toList())
    }

    /** One line per item, as the ERP sent it; a blind count shows no expected quantities. */
    fun linesFrom(dto: StockCountDto): List<StockCountLineEntity> =
        dto.lines.orEmpty().distinctBy { it.itemCode.uppercase() }.map {
            StockCountLineEntity(trxNo = dto.trxNo, itemCode = it.itemCode, itemName = it.itemName ?: it.itemCode,
                barcode = it.barcode?.trim()?.takeIf { b -> b.isNotEmpty() },
                expected = if (dto.blind) null else it.expectedQuantity)
        }
}

/** What a scan did to a count: the line and its new counted quantity. */
data class CountScan(val line: StockCountLineEntity, val added: Boolean)

/**
 * Stock counts on the device (legacy "Fiziki inventarlaşma"). A count is taken from the server
 * (which marks it in progress in the ERP), counted offline, then its result is uploaded. The
 * upload replaces any earlier one, so a saved count can be opened, changed and sent again.
 */
class StockCountRepository(
    private val counts: StockCountDao,
    /** The device's item for a scanned or typed code (MasterDataDao.itemByScan). */
    private val findItem: suspend (code: String) -> ItemEntity?,
    private val client: ApiClient,
    private val userId: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val today: () -> LocalDate = LocalDate::now,
) {
    private val gson = Gson()

    private fun user(): String = userId() ?: throw SalesException(SalesProblem.NotEditable)

    fun observeList(): Flow<List<StockCountSummary>> = userId()?.let(counts::observeSummaries) ?: flowOf(emptyList())
    fun observeCount(trxNo: String): Flow<StockCountEntity?> = counts.observeCount(trxNo)
    fun observeLines(trxNo: String): Flow<List<StockCountLineEntity>> = counts.observeLines(trxNo)
    val unsentCount: Flow<Int> get() = userId()?.let(counts::observeUnsentCount) ?: flowOf(0)
    suspend fun count(trxNo: String): StockCountEntity? = counts.count(trxNo)

    // --- from the server --------------------------------------------------------------------------

    /** Counts assigned to the user that are not started or in progress (legacy getInventorizations). */
    suspend fun assigned(from: LocalDate, to: LocalDate, search: String): List<StockCountSummaryDto> =
        online { client.api().stockCounts(from.toString(), to.toString(), search.trim().ifEmpty { null }) }

    /**
     * Takes a count onto the device: marks it in progress in the ERP (legacy "wait") and stores its
     * lines, counted 0. A count already on the device is kept as it is, with what was counted.
     */
    suspend fun take(trxNo: String) {
        val me = user()
        counts.count(trxNo)?.let { local ->
            if (local.userId.equals(me, ignoreCase = true)) return
            counts.delete(trxNo)   // another user's copy: the server decides whose count it is
        }
        val dto = online { client.api().stockCount(trxNo) }
        if (dto.status == "CLOSED") {
            throw SalesException(SalesProblem.Api(ApiError(409, "stock_count_closed", "Stock count closed")))
        }
        online { client.api().startStockCount(dto.trxNo) }
        counts.insertWithLines(
            StockCountEntity(trxNo = dto.trxNo, userId = me, date = dto.date?.take(10), description = dto.description,
                warehouseCode = dto.warehouseCode, blind = dto.blind, takenAt = clock(), updatedAt = clock()),
            CountRules.linesFrom(dto),
        )
    }

    // --- counting ---------------------------------------------------------------------------------

    private suspend fun editable(trxNo: String): StockCountEntity {
        val c = counts.count(trxNo) ?: throw SalesException(SalesProblem.NotEditable)
        if (c.status != DocStatus.DRAFT) throw SalesException(SalesProblem.NotEditable)
        return c
    }

    private suspend fun touch(c: StockCountEntity) = counts.update(c.copy(updatedAt = clock()))

    /**
     * A scanned or typed code adds 1 to its item's line, as in legacy. A blind count also takes items
     * that are not on it, from the device's catalog; a normal count refuses them.
     */
    suspend fun scan(trxNo: String, code: String): CountScan {
        val c = editable(trxNo)
        val text = code.trim()
        val line = counts.lineByBarcode(trxNo, text)
            ?: findItem(text)?.let { counts.line(trxNo, it.code) }
            ?: counts.line(trxNo, text)
        if (line != null) return CountScan(addOne(c, line), added = false)
        if (!c.blind) throw SalesException(SalesProblem.ItemNotFound)
        val item = findItem(text) ?: throw SalesException(SalesProblem.ItemNotFound)
        return CountScan(newLine(c, item), added = true)
    }

    /** Legacy "Mal seç" of a blind count: the chosen item counts 1 more. */
    suspend fun addItem(trxNo: String, item: ItemEntity): CountScan {
        val c = editable(trxNo)
        val line = counts.line(trxNo, item.code)
        if (line != null) return CountScan(addOne(c, line), added = false)
        if (!c.blind) throw SalesException(SalesProblem.ItemNotFound)
        return CountScan(newLine(c, item), added = true)
    }

    private suspend fun addOne(c: StockCountEntity, line: StockCountLineEntity): StockCountLineEntity {
        val counted = line.counted + BigDecimal.ONE
        CountRules.checkQuantity(counted)
        val changed = line.copy(counted = counted, updatedAt = clock())
        counts.updateLine(changed)
        touch(c)
        return changed
    }

    private suspend fun newLine(c: StockCountEntity, item: ItemEntity): StockCountLineEntity {
        val line = StockCountLineEntity(trxNo = c.trxNo, itemCode = item.code, itemName = item.name, barcode = item.barcode,
            expected = null, counted = BigDecimal.ONE, fromErp = false, updatedAt = clock())
        val id = counts.insertLine(line)
        touch(c)
        return line.copy(id = id)
    }

    /** The counted quantity typed in for a line (legacy dialog "Sayılmış"). */
    suspend fun setCounted(trxNo: String, line: StockCountLineEntity, quantity: BigDecimal?) {
        val c = editable(trxNo)
        CountRules.checkQuantity(quantity)
        counts.updateLine(line.copy(counted = quantity!!, updatedAt = clock()))
        touch(c)
    }

    /** Only in blind counts, as in legacy; a normal count's lines are set to 0 instead. */
    suspend fun deleteLine(trxNo: String, line: StockCountLineEntity) {
        val c = editable(trxNo)
        if (!c.blind) throw SalesException(SalesProblem.CannotDelete)
        counts.deleteLine(line.id)
        touch(c)
    }

    // --- saving, sending, deleting ----------------------------------------------------------------

    /** Fixes the result and queues it. Refused when nothing is counted. */
    suspend fun save(trxNo: String) {
        val c = editable(trxNo)
        val request = CountRules.request(counts.lines(trxNo))
        if (request.lines.isEmpty()) throw SalesException(SalesProblem.NothingCounted)
        counts.update(c.copy(status = DocStatus.READY, payload = gson.toJson(request), attempts = 0,
            errorCode = null, errorMessage = null, updatedAt = clock()))
    }

    /** A saved count can always be changed again: its next upload replaces the earlier one. */
    fun canReopen(c: StockCountEntity) = c.status == DocStatus.READY || c.status == DocStatus.REJECTED

    suspend fun reopen(trxNo: String) {
        val c = counts.count(trxNo) ?: return
        if (!canReopen(c)) throw SalesException(SalesProblem.NotEditable)
        counts.update(c.copy(status = DocStatus.DRAFT, payload = null, attempts = 0, updatedAt = clock()))
    }

    /**
     * Removes the count from the device. One never uploaded is given back to the ERP first (legacy
     * "reverse"), which needs the server. One whose result may already be in the ERP is only
     * removed here; one waiting for the outcome of a send cannot be deleted.
     */
    suspend fun delete(trxNo: String) {
        val c = counts.count(trxNo) ?: return
        if (c.status == DocStatus.READY && c.attempts > 0) throw SalesException(SalesProblem.Waiting)
        if (c.status != DocStatus.SENT && !c.uploadTried) {
            try {
                online { client.api().releaseStockCount(trxNo) }
            } catch (e: SalesException) {
                val code = (e.problem as? SalesProblem.Api)?.error?.code
                // Closed in the ERP, or no longer assigned to the user: nothing to give back.
                if (code != "stock_count_closed" && code != "stock_count_not_found") throw e
            }
        }
        counts.delete(trxNo)
    }

    suspend fun purgeSent(days: Int = 30) = counts.purgeSent(clock() - days * 24L * 3600 * 1000)

    /** The default range of the server list, as legacy: the last year up to today. */
    fun defaultRange(): Pair<LocalDate, LocalDate> = today().let { it.minusDays(365) to it }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }

    /** Saved counts of the signed-in user, for [QueueSender]. */
    fun queue(): SendQueue<StockCountEntity> = object : SendQueue<StockCountEntity> {
        override suspend fun ready() = userId()?.let { counts.ready(it) } ?: emptyList()

        override suspend fun tried(item: StockCountEntity) =
            item.copy(attempts = item.attempts + 1, uploadTried = true, updatedAt = clock()).also { counts.update(it) }

        override suspend fun sent(item: StockCountEntity) =
            counts.update(item.copy(status = DocStatus.SENT, sentAt = clock(), errorCode = null, errorMessage = null))

        override suspend fun waiting(item: StockCountEntity, error: ApiError) =
            counts.update(item.copy(errorCode = error.code, errorMessage = error.message))

        override suspend fun rejected(item: StockCountEntity, error: ApiError) =
            counts.update(item.copy(status = DocStatus.REJECTED, errorCode = error.code, errorMessage = error.message))

        override suspend fun submit(api: ZDroidApi, item: StockCountEntity): Response<*> {
            val payload = item.payload ?: throw ApiError(null, "no_payload", "Count has no result")
            return api.submitStockCount(item.trxNo, payload.toRequestBody(QueueSender.JSON))
        }
    }
}
