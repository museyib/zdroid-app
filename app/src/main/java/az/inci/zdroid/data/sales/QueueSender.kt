package az.inci.zdroid.data.sales

import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.ZDroidApi
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Response

/** One kind of saved work waiting to be sent, and how its states are stored. Room on the device, a fake in tests. */
interface SendQueue<T> {
    suspend fun ready(): List<T>
    /** Records a try before the call: if the app dies during it, the item stays locked. */
    suspend fun tried(item: T): T
    suspend fun sent(item: T)
    /** Outcome unknown or temporary: stays queued. */
    suspend fun waiting(item: T, error: ApiError)
    /** Refused for a reason the user can fix. */
    suspend fun rejected(item: T, error: ApiError)
    /** The call itself, with the request fixed when the item was saved. */
    suspend fun submit(api: ZDroidApi, item: T): Response<*>
}

/**
 * Sends a queue one item at a time by the rules of [OutboxSender]: accepted → sent; refused for a
 * fixable reason (4xx) → rejected; unknown outcome (no connection, 5xx, 401, 426, …) → stays queued.
 * Without a connection or a session the rest is not tried.
 */
class QueueSender<T>(
    private val api: () -> ZDroidApi,
    private val queue: SendQueue<T>,
) : Uploader {
    private val mutex = Mutex()

    override suspend fun sendAll(): SendReport = mutex.withLock {
        var report = SendReport(0, 0, 0, null)
        val items = queue.ready()
        for ((i, item) in items.withIndex()) {
            report += send(item)
            if (report.stopsOthers) {
                report += SendReport(0, 0, items.size - i - 1, null)
                break
            }
        }
        report
    }

    private suspend fun send(item: T): SendReport {
        val tried = queue.tried(item)
        val error = try {
            val response = queue.submit(api(), tried)
            if (response.isSuccessful) {
                queue.sent(tried)
                return SendReport(1, 0, 0, null)
            }
            ApiError.fromBody(response.code(), response.errorBody()?.string())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            e
        } catch (e: Exception) {
            ApiError.from(e)
        }
        return if (OutboxSender.isRetryable(error)) {
            queue.waiting(tried, error)
            SendReport(0, 0, 1, error)
        } else {
            queue.rejected(tried, error)
            SendReport(0, 1, 0, error)
        }
    }

    companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
