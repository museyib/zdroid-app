package az.inci.zdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import az.inci.zdroid.AppContainer
import az.inci.zdroid.ui.customers.CustomersScreen
import az.inci.zdroid.ui.customers.CustomersViewModel
import az.inci.zdroid.ui.customers.CustomerAccountScreen
import az.inci.zdroid.ui.customers.CustomerAccountViewModel
import az.inci.zdroid.ui.customers.DeviceLocation
import az.inci.zdroid.ui.home.HomeScreen
import az.inci.zdroid.ui.home.HomeViewModel
import az.inci.zdroid.ui.items.ItemsScreen
import az.inci.zdroid.ui.items.ItemsViewModel
import az.inci.zdroid.ui.login.LoginScreen
import az.inci.zdroid.ui.login.LoginViewModel
import az.inci.zdroid.data.local.SalesDocType
import az.inci.zdroid.ui.sales.DocumentListScreen
import az.inci.zdroid.ui.sales.DocumentListViewModel
import az.inci.zdroid.ui.sales.DocumentScreen
import az.inci.zdroid.ui.sales.DocumentViewModel
import androidx.navigation.NavType
import androidx.navigation.navArgument
import az.inci.zdroid.ui.payments.CustomerPaymentScreen
import az.inci.zdroid.ui.payments.CustomerPaymentViewModel
import az.inci.zdroid.ui.payments.PaymentInfoScreen
import az.inci.zdroid.ui.payments.PaymentInfoViewModel
import az.inci.zdroid.ui.payments.PaymentListScreen
import az.inci.zdroid.ui.payments.PaymentListViewModel
import android.net.Uri
import az.inci.zdroid.ui.counts.StockCountListScreen
import az.inci.zdroid.ui.counts.StockCountListViewModel
import az.inci.zdroid.ui.counts.StockCountScreen
import az.inci.zdroid.ui.counts.StockCountViewModel
import az.inci.zdroid.ui.transfers.TransferListScreen
import az.inci.zdroid.ui.transfers.TransferListViewModel
import az.inci.zdroid.ui.transfers.TransferScreen
import az.inci.zdroid.ui.transfers.TransferStatusListScreen
import az.inci.zdroid.ui.transfers.TransferStatusListViewModel
import az.inci.zdroid.ui.transfers.TransferStatusScreen
import az.inci.zdroid.ui.transfers.TransferStatusViewModel
import az.inci.zdroid.data.approvals.ApprovalKind
import az.inci.zdroid.ui.approvals.ApprovalListScreen
import az.inci.zdroid.ui.approvals.ApprovalListViewModel
import az.inci.zdroid.ui.approvals.ApprovalScreen
import az.inci.zdroid.ui.approvals.ApprovalViewModel
import az.inci.zdroid.ui.approvals.RequestListScreen
import az.inci.zdroid.ui.approvals.RequestListViewModel
import az.inci.zdroid.ui.transfers.TransferViewModel
import az.inci.zdroid.ui.reports.Choice
import az.inci.zdroid.ui.reports.DocumentReportScreen
import az.inci.zdroid.ui.reports.DocumentReportViewModel
import az.inci.zdroid.ui.reports.MenuTarget
import az.inci.zdroid.ui.reports.ReportInput
import az.inci.zdroid.ui.reports.ReportKind
import az.inci.zdroid.ui.reports.ReportLink
import az.inci.zdroid.ui.home.HomeAction
import az.inci.zdroid.ui.reports.ReportScreen
import az.inci.zdroid.ui.reports.ReportViewModel
import az.inci.zdroid.ui.scan.ScanTestScreen
import az.inci.zdroid.ui.settings.SettingsScreen

private fun NavHostController.openReportLink(link: ReportLink) {
    navigate(when (link) {
        is ReportLink.CustomerDocuments -> Routes.customerDocs(link.customer, link.deliveries)
        is ReportLink.Document -> Routes.reportDoc(link.trxNo, link.refused)
        is ReportLink.CustomerTransactions -> Routes.report(ReportKind.CUSTOMER_TRANSACTIONS, link.customer, link.from, link.to)
        is ReportLink.CustomerAccount -> Routes.account(link.customer)
        // Shown by the report screen itself.
        is ReportLink.CreditMemos -> return
    })
}

