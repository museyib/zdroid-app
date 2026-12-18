package az.inci.zdroid.ui.reports

import az.inci.zdroid.R
import az.inci.zdroid.api.DocumentReportDto
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesLineEntity
import az.inci.zdroid.data.local.StockCountEntity
import az.inci.zdroid.data.local.StockCountLineEntity
import az.inci.zdroid.api.TransferDocLineDto
import az.inci.zdroid.api.TransferDocSummaryDto
import az.inci.zdroid.ui.common.A4Print
import az.inci.zdroid.ui.common.PrintColumn
import az.inci.zdroid.ui.common.PrintSheet
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.sales.money
import az.inci.zdroid.ui.sales.qty
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The pages legacy printed on A4, now laid out by the app from what the screens show. [text]
 * resolves a string resource, so the pages are built and tested without Android.
 */
object DocumentPrint {

    /**
     * A document from the document report, as legacy's "A4 çap" (getDocForPrint) laid it out on the
     * server: number, date, customer, sales unit, warehouse, then code, barcode, name, brand, unit,
     * quantity, price, discount and amount per line, and the totals.
     */
    fun document(doc: DocumentReportDto, text: (Int) -> String): PrintSheet {
        val h = doc.header
        val t = doc.totals
        return PrintSheet(
            title = h.trxNo,
            header = listOf(
                text(R.string.p_date) to h.date,
                text(R.string.p_customer) to Choice(h.customerCode.orEmpty(), h.customerName).label,
                text(R.string.p_sales_unit) to Choice(h.salesUnitCode.orEmpty(), h.salesUnitName).label,
                text(R.string.p_warehouse) to h.warehouseCode,
                text(R.string.p_pay_method) to h.payMethod,
                text(R.string.p_invoice_number) to h.invoiceNumber,
            ),
            bold = setOf(text(R.string.p_customer)),
            columns = listOf(PrintColumn(text(R.string.p_code)), PrintColumn(text(R.string.barcode)), PrintColumn(text(R.string.p_name)),
                PrintColumn(text(R.string.p_brand)), PrintColumn(text(R.string.p_unit)), PrintColumn(text(R.string.quantity), true),
                PrintColumn(text(R.string.price), true), PrintColumn(text(R.string.p_discount), true), PrintColumn(text(R.string.p_amount), true)),
            rows = doc.lines.orEmpty().map { l ->
                listOf(l.itemCode, l.barcode, l.itemName, l.brand, l.unit, qty(l.quantity), money(l.price), money(l.discountAmount), money(l.amount))
            },
            totals = t?.let {
                listOf(text(R.string.p_gross) to money(it.gross), text(R.string.p_discount) to money(it.discount),
                    text(R.string.p_net) to money(it.net), text(R.string.p_tax) to money(it.tax), text(R.string.p_total) to money(it.total))
            }.orEmpty(),
        )
    }

    fun html(doc: DocumentReportDto, text: (Int) -> String): String = A4Print.html(document(doc, text))

    /**
     * Legacy "Satışdan geri qaytarma" (MenuActivity, return mode): the return on the device, for the
     * customer to sign, lines in the order of the invoices they come from.
     */
    fun saleReturn(doc: SalesDocEntity, lines: List<SalesLineEntity>, text: (Int) -> String): PrintSheet {
        val sorted = lines.sortedWith(compareBy<SalesLineEntity>({ it.prevTrxNo.orEmpty() }, { it.prevTrxId ?: 0L }))
        val gross = lines.sumOf { it.quantity * it.price }
        val net = lines.sumOf { lineNet(it) }
        return PrintSheet(
            title = text(R.string.p_return_title),
            header = listOf(
                text(R.string.p_customer) to Choice(doc.customerCode.orEmpty(), doc.customerName).label,
                text(R.string.p_sales_unit) to Choice((doc.bookUnitCode ?: doc.salesUnitCode).orEmpty(),
                if (doc.bookUnitCode != null) doc.bookUnitName else doc.salesUnitName).label,
                text(R.string.p_warehouse) to doc.warehouseCode,
                text(R.string.p_date) to doc.date.take(10),
                text(R.string.p_document_no) to doc.documentNo,
            ),
            bold = setOf(text(R.string.p_customer)),
            columns = listOf(PrintColumn(text(R.string.p_code)), PrintColumn(text(R.string.p_name)), PrintColumn(text(R.string.quantity), true),
                PrintColumn(text(R.string.price), true), PrintColumn(text(R.string.p_discount_percent), true),
                PrintColumn(text(R.string.p_amount), true), PrintColumn(text(R.string.p_prev_invoice))),
            rows = sorted.map { l -> listOf(l.itemCode, l.itemName, qty(l.quantity), money(l.price), qty(l.discount), money(lineNet(l)), l.prevTrxNo) },
            // The invoice column is last, so the totals stand under it as in a plain list.
            totals = listOf(text(R.string.p_gross) to money(gross), text(R.string.p_discount) to money(gross - net),
                text(R.string.p_net) to money(net)),
        )
    }

