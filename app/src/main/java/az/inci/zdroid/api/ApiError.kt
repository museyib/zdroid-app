package az.inci.zdroid.api

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import java.io.IOException
import retrofit2.HttpException

/** A failed API call, reduced to what the screens need: a message for the user and the API's code. */
class ApiError(
    val status: Int?,
    val code: String?,
    override val message: String,
    cause: Throwable? = null,
    /** Documents named by the error (409 open_documents). */
    val documents: List<String> = emptyList(),
    /** Items named by the error (400 unknown_items). */
    val items: List<String> = emptyList(),
    /** Who has the document open (409 document_locked), and since when. */
    val lockedBy: String? = null,
    val lockedAt: String? = null,
) : Exception(message, cause) {

    val isUpgradeRequired: Boolean get() = status == 426
    val isNetwork: Boolean get() = status == null

    companion object {
        private val gson = Gson()

        fun from(e: Throwable): ApiError = when (e) {
            is ApiError -> e
            is HttpException -> fromBody(e.code(), e.response()?.errorBody()?.string(), e)
            is IOException -> ApiError(null, "network", "Cannot reach the server. Check the connection and the server address.", e)
            else -> ApiError(null, "unexpected", e.message ?: e.javaClass.simpleName, e)
        }

        /** Builds the error from an HTTP status and the API's ProblemDetail body, if it has one. */
        fun fromBody(status: Int, body: String?, cause: Throwable? = null): ApiError {
            val problem = try {
                body?.takeIf { it.isNotBlank() }?.let { gson.fromJson(it, Problem::class.java) }
            } catch (_: JsonSyntaxException) {
                null
            }
            val message = problem?.detail?.takeIf { it.isNotBlank() }
                ?: problem?.title?.takeIf { it.isNotBlank() }
                ?: defaultMessage(status)
            return ApiError(status, problem?.code, message, cause, problem?.documents.orEmpty().mapNotNull { it.trxNo },
                problem?.items.orEmpty(), problem?.lockedBy, problem?.lockedAt)
        }

        private fun defaultMessage(status: Int) = when (status) {
            401 -> "Your session has ended. Please sign in again."
            403 -> "You are not allowed to do this."
            404 -> "Not found."
            426 -> "This app version is no longer supported. Please update."
            in 500..599 -> "The server had a problem. Try again later."
            else -> "The request failed ($status)."
        }
    }
}
