package az.inci.zdroid.ui.reports

import androidx.annotation.StringRes
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.BrandTurnoverDto
import az.inci.zdroid.api.DocumentReportDto
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.ReportEntryDto
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.qty
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException

/** What a report asks for before it is shown. */
enum class ReportParam {
    /** From and to date, inclusive. */
    PERIOD,
    /** One of the user's sales units, or all of them. */
    SALES_UNIT,
    YEAR,
    MONTH,
    CUSTOMER,
    ITEM,
    /** One of the user's warehouses; the user's own when left out. */
    WAREHOUSE,
    /** Part of an item code or name, to narrow a customer's transactions. */
    ITEM_FILTER,
    /** Orders or deliveries (order status), as legacy's two radio buttons. */
    DELIVERIES,
    /** Turnover by category, producer or brand, as legacy's three choices. */
    TURNOVER_VIEW,
    /** Transaction type codes, as legacy's "Əməl. koduna görə" (customer transactions). */
    TRX_TYPES,
}

/**
 * The reports of the legacy "Hesabatlar" menu that open here, by the key the server's menu
 * (`GET /reports`) gives them. [CUSTOMER_DOCUMENTS] is not on the menu: it opens from order status.
 */
enum class ReportKind(val key: String, @param:StringRes val title: Int, val params: Set<ReportParam>) {
    TURNOVER("sales-unit-turnover", R.string.r_turnover, setOf(ReportParam.PERIOD, ReportParam.SALES_UNIT, ReportParam.TURNOVER_VIEW)),
    MONTHLY_TARGETS("sales-targets-monthly", R.string.r_monthly_targets, setOf(ReportParam.YEAR, ReportParam.MONTH)),
    YEARLY_TARGETS("sales-targets-yearly", R.string.r_yearly_targets, setOf(ReportParam.YEAR, ReportParam.SALES_UNIT)),
    CUSTOMER_BALANCES("customer-balances", R.string.r_customer_balances, setOf(ReportParam.PERIOD, ReportParam.SALES_UNIT)),
    /** The customer may be left out, as in legacy: then an item, a keyword or a type must narrow it. */
    CUSTOMER_TRANSACTIONS("customer-transactions", R.string.r_customer_transactions,
        setOf(ReportParam.CUSTOMER, ReportParam.ITEM, ReportParam.PERIOD, ReportParam.ITEM_FILTER, ReportParam.TRX_TYPES)),
    ORDER_STATUS("order-status", R.string.r_order_status, setOf(ReportParam.SALES_UNIT, ReportParam.DELIVERIES)),
    CUSTOMER_SALES("customer-sales", R.string.r_customer_sales, setOf(ReportParam.CUSTOMER, ReportParam.PERIOD, ReportParam.SALES_UNIT)),
    STOCK_MOVEMENT("stock-movement", R.string.r_stock_movement, setOf(ReportParam.ITEM, ReportParam.WAREHOUSE, ReportParam.PERIOD)),
    CUSTOMER_CATEGORY_SALES("customer-category-sales", R.string.r_customer_category_sales,
        setOf(ReportParam.CUSTOMER, ReportParam.PERIOD, ReportParam.SALES_UNIT)),
    DELETED_PICKS("deleted-picks", R.string.r_deleted_picks, setOf(ReportParam.PERIOD, ReportParam.SALES_UNIT)),
    EXCHANGE_ITEMS("exchange-items", R.string.r_exchange_items, emptySet()),
    CUSTOMER_DOCUMENTS("customer-documents", R.string.r_customer_documents, setOf(ReportParam.DELIVERIES));

    /** Shown as soon as the screen opens: nothing to choose first. */
    val runsAtOnce get() = params.none { it in REQUIRED }

    companion object {
        private val REQUIRED = setOf(ReportParam.CUSTOMER, ReportParam.ITEM)
        fun byKey(key: String): ReportKind? = entries.firstOrNull { it.key == key && it != CUSTOMER_DOCUMENTS }
    }
}

/** Where a menu entry leads. Some open screens the app already has. */
sealed interface MenuTarget {
    data class Report(val kind: ReportKind) : MenuTarget
    data object OpenRequests : MenuTarget
    data object TransferStatus : MenuTarget
    data object Approvals : MenuTarget
    /** "Kredit limiti təyin et": a customer is chosen from the customers screen, then their account. */
    data object Customers : MenuTarget
    /** "Satış əmsal hesabatı": a web page from the API, narrowed to the user's units. */
    data object SalesRatio : MenuTarget

