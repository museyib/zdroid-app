package az.inci.zdroid.ui.sales

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.ReturnableSaleDto
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.local.CustomerEntity
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.data.local.WarehouseEntity
import az.inci.zdroid.data.sales.ItemOffer
import az.inci.zdroid.data.sales.LevelLimits
import az.inci.zdroid.data.sales.LevelNeeds
import az.inci.zdroid.data.sales.LineLevel
import az.inci.zdroid.data.sales.SalesLevels
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesRepository
import az.inci.zdroid.data.sales.SalesRules
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.toUiText
import java.math.BigDecimal
import kotlinx.coroutines.Job
import az.inci.zdroid.ui.items.ItemInfoRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import az.inci.zdroid.ui.common.UnitPickerRules
import kotlinx.coroutines.launch

/** A full-screen list to choose from. */
sealed interface Pick {
    val query: String
    /** [units]: the customers' sales units, to narrow the list to one ([unit]); shown when there are several. */
    data class Customer(
        override val query: String = "",
        val results: List<CustomerEntity> = emptyList(),
        val units: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
        val unit: String? = null,
    ) : Pick
    data class Item(
        override val query: String = "",
        val results: List<ItemEntity> = emptyList(),
        /** Each row's price in the document's price list (legacy GoodsActivity showed it on the row). */
        val prices: Map<String, BigDecimal> = emptyMap(),
        /** Legacy PARAM_QTY_VISIBLE. */
        val showStock: Boolean = false,
        /** Orders: the order warehouse's stock shown on the rows instead of the device's. */
        val warehouseStock: Map<String, BigDecimal>? = null,
        /** Why the list is not what legacy showed (the warehouse stock could not be loaded). */
        val note: UiText? = null,
    ) : Pick
}

/** The add / change line dialog of orders and van sales. */
data class LineEdit(
    val offer: ItemOffer,
    val lineId: Long? = null,
    val quantity: String = "1",
    val discount: String = "",
    val netPrice: String = "",
    val asNewLine: Boolean = false,
)

/** The return dialog: quantity, then the past sales it is split over. */
data class ReturnEdit(
    val item: ItemEntity,
    val quantity: String = "1",
    val loading: Boolean = false,
    val split: SalesRules.ReturnSplit? = null,
)

data class DocState(
    val doc: SalesDocEntity? = null,
    val lines: List<SalesLineEntity> = emptyList(),
    /** The lines' unit costs (M01), for M%. */
    val unitCosts: Map<String, java.math.BigDecimal> = emptyMap(),
    val warehouses: List<WarehouseEntity> = emptyList(),
    val pick: Pick? = null,
    val lineEdit: LineEdit? = null,
    val returnEdit: ReturnEdit? = null,
    val payDialog: Boolean = false,
    val noteDialog: String? = null,
    val discountDialog: String? = null,
    val lineToDelete: SalesLineEntity? = null,
    /** The customer's unit and the manager's own: the units the document may be booked to. */
    val bookUnits: List<az.inci.zdroid.ui.common.UnitOption> = emptyList(),
    /** A message the user must acknowledge (legacy dialogs). */
    val warning: UiText? = null,
    /** A short message under the header. */
    val message: UiText? = null,
    val busy: Boolean = false,
    /** The cost and level limits of the items seen so far. */
    val levelLimits: LevelLimits = LevelLimits(),
) {
    /** Levels are for documents being written, and not for returns. */
    val showsLevels: Boolean get() = editable && doc?.let { SalesRules.showsProfit(it.type) } == true
    /** The level at the line dialog's discount; null while that is not a number or the limits are not known. */
    val editLevel: LineLevel? get() = lineEdit?.let { e ->
        parseNumber(e.discount)?.let { levelLimits.level(e.offer.item.code, e.offer.price, it, doc?.taxCode) }
    }
    fun lineLevel(l: SalesLineEntity): LineLevel? = levelLimits.level(l.itemCode, l.price, l.discount, doc?.taxCode)
    /** The items whose limits the screen needs now. */
    val levelNeeds: LevelNeeds get() =
        if (!showsLevels) LevelNeeds()
        else LevelNeeds((lines.map { it.itemCode } + listOfNotNull(lineEdit?.offer?.item?.code)).map { it.uppercase() }.toSet(),
            lineEdit?.offer?.item?.code)
    val editable: Boolean get() = doc?.status == DocStatus.DRAFT
    /** Said on the item list, which hides the document's lines; without the list the new line itself shows. */
    fun addedMessage(item: ItemEntity): UiText? =
        if (pick is Pick.Item) UiText.Res(R.string.item_added, listOf(item.name)) else null
    val total: BigDecimal get() = SalesRules.total(lines)
    val profitPercent: BigDecimal? get() = SalesRules.profitPercent(lines, unitCosts)
}