    private fun lineNet(l: SalesLineEntity): BigDecimal =
        (l.quantity * l.price * (BigDecimal(100) - l.discount)).divide(BigDecimal(100), 4, RoundingMode.HALF_UP)

    /** Legacy SelectedInventorizationActivity: item, quantity, counted and difference. */
    fun count(c: StockCountEntity, lines: List<StockCountLineEntity>, text: (Int) -> String): PrintSheet = PrintSheet(
        title = text(R.string.p_count_title).format(c.trxNo),
        header = listOf(text(R.string.p_warehouse) to c.warehouseCode, text(R.string.p_date) to c.date,
            text(R.string.p_description) to c.description),
        columns = buildList {
            add(PrintColumn(text(R.string.p_code)))
            add(PrintColumn(text(R.string.p_name)))
            add(PrintColumn(text(R.string.barcode)))
            // A blind count shows no expected quantities, on paper either.
            if (!c.blind) add(PrintColumn(text(R.string.quantity), true))
            add(PrintColumn(text(R.string.p_counted), true))
            if (!c.blind) add(PrintColumn(text(R.string.p_difference), true))
        },
        rows = lines.sortedBy { it.itemName }.map { l ->
            buildList {
                add(l.itemCode); add(l.itemName); add(l.barcode)
                if (!c.blind) add(l.expected?.let(::qty))
                add(qty(l.counted))
                if (!c.blind) add(l.expected?.let { qty(l.counted - it) })
            }
        },
    )

    /** Legacy WhsTransferStatusDetailsActivity: the warehouses, the date, and item and quantity per line. */
    fun transfer(s: TransferDocSummaryDto?, trxNo: String, lines: List<TransferDocLineDto>, text: (Int) -> String): PrintSheet {
        val counted = lines.any { it.pickedQuantity != null }
        return PrintSheet(
            title = text(R.string.p_transfer_title).format(trxNo),
            header = listOf(
                text(R.string.p_source_whs) to s?.let { Choice(it.sourceWarehouseCode.orEmpty(), it.sourceWarehouseName).label },
                text(R.string.p_target_whs) to s?.let { Choice(it.targetWarehouseCode.orEmpty(), it.targetWarehouseName).label },
                text(R.string.p_date) to s?.date,
            ),
            columns = buildList {
                add(PrintColumn(text(R.string.p_code)))
                add(PrintColumn(text(R.string.p_name)))
                add(PrintColumn(text(R.string.quantity), true))
                if (counted) add(PrintColumn(text(R.string.p_counted), true))
            },
            rows = lines.map { l ->
                buildList {
                    add(l.itemCode); add(l.itemName); add(qty(l.quantity))
                    if (counted) add(l.pickedQuantity?.let(::qty))
                }
            },
        )
    }

    /**
     * A report as the screen shows it: what it was asked for, then one row per entry with its lines.
     * Legacy printed the balance and transaction reports this way, as tables.
     */
    fun report(title: String, asked: List<Pair<String, String?>>, result: ReportResult, rows: List<ReportRow>,
               text: (Int) -> String, resolve: (UiText) -> String): PrintSheet = PrintSheet(
        title = title,
        header = asked,
        columns = result.columns.map { PrintColumn(it.title ?: text(it.label), it.numeric) },
        rows = rows.map { it.cells },
        boldRows = rows.indices.filter { rows[it].heading }.toSet(),
        sumRow = result.totals?.let { totals ->
            val labelAt = result.columns.indices.firstOrNull { totals.getOrNull(it) == null && !result.columns[it].numeric }
            result.columns.indices.map { if (it == labelAt) text(R.string.p_gross) else totals.getOrNull(it) }
        },
        notes = result.notes.map(resolve),
    )
}
