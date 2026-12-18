package az.inci.zdroid.ui.customers

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.AccountReportDto
import az.inci.zdroid.api.AmountBody
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.CreditMemoRequestDto
import az.inci.zdroid.api.CustomerAccountDto
import az.inci.zdroid.api.EInvoiceRequestDto
import az.inci.zdroid.api.LocationBody
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A point on the map, as the device measured it or the ERP keeps it. */
data class Coordinates(val latitude: BigDecimal, val longitude: BigDecimal) {
    companion object {
        /** A device reading, kept to seven decimals (about a centimetre): a double has some fifteen. */
        fun of(latitude: Double, longitude: Double) = Coordinates(round(latitude), round(longitude))

        private fun round(v: Double) = BigDecimal.valueOf(v).setScale(7, java.math.RoundingMode.HALF_UP).stripTrailingZeros()
            .let { if (it.scale() < 0) it.setScale(0) else it }
    }
}

/** The device's current position; null when it cannot be had (location off, no fix in time). */
fun interface LocationSource {
    suspend fun current(): Coordinates?
}

/** The values of an account that may be changed, each by its own endpoint and right (legacy CreditLimitActivity). */
enum class AccountValue(@param:StringRes val title: Int, @param:StringRes val newTitle: Int) {
    CREDIT_LIMIT(R.string.update_credit_limit, R.string.new_credit_limit),
    SALE_TARGET(R.string.update_sale_target, R.string.new_sale_target),
    PAYMENT_TARGET(R.string.update_payment_target, R.string.new_payment_target),
}

object AccountRules {
    private val MAX = BigDecimal("9999999999999.99")

    /** Legacy's remaining limit: the limit less the closing balance. */
    fun remaining(a: CustomerAccountDto): BigDecimal? = a.creditLimit?.let { it - (a.closingBalance ?: BigDecimal.ZERO) }

    /**
     * Credit limits: credit-limit editors (the server says so). Targets: branch managers, as legacy
     * showed those buttons; the server also checks the unit is the user's.
     */
    fun canChange(v: AccountValue, canEditCreditLimit: Boolean, me: MeResponse?) = when (v) {
        AccountValue.CREDIT_LIMIT -> canEditCreditLimit
        AccountValue.SALE_TARGET, AccountValue.PAYMENT_TARGET -> me?.scope?.branchManager == true
    }

    /** An amount the server takes: not negative, at most two decimals and 13 digits before them. A comma is a decimal point. */
    fun amount(text: String): BigDecimal? {
        val v = text.trim().replace(',', '.').toBigDecimalOrNull() ?: return null
        return v.takeIf { it.signum() >= 0 && it.scale() <= 2 && it <= MAX }
    }

    /** Coordinates the ERP keeps as text; none when blank or (0, 0). */
    fun coordinates(latitude: String?, longitude: String?): Coordinates? {
        val lat = latitude?.trim()?.replace(',', '.')?.toBigDecimalOrNull() ?: return null
        val lon = longitude?.trim()?.replace(',', '.')?.toBigDecimalOrNull() ?: return null
        return Coordinates(lat, lon).takeIf { lat.signum() != 0 || lon.signum() != 0 }
    }

    /** Legacy offered the e-invoice for an untaxed sales invoice paid by bank; the server checks the same. */
    fun canRequestEInvoice(trxNo: String, payMethod: String?, taxed: Boolean) =
        trxNo.trim().startsWith("SIN", ignoreCase = true) && payMethod.orEmpty().contains("BANK", ignoreCase = true) && !taxed
}

/** A customer's account, location and e-invoice requests on the server. Nothing is kept on the device. */
class CustomerAccounts(private val client: ApiClient) {
    suspend fun account(code: String, from: LocalDate, to: LocalDate): AccountReportDto =
        online { client.api().customerAccount(code, from.toString(), to.toString()) }

    suspend fun creditMemoRequests(code: String): List<CreditMemoRequestDto> = online { client.api().openCreditMemoRequests(code) }

    suspend fun location(code: String): Coordinates? =
        online { client.api().customerLocation(code) }.let { AccountRules.coordinates(it.latitude, it.longitude) }

    suspend fun saveLocation(code: String, at: Coordinates) {
        online { client.api().saveCustomerLocation(code, LocationBody(at.latitude, at.longitude)) }
    }

    suspend fun change(v: AccountValue, code: String, salesUnit: String, amount: BigDecimal) {
        online {
            val api = client.api()
            when (v) {
                AccountValue.CREDIT_LIMIT -> api.setCreditLimit(code, salesUnit, AmountBody(amount))
                AccountValue.SALE_TARGET -> api.setSaleTarget(code, salesUnit, AmountBody(amount))
                AccountValue.PAYMENT_TARGET -> api.setPaymentTarget(code, salesUnit, AmountBody(amount))
            }
        }
    }

