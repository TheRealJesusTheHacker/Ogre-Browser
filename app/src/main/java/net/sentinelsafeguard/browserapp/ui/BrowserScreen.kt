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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.data.SearchEngine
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
import net.sentinelsafeguard.browserapp.ui.theme.SentinelDanger
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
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

enum class SubScreen { NONE, BOOKMARKS, HISTORY, DOWNLOADS, SETTINGS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(vm: BrowserViewModel) {
    val context = LocalContext.current
    val state by vm.state.collectAsState()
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
    ) { vm.importTorSync() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Denied or granted, Tor still runs — see TorKeeperService. */ }

    fun openTorSpace(selectedId: String?) {
        vm.writeTorSync(selectedId)
        torLauncher.launch(
            Intent(context, TorActivity::class.java)
                .putExtra(TorActivity.EXTRA_SOCKS_PORT, vm.torSocksPort()),
        )
    }

    fun requestNewTorTab() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            Toast.makeText(context, R.string.tor_permission_rationale, Toast.LENGTH_LONG).show()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (torState.isReady) {
            val tab = vm.newTorTab()
            openTorSpace(tab?.id)
        } else {
            // STARTING path: Tor space opens in its connecting
            // state; no session exists until READY is confirmed.
            vm.startTor()
            openTorSpace(null)
        }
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

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (subScreen == SubScreen.NONE) {
          if (state.fullScreenTabId == null) {
            ChromeBar(
                vm = vm,
                tab = selected,
                tabCount = state.tabs.size,
                shieldsTotal = state.selectedShields,
                onTabs = { trayOpen = true },
                onShields = { shieldsOpen = true },
                onSubScreen = { subScreen = it },
                onFind = { findOpen = true },
                onClearData = { clearDataOpen = true },
                onNewTorTab = { requestNewTorTab() },
            )
          }
            if (selected?.loading == true && state.fullScreenTabId == null) {
                LinearProgressIndicator(
                    progress = { (selected.progress.coerceIn(0, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = SentinelGreen,
                    trackColor = SentinelContainer,
                )
            }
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
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = {
                            if (torState.isReady) openTorSpace(selected.id) else requestNewTorTab()
                        }) { Text(stringResource(R.string.tor_space_title)) }
                    }
                } else if (selected == null || selected.url.isBlank()) {
                    HomeSurface(privateTab = selected?.kind?.let { PrivacyRules.isEphemeral(it) } == true)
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
    val scheme = UrlLogic.classify(tab?.url ?: "")
    val displayText = if (editing) addressText else addressText.removePrefix("https://")

    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { vm.goBack() }, enabled = tab?.canGoBack == true) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            IconButton(onClick = { vm.goForward() }, enabled = tab?.canGoForward == true) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.forward))
            }
            // Security indicator — opens Shields; the icon is the
            // classify() truth table, never decoration.
            IconButton(onClick = onShields, modifier = Modifier.size(48.dp)) {
                when (scheme) {
                    SchemeClass.SECURE -> Icon(Icons.Filled.Lock, stringResource(R.string.security_secure), tint = SentinelGreen)
                    SchemeClass.INSECURE -> Icon(Icons.Filled.Warning, stringResource(R.string.security_insecure), tint = SentinelAmber)
                    SchemeClass.LOCAL -> Icon(Icons.Filled.DesktopWindows, stringResource(R.string.security_local), tint = SentinelMuted)
                    SchemeClass.INTERNAL -> Icon(Icons.Filled.Shield, stringResource(R.string.security_internal), tint = SentinelGreen)
                    SchemeClass.NONE -> Icon(Icons.Filled.Search, stringResource(R.string.security_unknown), tint = SentinelMuted)
                }
            }
            OutlinedTextField(
                value = displayText,
                onValueChange = {
                    editing = true
                    addressText = it
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.address_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    vm.submitAddress(addressText)
                    editing = false
                }),
                trailingIcon = {
                    if (tab?.loading == true) {
                        IconButton(onClick = { vm.reloadOrStop() }) {
                            Icon(Icons.Filled.Stop, stringResource(R.string.stop))
                        }
                    } else if (tab?.hasPage == true) {
                        IconButton(onClick = { vm.reloadOrStop() }) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.reload))
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = SentinelSurfaceVariant,
                    unfocusedContainerColor = SentinelSurfaceVariant,
                    focusedBorderColor = SentinelGreen,
                    unfocusedBorderColor = SentinelContainer,
                ),
                shape = RoundedCornerShape(12.dp),
            )
            IconButton(onClick = onShields) {
                BadgedBox(badge = {
                    if (shieldsTotal > 0) Badge(containerColor = SentinelGreen) { Text(shieldsTotal.toString()) }
                }) {
                    Icon(Icons.Filled.Shield, stringResource(R.string.shields_title))
                }
            }
            IconButton(onClick = onTabs) {
                BadgedBox(badge = {
                    Badge(containerColor = SentinelContainer) { Text(tabCount.toString()) }
                }) {
                    Icon(Icons.Filled.Add, stringResource(R.string.tabs))
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.menu))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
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
                    if (tab?.hasPage == true && PrivacyRules.canBookmark(tab.kind)) {
                        val marked = vm.isBookmarked(tab.url)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(
                                        if (marked) R.string.menu_remove_bookmark else R.string.menu_add_bookmark,
                                    ),
                                )
                            },
                            leadingIcon = {
                                Icon(if (marked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, null)
                            },
                            onClick = {
                                menuOpen = false
                                vm.toggleBookmark()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.menu_bookmarks)) },
                        leadingIcon = { Icon(Icons.Filled.Star, null) },
                        onClick = {
                            menuOpen = false
                            onSubScreen(SubScreen.BOOKMARKS)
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
                                    onCheckedChange = { vm.toggleDesktopMode() },
                                    colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
                                )
                            },
                            onClick = {
                                vm.toggleDesktopMode()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.menu_share)) },
                            leadingIcon = { Icon(Icons.Filled.Share, null) },
                            onClick = {
                                menuOpen = false
                                sharePage(context, tab)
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
                            onSubScreen(SubScreen.SETTINGS)
                        },
                    )
                }
            }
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
private fun HomeSurface(privateTab: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.sentinel_logo),
            contentDescription = null,
            modifier = Modifier.size(120.dp).clip(RoundedCornerShape(20.dp)),
            contentScale = ContentScale.Crop,
        )
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.home_tagline),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelMuted,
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
    }
}