object Routes {
    const val LOGIN = "login"
    const val HOME = "home"
    const val SCAN = "scan"
    const val ITEMS = "items"
    const val CUSTOMERS = "customers"
    const val SALES = "sales/{type}"
    const val DOC = "doc/{id}"
    fun sales(type: SalesDocType) = "sales/${type.name}"
    fun doc(id: Long) = "doc/$id"
    const val PAYMENTS = "payments"
    const val PAYMENT_INFO = "payments/info"
    const val CUSTOMER_PAYMENT = "payment/{code}/{unit}"
    fun customerPayment(code: String, unit: String) = "payment/${Uri.encode(code)}/${Uri.encode(unit.ifEmpty { "-" })}"
    const val COUNTS = "counts"
    const val COUNT = "count/{trxNo}"
    fun count(trxNo: String) = "count/${Uri.encode(trxNo)}"
    const val TRANSFERS = "transfers"
    const val TRANSFER = "transfer/{id}"
    fun transfer(id: Long) = "transfer/$id"
    const val TRANSFER_STATUS = "transfer-status"
    const val TRANSFER_DOC = "transfer-status/{trxNo}"
    fun transferDoc(trxNo: String) = "transfer-status/${Uri.encode(trxNo)}"
    const val APPROVALS = "approvals"
    const val REQUESTS = "requests"
    const val APPROVAL = "approval/{kind}/{trxNo}"
    fun approval(kind: ApprovalKind, trxNo: String) = "approval/${kind.name}/${Uri.encode(trxNo)}"
    const val REPORT = "report/{key}?code={code}&name={name}&from={from}&to={to}"
    fun report(kind: ReportKind, customer: Choice? = null, from: java.time.LocalDate? = null, to: java.time.LocalDate? = null) =
        "report/${kind.key}" + listOfNotNull(
            customer?.let { "code=${Uri.encode(it.code)}&name=${Uri.encode(it.name.orEmpty())}" },
            from?.let { "from=$it" }, to?.let { "to=$it" },
        ).takeIf { it.isNotEmpty() }?.joinToString("&", prefix = "?").orEmpty()
    const val ACCOUNT = "account/{code}?name={name}"
    fun account(c: Choice) = "account/${Uri.encode(c.code)}?name=${Uri.encode(c.name.orEmpty())}"
    const val CUSTOMER_DOCS = "report-customer/{code}/{deliveries}?name={name}"
    fun customerDocs(c: Choice, deliveries: Boolean) =
        "report-customer/${Uri.encode(c.code)}/$deliveries?name=${Uri.encode(c.name.orEmpty())}"
    const val REPORT_DOC = "report-doc/{trxNo}/{refused}"
    fun reportDoc(trxNo: String, refused: Boolean) = "report-doc/${Uri.encode(trxNo)}/$refused"
    const val PRICE_CHECK = "price-check"
    const val SALES_RATIO = "sales-ratio"
    const val LABELS = "labels"
    const val SETTINGS = "settings"
    const val LOG = "log"
}

