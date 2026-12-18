package az.inci.zdroid.data.approvals

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.DocumentLineDto
import az.inci.zdroid.api.LineChange
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.NewLine
import az.inci.zdroid.api.QuantityChange
import az.inci.zdroid.api.RequestSummaryDto
import az.inci.zdroid.api.SaleOrderHeaderDto
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferOrderHeaderDto
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.ItemPriceEntity
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** The ERP documents the approval screens work on. */
enum class ApprovalKind {
    /** Sale order awaiting approval (legacy "Təsdiqləmələr", Satış). */
    SALE_ORDER,
    /** Transfer order awaiting approval (legacy "Təsdiqləmələr", Transfer). */
    TRANSFER_ORDER,
    /** Open sale request (legacy "Sorğu Statistikası"). */
    SALE_REQUEST;

    /** Lines carry prices and discounts (else only a quantity). */
    val priced: Boolean get() = this != TRANSFER_ORDER
}

enum class ApprovalAction {
    /** "Təsdiqlə". */
    APPROVE,
    /** "Ləğv et". */
    CANCEL,
    /** "Sifarişə" (a request becomes a sale order). */
    TO_ORDER,
}

/** A line of any of the three documents, as the screen shows it. */
data class ApprovalLine(
    val lineId: Long,
    val itemCode: String,
    val itemName: String,
    val quantity: BigDecimal,
    val price: BigDecimal? = null,
    val discount: BigDecimal? = null,
    val discountAmount: BigDecimal? = null,
    val taxAmount: BigDecimal? = null,
    val taxCode: String? = null,
    val maxDiscount: BigDecimal? = null,
    val lastSalePrice: BigDecimal? = null,
    val lastPurchasePrice: BigDecimal? = null,
    val targetQuantity: BigDecimal? = null,
    val targetSales: BigDecimal? = null,
    val targetTransfers: BigDecimal? = null,
)

/** The header of any of the three documents; fields a kind does not have are null. */
data class ApprovalDoc(
    val kind: ApprovalKind,
    val trxNo: String,
    val date: String?,
    val customerCode: String? = null,
    val customerName: String? = null,
    val salesUnitCode: String? = null,
    val salesUnitName: String? = null,
    val warehouseCode: String? = null,
    val sourceWarehouse: String? = null,
    val targetWarehouse: String? = null,
    val description: String? = null,
    val customerBalance: BigDecimal? = null,
    val remainingCreditLimit: BigDecimal? = null,
    /** Requests: the price list items added to it are priced from. */
    val priceCode: String? = null,
    /** Still awaiting approval (orders) or open (requests): it can be changed. */
    val open: Boolean,
    val lines: List<ApprovalLine>,
)

/** The device's items, to choose one to add to a request; prices are only shown, the server sets them. */
interface ItemCatalog {
    suspend fun search(text: String): List<ItemEntity>
    suspend fun byScan(code: String): ItemEntity?
    suspend fun price(itemCode: String, priceCode: String): ItemPriceEntity?
}

/** Sums shown under a priced document, as legacy computed them from the lines. */
data class ApprovalTotals(val amount: BigDecimal, val discountPercent: BigDecimal, val tax: BigDecimal)

object ApprovalRules {
    const val ORDER_APPROVER = "order-approver"
    const val BRANCH_MANAGER = "branch-manager"
    private val HUNDRED = BigDecimal(100)
    private val MAX_QUANTITY = BigDecimal("999999999")
    private val MAX_PRICED_QUANTITY = BigDecimal("9999999")
    private val MAX_DISCOUNT = BigDecimal("99.999")

    fun isOrderApprover(p: MeResponse?) = p?.permissions.orEmpty().contains(ORDER_APPROVER)
    fun isBranchManager(p: MeResponse?) =
        p?.permissions.orEmpty().contains(BRANCH_MANAGER) || p?.scope?.branchManager == true

    /** The buttons the user gets, as the server allows them. Legacy showed request buttons to branch managers only. */
    fun actions(kind: ApprovalKind, p: MeResponse?): List<ApprovalAction> = when (kind) {
        ApprovalKind.SALE_ORDER, ApprovalKind.TRANSFER_ORDER ->
            if (isOrderApprover(p)) listOf(ApprovalAction.APPROVE, ApprovalAction.CANCEL) else emptyList()
        ApprovalKind.SALE_REQUEST ->
            if (isBranchManager(p)) listOf(ApprovalAction.TO_ORDER, ApprovalAction.CANCEL) else emptyList()
    }

    /** Lines of orders are changed by approvers; lines of a request by anyone who sees it. */
    fun canChangeLines(kind: ApprovalKind, p: MeResponse?) = kind == ApprovalKind.SALE_REQUEST || isOrderApprover(p)

