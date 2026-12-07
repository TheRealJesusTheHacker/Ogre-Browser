package net.sentinelsafeguard.browserapp.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.DefaultBrowser
import net.sentinelsafeguard.browserapp.data.SearchEngine
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.engine.Downloads
import net.sentinelsafeguard.browserapp.engine.ExtensionState
import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.SchemeClass
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.TorActivity
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainerHigh
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreenDim
import net.sentinelsafeguard.browserapp.ui.theme.SentinelOnGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelDanger
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSectionLabel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import org.mozilla.geckoview.GeckoView

// ---------------------------------------------------------------------------
// The browser surface. Chrome on top (back/forward, address bar
// with the honest security indicator, shields, tabs, menu), the
// engine view under it, and the app's own surfaces (home, tray,
// shields, bookmarks, history, downloads, settings) as sheets and
// full screens. Every control here is wired to a real action —
// the family rule: a rendered control that does nothing is a
// defect, and this file is where that rule is kept.
// ---------------------------------------------------------------------------

enum class SubScreen { NONE, FAVORITES, HISTORY, DOWNLOADS, SETTINGS, ABOUT, TOR_CONNECTIONS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(vm: BrowserViewModel) {
    val context = LocalContext.current
    val state by vm.state.collectAsState()
    val favorites by vm.bookmarks.collectAsState()
    val selected = state.selected
    val reduced = rememberReducedMotion()

    var subScreen by remember { mutableStateOf(SubScreen.NONE) }
    var trayOpen by remember { mutableStateOf(false) }
    var shieldsOpen by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }
    var clearDataOpen by remember { mutableStateOf(false) }
    var clearResult by remember { mutableStateOf<String?>(null) }

    val torState by vm.torStateFlow.collectAsState()
    LaunchedEffect(torState) { vm.syncTorReadiness() }

