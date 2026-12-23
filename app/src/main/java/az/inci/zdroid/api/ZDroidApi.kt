package az.inci.zdroid.api

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

/** zdroid-api endpoints used by the app. */
interface ZDroidApi {

    @POST("api/v1/auth/login")
    suspend fun login(@Body body: LoginRequest): TokenPair

    @POST("api/v1/auth/refresh")
    suspend fun refresh(@Body body: RefreshRequest): TokenPair

    @GET("api/v1/me")
    suspend fun me(): MeResponse

    // Master data. Each answers 304 with no body when the If-None-Match ETag is still current.

    @GET("api/v1/catalog")
    suspend fun catalog(@Header("If-None-Match") etag: String?): Response<CatalogDto>

    @GET("api/v1/barcodes")
    suspend fun barcodes(@Header("If-None-Match") etag: String?): Response<List<BarcodeDto>>

    @GET("api/v1/customers")
    suspend fun customers(@Header("If-None-Match") etag: String?): Response<List<CustomerDto>>

    @GET("api/v1/open-invoices")
    suspend fun openInvoices(@Header("If-None-Match") etag: String?): Response<List<OpenInvoiceDto>>

    @GET("api/v1/warehouses")
    suspend fun warehouses(@Header("If-None-Match") etag: String?): Response<List<WarehouseDto>>

    // Sales documents

    /**
     * [body] is the request stored when the document was saved, sent unchanged on every retry:
     * with the same [key] the API then answers the first result again instead of a second document.
     */
    @POST("api/v1/sales-documents")
    suspend fun submitSalesDocument(@Header("Idempotency-Key") key: String, @Body body: RequestBody): Response<SalesDocumentResult>

    /** Items' cost and level limits, in the order sent. Changes nothing. */
    @POST("api/v1/sales-levels")
    suspend fun salesLevels(@Body body: SalesLevelRequest): List<LevelLimitsDto>

    @GET("api/v1/customers/{code}/returnable-sales")
    suspend fun returnableSales(
        @Path("code") customer: String,
        @Query("item") item: String,
        @Query("quantity") quantity: String,
    ): List<ReturnableSaleDto>

    /** [since]: the catalog's syncedAt. */
    @GET("api/v1/sync/status")
    suspend fun syncStatus(@Query("since") since: String): SyncStatusDto

    // Payments

    @POST("api/v1/payments")
    suspend fun submitPayment(@Header("Idempotency-Key") key: String, @Body body: RequestBody): Response<PaymentResult>

    @GET("api/v1/payments/summary")
    suspend fun paymentSummary(@Query("from") from: String, @Query("to") to: String): List<PaymentSummaryDto>

    @GET("api/v1/payments")
    suspend fun paymentDetails(
        @Query("from") from: String,
        @Query("to") to: String,
        @Query("customer") customer: String,
        @Query("currency") currency: String,
    ): List<PaymentDetailDto>

    // Stock counts

    /** Counts assigned to me, not started or in progress. [from]/[to]: yyyy-MM-dd, at most 366 days apart. */
    @GET("api/v1/stock-counts")
    suspend fun stockCounts(
        @Query("from") from: String,
        @Query("to") to: String,
        @Query("search") search: String?,
        @Query("page") page: Int = 0,
        @Query("size") size: Int = 200,
    ): List<StockCountSummaryDto>

    @GET("api/v1/stock-counts/{trxNo}")
    suspend fun stockCount(@Path("trxNo") trxNo: String): StockCountDto

    /** Marks the count in progress in the ERP (legacy "wait"); repeating it is harmless. */
    @POST("api/v1/stock-counts/{trxNo}/start")
    suspend fun startStockCount(@Path("trxNo") trxNo: String): CountStatusDto

    /** Gives the count back (legacy "reverse"). */
    @POST("api/v1/stock-counts/{trxNo}/release")
    suspend fun releaseStockCount(@Path("trxNo") trxNo: String): CountStatusDto

    /** A replace: repeating it leaves the same result, so it needs no Idempotency-Key. */
    @PUT("api/v1/stock-counts/{trxNo}/result")
    suspend fun submitStockCount(@Path("trxNo") trxNo: String, @Body body: RequestBody): Response<StockCountResultDto>

    // Warehouse transfers

    @POST("api/v1/warehouse-transfers")
    suspend fun submitWarehouseTransfer(@Header("Idempotency-Key") key: String, @Body body: RequestBody): Response<WarehouseTransferResult>

    @GET("api/v1/warehouse-transfers/amount-limit")
    suspend fun warehouseAmountLimit(): AmountLimitDto

