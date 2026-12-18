package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.ZDroidApi
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.SalesDocEntity
import az.inci.zdroid.data.local.SalesDocType
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** The saved documents waiting to be sent; Room on the device, a fake in tests. */
interface Outbox {
    suspend fun ready(): List<SalesDocEntity>
    suspend fun update(doc: SalesDocEntity)
}

data class SendReport(val sent: Int, val rejected: Int, val waiting: Int, val lastError: ApiError?) {
    operator fun plus(o: SendReport) = SendReport(sent + o.sent, rejected + o.rejected, waiting + o.waiting, o.lastError ?: lastError)

    /** No connection or no session: whatever else is queued would fail the same way. */
    val stopsOthers: Boolean get() = lastError?.let { it.isNetwork || it.status == 401 || it.status == 426 } ?: false
}

/** Something that sends what the user saved: sales documents, payments, or all of them. */
interface Uploader {
    suspend fun sendAll(): SendReport
}

/** Sends every queue in turn; stops early when the connection or session is gone. */
class AllUploads(private val queues: List<Uploader>) : Uploader {
    private val mutex = Mutex()

    override suspend fun sendAll(): SendReport = mutex.withLock {
        var total = SendReport(0, 0, 0, null)
        for (q in queues) {
            total += q.sendAll()
            if (total.stopsOthers) break
        }
        total
    }
}

/**
 * Sends saved documents one by one, each with its stored request and Idempotency-Key. Whatever
 * happens on the way, a retry is safe: the API answers a repeated key with the first result.
 *
 * - 201: SENT (also when the API replays an earlier success).
 * - Refused for a reason the user can fix (4xx: ERP rule, scope, validation): REJECTED, with the
 *   message; the user corrects the document and saves it again.
 * - Outcome unknown or temporary (no connection, 5xx, 503 upload_in_progress, 408, 429, and 401 or
 *   426, which need the user first): stays READY and is tried again later. It can no longer be
 *   changed, because the ERP may already have it.
 */
class OutboxSender(
    private val api: () -> ZDroidApi,
    private val outbox: Outbox,
    private val clock: () -> Long = System::currentTimeMillis,
) : Uploader {
    private val mutex = Mutex()

    override suspend fun sendAll(): SendReport = mutex.withLock {
        var sent = 0
        var rejected = 0
        var waiting = 0
        var lastError: ApiError? = null
        val queue = outbox.ready()
        for ((i, doc) in queue.withIndex()) {
            when (val r = send(doc)) {
                is Result.Sent -> sent++
                is Result.Rejected -> { rejected++; lastError = r.error }
                is Result.Waiting -> {
                    waiting++
                    lastError = r.error
                    // Without a connection or a session the rest would fail the same way.
                    if (r.error.isNetwork || r.error.status == 401 || r.error.status == 426) {
                        waiting += queue.size - i - 1
                        break
                    }
                }
            }
        }
        SendReport(sent, rejected, waiting, lastError)
    }

    private sealed interface Result {
        data object Sent : Result
        data class Rejected(val error: ApiError) : Result
        data class Waiting(val error: ApiError) : Result
    }

    private suspend fun send(doc: SalesDocEntity): Result {
        val payload = doc.payload ?: return Result.Waiting(ApiError(null, "no_payload", "Document has no request"))
        val key = doc.idempotencyKey ?: return Result.Waiting(ApiError(null, "no_key", "Document has no key"))
        val tried = doc.copy(attempts = doc.attempts + 1, updatedAt = clock())
        // Recorded before the call: if the app dies during it, the document stays locked.
        outbox.update(tried)
        val error = try {
            val response = api().submitSalesDocument(key, payload.toRequestBody(JSON))
            val body = response.body()
            if (response.isSuccessful && body != null) {
                outbox.update(
                    tried.copy(
                        status = DocStatus.SENT, sentAt = clock(), errorCode = null, errorMessage = null,
                        resultType = body.type?.let { t -> SalesDocType.entries.firstOrNull { it.name == t } },
                        overDiscountItems = body.overDiscountItems?.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    )
                )
                return Result.Sent
            }
            ApiError.fromBody(response.code(), response.errorBody()?.string())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiError.from(e)
        }
        return if (isRetryable(error)) {
            outbox.update(tried.copy(errorCode = error.code, errorMessage = error.message))
            Result.Waiting(error)
        } else {
            outbox.update(tried.copy(status = DocStatus.REJECTED, errorCode = error.code, errorMessage = error.message))
            Result.Rejected(error)
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun isRetryable(e: ApiError): Boolean {
            val s = e.status ?: return true
            return s >= 500 || s == 401 || s == 408 || s == 426 || s == 429
        }
    }
}