    val torLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        vm.importTorSync()
        // 1.1.1 (WS3): leaving the Tor space via "Tor
        // connections" opens the connections view here, where
        // the control connection lives. 1.3.5: the Tor space's
        // toolbar Settings/About entries hand back the same
        // way — the main window opens the requested sub-screen
        // (ChromeLogic.subScreenForTorReturn pins the mapping).
        val requested = ChromeLogic.subScreenForTorReturn(
            openConnections =
                result.data?.getBooleanExtra(TorActivity.EXTRA_OPEN_CONNECTIONS, false) == true,
            openSettings =
                result.data?.getBooleanExtra(TorActivity.EXTRA_OPEN_SETTINGS, false) == true,
            openAbout =
                result.data?.getBooleanExtra(TorActivity.EXTRA_OPEN_ABOUT, false) == true,
        )
        if (requested != null) subScreen = requested
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Denied or granted, Tor still runs — see TorKeeperService. */ }

    // Default browser (1.3.0): status is computed live (the
    // pure decision lives in data/DefaultBrowser.kt; the
    // platform facts are gathered by isOgreDefaultBrowser
    // below), refreshed whenever a sub-screen closes — the
    // Settings set-default flow returns through here — and
    // after this screen's own role request returns.
    var isDefaultBrowser by remember { mutableStateOf(isOgreDefaultBrowser(context)) }
    var defaultBannerDismissed by remember {
        mutableStateOf(vm.settingsStore.defaultBrowserPromptDismissed)
    }
    val defaultBrowserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { isDefaultBrowser = isOgreDefaultBrowser(context) }
    LaunchedEffect(subScreen) { isDefaultBrowser = isOgreDefaultBrowser(context) }

    fun requestDefaultBrowser() {
        runCatching { defaultBrowserLauncher.launch(buildDefaultBrowserIntent(context)) }
    }

    // Notification permission for media playback is asked IN
    // CONTEXT — the first time a page's media actually activates
    // in this process — never at first launch. If the owner
    // denies it, playback still survives in the background; the
    // media notification (and with it the system media controls)
    // is then not user-visible on API 33+, the same posture the
    // Tor keeper records.
    val mediaActivations by vm.mediaActivationCount.collectAsState()
    var mediaPermissionAsked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(mediaActivations) {
        if (mediaActivations > 0 && !mediaPermissionAsked &&
            android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            mediaPermissionAsked = true
            Toast.makeText(context, R.string.media_permission_rationale, Toast.LENGTH_LONG).show()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openTorSpace(selectedId: String?, extraTorUrl: String = "") {
        vm.writeTorSync(selectedId, extraTorUrl)
        torLauncher.launch(
            Intent(context, TorActivity::class.java)
                .putExtra(TorActivity.EXTRA_SOCKS_PORT, vm.torSocksPort()),
        )
    }

    fun requestNewTorTab(url: String = "") {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            Toast.makeText(context, R.string.tor_permission_rationale, Toast.LENGTH_LONG).show()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (torState.isReady) {
            val tab = vm.newTorTab(url)
            openTorSpace(tab?.id)
        } else {
            // STARTING path: Tor space opens in its connecting
            // state; no session exists until READY is confirmed.
            // A rerouted .onion URL (F-04) cannot become a tab
            // record until the transport is READY (TabStore
            // refuses TOR while not ready) — it is carried in
            // the sync file directly, and TorActivity reads its
            // tabs from that file, so the onion page is waiting
            // in Tor space when the circuit is up. The main
            // store's import on return picks the record up.
            vm.startTor()
            openTorSpace(null, extraTorUrl = url)
        }
    }

    // F-04 (1.3.1): the ViewModel's load funnel refused an
    // .onion address in a non-Tor tab (it must never resolve
    // over clearnet DNS) and rerouted it here — run the same
    // Tor entry flow with that URL, once per reroute.
    val pendingOnionUrl by vm.onionTorRequests.collectAsState()
    LaunchedEffect(pendingOnionUrl) {
        val url = pendingOnionUrl ?: return@LaunchedEffect
        vm.consumeOnionTorRequest()
        Toast.makeText(context, R.string.tor_onion_rerouted, Toast.LENGTH_LONG).show()
        requestNewTorTab(url)
    }

    // Fullscreen (video): hide/show the system bars with the
    // engine's fullscreen state; chrome below hides too.
    val activity = context as? Activity
    LaunchedEffect(state.fullScreenTabId) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (state.fullScreenTabId != null) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val lastDownload by vm.lastDownloadStarted.collectAsState()
    LaunchedEffect(lastDownload) {
        lastDownload?.let {
            Toast.makeText(
                context,
                context.getString(R.string.download_started, it),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    BackHandler(enabled = subScreen != SubScreen.NONE) { subScreen = SubScreen.NONE }
    BackHandler(enabled = subScreen == SubScreen.NONE && findOpen) {
        findOpen = false
        vm.clearFind()
    }
    BackHandler(
        enabled = subScreen == SubScreen.NONE && !findOpen &&
            (selected?.canGoBack == true),
    ) { vm.goBack() }

    // 1.1.1 insets (WS2): the root consumes systemBars +
    // displayCutout — status bar top, navigation bar bottom —
    // so no chrome, control, or content sits under either bar.
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .sentinelInsets(),
    ) {
        if (subScreen == SubScreen.NONE) {
          if (state.fullScreenTabId == null) {
            ChromeBar(
                vm = vm,
                tab = selected,
                tabCount = state.tabs.size,
                shieldsTotal = state.selectedShields,
                reduced = reduced,
                onTabs = { trayOpen = true },
                onShields = { shieldsOpen = true },
                onSubScreen = { subScreen = it },
                onFind = { findOpen = true },
                onClearData = { clearDataOpen = true },
                onNewTorTab = { requestNewTorTab() },
            )
          }
            // Load progress is integrated into the ChromeBar (1.0.1).
            val error = selected?.let { state.errorByTab[it.id] }
            if (error != null) {
                Row(
                    Modifier.fillMaxWidth().background(SentinelDanger.copy(alpha = 0.18f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Warning, null, tint = SentinelAmber, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.error_page_body, error),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (selected?.kind == TabKind.TOR) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Filled.VpnKey, null, tint = SentinelGreen, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.tor_space_title), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.tor_honest_note), color = SentinelMuted, style = MaterialTheme.typography.bodyMedium)
                        // 1.1.1: on failure, this placeholder
                        // shows the stage + captured error too.
                        if (torState.status == TorStatus.FAILED) {
                            torState.failure?.let { detail ->
                                Spacer(Modifier.height(8.dp))
                                TorFailureLine(detail)
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = {
                            if (torState.isReady) openTorSpace(selected.id) else requestNewTorTab()
                        }) { Text(stringResource(R.string.tor_space_title)) }
                        TextButton(onClick = { subScreen = SubScreen.TOR_CONNECTIONS }) {
                            Text(stringResource(R.string.tor_connections_title))
                        }
                    }
                } else if (selected == null || selected.url.isBlank()) {
                    HomeSurface(
                        tabKind = selected?.kind ?: TabKind.NORMAL,
                        reduced = reduced,
                        onSubmitAddress = { vm.submitAddress(it) },
                        onNewPrivateTab = { vm.newTab(TabKind.PRIVATE) },
                        onNewTorTab = { requestNewTorTab() },
                        onFavorites = { subScreen = SubScreen.FAVORITES },
                        onHistory = { subScreen = SubScreen.HISTORY },
                        favorites = favorites,
                        isDefaultBrowser = isDefaultBrowser,
                        defaultBannerDismissed = defaultBannerDismissed,
                        onSetDefaultBrowser = { requestDefaultBrowser() },
                        onDismissDefaultBanner = {
                            defaultBannerDismissed = true
                            vm.setDefaultBrowserPromptDismissed(true)
                        },
                    )
                } else {
                    EngineSurface(vm = vm, tabId = selected.id)
                }
            }
            if (findOpen) {
                FindBar(
                    vm = vm,
                    onClose = {
                        findOpen = false
                        vm.clearFind()
                    },
                )
            }
        } else {
            ListScreens(
                vm = vm,
                screen = subScreen,
                onBack = { subScreen = SubScreen.NONE },
                onTorConnections = { subScreen = SubScreen.TOR_CONNECTIONS },
                onOpenUrl = { url ->
                    subScreen = SubScreen.NONE
                    val tab = state.selected
                    if (tab != null && tab.kind == TabKind.NORMAL) {
                        vm.submitAddress(url)
                    } else {
                        vm.openUrl(url)
                    }
                },
            )
        }
    }

    if (trayOpen) {
        ModalBottomSheet(onDismissRequest = { trayOpen = false }) {
            TabTray(
                vm = vm,
                state = state,
                reduced = reduced,
                torStatus = torState.status,
                torFailure = torState.failure,
                onTorConnections = {
                    trayOpen = false
                    subScreen = SubScreen.TOR_CONNECTIONS
                },
                onPick = { id ->
                    val tab = state.tabs.firstOrNull { it.id == id }
                    trayOpen = false
                    if (tab?.kind == TabKind.TOR) {
                        vm.selectTab(id)
                        if (torState.isReady) openTorSpace(id) else requestNewTorTab()
                    } else {
                        vm.selectTab(id)
                    }
                },
                onNewTorTab = {
                    trayOpen = false
                    requestNewTorTab()
                },
                onStopTor = { vm.stopTor() },
                onDone = { trayOpen = false },
            )
        }
    }
    if (shieldsOpen && selected != null) {
        ModalBottomSheet(onDismissRequest = { shieldsOpen = false }) {
            ShieldsPanel(vm = vm, tab = selected)
        }
    }
    if (clearDataOpen) {
        AlertDialog(
            onDismissRequest = { clearDataOpen = false },
            title = { Text(stringResource(R.string.clear_data_title)) },
            text = { Text(stringResource(R.string.clear_data_body)) },
            confirmButton = {
                TextButton(onClick = {
                    clearDataOpen = false
                    vm.clearBrowsingData { ok ->
                        clearResult = context.getString(
                            if (ok) R.string.clear_data_done else R.string.clear_data_failed,
                        )
                    }
                }) { Text(stringResource(R.string.clear)) }
            },
            dismissButton = {
                TextButton(onClick = { clearDataOpen = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    state.pendingAuth?.let { challenge ->
        AuthPromptDialog(
            challenge = challenge,
            onAnswer = { user, pass -> vm.answerAuth(user, pass) },
        )
    }
    LaunchedEffect(clearResult) {
        clearResult?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            clearResult = null
        }
    }
}

@Composable
private fun EngineSurface(vm: BrowserViewModel, tabId: String) {
    val context = LocalContext.current
    val state by vm.state.collectAsState()
    val tab = state.tabs.firstOrNull { it.id == tabId }
    val geckoView = remember { GeckoView(context) }
    DisposableEffect(tabId, tab?.url?.isNotBlank()) {
        val session = vm.sessionForSelected()
        if (session != null && geckoView.session !== session) {
            geckoView.setSession(session)
        }
        onDispose {
            if (session != null && geckoView.session == session) {
                geckoView.releaseSession()
            }
        }
    }
    AndroidView(factory = { geckoView }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun ChromeBar(
    vm: BrowserViewModel,
    tab: TabState?,
    tabCount: Int,
    shieldsTotal: Int,
    reduced: Boolean,
    onTabs: () -> Unit,
    onShields: () -> Unit,
    onSubScreen: (SubScreen) -> Unit,
    onFind: () -> Unit,
    onClearData: () -> Unit,
    onNewTorTab: () -> Unit = {},
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var addressText by remember(tab?.id) { mutableStateOf(tab?.url ?: "") }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(tab?.url, editing) {
        if (!editing) addressText = tab?.url ?: ""
    }
    // 1.0.1 chrome: ONE row — back, the weight-filled omnibox
    // pill, shields, tabs, overflow. Forward rides the overflow
    // menu (its handler is unchanged). The 1.0.0 row spent 288dp
    // on six fixed buttons and starved the field; see
    // ChromeLogic.kt for the root-cause record.
    val indicator = ChromeLogic.indicatorFor(tab?.kind ?: TabKind.NORMAL, tab?.url ?: "")

    // 1.4.0 polish: the address shows the HOST until the field is
    // focused (Chrome's convention) — the full URL in a ~140dp
    // field read as "en.wiki|". Focus or typing restores the full
    // address for editing.
    var focused by remember { mutableStateOf(false) }
    val onHome = tab == null || tab.url.isBlank()
    val shownText = when {
        editing || focused -> addressText
        else -> UrlLogic.hostOf(addressText).ifBlank { addressText.removePrefix("https://") }
    }

    // 1.4.0: the bar is a plain Column, not a Surface, so untinted
    // icons inherited the default near-black content color (the
    // favorites star and the stop glyph were all but invisible).
    // Provide the chrome's text color once for everything inside.
    CompositionLocalProvider(LocalContentColor provides SentinelText) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 1.4.0 polish: back appears only when there is history
            // to go back to — Android's system back gesture covers
            // the rest, and a permanently-greyed arrow cost the
            // address field 48dp on every page.
            if (tab?.canGoBack == true) {
                IconButton(onClick = { vm.goBack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
            }
            if (onHome && !focused) {
                // Home already carries its own large search field;
                // the toolbar does not repeat it (Chrome NTP rule).
                Spacer(Modifier.weight(1f))
            } else SentinelOmnibox(
                text = shownText,
                onTextChange = {
                    editing = true
                    addressText = it
                },
                onSubmit = {
                    vm.submitAddress(addressText)
                    editing = false
                },
                onFocusChange = { focused = it },
                indicator = indicator,
                indicatorContentDescription = stringResource(
                    when (indicator) {
                        OmniboxIndicator.TOR -> R.string.tor_indicator
                        OmniboxIndicator.SECURE -> R.string.security_secure
                        OmniboxIndicator.INSECURE -> R.string.security_insecure
                        OmniboxIndicator.LOCAL -> R.string.security_local
                        OmniboxIndicator.INTERNAL -> R.string.security_internal
                        OmniboxIndicator.PRIVATE -> R.string.tray_private_section
                        OmniboxIndicator.SEARCH -> R.string.security_unknown
                    },
                ),
                onIndicatorClick = onShields,
                // Reload lives in the menu's action row (1.4.0); the
                // field keeps only STOP, while a load is running.
                trailing = if (tab?.loading == true) OmniboxTrailing.STOP else OmniboxTrailing.NONE,
                onTrailingClick = { vm.reloadOrStop() },
                hint = stringResource(R.string.address_hint),
                reduced = reduced,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            IconButton(onClick = onShields) {
                BadgedBox(badge = {
                    if (shieldsTotal > 0) Badge(containerColor = SentinelGreen) { Text(shieldsTotal.toString()) }
                }) {
                    // 1.3.6 (owner design correction): the
                    // shield renders emerald — OUTLINE at rest,
                    // SOLID once the shield is active on this
                    // tab, where active is the badge's own
                    // condition (blocked count > 0), decided
                    // by ChromeLogic.shieldFaceFor.
                    Icon(
                        if (ChromeLogic.shieldFaceFor(shieldsTotal) ==
                            ShieldFace.SOLID
                        ) {
                            Icons.Filled.Shield
                        } else {
                            Icons.Outlined.Shield
                        },
                        stringResource(R.string.shields_title),
                        tint = ChromeLogic.ToolbarIconTint,
                    )
                }
            }
            // 1.3.5 (owner order): Favorites gets its own button
            // beside the shield — one tap to the favorites list,
            // in addition to the overflow menu's entry.
            IconButton(
                onClick = {
                    onSubScreen(ChromeLogic.subScreenFor(ChromeLogic.StarDestination))
                },
            ) {
                Icon(
                    Icons.Filled.Star,
                    stringResource(R.string.menu_bookmarks),
                    tint = ChromeLogic.ToolbarIconTint,
                )
            }
            val tabsLabel = stringResource(R.string.tabs)
            IconButton(
                onClick = onTabs,
                // 1.4.0: a spoken name for the tab switcher (it had
                // none — TalkBack read only the bare count).
                modifier = Modifier.semantics { contentDescription = "$tabsLabel: $tabCount" },
            ) {
                TabsCountBox(count = tabCount)
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    // 1.3.6 (owner design correction): the
                    // 3-dot overflow button renders emerald.
                    Icon(
                        Icons.Filled.MoreVert,
                        stringResource(R.string.menu),
                        tint = ChromeLogic.ToolbarIconTint,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    // 1.4.0 polish: the page actions ride one icon
                    // row at the top of the menu (Chrome's action
                    // row): forward, favorite, reload, share.
                    MenuActionRow(
                        vm = vm,
                        tab = tab,
                        onDone = { menuOpen = false },
                        onShare = { t -> sharePage(context, t) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_new_tab)) },
                        leadingIcon = { Icon(Icons.Filled.Add, null) },
                        onClick = {
                            menuOpen = false
                            vm.newTab(TabKind.NORMAL)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_new_private_tab)) },
                        leadingIcon = { Icon(Icons.Filled.VisibilityOff, null) },
                        onClick = {
                            menuOpen = false
                            vm.newTab(TabKind.PRIVATE)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_new_tor_tab)) },
                        leadingIcon = { Icon(Icons.Filled.VpnKey, null) },
                        onClick = {
                            menuOpen = false
                            onNewTorTab()
                        },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_bookmarks)) },
                        leadingIcon = { Icon(Icons.Filled.Star, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(
                                ChromeLogic.subScreenFor(ToolbarDestination.FAVORITES),
                            )
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_history)) },
                        leadingIcon = { Icon(Icons.Filled.History, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(SubScreen.HISTORY)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_downloads)) },
                        leadingIcon = { Icon(Icons.Filled.Download, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(SubScreen.DOWNLOADS)
                        },
                    )
                    if (tab?.hasPage == true) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_find)) },
                            leadingIcon = { Icon(Icons.Filled.FindInPage, null) },
                            onClick = {
                                menuOpen = false
                                onFind()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_desktop_site)) },
                            trailingIcon = {
                                Switch(
                                    checked = tab.desktopMode,
                                    onCheckedChange = { vm.setSiteDesktopMode(it) },
                                    colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
                                )
                            },
                            onClick = {
                                vm.setSiteDesktopMode(!tab.desktopMode)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_open_in)) },
                            leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                            onClick = {
                                menuOpen = false
                                openInOtherApp(context, tab)
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_clear_data)) },
                        leadingIcon = { Icon(Icons.Filled.DeleteSweep, null) },
                        onClick = {
                            menuOpen = false
                            onClearData()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_settings)) },
                        leadingIcon = { Icon(Icons.Filled.Settings, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(
                                ChromeLogic.subScreenFor(ToolbarDestination.SETTINGS),
                            )
                        },
                    )
                    // 1.3.5: About joins Settings at the top
                    // level of the overflow — one tap from
                    // anywhere in browsing, no longer only the
                    // bottom of the Settings list.
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_about)) },
                        leadingIcon = { Icon(Icons.Filled.Info, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(
                                ChromeLogic.subScreenFor(ToolbarDestination.ABOUT),
                            )
                        },
                    )
                }
            }
        }
        // Load progress rides the bar's bottom edge — part of
        // the chrome, not a stripe floating under it.
        if (tab?.loading == true) {
            LinearProgressIndicator(
                progress = { (tab.progress.coerceIn(0, 100)) / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = SentinelGreen,
                trackColor = Color.Transparent,
            )
        }
    }
    }
}