    companion object {
        /** Null for menu entries this app does not have. */
        fun of(key: String): MenuTarget? = when (key) {
            "open-requests" -> OpenRequests
            "transfer-status" -> TransferStatus
            "approvals" -> Approvals
            "credit-limits" -> Customers
            "sales-ratio" -> SalesRatio
            else -> ReportKind.byKey(key)?.let(::Report)
        }
    }
}

data class Choice(val code: String, val name: String?) {
    val label get() = listOfNotNull(code, name?.takeIf { it.isNotBlank() }).joinToString(" - ")
}

data class ReportInput(
    val from: LocalDate,
    val to: LocalDate,
    val salesUnit: String? = null,
    val year: Int = to.year,
    val month: Int = to.monthValue,
    val customer: Choice? = null,
    val item: Choice? = null,
    val warehouse: String? = null,
    val itemFilter: String = "",
    val deliveries: Boolean = false,
    val view: TurnoverView = TurnoverView.CATEGORY,
    /** Transaction type codes as typed: numbers separated by commas or spaces. */
    val types: String = "",
) {
    companion object {
        /** Legacy opened reports on the current month so far. */
        fun startingAt(today: LocalDate) = ReportInput(from = today.withDayOfMonth(1), to = today)
    }
}

sealed interface ReportLink {
    /** Order status → the customer's open orders or deliveries. */
    data class CustomerDocuments(val customer: Choice, val deliveries: Boolean) : ReportLink
    /** A document with its lines; a [refused] order can be cancelled there. */
    data class Document(val trxNo: String, val refused: Boolean = false) : ReportLink
    /** Customer balances → the customer's transactions over the same period (legacy BPTrxReport). */
    data class CustomerTransactions(val customer: Choice, val from: LocalDate, val to: LocalDate) : ReportLink
    /** Customer balances, long press → the customer's account: credit limit and targets (legacy CreditLimitActivity). */
    data class CustomerAccount(val customer: Choice) : ReportLink
    /** Customer balances → the customer's open credit-memo requests, shown over the report. */
    data class CreditMemos(val customer: Choice, val salesUnit: String?) : ReportLink
}

/**
 * A column of a report table. [label] is a string resource; [title] replaces it for columns named by the data
 * (turnover categories). Numbers are right-aligned and sort as numbers. [width] is in dp.
 */
data class ReportColumn(
    @param:StringRes val label: Int,
    val numeric: Boolean = false,
    val width: Int = if (numeric) 96 else 150,
    val title: String? = null,
)

/** Legacy's target bar colours. */
enum class Band { RED, YELLOW, GREEN, BLUE, GREY }

/** Legacy SBETOReportActivity's choices: sales per category, or per producer or brand grouped by sales unit. */
enum class TurnoverView(@StringRes val label: Int) {
    CATEGORY(R.string.by_category),
    PRODUCER(R.string.by_producer),
    BRAND(R.string.by_brand),
}

/** A share collected, as legacy's target bar showed it. */
data class Progress(val percent: BigDecimal, val band: Band)

/** The rows' sort: by [column], highest first when [descending]. */
data class ReportOrder(val column: Int, val descending: Boolean)

data class ReportRow(
    /** One text per column of [ReportResult.columns]. */
    val cells: List<String?>,
    /** Shown in the error colours, as legacy painted such rows red. */
    val highlight: Boolean = false,
    val link: ReportLink? = null,
    /** Opened by a long press. */
    val longLink: ReportLink? = null,
    /** Cells that open something themselves, by column, as legacy's tappable cells. */
    val cellLinks: Map<Int, ReportLink> = emptyMap(),
    /** Cells drawn as a coloured bar under their text, by column (targets). */
    val progress: Map<Int, Progress> = emptyMap(),
    /** Cells in the error colour, by column (a missing target). */
    val alertCells: Set<Int> = emptySet(),
    /** Rows of one group stay together when sorted or filtered: a [heading] row, then its members. */
    val group: Int? = null,
    /** The group's own row (a sales unit with its total), drawn in bold above its members. */
    val heading: Boolean = false,
) {
    fun matches(filter: String) = filter.isBlank() || cells.any { it?.contains(filter.trim(), ignoreCase = true) == true }
}

data class ReportResult(
    val columns: List<ReportColumn>,
    val rows: List<ReportRow>,
    /** The totals row, one text per column (null where there is none); its first empty text cell says "Cəmi". */
    val totals: List<String?>? = null,
    /** Lines under the table that belong to no column. */
    val notes: List<UiText> = emptyList(),
    /** The order rows start in; null keeps the server's. */
    val defaultOrder: ReportOrder? = null,
    /** Shown as legacy's cards instead of the table (turnover); the rows stay for printing. */
    val cards: ReportCards? = null,
)

