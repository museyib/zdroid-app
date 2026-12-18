package az.inci.zdroid.ui.common

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiError

/**
 * Text for the user, resolved from resources when shown, so view models stay free of Android
 * resources. API errors are shown in Azerbaijani by their code: the API's own texts are English.
 */
sealed interface UiText {
    data class Res(@param:StringRes val id: Int, val args: List<Any> = emptyList()) : UiText
    data class Error(val error: ApiError) : UiText

    fun resolve(res: Resources): String = when (this) {
        is Res -> res.getString(id, *args.toTypedArray())
        is Error -> errorText(res, error)
    }
}

@Composable
fun UiText.asString(): String = resolve(LocalResources.current)

fun ApiError.toUiText(): UiText = UiText.Error(this)

private val byCode = mapOf(
    "invalid_credentials" to R.string.err_invalid_credentials,
    "image_not_found" to R.string.err_image_not_found,
    "apk_not_found" to R.string.err_apk_not_found,
    "filter_required" to R.string.err_filter_required,
    "invalid_types" to R.string.err_invalid_types,
    "too_many_types" to R.string.err_invalid_types,
    "user_inactive" to R.string.err_user_inactive,
    "invalid_refresh_token" to R.string.err_401,
    "no_sales_units" to R.string.err_no_sales_units,
    "not_in_report" to R.string.err_not_in_report,
    "report_unavailable" to R.string.err_report_unavailable,
    "report_format_changed" to R.string.err_report_format_changed,
    "report_not_configured" to R.string.err_report_not_allowed,
    "customer_not_allowed" to R.string.err_customer_not_allowed,
    "customer_not_found" to R.string.err_customer_not_found,
    "account_not_found" to R.string.err_customer_not_found,
    "sales_unit_not_allowed" to R.string.err_sales_unit_not_allowed,
    "warehouse_not_allowed" to R.string.err_warehouse_not_allowed,
    "unknown_warehouse" to R.string.err_unknown_warehouse,
    "invalid_warehouse" to R.string.err_unknown_warehouse,
    "invalid_item_code" to R.string.err_invalid_item_code,
    "invalid_quantity" to R.string.err_invalid_quantity,
    "document_locked" to R.string.err_document_locked,
    "lock_required" to R.string.err_lock_required,
    "document_not_found" to R.string.err_document_not_found,
    "order_not_found" to R.string.err_document_not_found,
    "request_not_found" to R.string.err_document_not_found,
    "invoice_not_found" to R.string.err_document_not_found,
    "order_closed" to R.string.err_order_closed,
    "not_awaiting_approval" to R.string.err_not_awaiting_approval,
    "last_line" to R.string.err_last_line,
    "not_order_approver" to R.string.err_not_order_approver,
    "amount_required" to R.string.err_amount_required,
    "invoices_required" to R.string.err_invoices_required,
    "duplicate_invoice" to R.string.err_duplicate_invoice,
    "copy_in_progress" to R.string.err_copy_in_progress,
    "stock_count_closed" to R.string.err_stock_count_closed,
    "stock_count_not_found" to R.string.err_stock_count_not_found,
    "invalid_date_range" to R.string.err_invalid_date_range,
    "date_range_too_long" to R.string.err_date_range_too_long,
    "invalid_period" to R.string.err_invalid_date_range,
    "period_too_long" to R.string.err_date_range_too_long,
    "invalid_year" to R.string.err_invalid_year,
    "invalid_month" to R.string.err_invalid_year,
    "sales_unit_required" to R.string.err_sales_unit_required,
    "order_not_refused" to R.string.err_order_not_refused,
    "not_allowed" to R.string.err_report_not_allowed,
    "database_error" to R.string.err_database_error,
    "same_warehouse" to R.string.err_same_warehouse,
    "no_warehouse_configured" to R.string.no_own_warehouse,
    "duplicate_items" to R.string.err_duplicate_items,
    "upload_in_progress" to R.string.err_upload_in_progress,
    "transfer_not_found" to R.string.err_document_not_found,
    "line_not_found" to R.string.err_line_not_found,
    "wrong_stage" to R.string.err_wrong_stage,
    "not_target_warehouse" to R.string.err_not_target_warehouse,
    "not_source_warehouse" to R.string.err_not_source_warehouse,
    "transfer_not_open" to R.string.err_transfer_not_open,
    "quantity_too_high" to R.string.picked_over_shipped,
    "no_own_warehouse" to R.string.err_no_separate_warehouse,
    "transfer_order_not_found" to R.string.err_document_not_found,
    "request_not_open" to R.string.err_request_not_open,
    "not_branch_manager" to R.string.err_not_branch_manager,
    "no_company_configured" to R.string.err_no_company,
    "item_on_request" to R.string.err_item_on_request,
    "item_not_found" to R.string.item_not_found,
    "no_price" to R.string.err_no_request_price,
    "no_price_code" to R.string.err_no_request_price_code,
    "not_credit_limit_editor" to R.string.err_not_credit_limit_editor,
    "invalid_location" to R.string.location_not_defined,
    "not_eligible" to R.string.err_not_eligible,
    "no_price_code_configured" to R.string.err_no_price_code_configured,
    "internal_error" to R.string.err_5xx,
)

fun errorText(res: Resources, e: ApiError): String {
    if (e.code == "open_documents") return res.getString(R.string.err_open_documents, e.documents.joinToString(", "))
    if (e.code == "unknown_items") return res.getString(R.string.err_unknown_items, e.items.joinToString(", "))
    // Legacy: "Sənəd {user} tərəfindən bloklanıb: {date}".
    if (e.code == "document_locked" && e.lockedBy != null) {
        return res.getString(R.string.err_document_locked_by, e.lockedBy, e.lockedAt?.replace('T', ' ')?.take(16).orEmpty())
    }
    // The ERP's own rule message, written for the user.
    if (e.code == "erp_rejected") return e.message
    byCode[e.code]?.let { return res.getString(it) }
    val status = e.status
    return when {
        e.code == "network" -> res.getString(R.string.err_network)
        status == null -> res.getString(R.string.err_unexpected, e.message)
        status == 401 -> res.getString(R.string.err_401)
        status == 403 -> res.getString(R.string.err_403)
        status == 404 -> res.getString(R.string.err_404)
        status == 426 -> res.getString(R.string.err_426)
        status in 500..599 -> res.getString(R.string.err_5xx)
        else -> res.getString(R.string.err_status, status)
    }
}
