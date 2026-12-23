package az.inci.zdroid

import android.annotation.SuppressLint
import android.app.Application
import android.provider.Settings
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.data.AuthRepository
import az.inci.zdroid.data.DeviceInfo
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.PrefsSessionStore
import az.inci.zdroid.data.local.RoomMasterDataStore
import az.inci.zdroid.data.local.RoomOutbox
import az.inci.zdroid.data.local.RoomPaymentOutbox
import az.inci.zdroid.data.payments.PaymentRepository
import az.inci.zdroid.data.payments.PaymentSender
import az.inci.zdroid.data.sales.AllUploads
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.sales.OutboxSender
import az.inci.zdroid.data.sales.QueueSender
import az.inci.zdroid.data.stock.StockCountRepository
import az.inci.zdroid.data.stock.TransferRepository
import az.inci.zdroid.data.stock.TransferStatusRepository
import az.inci.zdroid.data.approvals.ApprovalRepository
import az.inci.zdroid.data.approvals.ItemCatalog
import az.inci.zdroid.ui.reports.Choice
import az.inci.zdroid.ui.reports.ReportRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import az.inci.zdroid.data.sales.SalesRepository
import az.inci.zdroid.data.local.ZDroidDatabase
import az.inci.zdroid.data.sync.MasterDataSync
import az.inci.zdroid.scan.ScanHub
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharedFlow

/** The app's shared objects, created once. */
class AppContainer(app: Application) {
    val session = PrefsSessionStore(app, BuildConfig.DEFAULT_SERVER_URL)

    @SuppressLint("HardwareIds")   // the API identifies devices by ANDROID_ID, as the legacy app did
    val device = DeviceInfo(
        deviceId = Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown",
        deviceType = if (app.resources.configuration.smallestScreenWidthDp >= 600) "Tablet" else "Phone",
        appVersion = BuildConfig.VERSION_CODE,
    )

    private val expired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Fires when the session can no longer be renewed: the user must sign in again. */
    val sessionExpired: SharedFlow<Unit> = expired

    /** The device log (legacy "Log"), read in Settings. */
    val log = az.inci.zdroid.log.AppLog(java.io.File(app.filesDir, "logs"))

    val apiClient = ApiClient(session, BuildConfig.VERSION_CODE, log = { log.warn("API", it) }) { expired.tryEmit(Unit) }

    /** Legacy "Proqramı yenilə". */
    val updater = az.inci.zdroid.update.AppUpdater(apiClient, java.io.File(app.cacheDir, "updates"), BuildConfig.VERSION_CODE,
        app.packageName, { az.inci.zdroid.update.apkIdentity(app, it) }) { log.warn("Update", it) }
    val auth = AuthRepository(session, apiClient, device)
    val scans = ScanHub()
    val sounds = az.inci.zdroid.scan.Sounds(app)

    val database = ZDroidDatabase.create(app)
    val masterData = MasterDataRepository(
        database.masterData(),
        MasterDataSync({ apiClient.api() }, RoomMasterDataStore(database.masterData())),
        session,
    )
    val sales = SalesRepository(database.sales(), database.masterData(), apiClient, device.deviceId,
        heldByTransfers = { whs -> database.transfers().heldOut(whs, -1) })
    val salesLevels = az.inci.zdroid.data.sales.SalesLevels(apiClient)
    val payments = PaymentRepository(database.payments(), database.masterData(), apiClient)
    val stockCounts = StockCountRepository(database.stockCounts(), { database.masterData().itemByScan(it) }, apiClient,
        { session.userId })
    val transfers = TransferRepository(database.transfers(), database.sales(), database.masterData(), apiClient, device.deviceId)
    val transferStatus = TransferStatusRepository(apiClient) { database.masterData().itemByScan(it) }
    val approvals = ApprovalRepository(apiClient)
    val reports = ReportRunner(apiClient)
    /** Sales-unit names for the booking-unit choice, from the device, completed from the server once. */
    val unitNames = az.inci.zdroid.ui.common.UnitNames({ masterData.customerUnits() }, { reports.salesUnits() })
    val customerAccounts = az.inci.zdroid.ui.customers.CustomerAccounts(apiClient)
    val storeTools = az.inci.zdroid.ui.store.StoreTools(apiClient)

    /** The device's customers for choosing one in a report: one row per customer, whatever its sales units. */
    val customerChoices: suspend (String) -> List<Choice> = { text ->
        database.masterData().searchCustomers(text.trim()).distinctBy { it.code }.map { Choice(it.code, it.name) }
    }

    val itemCatalog = object : ItemCatalog {
        override suspend fun search(text: String) = masterData.searchItems(text)
        override suspend fun byScan(code: String) = database.masterData().itemByScan(code.trim())
        override suspend fun price(itemCode: String, priceCode: String) = database.masterData().price(itemCode, priceCode)
    }

    /** Item dialog facts: stock per warehouse and photo (online), and the item lists' order. */
    val itemInfo = az.inci.zdroid.ui.items.ItemInfoSource(apiClient, { auth.cachedProfile() }, masterData::item, masterData.order)

    /** Legacy "Bazanı sıfırla": every table, the master data's owner included, so the next sync starts afresh. */
    val databaseReset = az.inci.zdroid.ui.settings.DatabaseReset({
        kotlinx.coroutines.withContext(Dispatchers.IO) { database.clearAllTables() }
        log.warn("Settings", "Database reset")
    })

    /** For work that must finish after its screen is gone, such as giving a document's lock back. */
    val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Saved documents, payments, transfers and counts not yet accepted by the ERP (for the signed-in user). */
    val unsentCount: Flow<Int>
        get() = combine(sales.unsentCount, payments.unsentCount, transfers.unsentCount, stockCounts.unsentCount) { n ->
            n.sum()
        }

    /** Sends everything saved: sales documents, payments, transfers, then counts. */
    val outbox: Uploader = AllUploads(listOf(
        OutboxSender({ apiClient.api() }, RoomOutbox(database.sales())),
        PaymentSender({ apiClient.api() }, RoomPaymentOutbox(database.payments())),
        QueueSender({ apiClient.api() }, transfers.queue()),
        QueueSender({ apiClient.api() }, stockCounts.queue()),
    ))
}

class ZDroidApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Crashes go to the device log first, then to Android as before.
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            container.log.error("Crash", "${thread.name}: ${e.javaClass.name}: ${e.message}", e)
            android?.uncaughtException(thread, e)
        }
    }
}