    /** Free stock of every item in the given warehouses (up to 30). */
    @GET("api/v1/stock")
    suspend fun stock(@Query("warehouse") warehouses: List<String>): List<StockLineDto>

    /** Free stock of one item in the given warehouses (legacy getWhsListQuantity). */
    @GET("api/v1/items/{code}/stock")
    suspend fun itemStock(@Path("code") code: String, @Query("warehouse") warehouses: List<String>): List<WarehouseStockDto>

    /** The numbers of the item's photos in order, 0 being the main one; 404 image_not_found when it has none. */
    @GET("api/v1/items/{code}/images")
    suspend fun itemImages(@Path("code") code: String): List<Int>

    /** One of the item's photos (JPEG); [number] null for the main one. */
    @GET("api/v1/items/{code}/image")
    suspend fun itemImage(@Path("code") code: String, @Query("number") number: Int?): ResponseBody

    // Transfer status: the ERP's transfer documents of my warehouse

    /** Incoming shipments, then orders and requests in or out. */
    @GET("api/v1/transfers")
    suspend fun transferDocs(): List<TransferDocSummaryDto>

    @GET("api/v1/transfers/{trxNo}")
    suspend fun transferDoc(@Path("trxNo") trxNo: String): TransferDetailDto

    /** 409 document_locked when someone else has it open. */
    @POST("api/v1/transfers/{trxNo}/lock")
    suspend fun lockTransferDoc(@Path("trxNo") trxNo: String): LockStatusDto

    @DELETE("api/v1/transfers/{trxNo}/lock")
    suspend fun unlockTransferDoc(@Path("trxNo") trxNo: String): LockStatusDto

    /** What arrived on a shipment line; returns the shipment's lines as stored. */
    @PUT("api/v1/transfers/{trxNo}/lines/{lineId}/picked")
    suspend fun setTransferPicked(
        @Path("trxNo") trxNo: String,
        @Path("lineId") lineId: Long,
        @Body body: PickedChange,
    ): List<TransferDocLineDto>

    @POST("api/v1/transfers/{trxNo}/receive")
    suspend fun receiveTransfer(@Path("trxNo") trxNo: String): DocumentResultDto

    @POST("api/v1/transfers/{trxNo}/convert-to-order")
    suspend fun convertTransferToOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    @POST("api/v1/transfers/{trxNo}/ship")
    suspend fun shipTransfer(@Path("trxNo") trxNo: String): DocumentResultDto

    // Sale order approval (order approvers). Every change needs the order's lock.

    @GET("api/v1/sale-orders/awaiting-approval")
    suspend fun saleOrdersAwaiting(): List<SaleOrderHeaderDto>

    @GET("api/v1/sale-orders/{trxNo}")
    suspend fun saleOrder(@Path("trxNo") trxNo: String): SaleOrderDetailDto

