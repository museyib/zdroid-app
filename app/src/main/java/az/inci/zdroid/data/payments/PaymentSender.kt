package az.inci.zdroid.data.payments

import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.ZDroidApi
import az.inci.zdroid.data.local.DocStatus
import az.inci.zdroid.data.local.PaymentEntity
import az.inci.zdroid.data.sales.OutboxSender
import az.inci.zdroid.data.sales.SendReport
import az.inci.zdroid.data.sales.Uploader
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** The saved payments waiting to be sent; Room on the device, a fake in tests. */
interface PaymentOutbox {
    suspend fun ready(): List<PaymentEntity>
    suspend fun update(p: PaymentEntity)
}

/**
 * Sends saved payments one by one with their stored request and Idempotency-Key, by the same rules
 * as [OutboxSender]: accepted → SENT; refused for a fixable reason → REJECTED; unknown outcome →
 * stays READY, locked, and is retried. Money that was collected is never dropped on the way.
 */
class PaymentSender(
    private val api: () -> ZDroidApi,
    private val outbox: PaymentOutbox,
    private val clock: () -> Long = System::currentTimeMillis,
) : Uploader {
    private val mutex = Mutex()

    override suspend fun sendAll(): SendReport = mutex.withLock {
        var report = SendReport(0, 0, 0, null)
        val queue = outbox.ready()
        for ((i, p) in queue.withIndex()) {
            report += send(p)
            if (report.stopsOthers) {
                report += SendReport(0, 0, queue.size - i - 1, null)
                break
            }
        }
        report
    }

    private suspend fun send(p: PaymentEntity): SendReport {
        val payload = p.payload ?: return SendReport(0, 0, 1, null)
        val key = p.idempotencyKey ?: return SendReport(0, 0, 1, null)
        val tried = p.copy(attempts = p.attempts + 1, updatedAt = clock())
        outbox.update(tried)   // before the call: if the app dies during it, the payment stays locked
        val error = try {
            val response = api().submitPayment(key, payload.toRequestBody(JSON))
            if (response.isSuccessful && response.body() != null) {
                outbox.update(tried.copy(status = DocStatus.SENT, sentAt = clock(), errorCode = null, errorMessage = null))
                return SendReport(1, 0, 0, null)
            }
            ApiError.fromBody(response.code(), response.errorBody()?.string())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ApiError.from(e)
        }
        return if (OutboxSender.isRetryable(error)) {
            outbox.update(tried.copy(errorCode = error.code, errorMessage = error.message))
            SendReport(0, 0, 1, error)
        } else {
            outbox.update(tried.copy(status = DocStatus.REJECTED, errorCode = error.code, errorMessage = error.message))
            SendReport(0, 1, 0, error)
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
