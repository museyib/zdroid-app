package az.inci.zdroid.ui.items

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.api.UserScope
import az.inci.zdroid.api.WarehouseStockDto
import az.inci.zdroid.data.ItemDetails
import az.inci.zdroid.data.ItemOrder
import az.inci.zdroid.data.ItemSort
import az.inci.zdroid.data.sales.SalesException
import az.inci.zdroid.data.sales.SalesProblem
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.sales.toUiText
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the legacy item dialog (GoodsActivity, TransferGoodsActivity) showed: brand and notes from the device,
 * and online the stock in each of the user's warehouses ("Say") and the item's photo ("Şəkil").
 */
class ItemInfoSource(
    private val client: ApiClient,
    private val profile: () -> MeResponse?,
    private val item: suspend (String) -> ItemDetails? = { null },
    private val sharedOrder: MutableStateFlow<ItemOrder> = MutableStateFlow(ItemOrder()),
) {
    val order: StateFlow<ItemOrder> get() = sharedOrder
    fun setOrder(o: ItemOrder) { sharedOrder.value = o }

    /** Legacy PARAM_QTY_VISIBLE: item lists show stock only when it is 1. */
    fun showsStock(): Boolean = ItemInfoRules.showsStock(profile())

    /** The user's own price code (PARAM_PRICE_CODE), for prices on the item list. */
    fun priceCode(): String? = profile()?.scope?.priceCode?.takeIf { it.isNotBlank() }

    suspend fun details(code: String): ItemDetails? = item(code)

    /** Free stock per warehouse, or null when the user has no warehouses to ask about. */
    suspend fun stock(code: String): List<WarehouseStockDto>? {
        val whs = ItemInfoRules.warehouses(profile()?.scope)
        if (whs.isEmpty()) return null
        return online { client.api().itemStock(code, whs) }
    }

    /** The numbers of the item's photos, 0 being the main one. */
    suspend fun images(code: String): List<Int> = online { client.api().itemImages(code) }

    suspend fun image(code: String, number: Int = 0): ByteArray =
        online { client.api().itemImage(code, number.takeIf { it > 0 }).use { it.bytes() } }

    private suspend fun <T> online(block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SalesException(SalesProblem.Api(ApiError.from(e)))
    }
}

object ItemInfoRules {
    private const val MAX_WAREHOUSES = 30

    /** Own warehouse, order warehouse and PARAM_WHS_LIST: the warehouses the API lets the user see. */
    fun warehouses(scope: UserScope?): List<String> {
        if (scope == null) return emptyList()
        return (listOf(scope.warehouse, scope.orderWarehouse) + scope.warehouseList.orEmpty().split(',', ';'))
            .mapNotNull { it?.trim()?.uppercase()?.takeIf(String::isNotEmpty) }
            .distinct()
            .take(MAX_WAREHOUSES)
    }

    fun showsStock(me: MeResponse?): Boolean =
        me?.params.orEmpty().firstOrNull { it.name.equals("PARAM_QTY_VISIBLE", ignoreCase = true) }?.value?.trim() == "1"

    /** Legacy listed the warehouses that hold some; none means "Anbarda yoxdur.". */
    fun inStock(lines: List<WarehouseStockDto>): List<WarehouseStockDto> =
        lines.filter { (it.quantity ?: BigDecimal.ZERO).signum() > 0 }
}

/** Given at the top of the app; item lists without it show no info. */
val LocalItemInfo = staticCompositionLocalOf<ItemInfoSource?> { null }

private sealed interface StockView {
    data object Loading : StockView
    data class Lines(val lines: List<WarehouseStockDto>) : StockView
    data class Message(val text: UiText) : StockView
}

/** The legacy item dialog: name, code, brand, notes, and the Şəkil and Say buttons. */
@Composable
fun ItemInfoDialog(code: String, name: String?, onClose: () -> Unit) {
    val source = LocalItemInfo.current
    var details by remember(code) { mutableStateOf<ItemDetails?>(null) }
    LaunchedEffect(code) { details = source?.details(code) }
    val item = details?.item
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(item?.name ?: name ?: code) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.inv_code_value, code))
                item?.brand?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.brand_value, it)) }
                item?.notes?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.note) + ": " + it) }
                ItemOnlineInfo(code, item?.name ?: name ?: code)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