    @POST("api/v1/sale-orders/{trxNo}/lock")
    suspend fun lockSaleOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @DELETE("api/v1/sale-orders/{trxNo}/lock")
    suspend fun unlockSaleOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @PUT("api/v1/sale-orders/{trxNo}/lines/{lineId}")
    suspend fun changeSaleOrderLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long, @Body body: LineChange): List<DocumentLineDto>

    @DELETE("api/v1/sale-orders/{trxNo}/lines/{lineId}")
    suspend fun deleteSaleOrderLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long): List<DocumentLineDto>

    @POST("api/v1/sale-orders/{trxNo}/approve")
    suspend fun approveSaleOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    @POST("api/v1/sale-orders/{trxNo}/cancel")
    suspend fun cancelSaleOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    // Transfer order approval (order approvers)

    @GET("api/v1/transfer-orders/awaiting-approval")
    suspend fun transferOrdersAwaiting(): List<TransferOrderHeaderDto>

    @GET("api/v1/transfer-orders/{trxNo}")
    suspend fun transferOrder(@Path("trxNo") trxNo: String): TransferOrderDetailDto

    @POST("api/v1/transfer-orders/{trxNo}/lock")
    suspend fun lockTransferOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @DELETE("api/v1/transfer-orders/{trxNo}/lock")
    suspend fun unlockTransferOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @PUT("api/v1/transfer-orders/{trxNo}/lines/{lineId}")
    suspend fun changeTransferOrderLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long, @Body body: QuantityChange): List<TransferDocLineDto>

    @DELETE("api/v1/transfer-orders/{trxNo}/lines/{lineId}")
    suspend fun deleteTransferOrderLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long): List<TransferDocLineDto>

    @POST("api/v1/transfer-orders/{trxNo}/approve")
    suspend fun approveTransferOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    @POST("api/v1/transfer-orders/{trxNo}/cancel")
    suspend fun cancelTransferOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    // Open sale requests: lines for anyone who sees the request; cancel and convert for branch managers

    @GET("api/v1/sale-requests/open")
    suspend fun openRequests(): List<RequestSummaryDto>

    @GET("api/v1/sale-requests/{trxNo}")
    suspend fun saleRequest(@Path("trxNo") trxNo: String): SaleRequestDetailDto

    @POST("api/v1/sale-requests/{trxNo}/lock")
    suspend fun lockSaleRequest(@Path("trxNo") trxNo: String): LockStatusDto

    @DELETE("api/v1/sale-requests/{trxNo}/lock")
    suspend fun unlockSaleRequest(@Path("trxNo") trxNo: String): LockStatusDto

    @POST("api/v1/sale-requests/{trxNo}/lines")
    suspend fun addSaleRequestLine(@Path("trxNo") trxNo: String, @Body body: NewLine): List<DocumentLineDto>

    @PUT("api/v1/sale-requests/{trxNo}/lines/{lineId}")
    suspend fun changeSaleRequestLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long, @Body body: LineChange): List<DocumentLineDto>

    @DELETE("api/v1/sale-requests/{trxNo}/lines/{lineId}")
    suspend fun deleteSaleRequestLine(@Path("trxNo") trxNo: String, @Path("lineId") lineId: Long): List<DocumentLineDto>

    @POST("api/v1/sale-requests/{trxNo}/cancel")
    suspend fun cancelSaleRequest(@Path("trxNo") trxNo: String): DocumentResultDto

    @POST("api/v1/sale-requests/{trxNo}/convert-to-order")
    suspend fun convertSaleRequest(@Path("trxNo") trxNo: String): DocumentResultDto

    // --- reports (legacy "Hesabatlar"); dates are yyyy-MM-dd, a missing salesUnit means all of the user's -----

    @GET("api/v1/reports")
    suspend fun reports(): List<ReportEntryDto>

    /** "Satış əmsal hesabatı": the web report as an HTML page, holding only the user's sales units. */
    @GET("api/v1/reports/sales-ratio")
    suspend fun salesRatioPage(): ResponseBody

    /** One of the user's units' product details, which the report page asks for; synchronous, for the page's loader. */
    @GET("api/v1/reports/sales-ratio/products/{code}")
    fun salesRatioProducts(@Path("code") code: String): retrofit2.Call<ResponseBody>

    @GET("api/v1/reports/sales-unit-turnover")
    suspend fun turnover(@Query("salesUnit") salesUnit: String?, @Query("from") from: String, @Query("to") to: String): TurnoverReportDto

    @GET("api/v1/reports/sales-unit-turnover/by-brand")
    suspend fun turnoverByBrand(@Query("salesUnit") salesUnit: String?, @Query("from") from: String, @Query("to") to: String): List<BrandTurnoverDto>

    @GET("api/v1/reports/sales-targets/monthly")
    suspend fun monthlyTargets(@Query("year") year: Int, @Query("month") month: Int): List<MonthlyTargetDto>

    @GET("api/v1/reports/sales-targets/yearly")
    suspend fun yearlyTargets(@Query("year") year: Int, @Query("salesUnit") salesUnit: String?): List<YearlyTargetDto>

    @GET("api/v1/reports/deleted-picks")
    suspend fun deletedPicks(@Query("salesUnit") salesUnit: String?, @Query("from") from: String, @Query("to") to: String): List<DeletedPickDto>

    @GET("api/v1/reports/customer-balances")
    suspend fun customerBalances(@Query("salesUnit") salesUnit: String?, @Query("from") from: String, @Query("to") to: String): List<CustomerBalanceDto>

    @GET("api/v1/reports/order-status")
    suspend fun orderStatus(@Query("salesUnit") salesUnit: String?): List<OrderStatusDto>

    @GET("api/v1/reports/delivery-status")
    suspend fun deliveryStatus(@Query("salesUnit") salesUnit: String?): List<DeliveryStatusDto>

    @GET("api/v1/reports/exchange-items")
    suspend fun exchangeItems(): List<ExchangeItemDto>

    @GET("api/v1/reports/customers/{code}/transactions")
    suspend fun customerTransactions(
        @Path("code") code: String,
        @Query("from") from: String,
        @Query("to") to: String,
        @Query("item") item: String?,
        @Query("type") types: List<Int> = emptyList(),
    ): List<CustomerTransactionDto>

    /** Every customer of the user's units; needs an item or a type. */
    @GET("api/v1/reports/customer-transactions")
    suspend fun allCustomerTransactions(
        @Query("from") from: String,
        @Query("to") to: String,
        @Query("item") item: String?,
        @Query("type") types: List<Int> = emptyList(),
    ): List<CustomerTransactionDto>

    @GET("api/v1/reports/customers/{code}/category-sales")
    suspend fun customerCategorySales(
        @Path("code") code: String,
        @Query("salesUnit") salesUnit: String?,
        @Query("from") from: String,
        @Query("to") to: String,
    ): CategorySalesReportDto

    @GET("api/v1/reports/customers/{code}/item-sales")
    suspend fun customerItemSales(
        @Path("code") code: String,
        @Query("salesUnit") salesUnit: String?,
        @Query("from") from: String,
        @Query("to") to: String,
    ): List<CustomerItemSalesDto>

    @GET("api/v1/reports/customers/{code}/open-orders")
    suspend fun customerOpenOrders(@Path("code") code: String): List<CustomerDocumentDto>

    @GET("api/v1/reports/customers/{code}/deliveries")
    suspend fun customerDeliveries(@Path("code") code: String): List<CustomerDocumentDto>

    @GET("api/v1/reports/documents/{trxNo}")
    suspend fun documentReport(@Path("trxNo") trxNo: String): DocumentReportDto

    @GET("api/v1/reports/stock-movement")
    suspend fun stockMovement(
        @Query("item") item: String,
        @Query("warehouse") warehouse: String?,
        @Query("from") from: String,
        @Query("to") to: String,
    ): List<StockMovementDto>

    // --- orders refused in picking, cancelled from the order-status report ---------------------

    @POST("api/v1/refused-orders/{trxNo}/lock")
    suspend fun lockRefusedOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @DELETE("api/v1/refused-orders/{trxNo}/lock")
    suspend fun unlockRefusedOrder(@Path("trxNo") trxNo: String): LockStatusDto

    @POST("api/v1/refused-orders/{trxNo}/cancel")
    suspend fun cancelRefusedOrder(@Path("trxNo") trxNo: String): DocumentResultDto

    // --- a customer's account, location and e-invoice requests ---------------------------------

    @GET("api/v1/reports/customers/{code}/account")
    suspend fun customerAccount(@Path("code") code: String, @Query("from") from: String, @Query("to") to: String): AccountReportDto

    @GET("api/v1/reports/customers/{code}/open-credit-memo-requests")
    suspend fun openCreditMemoRequests(@Path("code") code: String, @Query("salesUnit") salesUnit: String? = null): List<CreditMemoRequestDto>

    // --- in-app update (legacy getAppVersion and ~/app/ZDroid.apk) --------------------------------

    @GET("api/v1/app/releases/latest")
    suspend fun latestRelease(): AppReleaseDto

    @Streaming
    @GET("api/v1/app/releases/latest/apk")
    suspend fun latestApk(): ResponseBody

    /** The user's sales units and every unit under them, in the ERP's hierarchy order (legacy `sbelist`). */
    @GET("api/v1/sales-units")
    suspend fun salesUnits(): List<SalesUnitDto>

    @GET("api/v1/customers/{code}/location")
    suspend fun customerLocation(@Path("code") code: String): CustomerLocationDto

    /** Every customer of the user's sales units, in one call (legacy asked once per list row). */
    @GET("api/v1/customers/locations")
    suspend fun customerLocations(): List<CustomerLocationDto>

    @PUT("api/v1/customers/{code}/location")
    suspend fun saveCustomerLocation(@Path("code") code: String, @Body body: LocationBody): CustomerLocationDto

    @PUT("api/v1/customers/{code}/accounts/{salesUnit}/credit-limit")
    suspend fun setCreditLimit(@Path("code") code: String, @Path("salesUnit") salesUnit: String, @Body body: AmountBody): AccountValueDto

    @PUT("api/v1/customers/{code}/accounts/{salesUnit}/sale-target")
    suspend fun setSaleTarget(@Path("code") code: String, @Path("salesUnit") salesUnit: String, @Body body: AmountBody): AccountValueDto

    @PUT("api/v1/customers/{code}/accounts/{salesUnit}/payment-target")
    suspend fun setPaymentTarget(@Path("code") code: String, @Path("salesUnit") salesUnit: String, @Body body: AmountBody): AccountValueDto

    @POST("api/v1/invoices/{trxNo}/e-invoice-request")
    suspend fun requestEInvoice(@Path("trxNo") trxNo: String): EInvoiceRequestDto

    // --- store tools ---------------------------------------------------------------------------

    @POST("api/v1/price-checks")
    suspend fun checkPrice(@Body body: PriceCheckBody): PriceCheckResultDto

    @PUT("api/v1/label-print-list")
    suspend fun replaceLabelList(@Body labels: List<LabelDto>): LabelPrintResultDto
}