    suspend fun requestEInvoice(trxNo: String): EInvoiceRequestDto = online { client.api().requestEInvoice(trxNo) }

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

data class AccountEdit(val salesUnit: String, val value: AccountValue, val text: String = "", val error: UiText? = null)

data class CustomerAccountState(
    val from: LocalDate,
    val to: LocalDate,
    val busy: Boolean = false,
    val accounts: List<CustomerAccountDto> = emptyList(),
    val canEditCreditLimit: Boolean = false,
    val creditMemos: List<CreditMemoRequestDto> = emptyList(),
    val location: Coordinates? = null,
    val message: UiText? = null,
    val notice: UiText? = null,
    val edit: AccountEdit? = null,
    val locating: Boolean = false,
    /** A position taken from the device, waiting for the user to confirm it. */
    val fix: Coordinates? = null,
)

/**
 * Legacy "Kredit limiti" screen (CreditLimitActivity) for one customer: the account with each of
 * the customer's sales units over a period, with the changes the user may make, the open
 * credit-memo requests (from the balance report) and the delivery point (AddCustomerLocationActivity).
 */
class CustomerAccountViewModel(
    val customer: az.inci.zdroid.ui.reports.Choice,
    private val accounts: CustomerAccounts,
    private val profile: () -> MeResponse?,
    private val device: LocationSource,
    today: LocalDate = LocalDate.now(),
) : ViewModel() {
    // Legacy opened on the month up to today.
    private val _state = MutableStateFlow(CustomerAccountState(from = today.minusMonths(1), to = today))
    val state: StateFlow<CustomerAccountState> = _state

    fun canChange(v: AccountValue) = AccountRules.canChange(v, _state.value.canEditCreditLimit, profile())

    fun load() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val s = _state.value
                az.inci.zdroid.ui.reports.ReportRules.checkPeriod(s.from, s.to)
                val report = accounts.account(customer.code, s.from, s.to)
                _state.update { it.copy(accounts = report.accounts.orEmpty(), canEditCreditLimit = report.canEditCreditLimit) }
                val memos = accounts.creditMemoRequests(customer.code)
                val at = accounts.location(customer.code)
                _state.update { it.copy(creditMemos = memos, location = at) }
            } catch (e: SalesException) {
                _state.update { it.copy(message = e.problem.toUiText()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun setFrom(d: LocalDate) = _state.update { it.copy(from = d) }
    fun setTo(d: LocalDate) = _state.update { it.copy(to = d) }
    fun dismissNotice() = _state.update { it.copy(notice = null) }

    // --- credit limit and targets ---------------------------------------------------------------

    fun startEdit(salesUnit: String, v: AccountValue) {
        if (!canChange(v) || _state.value.busy) return
        _state.update { it.copy(edit = AccountEdit(salesUnit, v), message = null) }
    }

    fun onEditText(t: String) = _state.update { s -> s.copy(edit = s.edit?.copy(text = t, error = null)) }

    fun closeEdit() = _state.update { it.copy(edit = null) }

    fun confirmEdit() {
        val e = _state.value.edit ?: return
        val amount = AccountRules.amount(e.text)
        if (amount == null) {
            _state.update { s -> s.copy(edit = e.copy(error = UiText.Res(R.string.amount_not_valid))) }
            return
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                accounts.change(e.value, customer.code, e.salesUnit, amount)
                _state.update { it.copy(edit = null, busy = false, notice = UiText.Res(R.string.value_changed)) }
                load()
            } catch (x: SalesException) {
                _state.update { s -> s.copy(busy = false, edit = e.copy(error = x.problem.toUiText())) }
            }
        }
    }

    // --- the delivery point ---------------------------------------------------------------------

    fun onLocationDenied() = _state.update { it.copy(message = UiText.Res(R.string.err_location_permission)) }

    /** Called once the user has allowed the device's location. */
    fun locate() {
        if (_state.value.locating) return
        _state.update { it.copy(locating = true, message = null) }
        viewModelScope.launch {
            val at = try { device.current() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            _state.update {
                if (at == null || (at.latitude.signum() == 0 && at.longitude.signum() == 0))
                    it.copy(locating = false, message = UiText.Res(R.string.err_location_unavailable))
                else it.copy(locating = false, fix = at)
            }
        }
    }

    fun closeFix() = _state.update { it.copy(fix = null) }

    fun saveFix() {
        val at = _state.value.fix ?: return
        _state.update { it.copy(busy = true, fix = null) }
        viewModelScope.launch {
            try {
                accounts.saveLocation(customer.code, at)
                _state.update { it.copy(busy = false, location = at, notice = UiText.Res(R.string.location_saved)) }
                // Saving the location also gives back credit limits the ERP held until it was recorded.
                load()
            } catch (e: SalesException) {
                _state.update { it.copy(busy = false, message = e.problem.toUiText()) }
            }
        }
    }
}