@Composable
private fun MenuActionRow(
    vm: BrowserViewModel,
    tab: TabState?,
    onDone: () -> Unit,
    onShare: (TabState) -> Unit,
) {
    val hasPage = tab?.hasPage == true
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(
            onClick = { onDone(); vm.goForward() },
            enabled = tab?.canGoForward == true,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.forward))
        }
        val canMark = hasPage && tab != null && PrivacyRules.canBookmark(tab.kind)
        val marked = canMark && vm.isBookmarked(tab!!.url)
        IconButton(onClick = { onDone(); vm.toggleBookmark() }, enabled = canMark) {
            Icon(
                if (marked) Icons.Filled.Star else Icons.Filled.StarBorder,
                stringResource(if (marked) R.string.menu_remove_bookmark else R.string.menu_add_bookmark),
                tint = if (marked) SentinelGreen else LocalContentColor.current,
            )
        }
        IconButton(onClick = { onDone(); vm.reloadOrStop() }, enabled = hasPage) {
            Icon(Icons.Filled.Refresh, stringResource(R.string.reload))
        }
        IconButton(onClick = { onDone(); tab?.let(onShare) }, enabled = hasPage) {
            Icon(Icons.Filled.Share, stringResource(R.string.menu_share))
        }
    }
}

private fun sharePage(context: Context, tab: TabState) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, tab.url)
        putExtra(Intent.EXTRA_SUBJECT, tab.title)
    }
    context.startActivity(
        Intent.createChooser(intent, context.getString(R.string.share_chooser)),
    )
}

