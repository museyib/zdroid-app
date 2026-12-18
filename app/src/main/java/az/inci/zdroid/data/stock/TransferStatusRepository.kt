package az.inci.zdroid.data.stock

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.DocumentResultDto
import az.inci.zdroid.api.LockStatusDto
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.PickedChange
import az.inci.zdroid.api.TransferDetailDto
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferDocSummaryDto
import az.inci.zdroid.api.TransferHeaderDto
import az.inci.zdroid.api.TransferStageCode
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** The step that moves a transfer on, from the side of it that may take it. */
enum class TransferStep {
    /** Shipment → receipt into my warehouse (legacy "Mədaxil et", copyToIti). */
    RECEIVE,
    /** Request for my warehouse's stock → order (legacy "Sifarişə çevir", copyToIro). */
    TO_ORDER,
    /** Approved order → shipment out of my warehouse (legacy "Məxaricə çevir", copyToIto). */
    SHIP,
}

/** What the user may do on a transfer, as the server allows it; plain functions, for tests. */
object TransferStatusRules {
    private const val OPEN = 3

    /**
     * Legacy `isHotSale`: the user works from a warehouse of their own, not straight from the
     * order warehouse. Needed for the three steps.
     */
    fun hasSeparateWarehouse(profile: MeResponse?): Boolean {
        val own = TransferRules.ownWarehouse(profile) ?: return false
        return !own.equals(profile?.scope?.orderWarehouse?.trim().orEmpty(), ignoreCase = true)
    }

    /** The receiving warehouse counts an open shipment as it arrives. */
    fun canCount(h: TransferHeaderDto, profile: MeResponse?): Boolean {
        val own = TransferRules.ownWarehouse(profile) ?: return false
        return h.stage == TransferStageCode.SHIPMENT && h.recStatus == OPEN && same(h.targetWarehouseCode, own)
    }

    fun step(h: TransferHeaderDto, profile: MeResponse?): TransferStep? {
        if (!hasSeparateWarehouse(profile) || h.recStatus != OPEN) return null
        val own = TransferRules.ownWarehouse(profile) ?: return null
        return when (h.stage) {
            TransferStageCode.SHIPMENT -> TransferStep.RECEIVE.takeIf { same(h.targetWarehouseCode, own) }
            TransferStageCode.REQUEST -> TransferStep.TO_ORDER.takeIf { same(h.sourceWarehouseCode, own) }
            TransferStageCode.ORDER -> TransferStep.SHIP.takeIf { same(h.sourceWarehouseCode, own) }
            else -> null
        }
    }

    /**
     * Only a transfer the user may change is opened with its lock. Legacy locked every transfer it
     * showed, which kept ERP users out of documents the app could only look at.
     */
    fun needsLock(h: TransferHeaderDto, profile: MeResponse?) = canCount(h, profile) || step(h, profile) != null

    /** Zero up to the shipped quantity (legacy: "Say orijinal sənəd sayından çox ola bilməz!"). */
    fun checkPicked(q: BigDecimal?, line: TransferDocLineDto) {
        if (q == null || q.signum() < 0) throw SalesException(SalesProblem.BadQuantity)
        if (q > (line.quantity ?: BigDecimal.ZERO)) throw SalesException(SalesProblem.OverShipped)
    }

    /** The line of a scanned code: one of the line's barcodes, or its item code. */
    fun line(lines: List<TransferDocLineDto>, code: String): TransferDocLineDto? {
        val c = code.trim()
        if (c.isEmpty()) return null
        return lines.firstOrNull { l -> l.barcodes.orEmpty().any { it.trim() == c } }
            ?: lines.firstOrNull { it.itemCode.trim().equals(c, ignoreCase = true) }
    }

    /** Lines where less was counted than shipped. */
    fun shortLines(lines: List<TransferDocLineDto>): Int =
        lines.count { (it.pickedQuantity ?: BigDecimal.ZERO) < (it.quantity ?: BigDecimal.ZERO) }

    private fun same(a: String?, b: String) = a?.trim()?.equals(b, ignoreCase = true) == true
}

/**
 * Transfer status (legacy "Transfer Statistikası"): the ERP's transfers of the user's own
 * warehouse, counting a shipment on arrival, and the step that moves each on. Online only: every
 * change goes straight to the ERP under the document's lock.
 */
class TransferStatusRepository(
    private val client: ApiClient,
    private val findItem: suspend (code: String) -> ItemEntity?,
) {
    /** The last list, so the detail screen can show warehouse names and the date. */
    private val summaries = ConcurrentHashMap<String, TransferDocSummaryDto>()

    suspend fun list(): List<TransferDocSummaryDto> = online { client.api().transferDocs() }.also { list ->
        summaries.clear()
        list.forEach { summaries[it.trxNo] = it }
    }

    fun summary(trxNo: String): TransferDocSummaryDto? = summaries[trxNo]

    suspend fun load(trxNo: String): TransferDetailDto = online { client.api().transferDoc(trxNo) }

    suspend fun lock(trxNo: String): LockStatusDto = online { client.api().lockTransferDoc(trxNo) }

    /** Best effort: a lock left behind is removed by opening and leaving the transfer again. */
    suspend fun unlock(trxNo: String) {
        try {
            client.api().unlockTransferDoc(trxNo)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** The scanned line: by its barcodes or item code, else through the device's barcode list. */
    suspend fun findLine(lines: List<TransferDocLineDto>, code: String): TransferDocLineDto? =
        TransferStatusRules.line(lines, code) ?: findItem(code.trim())?.let { TransferStatusRules.line(lines, it.code) }

    suspend fun setPicked(trxNo: String, line: TransferDocLineDto, quantity: BigDecimal?): List<TransferDocLineDto> {
        TransferStatusRules.checkPicked(quantity, line)
        return online { client.api().setTransferPicked(trxNo, line.lineId, PickedChange(quantity!!)) }
    }

    suspend fun run(trxNo: String, step: TransferStep): DocumentResultDto = online {
        when (step) {
            TransferStep.RECEIVE -> client.api().receiveTransfer(trxNo)
            TransferStep.TO_ORDER -> client.api().convertTransferToOrder(trxNo)
            TransferStep.SHIP -> client.api().shipTransfer(trxNo)
        }
    }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SalesException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }
}
