package az.inci.zdroid.data.sync

import androidx.annotation.StringRes
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.BarcodeDto
import az.inci.zdroid.api.CatalogDto
import az.inci.zdroid.api.CustomerDto
import az.inci.zdroid.api.OpenInvoiceDto
import az.inci.zdroid.api.WarehouseDto
import az.inci.zdroid.api.ZDroidApi
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.Response

/** The datasets kept on the device, in download order. */
enum class Dataset(@param:StringRes val label: Int) {
    WAREHOUSES(R.string.dataset_warehouses),
    CATALOG(R.string.dataset_catalog),
    BARCODES(R.string.dataset_barcodes),
    CUSTOMERS(R.string.dataset_customers),
    OPEN_INVOICES(R.string.dataset_open_invoices),
}

/** Where downloaded master data is kept; Room on the device, a fake in tests. */
interface MasterDataStore {
    suspend fun owner(): String?
    /** Drops everything and records the new owner. */
    suspend fun clearFor(userId: String)
    suspend fun etag(dataset: Dataset): String?
    suspend fun markChecked(dataset: Dataset, at: Long)
    suspend fun saveCatalog(c: CatalogDto, etag: String?, at: Long): Int
    suspend fun saveBarcodes(rows: List<BarcodeDto>, etag: String?, at: Long): Int
    suspend fun saveCustomers(rows: List<CustomerDto>, etag: String?, at: Long): Int
    suspend fun saveOpenInvoices(rows: List<OpenInvoiceDto>, etag: String?, at: Long): Int
    suspend fun saveWarehouses(rows: List<WarehouseDto>, etag: String?, at: Long): Int
}

sealed interface SyncOutcome {
    data class Updated(val rows: Int) : SyncOutcome
    data object Unchanged : SyncOutcome
    data class Failed(val error: ApiError) : SyncOutcome
}

data class SyncReport(val outcomes: Map<Dataset, SyncOutcome>) {
    val failures: Map<Dataset, ApiError>
        get() = outcomes.mapNotNull { (d, o) -> (o as? SyncOutcome.Failed)?.let { d to it.error } }.toMap()
}

/**
 * Downloads the master data the app works with offline. Each dataset is asked for with its stored
 * ETag: unchanged data costs a 304 and nothing is rewritten; changed data replaces the stored copy
 * in one transaction. A failure of one dataset keeps its old copy and does not stop the others.
 * Data stored for another user is dropped first, because what a user may see depends on the user.
 */
class MasterDataSync(
    private val api: () -> ZDroidApi,
    private val store: MasterDataStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** [only]: the datasets chosen (legacy "Sinxronizasiya" let the user tick them); the rest stay as they are. */
    suspend fun syncAll(userId: String, only: Set<Dataset> = Dataset.entries.toSet()): SyncReport {
        if (store.owner() != userId) {
            store.clearFor(userId)
        }
        val outcomes = linkedMapOf<Dataset, SyncOutcome>()
        for (d in Dataset.entries.filter { it in only }) {
            outcomes[d] = sync(d)
        }
        return SyncReport(outcomes)
    }

    suspend fun sync(dataset: Dataset): SyncOutcome {
        val etag = store.etag(dataset)
        val now = clock()
        return try {
            val api = api()
            when (dataset) {
                Dataset.WAREHOUSES -> fetch(dataset, api.warehouses(etag), now) { b, e -> store.saveWarehouses(b, e, now) }
                Dataset.CATALOG -> fetch(dataset, api.catalog(etag), now) { b, e -> store.saveCatalog(b, e, now) }
                Dataset.BARCODES -> fetch(dataset, api.barcodes(etag), now) { b, e -> store.saveBarcodes(b, e, now) }
                Dataset.CUSTOMERS -> fetch(dataset, api.customers(etag), now) { b, e -> store.saveCustomers(b, e, now) }
                Dataset.OPEN_INVOICES -> fetch(dataset, api.openInvoices(etag), now) { b, e -> store.saveOpenInvoices(b, e, now) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(ApiError.from(e))
        }
    }

    private suspend fun <T : Any> fetch(
        dataset: Dataset,
        response: Response<T>,
        now: Long,
        save: suspend (T, String?) -> Int,
    ): SyncOutcome {
        if (response.code() == 304) {
            store.markChecked(dataset, now)
            return SyncOutcome.Unchanged
        }
        val body = response.body()
        if (!response.isSuccessful || body == null) {
            return SyncOutcome.Failed(ApiError.fromBody(response.code(), response.errorBody()?.string()))
        }
        return SyncOutcome.Updated(save(body, response.headers()["ETag"]))
    }
}