/**
 * One sales unit as legacy's turnover list drew it: its name (and total) in bold, its figures two by two,
 * then a line per category, producer or brand.
 */
data class ReportCard(
    val title: String,
    val total: String? = null,
    val fields: List<Pair<Int, String>> = emptyList(),
    @StringRes val linesCaption: Int? = null,
    val lines: List<Pair<String, String>> = emptyList(),
) {
    /** Kept whole when its title matches, otherwise with the lines that match; null when nothing does. */
    fun filtered(filter: String): ReportCard? {
        val f = filter.trim()
        if (f.isEmpty() || title.contains(f, ignoreCase = true)) return this
        val m = lines.filter { it.first.contains(f, ignoreCase = true) }
        return if (m.isEmpty()) null else copy(lines = m)
    }
}

/** The cards and legacy's grey footer with the totals. */
data class ReportCards(val cards: List<ReportCard>, val footer: List<Pair<Int, String>>)

object ReportRules {
    private val HUNDRED = BigDecimal(100)

    /** The user's root sales units (PARAM_MANAGER), offered for the sales-unit choice. */
    fun salesUnits(p: MeResponse?): List<String> = split(p?.scope?.salesUnitList)

    /** The user's warehouses (own, order warehouse, warehouse list), as the server allows them. */
    fun warehouses(p: MeResponse?): List<String> = p?.scope.let { s ->
        (listOfNotNull(s?.warehouse, s?.orderWarehouse) + split(s?.warehouseList))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.uppercase() }
    }

    /**
     * Turnover and turnover by brand take one sales unit: with a single root that is the one,
     * otherwise the user must choose (the server answers 400 sales_unit_required).
     */
    fun needsOneUnit(kind: ReportKind) = kind == ReportKind.TURNOVER

    /** Legacy's target reports offer the years from this one on. */
    const val FIRST_TARGET_YEAR = 2013

    /**
     * Legacy SBETargetReportActivity: the share collected; with no target, 100 when anything was collected and
     * 0 when not, drawn grey. Red under 50, yellow under 90, green up to 100, blue above.
     */
    fun progress(collected: BigDecimal?, target: BigDecimal?): Progress {
        val c = collected ?: BigDecimal.ZERO
        if (target == null || target.signum() == 0) return Progress(if (c.signum() > 0) HUNDRED else BigDecimal.ZERO, Band.GREY)
        val p = c.multiply(HUNDRED).divide(target, 1, RoundingMode.HALF_UP)
        return Progress(p, when {
            p < BigDecimal(50) -> Band.RED
            p < BigDecimal(90) -> Band.YELLOW
            p <= HUNDRED -> Band.GREEN
            else -> Band.BLUE
        })
    }

    private const val MAX_TYPES = 20

    /** Typed transaction type codes, once each; null when they are not numbers or more than the server takes. */
    fun types(text: String): List<Int>? {
        val parts = text.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }
        val codes = parts.map { it.toIntOrNull()?.takeIf { n -> n > 0 } ?: return null }.distinct()
        return codes.takeIf { it.size <= MAX_TYPES }
    }

    /** A period the server accepts: from ≤ to, at most 366 days. */
    fun checkPeriod(from: LocalDate, to: LocalDate) {
        if (from.isAfter(to)) throw SalesException(SalesProblem.Api(ApiError(400, "invalid_period", "from is after to")))
        if (from.plusDays(366).isBefore(to)) throw SalesException(SalesProblem.Api(ApiError(400, "period_too_long", "longer than 366 days")))
    }

    /**
     * Rows in [order]: numeric columns by number, others by text ignoring case. Rows with nothing in the
     * column go last either way. Grouped rows stay under their heading: the groups are ordered by their
     * headings, and the members within each group.
     */
    fun sorted(rows: List<ReportRow>, columns: List<ReportColumn>, order: ReportOrder?): List<ReportRow> {
        if (rows.none { it.group != null }) return sortedBy(rows, columns, order) { it }
        val groups = rows.groupBy { it.group }.values.map { g -> g.filter { it.heading } to g.filterNot { it.heading } }
        return sortedBy(groups, columns, order) { it.first.firstOrNull() ?: it.second.first() }
            .flatMap { (head, members) -> head + sortedBy(members, columns, order) { it } }
    }

    private fun <T> sortedBy(items: List<T>, columns: List<ReportColumn>, order: ReportOrder?, row: (T) -> ReportRow): List<T> {
        val column = order?.let { columns.getOrNull(it.column) } ?: return items
        fun key(t: T): Comparable<*>? = row(t).cells.getOrNull(order.column)?.trim()?.takeIf { it.isNotEmpty() && it != "-" }?.let {
            if (column.numeric) it.toBigDecimalOrNull() else it.lowercase()
        }
        val (with, without) = items.partition { key(it) != null }
        val ascending = with.sortedWith { a, b -> compareValues(key(a), key(b)) }
        return (if (order.descending) ascending.reversed() else ascending) + without
    }

    /**
     * Rows matching [filter]. A group whose heading matches is kept whole; otherwise its heading stays above
     * the members that match.
     */
    fun filtered(rows: List<ReportRow>, filter: String): List<ReportRow> {
        if (filter.isBlank()) return rows
        return rows.groupBy { it.group }.flatMap { (group, g) ->
            val head = g.filter { it.heading }
            when {
                group == null -> g.filter { it.matches(filter) }
                head.any { it.matches(filter) } -> g
                else -> g.filter { !it.heading && it.matches(filter) }.let { m -> if (m.isEmpty()) m else head + m }
            }
        }
    }

    /**
     * Legacy's producer and brand views: per sales unit a heading with its total, then the producers
     * (or brands, whatever their producer) with what they sold, as legacy summed them on the device.
     */
    fun grouped(rows: List<BrandTurnoverDto>, view: TurnoverView): ReportResult {
        val units = rows.groupBy { it.salesUnitCode.orEmpty().trim() }
        val out = mutableListOf<ReportRow>()
        units.values.forEachIndexed { index, unitRows ->
            val first = unitRows.first()
            out += ReportRow(listOf(name(first.salesUnitCode, first.salesUnitName), null, money(unitRows.total { it.amount })),
                group = index, heading = true)
            unitRows.groupBy { r ->
                if (view == TurnoverView.PRODUCER) name(r.producerCode, r.producerName) else r.brand.orEmpty().trim()
            }.forEach { (key, members) ->
                out += ReportRow(listOf(null, key.ifEmpty { "-" }, money(members.total { it.amount })), group = index)
            }
        }
        return ReportResult(
            listOf(text(R.string.p_sales_unit, 170), text(if (view == TurnoverView.PRODUCER) R.string.c_producer else R.string.p_brand, 170),
                number(R.string.p_amount, 110)),
            out,
            totals = listOf(null, null, money(rows.total { it.amount })),
            defaultOrder = ReportOrder(column = 2, descending = true),
            cards = ReportCards(
                units.values.map { unitRows ->
                        val first = unitRows.first()
                        ReportCard(name(first.salesUnitCode, first.salesUnitName), total = money(unitRows.total { it.amount }),
                            lines = unitRows.groupBy { r ->
                                if (view == TurnoverView.PRODUCER) name(r.producerCode, r.producerName) else r.brand.orEmpty().trim()
                            }.map { (key, m) -> key.ifEmpty { "-" } to m.total { it.amount } }
                                .sortedByDescending { it.second }.map { it.first to money(it.second) }) to unitRows.total { it.amount }
                }.sortedByDescending { it.second }.map { it.first },
                footer = listOf(R.string.p_gross to money(rows.total { it.amount })),
            ),
        )
    }

    /**
     * Legacy BpOrderStatusDocDetailsActivity's lines: code, name, quantity, price, discount, the discounted price
     * (to 4 decimals, as legacy showed it) and the discount amount; and the line amount.
     */
    fun documentLines(lines: List<az.inci.zdroid.api.DocumentReportLineDto>): ReportResult = ReportResult(
        listOf(text(R.string.p_code, 100), text(R.string.p_name, 200), number(R.string.c_quantity, 80), number(R.string.price, 90),
            number(R.string.p_discount_percent, 90), number(R.string.discount_price, 110), number(R.string.discount_amount, 110),
            number(R.string.p_amount, 100)),
        lines.map { l ->
            ReportRow(listOf(l.itemCode, l.itemName, qty(l.quantity), money(l.price), qty(l.discountPercent),
                discountedPrice(l.price, l.discountPercent)?.toPlainString(), money(l.discountAmount), money(l.amount)))
        },
        totals = listOf(null, null, null, null, null, null, money(lines.total { it.discountAmount }), money(lines.total { it.amount })),
    )

    fun discountedPrice(price: BigDecimal?, percent: BigDecimal?): BigDecimal? = price?.let {
        it.multiply(BigDecimal(100).subtract(percent ?: BigDecimal.ZERO)).divide(BigDecimal(100), 4, RoundingMode.HALF_UP)
    }

    private fun split(s: String?) = s.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

