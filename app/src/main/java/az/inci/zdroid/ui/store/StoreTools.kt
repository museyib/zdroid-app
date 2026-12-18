package az.inci.zdroid.ui.store

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.LabelDto
import az.inci.zdroid.api.LabelPrintResultDto
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.PriceCheckBody
import az.inci.zdroid.api.PriceCheckResultDto
import az.inci.zdroid.data.approvals.ItemCatalog
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Shelf price check and the label print list (legacy CheckPriceActivity, BarcodesForPrintActivity). Online only. */
class StoreTools(private val client: ApiClient) {
    suspend fun checkPrice(barcode: String, price: BigDecimal): PriceCheckResultDto =
        online { client.api().checkPrice(PriceCheckBody(barcode, price)) }

    /** Replaces the user's whole list on the server. */
    suspend fun sendLabels(labels: List<LabelDto>): LabelPrintResultDto = online { client.api().replaceLabelList(labels) }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }
}

object StoreRules {
    const val MAX_LABELS = 2000
    const val MAX_LABEL_QUANTITY = 1000
    private const val MAX_BARCODE = 30

    /** A shelf price the server takes: not negative, at most four decimals. A comma is a decimal point. */
    fun price(text: String): BigDecimal? =
        text.trim().replace(',', '.').toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it.scale() <= 4 && it.precision() - it.scale() <= 15 }

    fun labelQuantity(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_LABEL_QUANTITY }

    fun labelBarcode(code: String): String? = code.trim().takeIf { it.isNotEmpty() && it.length <= MAX_BARCODE }
}

// --- price check ----------------------------------------------------------------------------------

data class PriceCheckOutcome(val barcode: String, val itemName: String?, val price: BigDecimal, val matches: Boolean, val message: String?)

data class PriceCheckState(
    val priceCode: String?,
    val barcode: String = "",
    val itemName: String? = null,
    val price: String = "",
    /** Legacy "Qiyməti təmizlə": empty the price after a correct check. */
    val clearPrice: Boolean = false,
    val busy: Boolean = false,
    val outcome: PriceCheckOutcome? = null,
    val message: UiText? = null,
)

/**
 * Compares the price on the shelf with the user's price list (`PARAM_PRICE_CODE`). The ERP logs the
 * check, so it is made only when asked, never on scanning alone.
 */