    /**
     * Legacy: "Say 0 ola bilməz"; the discount is a percentage. The P01 maximum is shown, not enforced, as in legacy.
     * Priced lines go through ERP procedures whose parameters hold a quantity below 10 million and a
     * discount below 100 (DECIMAL(10,3), DECIMAL(5,3)).
     */
    fun checkLine(quantity: BigDecimal?, discount: BigDecimal?, priced: Boolean) {
        val maxQuantity = if (priced) MAX_PRICED_QUANTITY else MAX_QUANTITY
        if (quantity == null || quantity.signum() <= 0 || quantity > maxQuantity) throw SalesException(SalesProblem.BadQuantity)
        if (priced && (discount == null || discount.signum() < 0 || discount > MAX_DISCOUNT)) throw SalesException(SalesProblem.BadDiscount)
    }

    /** An item added to a request: the same limits as a changed request line. */
    fun checkNewLine(quantity: BigDecimal?, discount: BigDecimal?) = checkLine(quantity, discount, priced = true)

    fun overMaxDiscount(l: ApprovalLine) = l.maxDiscount != null && l.discount != null && l.discount > l.maxDiscount

    /** Amount after discounts, the discount as a share of the amount before them, and tax. */
    /**
     * Legacy SaleOrderDetailsActivity's "Məbləğ": the quantity at the discounted price, here as the totals count it
     * (quantity × price less the line's discount amount). Null for lines without a price (transfers).
     */
    fun lineAmount(l: ApprovalLine): BigDecimal? = l.price?.let { p ->
        val gross = l.quantity.multiply(p)
        val discount = l.discountAmount
            ?: gross.multiply(l.discount ?: BigDecimal.ZERO).divide(HUNDRED, 4, RoundingMode.HALF_UP)
        gross - discount
    }

    fun totals(lines: List<ApprovalLine>): ApprovalTotals {
        var gross = BigDecimal.ZERO
        var disc = BigDecimal.ZERO
        var tax = BigDecimal.ZERO
        lines.forEach { l ->
            gross += l.quantity.multiply(l.price ?: BigDecimal.ZERO)
            disc += l.discountAmount ?: BigDecimal.ZERO
            tax += l.taxAmount ?: BigDecimal.ZERO
        }
        val percent = if (gross.signum() == 0) BigDecimal.ZERO else disc.multiply(HUNDRED).divide(gross, 2, RoundingMode.HALF_UP)
        return ApprovalTotals(gross - disc, percent, tax)
    }

    fun line(d: DocumentLineDto) = ApprovalLine(d.lineId, d.itemCode, d.itemName ?: d.itemCode, d.quantity ?: BigDecimal.ZERO,
        d.price, d.discount, d.discountAmount, d.taxAmount, d.taxCode, d.maxDiscount, d.lastSalePrice, d.lastPurchasePrice)

    fun line(d: TransferDocLineDto) = ApprovalLine(d.lineId, d.itemCode, d.itemName ?: d.itemCode, d.quantity ?: BigDecimal.ZERO,
        targetQuantity = d.targetWarehouseQuantity, targetSales = d.targetWarehouseSales, targetTransfers = d.targetWarehouseTransfers)

    fun warehouse(code: String?, name: String?) = listOfNotNull(code, name).joinToString(" - ")
}

/**
 * Approval of sale and transfer orders (legacy "Təsdiqləmələr") and open sale requests (legacy
 * "Sorğu Statistikası"). Online only: each change goes straight to the ERP under the document's lock.
 */
class ApprovalRepository(private val client: ApiClient) {
    private companion object {
        const val AWAITING_APPROVAL = 2
        const val OPEN = 3
    }

    /** The last request list, for the balance and credit limit the request itself does not carry. */
    private val requests = ConcurrentHashMap<String, RequestSummaryDto>()

    suspend fun saleOrders(): List<SaleOrderHeaderDto> = online { client.api().saleOrdersAwaiting() }
    suspend fun transferOrders(): List<TransferOrderHeaderDto> = online { client.api().transferOrdersAwaiting() }
    suspend fun openRequests(): List<RequestSummaryDto> = online { client.api().openRequests() }.also { list ->
        requests.clear()
        list.forEach { requests[it.trxNo] = it }
    }