private fun text(@StringRes label: Int, width: Int = 150) = ReportColumn(label, numeric = false, width = width)
private fun number(@StringRes label: Int, width: Int = 96) = ReportColumn(label, numeric = true, width = width)
private fun <T> List<T>.total(f: (T) -> BigDecimal?): BigDecimal = sumOf { f(it) ?: BigDecimal.ZERO }
private fun name(code: String?, name: String?) = Choice(code.orEmpty(), name).label

/** Runs the reports against the API and lays their rows out as tables for the one report screen. */
class ReportRunner(private val client: ApiClient) {

    suspend fun menu(): List<ReportEntryDto> = online { client.api().reports() }

    /** The units a report may be run for: the user's and every subunit, with names. */
    suspend fun salesUnits(): List<az.inci.zdroid.ui.common.UnitOption> = online {
        client.api().salesUnits().map { az.inci.zdroid.ui.common.UnitOption(it.code.trim(), it.name?.trim()) }
    }

    suspend fun run(kind: ReportKind, input: ReportInput): ReportResult {
        if (ReportParam.PERIOD in kind.params) ReportRules.checkPeriod(input.from, input.to)
        val from = input.from.toString()
        val to = input.to.toString()
        val unit = input.salesUnit?.takeIf { it.isNotBlank() }
        return online {
            val api = client.api()
            when (kind) {
                ReportKind.TURNOVER -> if (input.view == TurnoverView.CATEGORY) {
                    turnover(api.turnover(unit, from, to))
                } else {
                    ReportRules.grouped(api.turnoverByBrand(unit, from, to), input.view)
                }
                ReportKind.MONTHLY_TARGETS -> {
                    val rows = api.monthlyTargets(input.year, input.month)
                    ReportResult(
                        listOf(text(R.string.p_sales_unit, 180), number(R.string.c_collected), number(R.string.c_target), number(R.string.c_percent, 110)),
                        rows.map { r -> targetRow(name(r.salesUnitCode, r.salesUnitName), r.collected, r.target) },
                        totals = listOf(null) + target(rows.total { it.collected }, rows.total { it.target }),
                    )
                }
                ReportKind.YEARLY_TARGETS -> {
                    val rows = api.yearlyTargets(input.year, unit)
                    ReportResult(
                        listOf(text(R.string.c_month, 110), number(R.string.c_collected), number(R.string.c_target), number(R.string.c_percent, 110)),
                        rows.map { r -> targetRow(monthName(r.month), r.collected, r.target) },
                        totals = listOf(null) + target(rows.total { it.collected }, rows.total { it.target }),
                    )
                }
                ReportKind.CUSTOMER_BALANCES -> balances(api.customerBalances(unit, from, to), input)
                ReportKind.CUSTOMER_TRANSACTIONS -> transactions(api, input, from, to)
                ReportKind.ORDER_STATUS -> if (input.deliveries) {
                    ReportResult(
                        listOf(text(R.string.p_customer, 180), text(R.string.p_sales_unit), number(R.string.c_documents, 80), text(R.string.p_warehouse, 80)),
                        api.deliveryStatus(unit).map { r ->
                            val c = Choice(r.customerCode.orEmpty(), r.customerName)
                            ReportRow(listOf(c.label, name(r.salesUnitCode, r.salesUnitName), r.documents.toString(), r.warehouseCode),
                                link = ReportLink.CustomerDocuments(c, deliveries = true))
                        },
                    )
                } else {
                    val counts = listOf(R.string.c_documents, R.string.c_open, R.string.c_pending, R.string.c_awaiting_approval, R.string.c_approved,
                        R.string.c_lines, R.string.c_not_picked, R.string.c_to_pick, R.string.c_in_progress, R.string.c_assigned,
                        R.string.c_partly_picked, R.string.c_picked, R.string.c_cancelled)
                    ReportResult(
                        listOf(text(R.string.p_customer, 180), text(R.string.p_sales_unit), text(R.string.p_warehouse, 80)) +
                            counts.map { number(it, 84) },
                        api.orderStatus(unit).map { r ->
                            val c = Choice(r.customerCode.orEmpty(), r.customerName)
                            val s = r.byStatus
                            val p = r.linesByPickStatus
                            ReportRow(
                                listOf(c.label, name(r.salesUnitCode, r.salesUnitName), r.warehouseCode) +
                                    listOf(r.orders, s?.open, s?.pending, s?.awaitingApproval, s?.approved, r.lines,
                                        p?.notPicked, p?.toPick, p?.inProgress, p?.assigned, p?.partlyPicked, p?.picked, p?.cancelled)
                                        .map { it?.toString() },
                                highlight = (p?.cancelled ?: 0) > 0,
                                link = ReportLink.CustomerDocuments(c, deliveries = false))
                        },
                    )
                }
                ReportKind.CUSTOMER_DOCUMENTS -> {
                    val c = input.customer ?: throw SalesException(SalesProblem.NoCustomer)
                    val docs = if (input.deliveries) api.customerDeliveries(c.code) else api.customerOpenOrders(c.code)
                    ReportResult(
                        listOf(text(R.string.p_document_no, 130), text(R.string.p_date, 100), number(R.string.p_amount), text(R.string.p_warehouse),
                            text(R.string.p_sales_unit), text(R.string.c_status, 140)) +
                            (if (input.deliveries) listOf(text(R.string.c_ship_status, 130), text(R.string.c_driver)) else emptyList()),
                        docs.map { d ->
                            ReportRow(
                                listOf(d.trxNo, d.date, money(d.amount), name(d.warehouseCode, d.warehouseName), name(d.salesUnitCode, d.salesUnitName),
                                    // Legacy: an order shows its pick status, other documents their status.
                                    d.pickStatus ?: d.statusText) +
                                    (if (input.deliveries) listOf(d.shipStatus, d.driver) else emptyList()),
                                highlight = d.refused,
                                link = ReportLink.Document(d.trxNo, d.refused))
                        },
                        totals = listOf(null, null, money(docs.total { it.amount })) + List(if (input.deliveries) 5 else 3) { null },
                    )
                }
                ReportKind.CUSTOMER_SALES -> {
                    val c = input.customer ?: throw SalesException(SalesProblem.NoCustomer)
                    val rows = api.customerItemSales(c.code, unit, from, to)
                    ReportResult(
                        listOf(text(R.string.p_code, 110), text(R.string.p_name, 200), number(R.string.c_quantity, 80), number(R.string.p_amount)),
                        rows.map { r -> ReportRow(listOf(r.itemCode, r.itemName, qty(r.quantity), money(r.amount))) },
                        totals = listOf(null, null, null, money(rows.total { it.amount })),
                    )
                }
                ReportKind.CUSTOMER_CATEGORY_SALES -> {
                    val c = input.customer ?: throw SalesException(SalesProblem.NoCustomer)
                    val r = api.customerCategorySales(c.code, unit, from, to)
                    val rows = r.categories.orEmpty()
                    ReportResult(
                        listOf(text(R.string.c_category, 200), number(R.string.p_amount)),
                        rows.map { x -> ReportRow(listOf(x.categoryName ?: x.categoryId, money(x.amount))) },
                        totals = listOf(null, money(rows.total { it.amount })),
                        notes = listOf(UiText.Res(R.string.r_profit_percent, listOf(qty(r.profitPercent)))),
                    )
                }
                ReportKind.STOCK_MOVEMENT -> {
                    val item = input.item ?: throw SalesException(SalesProblem.ItemNotFound)
                    ReportResult(
                        listOf(text(R.string.p_document_no, 130), text(R.string.p_date, 100), text(R.string.c_counterpart, 180),
                            number(R.string.c_before, 80), number(R.string.c_movement, 80), number(R.string.c_after, 80)),
                        api.stockMovement(item.code, input.warehouse, from, to).map { r ->
                            ReportRow(listOf(r.documentNo, r.date, name(r.counterpartCode, r.counterpartName).takeIf { it.isNotBlank() },
                                qty(r.quantityBefore), qty(r.quantity), qty(r.quantityAfter)),
                                highlight = (r.quantity ?: BigDecimal.ZERO).signum() < 0)
                        },
                    )
                }
                ReportKind.DELETED_PICKS -> ReportResult(
                    listOf(text(R.string.p_document_no, 130), text(R.string.p_date, 100), text(R.string.p_code, 110), text(R.string.p_name, 200),
                        text(R.string.p_brand, 110), number(R.string.c_ordered, 80), number(R.string.c_deleted, 80), text(R.string.c_pick_status, 130),
                        text(R.string.p_warehouse, 80), text(R.string.p_customer, 180), text(R.string.p_sales_unit), text(R.string.c_order_target, 150),
                        text(R.string.c_reason, 180)),
                    api.deletedPicks(unit, from, to).map { r ->
                        ReportRow(listOf(r.trxNo, r.date, r.itemCode, r.itemName, r.brand, qty(r.orderedQuantity), qty(r.deletedQuantity), r.pickStatus,
                            r.warehouseCode, name(r.customerCode, r.customerName).takeIf { it.isNotBlank() },
                            name(r.salesUnitCode, r.salesUnitName).takeIf { it.isNotBlank() }, r.target, r.reason),
                            link = r.trxNo?.takeIf { DocumentRules.canShow(it) }?.let { ReportLink.Document(it) })
                    },
                )
                ReportKind.EXCHANGE_ITEMS -> ReportResult(
                    listOf(text(R.string.p_customer, 180), text(R.string.p_code, 110), text(R.string.p_name, 200),
                        number(R.string.c_quantity, 80), number(R.string.c_valid_days, 80)),
                    api.exchangeItems().map { r ->
                        ReportRow(listOf(name(r.customerCode, r.customerName), r.itemCode, r.itemName, qty(r.quantity), r.validDays?.toString()))
                    },
                )
            }
        }
    }