class PriceCheckViewModel(
    private val tools: StoreTools,
    profile: () -> MeResponse?,
    private val items: ItemCatalog? = null,
    /** Legacy's error sound: a wrong price or a failed check. */
    private val fail: () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(PriceCheckState(priceCode = profile()?.scope?.priceCode?.trim()?.takeIf { it.isNotEmpty() }))
    val state: StateFlow<PriceCheckState> = _state

    fun onBarcode(v: String) = _state.update { it.copy(barcode = v, itemName = null, outcome = null, message = null) }
    fun onPrice(v: String) = _state.update { it.copy(price = v, outcome = null, message = null) }
    fun onClearPrice(v: Boolean) = _state.update { it.copy(clearPrice = v) }

    /** A scan fills the barcode and shows which item it is, from the device's items. */
    fun onScan(code: String) {
        onBarcode(code.trim())
        val catalog = items ?: return
        viewModelScope.launch {
            val name = catalog.byScan(code)?.name
            _state.update { if (it.barcode == code.trim()) it.copy(itemName = name) else it }
        }
    }

    fun check() {
        val s = _state.value
        if (s.busy) return
        val problem = when {
            s.priceCode == null -> R.string.err_no_price_code_configured
            s.barcode.isBlank() -> R.string.err_no_barcode
            else -> null
        }
        if (problem != null) {
            fail()
            _state.update { it.copy(message = UiText.Res(problem)) }
            return
        }
        val price = StoreRules.price(s.price)
        if (price == null) {
            fail()
            _state.update { it.copy(message = UiText.Res(R.string.err_price_format)) }
            return
        }
        val barcode = s.barcode.trim()
        _state.update { it.copy(busy = true, message = null, outcome = null) }
        viewModelScope.launch {
            try {
                val r = tools.checkPrice(barcode, price)
                if (!r.matches) fail()
                _state.update {
                    it.copy(busy = false, outcome = PriceCheckOutcome(barcode, it.itemName, price, r.matches, r.message),
                        price = if (r.matches && it.clearPrice) "" else it.price)
                }
            } catch (e: SalesException) {
                fail()
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }
}

// --- label print list -----------------------------------------------------------------------------

data class LabelRow(val barcode: String, val quantity: Int, val itemName: String? = null, val unknown: Boolean = false)

data class LabelEdit(val barcode: String, val text: String, val error: UiText? = null)

data class LabelListState(
    val rows: List<LabelRow> = emptyList(),
    val busy: Boolean = false,
    val edit: LabelEdit? = null,
    val message: UiText? = null,
    val notice: UiText? = null,
) {
    val unknown get() = rows.filter { it.unknown }
}

/**
 * Legacy "Barkod/Qiymət çapı": each scan adds a label; sending replaces the user's list in the ERP,
 * which prints it. After a full send the list is emptied, as in legacy. When some barcodes are
 * unknown the whole list stays, with those marked: a later send replaces the list again, so the
 * known ones must go with it.
 */
class LabelListViewModel(
    private val tools: StoreTools,
    private val items: ItemCatalog? = null,
    /** Legacy's error sound: a full list or a send the ERP did not take whole. */
    private val fail: () -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow(LabelListState())
    val state: StateFlow<LabelListState> = _state

    fun onScan(code: String) {
        val barcode = StoreRules.labelBarcode(code) ?: return
        val rows = _state.value.rows
        val i = rows.indexOfFirst { it.barcode == barcode }
        if (i < 0 && rows.size >= StoreRules.MAX_LABELS) {
            fail()
            _state.update { it.copy(message = UiText.Res(R.string.err_too_many_labels, listOf(StoreRules.MAX_LABELS))) }
            return
        }
        _state.update { s ->
            val updated = if (i >= 0) s.rows.toMutableList().also { l ->
                l[i] = l[i].copy(quantity = (l[i].quantity + 1).coerceAtMost(StoreRules.MAX_LABEL_QUANTITY))
            } else s.rows + LabelRow(barcode, 1)
            s.copy(rows = updated, message = null)
        }
        if (i < 0) items?.let { catalog ->
            viewModelScope.launch {
                val name = catalog.byScan(barcode)?.name ?: return@launch
                _state.update { s -> s.copy(rows = s.rows.map { if (it.barcode == barcode) it.copy(itemName = name) else it }) }
            }
        }
    }

    fun startEdit(barcode: String) {
        val row = _state.value.rows.firstOrNull { it.barcode == barcode } ?: return
        _state.update { it.copy(edit = LabelEdit(barcode, row.quantity.toString())) }
    }

    fun onEditText(t: String) = _state.update { s -> s.copy(edit = s.edit?.copy(text = t, error = null)) }
    fun closeEdit() = _state.update { it.copy(edit = null) }

    fun confirmEdit() {
        val e = _state.value.edit ?: return
        val q = StoreRules.labelQuantity(e.text)
        if (q == null) {
            _state.update { it.copy(edit = e.copy(error = UiText.Res(R.string.err_label_quantity, listOf(StoreRules.MAX_LABEL_QUANTITY)))) }
            return
        }
        _state.update { s -> s.copy(edit = null, rows = s.rows.map { if (it.barcode == e.barcode) it.copy(quantity = q) else it }) }
    }

    fun remove(barcode: String) = _state.update { s -> s.copy(rows = s.rows.filterNot { it.barcode == barcode }, edit = null) }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun send() {
        val s = _state.value
        if (s.busy || s.rows.isEmpty()) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val r = tools.sendLabels(s.rows.map { LabelDto(it.barcode, it.quantity) })
                val unknown = r.unknownBarcodes.orEmpty().toSet()
                if (unknown.isNotEmpty()) fail()
                _state.update { now ->
                    if (unknown.isEmpty()) now.copy(busy = false, rows = emptyList(), notice = UiText.Res(R.string.labels_sent, listOf(r.added)))
                    else now.copy(busy = false, rows = now.rows.map { it.copy(unknown = it.barcode in unknown) },
                        message = UiText.Res(R.string.err_unknown_barcodes, listOf(unknown.joinToString(", "))))
                }
            } catch (e: SalesException) {
                fail()
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }
}