/** The Şəkil and Say buttons with the stock list under them; used in the dialog and on the Items card. */
@Composable
fun ItemOnlineInfo(code: String, title: String) {
    val source = LocalItemInfo.current ?: return
    val scope = rememberCoroutineScope()
    var stock by remember(code) { mutableStateOf<StockView?>(null) }
    var showImage by remember(code) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showImage = true }) { Text(stringResource(R.string.image)) }
            OutlinedButton(enabled = stock != StockView.Loading, onClick = {
                stock = StockView.Loading
                scope.launch {
                    stock = try {
                        val lines = source.stock(code)
                        when {
                            lines == null -> StockView.Message(UiText.Res(R.string.no_user_warehouses))
                            ItemInfoRules.inStock(lines).isEmpty() -> StockView.Message(UiText.Res(R.string.not_in_stock))
                            else -> StockView.Lines(ItemInfoRules.inStock(lines))
                        }
                    } catch (e: SalesException) {
                        StockView.Message(e.problem.toUiText())
                    }
                }
            }) { Text(stringResource(R.string.item_stock)) }
        }
        when (val s = stock) {
            null -> {}
            StockView.Loading -> CircularProgressIndicator()
            is StockView.Message -> Text(s.text.asString(), color = MaterialTheme.colorScheme.error)
            is StockView.Lines -> s.lines.forEach { l ->
                Text(stringResource(R.string.whs_stock_line, l.warehouseCode.orEmpty(), l.warehouseName.orEmpty(), qty(l.quantity)))
            }
        }
    }
    if (showImage) ItemImageViewer(code, title) { showImage = false }
}

/** Downloads each photo once, though its page and its thumbnail both ask for it. A failure is not kept, so it can be tried again. */
class PhotoCache(private val load: suspend (Int) -> ByteArray) {
    private val locks = ConcurrentHashMap<Int, Mutex>()
    private val photos = ConcurrentHashMap<Int, ByteArray>()

    suspend fun get(number: Int): ByteArray = locks.getOrPut(number) { Mutex() }.withLock {
        photos[number] ?: load(number).also { photos[number] = it }
    }
}

private sealed interface PhotosView {
    data object Loading : PhotosView
    data class Shown(val numbers: List<Int>) : PhotosView
    data class Message(val text: UiText) : PhotosView
}

/** The item's photos on the whole screen: swipe or tap a thumbnail to change photo; pinch to zoom, drag to move. */
@Composable
fun ItemImageViewer(code: String, title: String, onClose: () -> Unit) {
    val source = LocalItemInfo.current ?: return
    var view by remember(code) { mutableStateOf<PhotosView>(PhotosView.Loading) }
    val cache = remember(code) { PhotoCache { source.image(code, it) } }
    LaunchedEffect(code) {
        view = try {
            PhotosView.Shown(source.images(code))
        } catch (e: SalesException) {
            PhotosView.Message(e.problem.toUiText())
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
            when (val v = view) {
                PhotosView.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is PhotosView.Message -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(v.text.asString(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                }
                is PhotosView.Shown -> PhotoPages(v.numbers, cache, title)
            }
        }
    }
}

@Composable
private fun PhotoPages(numbers: List<Int>, cache: PhotoCache, title: String) {
    val pager = rememberPagerState { numbers.size }
    val strip = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) {
        zoomed = false
        strip.animateScrollToItem((pager.settledPage - 1).coerceAtLeast(0))
    }
    Column(Modifier.fillMaxSize()) {
        // While zoomed, dragging moves the photo.
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().background(Color.White), userScrollEnabled = !zoomed) { page ->
            Photo(cache, numbers[page], MAX_PHOTO) { bitmap ->
                ZoomableImage(bitmap, title, current = pager.settledPage == page) { zoomed = it }
            }
        }
        if (numbers.size > 1) {
            Text(stringResource(R.string.image_position, pager.currentPage + 1, numbers.size),
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 6.dp))
            LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(8.dp)) {
                itemsIndexed(numbers, key = { _, n -> n }) { i, n ->
                    val chosen = i == pager.currentPage
                    Box(
                        Modifier.size(64.dp).background(Color.White)
                            .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                            .clickable { scope.launch { pager.animateScrollToPage(i) } }
                            .padding(3.dp),
                    ) {
                        Photo(cache, n, MAX_THUMBNAIL, small = true) {
                            Image(it, stringResource(R.string.image_position, i + 1, numbers.size), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        }
                    }
                }
            }
        }
    }
}