    /**
     * Legacy BPTrxReportActivity: one customer's entries with the running balance, or, with no customer, every
     * customer's entries narrowed by item, keyword or type, with a customer column instead of the balance.
     * A chosen item wins over the typed keyword.
     */
    private suspend fun transactions(api: az.inci.zdroid.api.ZDroidApi, input: ReportInput, from: String, to: String): ReportResult {
        val types = ReportRules.types(input.types)
            ?: throw SalesException(SalesProblem.Api(ApiError(400, "invalid_types", "transaction types must be numbers")))
        val item = input.item?.code ?: input.itemFilter.trim().ifEmpty { null }
        val c = input.customer
        if (c == null && item == null && types.isEmpty()) {
            throw SalesException(SalesProblem.Api(ApiError(400, "filter_required", "no customer, item or type")))
        }
        val rows = if (c != null) api.customerTransactions(c.code, from, to, item, types)
        else api.allCustomerTransactions(from, to, item, types)
        val all = c == null
        val columns = listOf(text(R.string.p_document_no, 130), text(R.string.p_date, 100)) +
            (if (all) listOf(text(R.string.p_customer, 180)) else emptyList()) +
            listOf(text(R.string.p_sales_unit), number(R.string.p_amount)) +
            (if (all) emptyList() else listOf(number(R.string.c_balance))) +
            listOf(text(R.string.p_pay_method, 110), text(R.string.p_invoice_number, 120))
        return ReportResult(
            columns,
            rows.map { r ->
                ReportRow(
                    listOf(r.trxNo, r.date) + (if (all) listOf(name(r.customerCode, r.customerName)) else emptyList()) +
                        listOf(name(r.salesUnitCode, r.salesUnitName), money(r.amount)) +
                        (if (all) emptyList() else listOf(money(r.balance))) + listOf(r.payMethod, r.invoiceNumber),
                    link = r.trxNo?.takeIf { DocumentRules.canShow(it) }?.let { ReportLink.Document(it) })
            },
            totals = columns.map { col -> if (col.label == R.string.p_amount) money(rows.total { it.amount }) else null },
        )
    }