private fun openInOtherApp(context: Context, tab: TabState) {
    // Hand the URL to the system WITHOUT our own activity in the
    // resolution path where possible; if nothing else can take
    // it, say so — never a silent no-op.
    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(tab.url)).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        setPackage(null)
    }
    val candidates = context.packageManager.queryIntentActivities(intent, 0)
        .filter { it.activityInfo.packageName != context.packageName }
    if (candidates.isEmpty()) {
        Toast.makeText(context, R.string.no_other_app, Toast.LENGTH_SHORT).show()
    } else {
        val chooser = Intent.createChooser(intent, context.getString(R.string.open_in_chooser))
        context.startActivity(chooser)
    }
}

@Composable
private fun HomeSurface(
    tabKind: TabKind,
    reduced: Boolean,
    onSubmitAddress: (String) -> Unit,
    onNewPrivateTab: () -> Unit,
    onNewTorTab: () -> Unit,
    onFavorites: () -> Unit,
    onHistory: () -> Unit,
    favorites: List<Bookmark> = emptyList(),
    isDefaultBrowser: Boolean = true,
    defaultBannerDismissed: Boolean = true,
    onSetDefaultBrowser: () -> Unit = {},
    onDismissDefaultBanner: () -> Unit = {},
) {
    var homeText by remember { mutableStateOf("") }
    val privateTab = PrivacyRules.isEphemeral(tabKind)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.55f))
        OgreLogoMark(size = 112.dp, corner = 20.dp, reduced = reduced, playOnce = true)
        Spacer(Modifier.height(20.dp))
        // The title's color is PINNED to the on-background token
        // (ChromeLogic.HomeTitleColor): 1.0.0 shipped this Text
        // with no color at all and it rendered black on the
        // near-black page — nearly invisible on the owner's phone.
        Text(
            stringResource(R.string.home_title),
            style = MaterialTheme.typography.headlineMedium,
            color = ChromeLogic.HomeTitleColor,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.home_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelMuted,
            textAlign = TextAlign.Center,
        )
        if (privateTab) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.clip(RoundedCornerShape(12.dp)).background(SentinelContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.VisibilityOff, null, tint = SentinelGreen, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.private_tab_note), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (DefaultBrowser.shouldShowHomeBanner(isDefaultBrowser, defaultBannerDismissed)) {
            Spacer(Modifier.height(16.dp))
            // 1.4.0 polish: the banner is a proper card — the mark
            // of what it is about, the sentence, and one emerald
            // primary action beside a quiet "Not now".
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(SentinelSurfaceVariant)
                    .border(1.dp, SentinelContainerHigh, RoundedCornerShape(16.dp))
                    .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Language, null, tint = SentinelGreen, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.home_default_browser_banner),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SentinelText,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismissDefaultBanner) {
                        Text(
                            stringResource(R.string.not_now),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SentinelMuted,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = onSetDefaultBrowser,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SentinelGreen,
                            contentColor = SentinelOnGreen,
                        ),
                        shape = RoundedCornerShape(percent = 50),
                    ) {
                        Text(
                            stringResource(R.string.default_browser_set_short),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(30.dp))
        SentinelOmnibox(
            text = homeText,
            onTextChange = { homeText = it },
            onSubmit = {
                val value = homeText
                if (value.isNotBlank()) {
                    homeText = ""
                    onSubmitAddress(value)
                }
            },
            indicator = ChromeLogic.indicatorFor(tabKind, ""),
            indicatorContentDescription = null,
            onIndicatorClick = null,
            trailing = OmniboxTrailing.NONE,
            onTrailingClick = {},
            hint = stringResource(R.string.address_hint),
            reduced = reduced,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeQuickAction(
                icon = Icons.Filled.VisibilityOff,
                label = stringResource(R.string.menu_new_private_tab),
                reduced = reduced,
                onClick = onNewPrivateTab,
                modifier = Modifier.weight(1f),
            )
            HomeQuickAction(
                icon = Icons.Filled.VpnKey,
                label = stringResource(R.string.menu_new_tor_tab),
                reduced = reduced,
                onClick = onNewTorTab,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HomeQuickAction(
                icon = Icons.Filled.Star,
                label = stringResource(R.string.menu_bookmarks),
                reduced = reduced,
                onClick = onFavorites,
                modifier = Modifier.weight(1f),
            )
            HomeQuickAction(
                icon = Icons.Filled.History,
                label = stringResource(R.string.menu_history),
                reduced = reduced,
                onClick = onHistory,
                modifier = Modifier.weight(1f),
            )
        }
        // Favorites on Home (1.3.0): when favorites exist, the
        // first few are listed right here — tapping one opens
        // it in this tab. Normal tabs only: a private or Tor
        // home never displays the saved list.
        if (!privateTab && favorites.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.bookmarks_title),
                style = MaterialTheme.typography.titleMedium,
                color = ChromeLogic.HomeTitleColor,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth()) {
                favorites.take(5).forEach { favorite ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSubmitAddress(favorite.url) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Filled.Star, null,
                            tint = SentinelGreen, modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                favorite.title.ifBlank { favorite.url },
                                style = MaterialTheme.typography.bodyMedium,
                                color = SentinelText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                UrlLogic.hostOf(favorite.url).ifBlank { favorite.url },
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun HomeQuickAction(
    icon: ImageVector,
    label: String,
    reduced: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The family press language (Motion.kt M-01): the tile sinks
    // under the finger; reduced motion keeps the state change
    // and drops the travel.
    val press = rememberPressable(reduced)
    Row(
        modifier.height(56.dp)
            .scale(press.scale)
            .clip(RoundedCornerShape(16.dp))
            .background(SentinelSurfaceVariant)
            .border(1.dp, SentinelContainer, RoundedCornerShape(16.dp))
            .clickable(interactionSource = press.interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = SentinelGreen, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TabTray(
    vm: BrowserViewModel,
    state: BrowserUiState,
    reduced: Boolean,
    torStatus: TorStatus = TorStatus.OFF,
    torFailure: net.sentinelsafeguard.browserapp.tor.TorFailureDetail? = null,
    onTorConnections: () -> Unit = {},
    onPick: (String) -> Unit,
    onNewTorTab: () -> Unit = {},
    onStopTor: () -> Unit = {},
    onDone: () -> Unit,
) {
    val entrance = rememberListEntrance(active = true, reduced = reduced)
    Column(Modifier.fillMaxWidth().padding(16.dp).sentinelSheetInsets()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tabs), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            if (state.canReopenClosed) {
                TextButton(onClick = { vm.reopenClosed(); onDone() }) {
                    Text(stringResource(R.string.tray_reopen_closed))
                }
            }
            IconButton(onClick = onDone) { Icon(Icons.Filled.Close, stringResource(R.string.close)) }
        }
        if (state.tabs.isEmpty()) {
            Text(stringResource(R.string.tray_empty), color = SentinelMuted)
        }
        val sections = remember(state.tabs) {
            listOf(
                Triple(false, false, state.tabs.filter { it.kind == TabKind.NORMAL }),
                Triple(true, false, state.tabs.filter { it.kind == TabKind.PRIVATE }),
                Triple(true, true, state.tabs.filter { it.kind == TabKind.TOR }),
            ).filter { it.third.isNotEmpty() }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            val listSections = sections.filter { !it.second }
            listSections.forEach { (ephemeral, isTor, tabs) ->
                // The sheet is already titled "Tabs": the normal
                // section's own header shows only when a private
                // section sits beside it to be told apart from.
                val showHeader = ephemeral || listSections.size > 1
                if (showHeader) item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(
                                when {
                                    isTor -> R.string.tray_tor_section
                                    ephemeral -> R.string.tray_private_section
                                    else -> R.string.tray_normal_section
                                },
                            ),
                            style = SentinelSectionLabel,
                            color = SentinelMuted,
                        )
                        Spacer(Modifier.weight(1f))
                        if (ephemeral && !isTor) {
                            TextButton(onClick = { vm.closeAllPrivate() }) {
                                Text(stringResource(R.string.tray_close_all_private))
                            }
                        }
                    }
                }
                itemsIndexed(tabs) { index, tab ->
                    TabRow(
                        tab = tab,
                        selected = tab.id == state.selectedId,
                        modifier = Modifier.listEntrance(entrance, index),
                        onPick = { onPick(tab.id) },
                        onClose = {
                            if (tab.kind == TabKind.TOR) vm.closeTorTabFromTray(tab.id)
                            else vm.closeTab(tab.id)
                        },
                    )
                }
            }
            // 1.4.0 polish: ONE Tor block — through 1.3.9 the Tor
            // header rendered twice (the always-on control header
            // at the top and a second section header above the Tor
            // tabs at the bottom). Now: normal, private, then the
            // Tor header with its controls directly above its tabs.
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.tray_tor_section),
                        style = SentinelSectionLabel,
                        color = SentinelMuted,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            when (torStatus) {
                                TorStatus.READY -> R.string.tor_status_connected
                                TorStatus.STARTING -> R.string.tor_status_connecting
                                TorStatus.FAILED -> R.string.tor_status_failed
                                TorStatus.STOPPING -> R.string.tor_status_stopping
                                TorStatus.OFF -> R.string.tor_status_off
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (torStatus == TorStatus.READY) SentinelGreen else SentinelMuted,
                    )
                    Spacer(Modifier.weight(1f))
                    if (torStatus == TorStatus.READY || torStatus == TorStatus.STARTING) {
                        TextButton(onClick = onStopTor) {
                            Text(stringResource(R.string.tor_stop))
                        }
                    }
                }
                // 1.1.1: the failure stage + captured error,
                // under the Tor section header.
                if (torStatus == TorStatus.FAILED && torFailure != null) {
                    TorFailureLine(torFailure, Modifier.padding(top = 4.dp))
                }
                // New Tor tab lives in the tile row below (1.4.0);
                // the status line above already says "Connecting".
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = onTorConnections) {
                        Text(stringResource(R.string.tor_connections_title))
                    }
                }
            }
            val torTabs = state.tabs.filter { it.kind == TabKind.TOR }
            itemsIndexed(torTabs) { index, tab ->
                TabRow(
                    tab = tab,
                    selected = tab.id == state.selectedId,
                    modifier = Modifier.listEntrance(entrance, index),
                    onPick = { onPick(tab.id) },
                    onClose = { vm.closeTorTabFromTray(tab.id) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        // 1.4.0 polish: three equal tiles (icon over a short label)
        // replace three long text buttons that wrapped at phone width.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TrayNewTile(Icons.Filled.Add, stringResource(R.string.tray_new_normal), reduced, Modifier.weight(1f)) {
                vm.newTab(TabKind.NORMAL); onDone()
            }
            TrayNewTile(Icons.Filled.VisibilityOff, stringResource(R.string.tray_new_private), reduced, Modifier.weight(1f)) {
                vm.newTab(TabKind.PRIVATE); onDone()
            }
            TrayNewTile(Icons.Filled.VpnKey, stringResource(R.string.tray_new_tor), reduced, Modifier.weight(1f)) {
                onNewTorTab()
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TabRow(
    tab: TabState,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth()
            .clip(shape)
            .background(if (selected) SentinelContainer else SentinelSurfaceVariant)
            .border(1.dp, if (selected) SentinelGreenDim else SentinelContainer, shape)
            .clickable(onClick = onPick)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 1.4.0 polish: every row leads with its kind — a host
        // monogram for normal tabs, the private eye, or the Tor key
        // (Tor rows used to borrow the private icon).
        Box(
            Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(SentinelContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            when (tab.kind) {
                TabKind.TOR -> Icon(Icons.Filled.VpnKey, null, tint = SentinelGreen, modifier = Modifier.size(18.dp))
                TabKind.PRIVATE -> Icon(Icons.Filled.VisibilityOff, null, tint = SentinelGreen, modifier = Modifier.size(18.dp))
                TabKind.NORMAL -> Text(
                    UrlLogic.hostOf(tab.url).removePrefix("www.").take(1).uppercase().ifBlank { "•" },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) SentinelGreen else SentinelMuted,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                tab.title.ifBlank { tab.url.ifBlank { stringResource(R.string.tab_untitled) } },
                style = MaterialTheme.typography.bodyLarge,
                color = SentinelText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (tab.url.isNotBlank()) {
                Text(
                    UrlLogic.hostOf(tab.url).ifBlank { tab.url },
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, stringResource(R.string.tray_close_tab), tint = SentinelMuted)
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun TrayNewTile(
    icon: ImageVector,
    label: String,
    reduced: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val press = rememberPressable(reduced)
    Column(
        modifier.height(64.dp)
            .scale(press.scale)
            .clip(RoundedCornerShape(16.dp))
            .background(SentinelSurfaceVariant)
            .border(1.dp, SentinelContainer, RoundedCornerShape(16.dp))
            .clickable(interactionSource = press.interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = SentinelGreen, modifier = Modifier.size(20.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = SentinelText, maxLines = 1)
    }
}

@Composable
private fun ShieldsPanel(vm: BrowserViewModel, tab: TabState) {
    val ublock by vm.ublockState.collectAsState()
    val total = vm.tabShieldsTotal(tab.id)
    val scheme = UrlLogic.classify(tab.url)
    Column(Modifier.fillMaxWidth().padding(20.dp).sentinelSheetInsets()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Shield, null, tint = SentinelGreen)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.shields_title), style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.shields_blocked_label), style = MaterialTheme.typography.bodyMedium, color = SentinelMuted)
        Text(
            if (total > 0) stringResource(R.string.shields_blocked_total, total)
            else stringResource(R.string.shields_none_yet),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(stringResource(R.string.shields_counts_note), style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_etp_label), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.shields_etp_strict_note), style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
            }
        }
        // Per-site controls (1.1.0): the panel speaks for the
        // SITE in this tab — its host is named, both switches
        // show their effective state, and where the value came
        // from is stated under it. NORMAL tabs save their choice
        // for the site; PRIVATE tabs apply it to this tab only
        // and save nothing (stated, not implied).
        val siteHost = UrlLogic.hostOf(tab.url)
        if (siteHost.isNotBlank()) {
            Text(
                siteHost,
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_tab_protection), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        when {
                            tab.kind != TabKind.NORMAL -> R.string.shields_not_saved_note
                            vm.protectionIsSavedChoice(tab) -> R.string.shields_source_yours
                            else -> R.string.shields_source_default
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
            Switch(
                checked = tab.trackingProtection,
                onCheckedChange = { vm.setSiteProtection(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_desktop_site), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        when {
                            tab.kind != TabKind.NORMAL -> R.string.shields_not_saved_note
                            vm.desktopSourceFor(tab) == SitePolicy.Source.USER ->
                                R.string.shields_source_yours
                            vm.desktopSourceFor(tab) == SitePolicy.Source.COMPAT ->
                                R.string.shields_source_compat
                            else -> R.string.shields_source_default
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
            Switch(
                checked = tab.desktopMode,
                onCheckedChange = { vm.setSiteDesktopMode(it) },
                colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_ublock_label), style = MaterialTheme.typography.bodyLarge)
                vm.uBlockVersion()?.let { version ->
                    Text(
                        stringResource(R.string.shields_ublock_version, version),
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelMuted,
                    )
                }
                vm.uBlockListsSummary()?.let { lists ->
                    Text(
                        stringResource(R.string.shields_ublock_lists) + "\n" + lists,
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelMuted,
                    )
                }
                val dashboardUrl = vm.uBlockOptionsUrl()
                if (dashboardUrl != null) {
                    TextButton(onClick = { vm.openUrl(dashboardUrl) }) {
                        Text(stringResource(R.string.shields_ublock_dashboard))
                    }
                }
                Text(
                    stringResource(
                        when (ublock) {
                            ExtensionState.READY -> R.string.shields_ublock_ready
                            ExtensionState.LOADING -> R.string.shields_ublock_loading
                            ExtensionState.FAILED -> R.string.shields_ublock_failed
                            ExtensionState.UNKNOWN -> R.string.shields_ublock_unknown
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ublock == ExtensionState.FAILED) SentinelAmber else SentinelMuted,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_https_label), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        when (scheme) {
                            SchemeClass.SECURE -> R.string.security_secure
                            SchemeClass.INSECURE -> R.string.security_insecure
                            SchemeClass.LOCAL -> R.string.security_local
                            SchemeClass.INTERNAL -> R.string.security_internal
                            SchemeClass.NONE -> R.string.security_unknown
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (scheme == SchemeClass.INSECURE) SentinelAmber else SentinelMuted,
                )
            }
            if (scheme == SchemeClass.SECURE) {
                Icon(Icons.Filled.Lock, null, tint = SentinelGreen)
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun FindBar(vm: BrowserViewModel, onClose: () -> Unit) {
    val state by vm.state.collectAsState()
    var query by remember { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                vm.findInPage(it)
            },
            modifier = Modifier.weight(1f),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.find_hint)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.findNext(false) }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = SentinelSurfaceVariant,
                unfocusedContainerColor = SentinelSurfaceVariant,
                focusedBorderColor = SentinelGreen,
                unfocusedBorderColor = SentinelContainer,
            ),
            shape = RoundedCornerShape(12.dp),
        )
        val result = state.findResult
        Text(
            when {
                query.isBlank() -> ""
                result == null -> ""
                result.second == 0 -> stringResource(R.string.find_none)
                else -> stringResource(R.string.find_count, result.first, result.second)
            },
            style = MaterialTheme.typography.bodySmall,
            color = SentinelMuted,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        IconButton(onClick = { vm.findNext(true) }) {
            Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.find_previous))
        }
        IconButton(onClick = { vm.findNext(false) }) {
            Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.find_next))
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, stringResource(R.string.close))
        }
    }
}

// Referenced by ListScreens for the clipboard copy action on
// long-press of a URL row (kept here so the helper has one home).
// ---------------------------------------------------------------------------
// Default-browser platform glue (1.3.0). The DECISION is pure
// (data/DefaultBrowser.kt); these two functions only gather the
// platform facts and build the platform intent. Shared by
// BrowserScreen (Home banner) and ListScreens (Settings section).
// ---------------------------------------------------------------------------

/** True when Ogre Browser is the system default browser: the
 *  ROLE_BROWSER role on API 29+, otherwise the package the
 *  system resolves a web VIEW intent to. */
internal fun isOgreDefaultBrowser(context: Context): Boolean {
    val sdk = android.os.Build.VERSION.SDK_INT
    val roleHeld: Boolean? = if (DefaultBrowser.useRoleManager(sdk)) {
        runCatching {
            val roleManager = context.getSystemService(
                android.app.role.RoleManager::class.java,
            )
            roleManager?.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)
        }.getOrNull()
    } else {
        null
    }
    val resolvedPackage: String? = if (DefaultBrowser.useRoleManager(sdk)) {
        null
    } else {
        runCatching {
            val intent = Intent(
                Intent.ACTION_VIEW,
                android.net.Uri.parse("https://example.com"),
            ).addCategory(Intent.CATEGORY_BROWSABLE)
            context.packageManager.resolveActivity(intent, 0)
                ?.activityInfo?.packageName
        }.getOrNull()
    }
    return DefaultBrowser.isDefault(sdk, roleHeld, resolvedPackage, context.packageName)
}