class DocumentViewModel(
    private val docId: Long,
    private val sales: SalesRepository,
    private val data: MasterDataRepository,
    private val outbox: Uploader,
    private val profile: () -> MeResponse?,
    private val unitNames: az.inci.zdroid.ui.common.UnitNames? = null,
    private val salesLevels: SalesLevels? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(DocState())
    val state: StateFlow<DocState> = _state
    private var search: Job? = null
    /** The customer unit [DocState.bookUnits] were made for. */
    private var unitsFor: String? = null
    /** The order warehouse's stock, loaded once per warehouse when the item list opens. */
    private var orderStock: Pair<String, Map<String, BigDecimal>?>? = null

    init {
        viewModelScope.launch {
            sales.observeDoc(docId).combine(sales.observeLines(docId)) { d, l -> d to l }.collect { (d, l) ->
                val costs = sales.unitCosts(l.map { it.itemCode })
                _state.update { it.copy(doc = d, lines = l, unitCosts = costs) }
                if (d != null && d.salesUnitCode != unitsFor) {
                    unitsFor = d.salesUnitCode
                    val own = profile()?.scope?.salesUnitList
                    val codes = UnitPickerRules.bookingUnits(d.salesUnitCode, d.salesUnitName, own, emptyMap()).map { it.code }
                    val names = unitNames?.names(codes).orEmpty()
                    _state.update { it.copy(bookUnits = UnitPickerRules.bookingUnits(d.salesUnitCode, d.salesUnitName, own, names)) }
                }
            }
        }
        viewModelScope.launch {
            val d = sales.doc(docId) ?: return@launch
            _state.update { it.copy(warehouses = sales.warehouseChoices(d.type, profile())) }
        }
        salesLevels?.let { source -> viewModelScope.launch {
            source.follow(_state.map { it.levelNeeds }) { limits -> _state.update { it.copy(levelLimits = limits) } }
        } }
    }

    val type: SalesDocType? get() = _state.value.doc?.type

    private fun fail(e: SalesException) = _state.update { it.copy(message = e.problem.toUiText(), busy = false) }

    private fun guarded(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: SalesException) {
                fail(e)
            }
        }
    }

    private fun requireEditable(): Boolean {
        if (_state.value.editable) return true
        val d = _state.value.doc
        val locked = d?.status == DocStatus.READY && d.attempts > 0
        _state.update { it.copy(message = UiText.Res(if (locked) R.string.doc_locked_waiting else R.string.doc_changes_not_allowed)) }
        return false
    }

    fun dismissWarning() = _state.update { it.copy(warning = null) }

    // --- customer -------------------------------------------------------------------------------

    fun pickCustomer() {
        if (!requireEditable()) return
        _state.update { it.copy(pick = Pick.Customer(unit = data.unitFilter.value), message = null) }
        onQuery("")
        viewModelScope.launch {
            val units = data.customerUnits().map { az.inci.zdroid.ui.common.UnitOption(it.code, it.name) }
            _state.update { s -> (s.pick as? Pick.Customer)?.let { s.copy(pick = it.copy(units = units, unit = data.unitFilter.value)) } ?: s }
        }
    }

    /** Narrows the customer list to one sales unit (null: all); remembered for payments and customers too. */
    fun setCustomerUnit(unit: String?) {
        val pick = _state.value.pick as? Pick.Customer ?: return
        data.unitFilter.value = unit
        _state.update { it.copy(pick = pick.copy(unit = unit)) }
        onQuery(pick.query)
    }

    /** Books the document to the customer's unit or to one of the manager's own. */
    fun setBookUnit(code: String?) {
        if (!requireEditable()) return
        val name = _state.value.bookUnits.firstOrNull { it.code == code }?.name
        guarded { sales.setBookUnit(docId, code, name) }
    }

    /** The list's last message goes with it. */
    fun closePick() = _state.update { it.copy(pick = null, message = null) }

    fun onQuery(q: String) {
        val pick = _state.value.pick ?: return
        _state.update {
            it.copy(pick = when (pick) {
                is Pick.Customer -> pick.copy(query = q)
                is Pick.Item -> pick.copy(query = q)
            })
        }
        search?.cancel()
        search = viewModelScope.launch {
            delay(200)
            val t = type
            when (pick) {
                is Pick.Customer -> {
                    // Legacy: orders and van sales list only customers with credit left.
                    val found = data.searchCustomers(q).filter {
                        t == SalesDocType.RETURN || SalesRules.availableCredit(it.creditLimit, it.balance).signum() > 0
                    }
                    _state.update { s -> (s.pick as? Pick.Customer)?.let { s.copy(pick = it.copy(results = found)) } ?: s }
                }
                is Pick.Item -> {
                    val whs = _state.value.doc?.warehouseCode?.takeIf { t == SalesDocType.ORDER && it.isNotBlank() }
                    val stock = whs?.let { w ->
                        orderStock?.takeIf { it.first == w }?.second ?: sales.warehouseStock(w).also { orderStock = w to it }
                    }
                    val found = when {
                        stock != null -> data.order.value.let { o ->
                            SalesRules.itemsHeld(data.searchItems(q, limit = 5000), stock, o.sort == az.inci.zdroid.data.ItemSort.STOCK, o.reverse)
                        }
                        else -> data.searchItems(q, inStockOnly = t != null && SalesRules.listsOnlyStock(t))
                    }
                    val prices = data.pricesOf(found, sales.priceCode(docId, profile()))
                    val showStock = ItemInfoRules.showsStock(profile())
                    val note = if (whs != null && stock == null) UiText.Res(R.string.order_stock_unknown, listOf(whs)) else null
                    _state.update { s ->
                        (s.pick as? Pick.Item)?.let {
                            s.copy(pick = it.copy(results = found, prices = prices, showStock = showStock, warehouseStock = stock, note = note))
                        } ?: s
                    }
                }
            }
        }
    }

    fun chooseCustomer(c: CustomerEntity) = guarded {
        sales.setCustomer(docId, c)
        _state.update {
            it.copy(pick = null, message = null,
                warning = if (c.taxCode.equals("V18", true)) UiText.Res(R.string.tax_warning) else null)
        }
    }

    // --- header ---------------------------------------------------------------------------------

    fun setWarehouse(code: String) = guarded { if (requireEditable()) sales.setWarehouse(docId, code) }
    fun setTaxed(taxed: Boolean) = guarded {
        if (requireEditable()) {
            sales.setTaxed(docId, taxed)
            if (taxed) _state.update { it.copy(warning = UiText.Res(R.string.tax_warning)) }
        }
    }

    fun editNote() { if (requireEditable()) _state.update { it.copy(noteDialog = it.doc?.note.orEmpty()) } }
    fun onNote(v: String) = _state.update { it.copy(noteDialog = v) }
    fun saveNote() = guarded {
        sales.setNote(docId, _state.value.noteDialog.orEmpty())
        _state.update { it.copy(noteDialog = null) }
    }
    fun closeNote() = _state.update { it.copy(noteDialog = null) }

    fun editDiscountAll() { if (requireEditable()) _state.update { it.copy(discountDialog = "") } }
    fun onDiscountAll(v: String) = _state.update { it.copy(discountDialog = v) }
    fun closeDiscountAll() = _state.update { it.copy(discountDialog = null) }
    fun applyDiscountAll() = guarded {
        val d = parseNumber(_state.value.discountDialog.orEmpty())
            ?: return@guarded _state.update { it.copy(message = UiText.Res(R.string.discount_not_valid)) }
        sales.discountAll(docId, d)
        _state.update { it.copy(discountDialog = null) }
    }

    // --- adding items ---------------------------------------------------------------------------

    private fun canAdd(): Boolean {
        if (!requireEditable()) return false
        if (_state.value.doc?.customerCode == null) {
            _state.update { it.copy(message = UiText.Res(R.string.select_customer)) }
            return false
        }
        return true
    }

    fun pickItem() {
        if (!canAdd()) return
        orderStock = null // fresh stock each time the list opens
        _state.update { it.copy(pick = Pick.Item(), message = null) }
        onQuery("")
    }

    fun onScan(barcode: String) {
        if (_state.value.pick is Pick.Customer || _state.value.lineEdit != null || _state.value.returnEdit != null) return
        if (!canAdd()) return
        viewModelScope.launch {
            val item = data.itemByScan(barcode)?.item
            if (item == null) _state.update { it.copy(message = UiText.Res(R.string.item_not_found)) }
            else chooseItem(item)
        }
    }

    /** The item list, if open, stays under the dialog so that items can be added one after another; the user closes it. */
    fun chooseItem(item: ItemEntity) = guarded {
        _state.update { it.copy(message = null) }
        if (type == SalesDocType.RETURN) {
            _state.update { it.copy(returnEdit = ReturnEdit(item)) }
            return@guarded
        }
        val offer = sales.offer(docId, item, profile())
        if (offer.available != null && offer.available.signum() <= 0) {
            _state.update { it.copy(message = UiText.Res(R.string.stock_exceeded, listOf(qty(offer.available)))) }
            return@guarded
        }
        // Legacy: the discount starts at the price list's maximum.
        _state.update { it.copy(lineEdit = lineEdit(offer, null, BigDecimal.ONE, offer.maxDiscount)) }
    }

    private fun lineEdit(offer: ItemOffer, lineId: Long?, quantity: BigDecimal, discount: BigDecimal) = LineEdit(
        offer, lineId, qty(quantity), qty(discount), SalesRules.netPrice(offer.price, discount).stripTrailingZeros().toPlainString(),
    )

    fun editLine(line: SalesLineEntity) = guarded {
        if (!requireEditable() || type == SalesDocType.RETURN) return@guarded
        val item = data.itemByScan(line.itemCode)?.item ?: ItemEntity(line.itemCode, null, line.itemName, null, null, null, false)
        val offer = sales.offer(docId, item, profile(), exceptLine = line.id)
            .copy(price = line.price, maxDiscount = line.maxDiscount ?: BigDecimal.ZERO)
        _state.update { it.copy(lineEdit = lineEdit(offer, line.id, line.quantity, line.discount)) }
    }

    fun onLineQuantity(v: String) = _state.update { s -> s.copy(lineEdit = s.lineEdit?.copy(quantity = v)) }
    fun onLineNewLine(v: Boolean) = _state.update { s -> s.copy(lineEdit = s.lineEdit?.copy(asNewLine = v)) }

    /** Discount and discounted price follow each other, as in the legacy dialog. */
    fun onLineDiscount(v: String) = _state.update { s ->
        val e = s.lineEdit ?: return@update s
        val net = parseNumber(v)?.let { SalesRules.netPrice(e.offer.price, it).stripTrailingZeros().toPlainString() } ?: e.netPrice
        s.copy(lineEdit = e.copy(discount = v, netPrice = net))
    }

    fun onLineNetPrice(v: String) = _state.update { s ->
        val e = s.lineEdit ?: return@update s
        val disc = parseNumber(v)?.let { SalesRules.discountFor(e.offer.price, it).stripTrailingZeros().toPlainString() } ?: e.discount
        s.copy(lineEdit = e.copy(netPrice = v, discount = disc))
    }

    fun closeLine() = _state.update { it.copy(lineEdit = null) }

    fun confirmLine() = guarded {
        val e = _state.value.lineEdit ?: return@guarded
        val q = parseNumber(e.quantity) ?: return@guarded _state.update { it.copy(message = UiText.Res(R.string.quantity_not_valid)) }
        val d = parseNumber(e.discount) ?: return@guarded _state.update { it.copy(message = UiText.Res(R.string.discount_not_valid)) }
        if (e.lineId == null) sales.addItem(docId, e.offer, q, d, e.asNewLine)
        else sales.updateLine(docId, e.lineId, q, d, profile())
        val over = type == SalesDocType.SALE && d > e.offer.maxDiscount
        _state.update {
            it.copy(lineEdit = null, message = if (e.lineId == null) it.addedMessage(e.offer.item) else null, warning = if (over) UiText.Res(R.string.discount_overflow_warning) else null)
        }
    }

    fun askDeleteLine(line: SalesLineEntity) { if (requireEditable()) _state.update { it.copy(lineToDelete = line) } }
    fun cancelDeleteLine() = _state.update { it.copy(lineToDelete = null) }
    fun deleteLine() = guarded {
        val l = _state.value.lineToDelete ?: return@guarded
        sales.deleteLine(docId, l.id)
        _state.update { it.copy(lineToDelete = null) }
    }

    // --- returns --------------------------------------------------------------------------------

    fun onReturnQuantity(v: String) = _state.update { s -> s.copy(returnEdit = s.returnEdit?.copy(quantity = v, split = null)) }
    fun closeReturn() = _state.update { it.copy(returnEdit = null) }

    fun findSales() {
        val e = _state.value.returnEdit ?: return
        val q = parseNumber(e.quantity)
        if (q == null || q.signum() <= 0) {
            _state.update { it.copy(message = UiText.Res(R.string.quantity_not_valid)) }
            return
        }
        _state.update { it.copy(returnEdit = e.copy(loading = true), message = null) }
        viewModelScope.launch {
            try {
                val found: List<ReturnableSaleDto> = sales.returnableSales(docId, e.item.code, q)
                if (found.isEmpty()) {
                    _state.update { it.copy(returnEdit = null, message = UiText.Res(R.string.no_sales_for_item)) }
                    return@launch
                }
                val split = SalesRules.splitReturn(found, q)
                _state.update {
                    it.copy(
                        returnEdit = e.copy(loading = false, split = split),
                        warning = if (split.excess.signum() > 0) UiText.Res(R.string.over_return,
                            listOf(qty(split.returnable), qty(split.excess))) else null,
                    )
                }
            } catch (ex: SalesException) {
                _state.update { it.copy(returnEdit = e.copy(loading = false), message = ex.problem.toUiText()) }
            }
        }
    }

    fun addReturn() = guarded {
        val e = _state.value.returnEdit ?: return@guarded
        val split = e.split ?: return@guarded
        sales.addReturn(docId, e.item, split)
        _state.update { it.copy(returnEdit = null, message = it.addedMessage(e.item)) }
    }

    // --- saving and sending ---------------------------------------------------------------------

    fun askSave() {
        val s = _state.value
        if (!requireEditable()) return
        val problem = when {
            s.doc?.customerCode == null -> R.string.select_customer
            s.lines.isEmpty() -> R.string.document_is_empty
            else -> null
        }
        _state.update { if (problem != null) it.copy(message = UiText.Res(problem)) else it.copy(payDialog = true) }
    }

    fun closePay() = _state.update { it.copy(payDialog = false) }

    fun save(payMethod: String) = guarded {
        _state.update { it.copy(payDialog = false, busy = true, message = UiText.Res(R.string.saved_queued)) }
        sales.save(docId, payMethod)
        sendNow()
    }

    fun send() = guarded {
        _state.update { it.copy(busy = true, message = null) }
        sendNow()
    }

    private suspend fun sendNow() {
        val r = outbox.sendAll()
        val d = sales.doc(docId)
        val msg = when {
            d?.status == DocStatus.SENT && d.resultType == SalesDocType.SALE_OVER_DISCOUNT ->
                UiText.Res(R.string.sent_over_discount, listOf(d.overDiscountItems.orEmpty()))
            d?.status == DocStatus.SENT -> UiText.Res(R.string.sent_ok)
            r.lastError != null -> r.lastError.toUiText()
            else -> null
        }
        _state.update { it.copy(busy = false, message = msg) }
    }

    fun reopen() = guarded {
        sales.reopen(docId)
        _state.update { it.copy(message = null) }
    }

    fun canReopen(): Boolean = _state.value.doc?.let(sales::canReopen) ?: false
}