    /** Legacy SBETOReportActivity by category: a row per sales unit, then a column per category's sales. */
    private fun turnover(t: az.inci.zdroid.api.TurnoverReportDto): ReportResult {
        val units = t.salesUnits.orEmpty()
        val categories = units.flatMap { u -> u.categories.orEmpty().map { it.category } }.distinct()
        fun sales(u: az.inci.zdroid.api.SalesUnitTurnoverDto, c: String?) = u.categories.orEmpty().filter { it.category == c }.total { it.sales }
        val s = t.totals
        return ReportResult(
            listOf(text(R.string.p_sales_unit, 180), number(R.string.c_cash), number(R.string.c_bank), number(R.string.c_sales),
                number(R.string.p_discount), number(R.string.c_profit), number(R.string.c_profit_percent, 80)) +
                categories.map { c -> ReportColumn(R.string.c_no_category, numeric = true, width = 110, title = c) },
            units.map { u ->
                ReportRow(listOf(name(u.salesUnitCode, u.salesUnitName), money(u.cash), money(u.bank), money(u.sales), money(u.discount),
                    money(u.profit), qty(u.profitPercent)) + categories.map { c -> money(sales(u, c)) })
            },
            totals = s?.let {
                listOf(null, money(it.cash), money(it.bank), money(it.sales), money(it.discount), money(it.profit), qty(it.profitPercent)) +
                    categories.map { c -> money(units.total { u -> sales(u, c) }) }
            },
            cards = ReportCards(
                units.map { u ->
                    ReportCard(name(u.salesUnitCode, u.salesUnitName),
                        fields = figures(u.cash, u.bank, u.sales, u.discount, u.profit, u.profitPercent),
                        linesCaption = R.string.of_which_by_category,
                        lines = u.categories.orEmpty().map { (it.category?.takeIf { c -> c.isNotBlank() } ?: "-") to money(it.sales) })
                },
                footer = s?.let { figures(it.cash, it.bank, it.sales, it.discount, it.profit, it.profitPercent) }.orEmpty(),
            ),
        )
    }

