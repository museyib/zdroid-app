package az.inci.zdroid.ui.home

import az.inci.zdroid.ui.common.ZIcons
import az.inci.zdroid.api.ReportEntryDto
import androidx.compose.ui.platform.LocalUriHandler
import az.inci.zdroid.ui.common.Tile
import az.inci.zdroid.ui.common.TileGrid
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import az.inci.zdroid.api.UserScope
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import az.inci.zdroid.R
import az.inci.zdroid.ui.common.UiText
import az.inci.zdroid.ui.common.asString
import az.inci.zdroid.ui.common.toUiText
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import az.inci.zdroid.api.ApiError
import az.inci.zdroid.api.MeResponse
import az.inci.zdroid.data.AuthRepository
import az.inci.zdroid.data.MasterDataRepository
import az.inci.zdroid.data.sales.Uploader
import az.inci.zdroid.data.local.SyncMetaEntity
import az.inci.zdroid.data.sync.Dataset
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeState(
    val loading: Boolean = true,
    val me: MeResponse? = null,
    val error: UiText? = null,
    val syncing: Boolean = false,
    /** Problems of the last update, one line per dataset. */
    val syncProblems: List<Pair<Dataset, UiText>> = emptyList(),
    /** True when [me] is the profile saved earlier, because the server could not be reached. */
    val offline: Boolean = false,
    /** The server's report entries for this user; null until loaded (or offline), see [HomeMenu]. */
    val reports: List<ReportEntryDto>? = null,
) {
    val sections: List<HomeSection> get() = HomeMenu.sections(me, vanSales, reports)

    /** Legacy isHotSale: van sales only for users whose own warehouse is not the order warehouse. */
    val vanSales: Boolean
        get() = me?.scope?.let { s -> !s.warehouse.isNullOrBlank() && !s.warehouse.trim().equals(s.orderWarehouse?.trim(), true) } ?: false
}

class HomeViewModel(
    private val auth: AuthRepository,
    private val data: MasterDataRepository,
    unsentCount: Flow<Int>,
    private val outbox: Uploader,
    /** `GET /reports`: which report entries the server lets this user open. */
    private val reportMenu: suspend () -> List<ReportEntryDto> = { emptyList() },
) : ViewModel() {
    // The saved profile first, so the menu is laid out at once and does not move when the fresh one arrives.
    private val _state = MutableStateFlow(HomeState(me = auth.cachedProfile()))
    val state: StateFlow<HomeState> = _state

    val unsent: StateFlow<Int> = unsentCount.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val datasets: StateFlow<List<SyncMetaEntity>> =
        data.syncState.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        load()
        viewModelScope.launch {
            if (data.isStale(AUTO_REFRESH_AFTER_MILLIS)) refresh()
        }
    }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val me = auth.me()
                _state.update { it.copy(loading = false, me = me, offline = false) }
                val reports = runCatching { reportMenu() }.getOrNull()
                if (reports != null) _state.update { it.copy(reports = reports) }
            } catch (e: ApiError) {
                val saved = auth.cachedProfile()
                _state.update {
                    if (saved != null && e.isNetwork) it.copy(loading = false, me = saved, offline = true)
                    else it.copy(loading = false, me = saved, error = e.toUiText())
                }
            }
        }
    }

    /** Everything, or what the user ticked: [send] the saved documents and download [only] these datasets. */
    fun refresh(send: Boolean = true, only: Set<Dataset> = Dataset.entries.toSet()) {
        if (_state.value.syncing || (!send && only.isEmpty())) return
        _state.update { it.copy(syncing = true, syncProblems = emptyList()) }
        viewModelScope.launch {
            // Documents first: the catalog's stock is only right once they reached the ERP.
            if (send) outbox.sendAll()
            val report = data.refresh(only)
            val problems = report.failures.map { (d, e) -> d to e.toUiText() }
            _state.update { it.copy(syncing = false, syncProblems = problems) }
        }
    }

    fun signOut() = auth.signOut()

    companion object {
        /** Opening the home screen updates the data when it was last checked longer ago than this. */
        const val AUTO_REFRESH_AFTER_MILLIS = 15 * 60 * 1000L
    }
}