/** The intent that asks the system to make Ogre the default:
 *  the ROLE_BROWSER request on API 29+ when the role is
 *  available, otherwise the system's default-apps settings. */
internal fun buildDefaultBrowserIntent(context: Context): Intent {
    if (DefaultBrowser.useRoleManager(android.os.Build.VERSION.SDK_INT)) {
        val roleIntent = runCatching {
            val roleManager = context.getSystemService(
                android.app.role.RoleManager::class.java,
            )
            if (roleManager != null &&
                roleManager.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER)
            ) {
                roleManager.createRequestRoleIntent(
                    android.app.role.RoleManager.ROLE_BROWSER,
                )
            } else {
                null
            }
        }.getOrNull()
        if (roleIntent != null) return roleIntent
    }
    return Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
}

internal fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("url", text))
    Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
}


@Composable
private fun AuthPromptDialog(
    challenge: net.sentinelsafeguard.browserapp.engine.AuthChallenge,
    onAnswer: (String?, String?) -> Unit,
) {
    var username by remember { mutableStateOf(challenge.suggestedUsername) }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { onAnswer(null, null) },
        title = { Text(stringResource(R.string.auth_title)) },
        text = {
            Column {
                Text(
                    challenge.message.ifBlank {
                        stringResource(R.string.auth_body, challenge.uri)
                    },
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.auth_username)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.auth_password)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(username, password) }) {
                Text(stringResource(R.string.auth_sign_in))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(null, null) }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