    /** Legacy's grid: Kassa and Bank, Satış and Endirim, then Mənfəət as amount and percent. */
    private fun figures(cash: BigDecimal?, bank: BigDecimal?, sales: BigDecimal?, discount: BigDecimal?, profit: BigDecimal?,
                        percent: BigDecimal?) = listOf(
        R.string.c_cash to money(cash), R.string.c_bank to money(bank), R.string.c_sales to money(sales),
        R.string.p_discount to money(discount), R.string.c_profit to money(profit), R.string.c_profit_percent to qty(percent),
    )

    /**
     * Legacy BPBalanceReportActivity: a row opens the customer's transactions over the same period, a long press the
     * credit-limit screen, and the open credit memos their list. Sorted by closing balance, highest first; totals below.
     */
    private fun balances(rows: List<az.inci.zdroid.api.CustomerBalanceDto>, input: ReportInput): ReportResult {
        val columns = listOf(text(R.string.p_code, 100), text(R.string.p_name, 180), text(R.string.p_sales_unit),
            number(R.string.turnover_opening, 110), number(R.string.debt_amount, 110), number(R.string.credit_amount, 110),
            number(R.string.turnover_closing, 110), number(R.string.c_sale_target, 110), number(R.string.c_payment_target, 110),
            number(R.string.open_credit_memo, 130))
        return ReportResult(
            columns,
            rows.map { r ->
                val c = Choice(r.customerCode.orEmpty(), r.customerName)
                val memos = r.openCreditMemoRequests?.takeIf { it.signum() != 0 }
                ReportRow(
                    listOf(r.customerCode, r.customerName, name(r.salesUnitCode, r.salesUnitName), money(r.openingBalance), money(r.debit),
                        money(r.credit), money(r.closingBalance), money(r.saleTarget), money(r.paymentTarget), money(r.openCreditMemoRequests)),
                    link = r.customerCode?.let { ReportLink.CustomerTransactions(c, input.from, input.to) },
                    longLink = r.customerCode?.let { ReportLink.CustomerAccount(c) },
                    cellLinks = if (memos != null && r.customerCode != null) mapOf(9 to ReportLink.CreditMemos(c, r.salesUnitCode)) else emptyMap(),
                )
            },
            totals = listOf(null, null, null, money(rows.total { it.openingBalance }), money(rows.total { it.debit }), money(rows.total { it.credit }),
                money(rows.total { it.closingBalance }), money(rows.total { it.saleTarget }), money(rows.total { it.paymentTarget }),
                money(rows.total { it.openCreditMemoRequests })),
            defaultOrder = ReportOrder(column = 6, descending = true),
        )
    }