@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onAction: (HomeAction) -> Unit,
    onSettings: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    val datasets by vm.datasets.collectAsStateWithLifecycle()
    val unsent by vm.unsent.collectAsStateWithLifecycle()

    var exiting by remember { mutableStateOf(false) }
    if (exiting) AlertDialog(
        onDismissRequest = { exiting = false },
        text = { Text(stringResource(R.string.want_to_exit)) },
        confirmButton = { TextButton(onClick = { exiting = false; vm.signOut(); onSignedOut() }) { Text(stringResource(R.string.yes)) } },
        dismissButton = { TextButton(onClick = { exiting = false }) { Text(stringResource(R.string.no)) } },
    )

    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.me?.userId ?: "ZDroid", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = onSettings) { Icon(ZIcons.Settings, contentDescription = stringResource(R.string.settings)) }
            IconButton(onClick = { exiting = true }) { Icon(ZIcons.Logout, contentDescription = stringResource(R.string.exit)) }
        }
        if (s.loading) CircularProgressIndicator()
        s.error?.let {
            Text(it.asString(), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = vm::load) { Text(stringResource(R.string.try_again)) }
        }
        s.me?.scope?.let { scope -> ProfileCard(scope) }

        if (s.offline) Text(stringResource(R.string.offline_profile), color = MaterialTheme.colorScheme.secondary)

        DataCard(datasets, s.syncing, s.syncProblems, { vm.refresh() }, vm::refresh)
        if (unsent > 0) Text(stringResource(R.string.unsent_documents, unsent), color = MaterialTheme.colorScheme.error)

        val uri = LocalUriHandler.current
        s.sections.forEach { section ->
            Text(stringResource(section.title), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            TileGrid(section.entries.map { e ->
                Tile(stringResource(e.label), HomeIcons.of(e.key)) {
                    when (val a = e.action) {
                        is HomeAction.Web -> runCatching { uri.openUri(a.url) }
                        else -> onAction(a)
                    }
                }
            })
        }
        Spacer(Modifier.height(24.dp))
    }
}


/** The user's scope as one line; a tap shows every fact. */
@Composable
private fun ProfileCard(scope: UserScope) {
    var open by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { open = !open }) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(HomeRules.profileLine(scope), style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (open) "▴" else "▾")
            }
            if (open) {
                Fact(stringResource(R.string.company_branch), listOfNotNull(scope.company, scope.branch).joinToString(" / "))
                Fact(stringResource(R.string.sales_units), scope.salesUnitList)
                Fact(stringResource(R.string.warehouse), scope.warehouse)
                Fact(stringResource(R.string.price_code), scope.priceCode)
            }
        }
    }
}

@Composable
private fun DataCard(
    datasets: List<SyncMetaEntity>,
    syncing: Boolean,
    problems: List<Pair<Dataset, UiText>>,
    onRefresh: () -> Unit,
    onChosen: (Boolean, Set<Dataset>) -> Unit,
) {
    val byName = datasets.associateBy { it.dataset }
    var choosing by remember { mutableStateOf(false) }
    if (choosing) SyncChoiceDialog(onDismiss = { choosing = false }) { send, only -> choosing = false; onChosen(send, only) }
    val time = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT)
    var open by rememberSaveable { mutableStateOf(false) }
    val missing = HomeRules.missing(datasets)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { open = !open }.padding(vertical = 4.dp)) {
                    Text((if (open) "▴ " else "▾ ") + stringResource(R.string.data_on_device), style = MaterialTheme.typography.titleSmall)
                    val checked = HomeRules.oldestCheck(datasets)
                    when {
                        missing > 0 -> Text(stringResource(R.string.datasets_missing, missing), color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                        checked != null -> Text(stringResource(R.string.data_checked_at, time.format(Date(checked))),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (syncing) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                } else {
                    TextButton(onClick = { choosing = true }) { Text(stringResource(R.string.sync_choose)) }
                    TextButton(onClick = onRefresh) { Text(stringResource(R.string.refresh)) }
                }
            }
            if (open) Dataset.entries.forEach { d ->
                val m = byName[d.name]
                Row {
                    Text(stringResource(d.label), modifier = Modifier.weight(1f))
                    Text(if (m == null) stringResource(R.string.not_loaded) else stringResource(R.string.dataset_rows_time, m.rows, time.format(Date(m.updatedAt))),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            problems.forEach { (d, e) -> Text(stringResource(R.string.dataset_problem, stringResource(d.label), e.asString()), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Legacy "Sinxronizasiya": tick what to send and what to download. */
@Composable
private fun SyncChoiceDialog(onDismiss: () -> Unit, onStart: (Boolean, Set<Dataset>) -> Unit) {
    var send by remember { mutableStateOf(true) }
    var chosen by remember { mutableStateOf(Dataset.entries.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.synchronization)) },
        text = {
            Column {
                CheckRow(stringResource(R.string.sync_send_documents), send) { send = it }
                Dataset.entries.forEach { d ->
                    CheckRow(stringResource(d.label), d in chosen) { on -> chosen = if (on) chosen + d else chosen - d }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onStart(send, chosen) }, enabled = send || chosen.isNotEmpty()) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label)
    }
}

@Composable
private fun Fact(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

object HomeRules {
    /** "company / branch · warehouse": the collapsed profile line. */
    fun profileLine(scope: UserScope): String =
        listOfNotNull(
            listOfNotNull(scope.company, scope.branch).filter { it.isNotBlank() }.joinToString(" / ").takeIf { it.isNotEmpty() },
            scope.warehouse?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    /** How many datasets were never downloaded for this user. */
    fun missing(stored: List<SyncMetaEntity>): Int {
        val have = stored.map { it.dataset }.toSet()
        return Dataset.entries.count { it.name !in have }
    }

    /** When the least recently checked dataset was checked: the data is at least this fresh. */
    fun oldestCheck(stored: List<SyncMetaEntity>): Long? =
        stored.filter { m -> Dataset.entries.any { it.name == m.dataset } }.minOfOrNull { it.checkedAt }
}