@Composable
fun ZDroidNavHost(container: AppContainer, scannerName: String) {
    val nav = rememberNavController()

    LaunchedEffect(Unit) {
        container.sessionExpired.collect { nav.toLogin() }
    }

    NavHost(nav, startDestination = if (container.auth.isSignedIn) Routes.HOME else Routes.LOGIN) {
        composable(Routes.LOGIN) {
            val vm = viewModel { LoginViewModel(container.auth, container.session.userId) }
            LoginScreen(
                vm = vm,
                onSignedIn = { nav.navigate(Routes.HOME) { popUpTo(Routes.LOGIN) { inclusive = true } } },
                onSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.HOME) {
            val vm = viewModel {
                HomeViewModel(container.auth, container.masterData, container.unsentCount, container.outbox, container.reports::menu)
            }
            HomeScreen(
                vm = vm,
                onAction = { action ->
                    nav.navigate(when (action) {
                        is HomeAction.Sales -> Routes.sales(action.type)
                        HomeAction.Payments -> Routes.PAYMENTS
                        HomeAction.Counts -> Routes.COUNTS
                        HomeAction.Transfers -> Routes.TRANSFERS
                        HomeAction.Items -> Routes.ITEMS
                        HomeAction.PriceCheck -> Routes.PRICE_CHECK
                        HomeAction.Labels -> Routes.LABELS
                        is HomeAction.Open -> when (val t = action.target) {
                            is MenuTarget.Report -> Routes.report(t.kind)
                            MenuTarget.OpenRequests -> Routes.REQUESTS
                            MenuTarget.TransferStatus -> Routes.TRANSFER_STATUS
                            MenuTarget.Approvals -> Routes.APPROVALS
                            MenuTarget.Customers -> Routes.CUSTOMERS
                            MenuTarget.SalesRatio -> Routes.SALES_RATIO
                        }
                        is HomeAction.Web -> return@HomeScreen   // opened in the browser by the screen
                    })
                },
                onSettings = { nav.navigate(Routes.SETTINGS) },
                onSignedOut = { nav.toLogin() },
            )
            // Legacy checked for a new version on its main menu.
            LaunchedEffect(Unit) { container.updater.checkOnce() }
            az.inci.zdroid.update.UpdateDialogs(container.updater)
        }
        composable(Routes.ITEMS) {
            val vm = viewModel { ItemsViewModel(container.masterData) { container.auth.cachedProfile() } }
            ItemsScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.CUSTOMERS) {
            val vm = viewModel { CustomersViewModel(container.masterData) { container.apiClient.api().customerLocations() } }
            CustomersScreen(vm, onAccount = { nav.navigate(Routes.account(it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.SALES, arguments = listOf(navArgument("type") { type = NavType.StringType })) { entry ->
            val type = SalesDocType.valueOf(entry.arguments?.getString("type") ?: SalesDocType.ORDER.name)
            val vm = viewModel(key = type.name) {
                DocumentListViewModel(type, container.sales, container.outbox) { container.auth.cachedProfile() }
            }
            DocumentListScreen(vm, onOpen = { nav.navigate(Routes.doc(it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.DOC, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            val id = entry.arguments?.getLong("id") ?: 0L
            val vm = viewModel(key = "doc$id") {
                DocumentViewModel(id, container.sales, container.masterData, container.outbox,
                profile = { container.auth.cachedProfile() }, unitNames = container.unitNames,
                salesLevels = container.salesLevels)
            }
            DocumentScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.PAYMENTS) {
            val vm = viewModel { PaymentListViewModel(container.payments, container.masterData, container.outbox) }
            PaymentListScreen(vm, onCustomer = { c, u -> nav.navigate(Routes.customerPayment(c, u)) },
                onInfo = { nav.navigate(Routes.PAYMENT_INFO) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.PAYMENT_INFO) {
            PaymentInfoScreen(viewModel { PaymentInfoViewModel(container.payments) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.CUSTOMER_PAYMENT) { entry ->
            val code = entry.arguments?.getString("code").orEmpty()
            // "-" stands for a customer row without a sales unit (an empty path segment would not match).
            val unit = entry.arguments?.getString("unit").orEmpty().let { if (it == "-") "" else it }
            val vm = viewModel(key = "pay$code|$unit") { CustomerPaymentViewModel(code, unit, container.payments, container.outbox,
                profile = { container.auth.cachedProfile() }, unitNames = container.unitNames) }
            CustomerPaymentScreen(vm, onBack = { nav.popBackStack() })
        }
        composable(Routes.COUNTS) {
            val vm = viewModel { StockCountListViewModel(container.stockCounts, container.outbox) }
            StockCountListScreen(vm, onOpen = { nav.navigate(Routes.count(it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.COUNT) { entry ->
            val trxNo = entry.arguments?.getString("trxNo").orEmpty()
            val vm = viewModel(key = "count$trxNo") { StockCountViewModel(trxNo, container.stockCounts, container.masterData, container.outbox) }
            StockCountScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.TRANSFERS) {
            val vm = viewModel { TransferListViewModel(container.transfers, container.outbox, { container.auth.cachedProfile() }) { container.masterData.itemByScan(it)?.item } }
            TransferListScreen(vm, container.scans, onOpen = { nav.navigate(Routes.transfer(it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.TRANSFER, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
            val id = entry.arguments?.getLong("id") ?: 0L
            val vm = viewModel(key = "transfer$id") {
                TransferViewModel(id, container.transfers, container.masterData, container.outbox) { container.auth.cachedProfile() }
            }
            TransferScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.TRANSFER_STATUS) {
            val vm = viewModel { TransferStatusListViewModel(container.transferStatus) }
            TransferStatusListScreen(vm, onOpen = { nav.navigate(Routes.transferDoc(it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.TRANSFER_DOC) { entry ->
            val trxNo = entry.arguments?.getString("trxNo").orEmpty()
            val vm = viewModel(key = "transferDoc$trxNo") {
                TransferStatusViewModel(trxNo, container.transferStatus, { container.auth.cachedProfile() }, container.background)
            }
            TransferStatusScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.APPROVALS) {
            val vm = viewModel { ApprovalListViewModel(container.approvals) }
            ApprovalListScreen(vm, onOpen = { kind, trxNo -> nav.navigate(Routes.approval(kind, trxNo)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.REQUESTS) {
            val vm = viewModel { RequestListViewModel(container.approvals) }
            RequestListScreen(vm, onOpen = { nav.navigate(Routes.approval(ApprovalKind.SALE_REQUEST, it)) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.APPROVAL) { entry ->
            val kind = ApprovalKind.valueOf(entry.arguments?.getString("kind") ?: ApprovalKind.SALE_ORDER.name)
            val trxNo = entry.arguments?.getString("trxNo").orEmpty()
            val vm = viewModel(key = "approval$kind$trxNo") {
                ApprovalViewModel(kind, trxNo, container.approvals, { container.auth.cachedProfile() }, container.background,
                    container.itemCatalog)
            }
            ApprovalScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(
            Routes.REPORT,
            arguments = listOf(
                navArgument("code") { type = NavType.StringType; defaultValue = "" },
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
                navArgument("from") { type = NavType.StringType; defaultValue = "" },
                navArgument("to") { type = NavType.StringType; defaultValue = "" },
            ),
        ) { entry ->
            val kind = ReportKind.byKey(entry.arguments?.getString("key").orEmpty()) ?: ReportKind.EXCHANGE_ITEMS
            val from = entry.arguments?.getString("from")?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            val to = entry.arguments?.getString("to")?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            val code = entry.arguments?.getString("code").orEmpty()
            val customer = code.takeIf { it.isNotBlank() }?.let { Choice(it, entry.arguments?.getString("name")?.takeIf { n -> n.isNotBlank() }) }
            val vm = viewModel(key = "report-${kind.key}-$code-$from-$to") {
                ReportViewModel(kind, container.reports, { container.auth.cachedProfile() }, container.customerChoices, container.itemCatalog,
                    unitHierarchy = container.reports::salesUnits,
                    preset = customer?.let {
                        val start = ReportInput.startingAt(java.time.LocalDate.now())
                        start.copy(customer = it, from = from ?: start.from, to = to ?: start.to)
                    })
            }
            ReportScreen(vm, container.scans, onLink = { nav.openReportLink(it) }, onBack = { nav.popBackStack() })
        }
        composable(
            Routes.CUSTOMER_DOCS,
            arguments = listOf(navArgument("name") { type = NavType.StringType; defaultValue = "" }),
        ) { entry ->
            val code = entry.arguments?.getString("code").orEmpty()
            val deliveries = entry.arguments?.getString("deliveries") == "true"
            val name = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }
            val vm = viewModel(key = "customer-docs-$code-$deliveries") {
                ReportViewModel(ReportKind.CUSTOMER_DOCUMENTS, container.reports, { container.auth.cachedProfile() },
                    container.customerChoices, container.itemCatalog,
                    preset = ReportInput.startingAt(java.time.LocalDate.now()).copy(customer = Choice(code, name), deliveries = deliveries))
            }
            ReportScreen(vm, container.scans, onLink = { nav.openReportLink(it) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.REPORT_DOC) { entry ->
            val trxNo = entry.arguments?.getString("trxNo").orEmpty()
            val refused = entry.arguments?.getString("refused") == "true"
            val vm = viewModel(key = "report-doc-$trxNo") {
                DocumentReportViewModel(trxNo, refused, container.reports, container.background, container.customerAccounts::requestEInvoice)
            }
            DocumentReportScreen(vm, onBack = { nav.popBackStack() })
        }
        composable(Routes.ACCOUNT, arguments = listOf(navArgument("name") { type = NavType.StringType; defaultValue = "" })) { entry ->
            val code = entry.arguments?.getString("code").orEmpty()
            val name = entry.arguments?.getString("name")?.takeIf { it.isNotBlank() }
            val context = androidx.compose.ui.platform.LocalContext.current
            val vm = viewModel(key = "account-$code") {
                CustomerAccountViewModel(Choice(code, name), container.customerAccounts, { container.auth.cachedProfile() }, DeviceLocation(context))
            }
            CustomerAccountScreen(vm,
                onTransactions = { nav.navigate(Routes.report(ReportKind.CUSTOMER_TRANSACTIONS, it)) },
                onDocuments = { c, deliveries -> nav.navigate(Routes.customerDocs(c, deliveries)) },
                onBack = { nav.popBackStack() })
        }
        composable(Routes.SALES_RATIO) {
            val vm = viewModel { az.inci.zdroid.ui.reports.SalesRatioViewModel(container.apiClient) { container.session.serverUrl } }
            az.inci.zdroid.ui.reports.SalesRatioScreen(vm, onBack = { nav.popBackStack() })
        }
        composable(Routes.PRICE_CHECK) {
            val vm = viewModel { az.inci.zdroid.ui.store.PriceCheckViewModel(container.storeTools, { container.auth.cachedProfile() }, container.itemCatalog, container.sounds::fail) }
            az.inci.zdroid.ui.store.PriceCheckScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.LABELS) {
            val vm = viewModel { az.inci.zdroid.ui.store.LabelListViewModel(container.storeTools, container.itemCatalog, container.sounds::fail) }
            az.inci.zdroid.ui.store.LabelListScreen(vm, container.scans, onBack = { nav.popBackStack() })
        }
        composable(Routes.SCAN) {
            ScanTestScreen(container.scans, scannerName, onBack = { nav.popBackStack() })
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(container, scannerName, onLog = { nav.navigate(Routes.LOG) }, onScanTest = { nav.navigate(Routes.SCAN) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.LOG) {
            az.inci.zdroid.ui.settings.LogScreen(container.log, onBack = { nav.popBackStack() })
        }
    }
}

private fun NavHostController.toLogin() {
    navigate(Routes.LOGIN) { popUpTo(graph.id) { inclusive = true } }
}