    suspend fun load(kind: ApprovalKind, trxNo: String): ApprovalDoc = online {
        val api = client.api()
        when (kind) {
            ApprovalKind.SALE_ORDER -> api.saleOrder(trxNo).let { d ->
                val o = d.order
                ApprovalDoc(kind, o.trxNo, o.date, customerName = o.customerName, salesUnitCode = o.salesUnitCode,
                    salesUnitName = o.salesUnitName, warehouseCode = o.warehouseCode, description = o.description,
                    open = o.recStatus == AWAITING_APPROVAL, lines = d.lines.orEmpty().map(ApprovalRules::line))
            }
            ApprovalKind.TRANSFER_ORDER -> api.transferOrder(trxNo).let { d ->
                val o = d.order
                ApprovalDoc(kind, o.trxNo, o.date,
                    sourceWarehouse = ApprovalRules.warehouse(o.sourceWarehouseCode, o.sourceWarehouseName),
                    targetWarehouse = ApprovalRules.warehouse(o.targetWarehouseCode, o.targetWarehouseName),
                    description = o.description, open = o.recStatus == AWAITING_APPROVAL,
                    lines = d.lines.orEmpty().map(ApprovalRules::line))
            }
            ApprovalKind.SALE_REQUEST -> api.saleRequest(trxNo).let { d ->
                val r = d.request
                val s = requests[r.trxNo]
                ApprovalDoc(kind, r.trxNo, r.date, customerCode = r.customerCode, customerName = r.customerName,
                    salesUnitCode = r.salesUnitCode, salesUnitName = s?.salesUnitName, warehouseCode = r.warehouseCode,
                    customerBalance = s?.customerBalance, remainingCreditLimit = s?.remainingCreditLimit,
                    priceCode = r.priceCode, open = r.recStatus == OPEN, lines = d.lines.orEmpty().map(ApprovalRules::line))
            }
        }
    }

    suspend fun lock(kind: ApprovalKind, trxNo: String) {
        online {
            val api = client.api()
            when (kind) {
                ApprovalKind.SALE_ORDER -> api.lockSaleOrder(trxNo)
                ApprovalKind.TRANSFER_ORDER -> api.lockTransferOrder(trxNo)
                ApprovalKind.SALE_REQUEST -> api.lockSaleRequest(trxNo)
            }
        }
    }

    /** Best effort: a lock left behind is removed by opening and leaving the document again. */
    suspend fun unlock(kind: ApprovalKind, trxNo: String) {
        try {
            val api = client.api()
            when (kind) {
                ApprovalKind.SALE_ORDER -> api.unlockSaleOrder(trxNo)
                ApprovalKind.TRANSFER_ORDER -> api.unlockTransferOrder(trxNo)
                ApprovalKind.SALE_REQUEST -> api.unlockSaleRequest(trxNo)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Returns the document's lines as stored after the change. */
    suspend fun changeLine(kind: ApprovalKind, trxNo: String, lineId: Long, quantity: BigDecimal?, discount: BigDecimal?): List<ApprovalLine> {
        ApprovalRules.checkLine(quantity, discount, kind.priced)
        val q = quantity!!
        return online {
            val api = client.api()
            when (kind) {
                ApprovalKind.SALE_ORDER -> api.changeSaleOrderLine(trxNo, lineId, LineChange(q, discount!!)).map(ApprovalRules::line)
                ApprovalKind.SALE_REQUEST -> api.changeSaleRequestLine(trxNo, lineId, LineChange(q, discount!!)).map(ApprovalRules::line)
                ApprovalKind.TRANSFER_ORDER -> api.changeTransferOrderLine(trxNo, lineId, QuantityChange(q)).map(ApprovalRules::line)
            }
        }
    }

    /** Legacy "Mallar": adds an item to an open request; the server sets the price. Returns the lines as stored. */
    suspend fun addRequestLine(trxNo: String, itemCode: String, quantity: BigDecimal?, discount: BigDecimal?): List<ApprovalLine> {
        ApprovalRules.checkNewLine(quantity, discount)
        return online { client.api().addSaleRequestLine(trxNo, NewLine(itemCode, quantity!!, discount!!)).map(ApprovalRules::line) }
    }

    suspend fun deleteLine(kind: ApprovalKind, trxNo: String, lineId: Long): List<ApprovalLine> = online {
        val api = client.api()
        when (kind) {
            ApprovalKind.SALE_ORDER -> api.deleteSaleOrderLine(trxNo, lineId).map(ApprovalRules::line)
            ApprovalKind.SALE_REQUEST -> api.deleteSaleRequestLine(trxNo, lineId).map(ApprovalRules::line)
            ApprovalKind.TRANSFER_ORDER -> api.deleteTransferOrderLine(trxNo, lineId).map(ApprovalRules::line)
        }
    }

    suspend fun run(kind: ApprovalKind, trxNo: String, action: ApprovalAction) {
        online {
            val api = client.api()
            when (kind to action) {
                ApprovalKind.SALE_ORDER to ApprovalAction.APPROVE -> api.approveSaleOrder(trxNo)
                ApprovalKind.SALE_ORDER to ApprovalAction.CANCEL -> api.cancelSaleOrder(trxNo)
                ApprovalKind.TRANSFER_ORDER to ApprovalAction.APPROVE -> api.approveTransferOrder(trxNo)
                ApprovalKind.TRANSFER_ORDER to ApprovalAction.CANCEL -> api.cancelTransferOrder(trxNo)
                ApprovalKind.SALE_REQUEST to ApprovalAction.TO_ORDER -> api.convertSaleRequest(trxNo)
                ApprovalKind.SALE_REQUEST to ApprovalAction.CANCEL -> api.cancelSaleRequest(trxNo)
                else -> error("$action is not a step of a $kind")
            }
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