    suspend fun creditMemos(customer: String, salesUnit: String?): List<az.inci.zdroid.api.CreditMemoRequestDto> =
        online { client.api().openCreditMemoRequests(customer, salesUnit?.takeIf { it.isNotBlank() }) }

    suspend fun document(trxNo: String): DocumentReportDto = online { client.api().documentReport(trxNo) }

    suspend fun lockRefused(trxNo: String) {
        online { client.api().lockRefusedOrder(trxNo) }
    }

    /** Best effort: a lock left behind is removed by opening and leaving the order again. */
    suspend fun unlockRefused(trxNo: String) {
        try {
            client.api().unlockRefusedOrder(trxNo)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    suspend fun cancelRefused(trxNo: String) {
        online { client.api().cancelRefusedOrder(trxNo) }
    }

    /** Collected, target and the share collected. */
    private fun target(collected: BigDecimal?, target: BigDecimal?) =
        listOf(money(collected), money(target), qty(ReportRules.progress(collected, target).percent))

    /** A row of the target reports: the share as a coloured bar, a missing target in red, as legacy drew them. */
    private fun targetRow(title: String, collected: BigDecimal?, target: BigDecimal?) = ReportRow(
        listOf(title) + target(collected, target),
        progress = mapOf(3 to ReportRules.progress(collected, target)),
        alertCells = if (target == null || target.signum() == 0) setOf(2) else emptySet(),
    )

    private fun monthName(m: Int) = java.time.Month.of(m.coerceIn(1, 12))
        .getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, java.util.Locale.forLanguageTag("az")).replaceFirstChar { it.uppercase() }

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

object DocumentRules {
    /** The document report covers requests, orders, invoices, credit memos and deliveries, by number. */
    private val MARKERS = listOf("SRQ", "SOR", "SIN", "SCM", "DLV")

    fun canShow(trxNo: String) = MARKERS.any { trxNo.contains(it, ignoreCase = true) }
}