private sealed interface ImageView {
    data object Loading : ImageView
    data class Shown(val bitmap: ImageBitmap) : ImageView
    data class Message(val text: UiText) : ImageView
}

/** Loads a photo and draws it with [content]; [small]: a thumbnail, with no room for a message. */
@Composable
private fun Photo(cache: PhotoCache, number: Int, maxPixels: Int, small: Boolean = false, content: @Composable (ImageBitmap) -> Unit) {
    var view by remember(cache, number) { mutableStateOf<ImageView>(ImageView.Loading) }
    LaunchedEffect(cache, number) {
        view = try {
            val bytes = cache.get(number)
            withContext(Dispatchers.Default) { decode(bytes, maxPixels) }?.let { ImageView.Shown(it) }
                ?: ImageView.Message(UiText.Res(R.string.err_image_unreadable))
        } catch (e: SalesException) {
            ImageView.Message(e.problem.toUiText())
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (val v = view) {
            ImageView.Loading -> CircularProgressIndicator(if (small) Modifier.size(20.dp) else Modifier)
            is ImageView.Message -> Text(if (small) "!" else v.text.asString(), color = MaterialTheme.colorScheme.error)
            is ImageView.Shown -> content(v.bitmap)
        }
    }
}

/** [current] false (another photo is shown) puts the zoom back. */
@Composable
private fun ZoomableImage(bitmap: ImageBitmap, description: String, current: Boolean, onZoomed: (Boolean) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
        onZoomed(scale > 1f)
    }
    LaunchedEffect(current) {
        if (!current) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    Image(
        bitmap, description, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().clipToBounds().transformable(state, canPan = { scale > 1f }).graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        },
    )
}

private const val MAX_PHOTO = 2048
private const val MAX_THUMBNAIL = 256

/** Decodes at most [maxPixels] on the long side, so camera-sized photos do not run out of memory. */
private fun decode(bytes: ByteArray, maxPixels: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxPixels) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

/** Legacy "Sırala" and the reverse button, above every item list. [onChanged] runs the search again. */
@Composable
fun ItemOrderBar(onChanged: () -> Unit) {
    val source = LocalItemInfo.current ?: return
    val order by source.order.collectAsState()
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            OutlinedButton(onClick = { open = true }) { Text(stringResource(sortLabel(order.sort))) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                ItemSort.entries.forEach { s ->
                    DropdownMenuItem(text = { Text(stringResource(sortLabel(s))) }, onClick = {
                        open = false
                        source.setOrder(order.copy(sort = s))
                        onChanged()
                    })
                }
            }
        }
        OutlinedButton(onClick = { source.setOrder(order.copy(reverse = !order.reverse)); onChanged() }) {
            Text(stringResource(R.string.reverse_order) + if (order.reverse) " ✓" else "")
        }
    }
}

private fun sortLabel(s: ItemSort) = when (s) {
    ItemSort.NAME -> R.string.sort_by_name
    ItemSort.CODE -> R.string.sort_by_code
    ItemSort.STOCK -> R.string.sort_by_stock
}

private fun qty(v: BigDecimal?) = v?.stripTrailingZeros()?.toPlainString() ?: "-"
