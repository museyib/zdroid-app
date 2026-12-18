package az.inci.zdroid.ui.items

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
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

    suspend fun image(code: String): ByteArray = online { client.api().itemImage(code).use { it.bytes() } }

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

private sealed interface ImageView {
    data object Loading : ImageView
    data class Shown(val bitmap: ImageBitmap) : ImageView
    data class Message(val text: UiText) : ImageView
}

/** Legacy PhotoViewActivity: the photo on the whole screen; pinch to zoom, drag to move. */
@Composable
fun ItemImageViewer(code: String, title: String, onClose: () -> Unit) {
    val source = LocalItemInfo.current ?: return
    var view by remember(code) { mutableStateOf<ImageView>(ImageView.Loading) }
    LaunchedEffect(code) {
        view = try {
            val bytes = source.image(code)
            withContext(Dispatchers.Default) { decode(bytes) }?.let { ImageView.Shown(it) }
                ?: ImageView.Message(UiText.Res(R.string.err_image_unreadable))
        } catch (e: SalesException) {
            ImageView.Message(e.problem.toUiText())
        }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
            Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) {
                when (val v = view) {
                    ImageView.Loading -> CircularProgressIndicator()
                    is ImageView.Message -> Text(v.text.asString(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                    is ImageView.Shown -> ZoomableImage(v.bitmap, title)
                }
            }
        }
    }
}

@Composable
private fun ZoomableImage(bitmap: ImageBitmap, description: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) Offset.Zero else offset + pan
    }
    Image(
        bitmap, description, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().transformable(state).graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        },
    )
}

/** Decodes at most about 2048 pixels on the long side, so a camera-sized photo does not run out of memory. */
private fun decode(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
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