@Composable
private fun TabTray(
    vm: BrowserViewModel,
    state: BrowserUiState,
    reduced: Boolean,
    torStatus: TorStatus = TorStatus.OFF,
    onPick: (String) -> Unit,
    onNewTorTab: () -> Unit = {},
    onStopTor: () -> Unit = {},
    onDone: () -> Unit,
) {
    val entrance = rememberListEntrance(active = true, reduced = reduced)
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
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
        LazyColumn(Modifier.fillMaxWidth()) {
            // The Tor section header + controls always show, even
            // with no Tor tabs yet — this is the Tor entry point.
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.tray_tor_section),
                        style = MaterialTheme.typography.labelLarge,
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
                Row(Modifier.fillMaxWidth()) {
                    TextButton(onClick = onNewTorTab) {
                        Icon(Icons.Filled.VpnKey, null)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (torStatus == TorStatus.STARTING) {
                                stringResource(R.string.tor_status_connecting)
                            } else {
                                stringResource(R.string.tor_new_tab)
                            },
                        )
                    }
                }
            }
            sections.forEach { (ephemeral, isTor, tabs) ->
                item {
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
                            style = MaterialTheme.typography.labelLarge,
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
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = { vm.newTab(TabKind.NORMAL); onDone() }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.menu_new_tab))
            }
            TextButton(onClick = { vm.newTab(TabKind.PRIVATE); onDone() }) {
                Icon(Icons.Filled.VisibilityOff, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.menu_new_private_tab))
            }
            TextButton(onClick = { onNewTorTab() }) {
                Icon(Icons.Filled.VpnKey, null)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.menu_new_tor_tab))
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
    Row(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) SentinelContainer else SentinelSurfaceVariant)
            .clickable(onClick = onPick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (PrivacyRules.isEphemeral(tab.kind)) {
            Icon(Icons.Filled.VisibilityOff, null, tint = SentinelGreen, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                tab.title.ifBlank { tab.url.ifBlank { stringResource(R.string.tab_untitled) } },
                style = MaterialTheme.typography.bodyLarge,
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
            Icon(Icons.Filled.Close, stringResource(R.string.tray_close_tab))
        }
    }
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun ShieldsPanel(vm: BrowserViewModel, tab: TabState) {
    val ublock by vm.ublockState.collectAsState()
    val total = vm.tabShieldsTotal(tab.id)
    val scheme = UrlLogic.classify(tab.url)
    Column(Modifier.fillMaxWidth().padding(20.dp)) {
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.shields_tab_protection), style = MaterialTheme.typography.bodyLarge)
            }
            Switch(
                checked = tab.trackingProtection,
                onCheckedChange = { vm.toggleTabProtection() },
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
