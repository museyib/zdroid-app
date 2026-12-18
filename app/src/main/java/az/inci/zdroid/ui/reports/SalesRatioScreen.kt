package az.inci.zdroid.ui.reports

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.R
import az.inci.zdroid.api.ApiClient
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Satış əmsal hesabatı": a web report the API serves narrowed to the user's sales units
 * (`GET /reports/sales-ratio`). It opens here rather than in the browser, because every request
 * must carry the user's token: the page is fetched through the API client, and the product details
 * it asks for later are answered through it too. The page cannot reach anything else.
 */
class SalesRatioViewModel(private val client: ApiClient, private val serverUrl: () -> String) : ViewModel() {

    sealed interface State {
        data object Loading : State
        data class Failed(val message: UiText) : State
        data class Ready(val html: String, val pageUrl: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state

    init {
        load()
    }

    fun load() {
        _state.value = State.Loading
        viewModelScope.launch {
            _state.value = try {
                val html = withContext(Dispatchers.IO) { client.api().salesRatioPage().use { it.string() } }
                State.Ready(html, pageUrl(serverUrl()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(ApiError.from(e).toUiText())
            }
        }
    }

    /** Answers the page's own requests: its units' product details, through the API client; nothing else. */
    fun answer(url: Uri): WebResourceResponse? {
        if (url.scheme != "http" && url.scheme != "https") return null   // data:, blob:, about: stay in the page
        val code = productCode(url.toString(), pageUrl(serverUrl())) ?: return refused(403)
        return try {
            val response = client.api().salesRatioProducts(code).execute()
            val body = response.body()
            if (response.isSuccessful && body != null) {
                WebResourceResponse("application/json", "utf-8", body.byteStream())
            } else {
                response.errorBody()?.close()
                refused(response.code())
            }
        } catch (_: IOException) {
            refused(502)
        }
    }

    companion object {
        fun pageUrl(server: String) = ApiClient.baseUrl(server) + "api/v1/reports/sales-ratio"

        /** The unit code of a product details request the page makes (`sales-ratio/products/{code}`), else null. */
        fun productCode(url: String, pageUrl: String): String? {
            val prefix = "$pageUrl/products/"
            if (!url.startsWith(prefix)) return null
            val code = runCatching {
                java.net.URLDecoder.decode(url.removePrefix(prefix).substringBefore('?').substringBefore('#'), "UTF-8")
            }.getOrNull() ?: return null
            return code.takeIf { it.isNotBlank() && '/' !in code }
        }

        private fun refused(status: Int) = WebResourceResponse("text/plain", "utf-8", status,
            if (status in 400..599) "Error" else "OK", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}

@Composable
fun SalesRatioScreen(vm: SalesRatioViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sales_ratio_report), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::load, enabled = state !is SalesRatioViewModel.State.Loading) { Text(stringResource(R.string.refresh)) }
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        when (val s = state) {
            SalesRatioViewModel.State.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.loading))
                }
            }
            is SalesRatioViewModel.State.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s.message.asString(), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = vm::load) { Text(stringResource(R.string.try_again)) }
            }
            is SalesRatioViewModel.State.Ready -> ReportPage(s, vm)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ReportPage(page: SalesRatioViewModel.State.Ready, vm: SalesRatioViewModel) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true          // the report is a script
                settings.domStorageEnabled = true          // it keeps its coefficient settings there
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        vm.answer(request.url)

                    // The page switches its views by #fragment; it never leaves itself.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                }
            }
        },
        update = { web ->
            if (web.tag != page) {
                web.tag = page
                web.loadDataWithBaseURL(page.pageUrl, page.html, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}
