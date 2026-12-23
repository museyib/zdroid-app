package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.LevelLimitsDto
import az.inci.zdroid.api.SalesLevel
import az.inci.zdroid.api.SalesLevelRequest
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** A line's level. [level] null with a [ratio]: not decided; without: the item has none. [ratio] is null without a cost. */
data class LineLevel(val level: SalesLevel?, val ratio: BigDecimal?)

/** The items a screen shows (codes in upper case), and the one in the line dialog: opening it asks again after a failure. */
data class LevelNeeds(val codes: Set<String> = emptySet(), val open: String? = null)

/** What is known so far, by item code in upper case. [failed]: the last question failed (offline, or an older server). */
data class LevelLimits(val items: Map<String, LevelLimitsDto> = emptyMap(), val failed: Boolean = false) {

    /**
     * The sales ratio report's level of an item sold at [price] less [discount] percent. The ratio is the discounted
     * price ÷ cost; with V18 the ERP adds 18% to the price, and the report's amounts include it. Null while the
     * item's limits are not known.
     */
    fun level(itemCode: String, price: BigDecimal, discount: BigDecimal, taxCode: String?): LineLevel? {
        val i = items[itemCode.uppercase()] ?: return null
        val low = i.low ?: return LineLevel(null, null)
        val cost = i.unitCost?.takeIf { it.signum() != 0 } ?: return LineLevel(SalesLevel.NON_ASSORTMENT, null)
        val net = SalesRules.netPrice(price, discount)
        val amount = if (taxCode == "V18") net.multiply(WITH_VAT) else net
        // Compared as amount against limit × cost, so no division rounds a ratio onto or off a limit.
        val atLow = amount.compareTo(low.multiply(cost))
        val level = when {
            atLow < 0 -> SalesLevel.NON_ASSORTMENT
            atLow == 0 -> i.atLow
            i.high != null && amount > i.high.multiply(cost) -> SalesLevel.BRAND
            else -> SalesLevel.ASSORTMENT
        }
        return LineLevel(level, amount.divide(cost, 4, RoundingMode.HALF_UP))
    }

    private companion object {
        val WITH_VAT = BigDecimal("1.18")
    }
}

/** Items' costs and level limits from the server, which alone knows the limits and the groups' classes. */
class SalesLevels(private val client: ApiClient) {

    /** Asks for the items not known yet whenever [needs] change. A failure is only reported: documents do not need levels. */
    suspend fun follow(needs: Flow<LevelNeeds>, onChange: (LevelLimits) -> Unit) {
        var known = LevelLimits()
        needs.distinctUntilChanged().collectLatest { n ->
            val missing = n.codes - known.items.keys
            if (missing.isEmpty()) return@collectLatest
            if (known.failed) {
                known = known.copy(failed = false)
                onChange(known)
            }
            known = try {
                known.copy(items = known.items + load(missing))
            } catch (_: SalesException) {
                known.copy(failed = true)
            }
            onChange(known)
        }
    }

    private suspend fun load(codes: Set<String>): Map<String, LevelLimitsDto> = try {
        // One result per code, in the order asked.
        codes.chunked(MAX_ITEMS).flatMap { part -> part.zip(client.api().salesLevels(SalesLevelRequest(part))) }.toMap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }

    private companion object {
        /** The API's limit per request. */
        const val MAX_ITEMS = 500
    }
}
