package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.desktop.Strings
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.TorWindowController
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainerHigh
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSectionLabel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import java.awt.BorderLayout
import javax.swing.JPanel

// ---------------------------------------------------------------------------
// The Tor window's chrome (Desktop 1.0.3): the second process's
// own tab strip, omnibox, viewport, find bar and status bar —
// the same estate styling and the same component shapes as the
// main window, scoped to what a Tor window is. Every tab here is
// a Tor tab; there is no other kind in this process. Find is
// this window's own; downloads land in the shared store and are
// managed from the main window.
//
// 1.2.0 (parity items 1–3): the chrome language is now the
// phone's in full — the emerald shield face (outline at rest,
// solid when active), the Favorites star beside it, and a 3-dot
// menu carrying exactly the three shared destinations
// (ChromeLogic.OverflowDestinations). Favorites opens IN this
// space as a read-only, two-tab surface (yours + the bundled
// Recommendations) whose taps load through Tor; Settings and
// About hand back to the main window over the session channel.
// Tor tabs still cannot CREATE favorites — the shared stores
// refuse them by construction — and Tor tabs write no history,
// so neither surface exists here as a writing surface.
// ---------------------------------------------------------------------------

@Composable
fun TorBrowserWindow(controller: TorWindowController) {
    var showShields by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        TorTabStrip(controller)
        TorOmniboxRow(controller, onShields = { showShields = !showShields })
        val selected = controller.selectedTab
        if (selected != null && controller.uiFor(selected.id).findOpen) {
            TorFindBar(controller, selected)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                controller.favoritesOpen -> TorFavoritesSurface(controller)
                showShields && selected != null -> TorShieldsPanel(controller, selected)
                else -> TorViewport(controller)
            }
        }
        TorStatusBar(controller)
    }
    controller.pendingAuth?.let { request ->
        TorAuthDialog(
            host = request.host,
            onSubmit = { u, p -> controller.answerAuth(u, p) },
            onDismiss = { controller.dismissAuth() },
        )
    }
}

// -- tab strip ------------------------------------------------------

@Composable
private fun TorTabStrip(controller: TorWindowController) {
    val tabs = controller.tabsSnapshot()
    val selectedId = controller.selectedTab?.id
    Row(
        Modifier
            .fillMaxWidth()
            .background(SentinelSurfaceVariant)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEach { tab ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (tab.id == selectedId) {
                        SentinelContainerHigh
                    } else {
                        SentinelContainer
                    },
                    modifier = Modifier.clickable { controller.selectTab(tab.id) },
                ) {
                    Row(
                        Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "TOR",
                            style = MaterialTheme.typography.labelSmall,
                            color = SentinelGreen,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = tab.title.ifBlank {
                                UrlLogic.hostOf(tab.url)
                                    .ifBlank { Strings.get("tab_untitled") }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tab.id == selectedId) {
                                SentinelText
                            } else {
                                SentinelMuted
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(140.dp),
                        )
                        IconButton(
                            onClick = { controller.closeTab(tab.id) },
                            modifier = Modifier.size(22.dp),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = null,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }
        }
        IconButton(
            onClick = { controller.newTab() },
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = Strings.get("menu_new_tab"),
                tint = SentinelGreen,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = SentinelContainer,
        ) {
            Text(
                text = Strings.get("tor_status_connected"),
                style = MaterialTheme.typography.labelMedium,
                color = SentinelGreen,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

// -- omnibox ----------------------------------------------------------

@Composable
private fun TorOmniboxRow(controller: TorWindowController, onShields: () -> Unit) {
    val tab = controller.selectedTab ?: return
    var menu by remember { mutableStateOf(false) }
    // One dispatch for the star and every menu destination —
    // the shared behavior split (ChromeLogic.torActionFor):
    // Favorites opens in this space; Settings and About hand
    // back to the main window over the session channel.
    val onDestination: (ToolbarDestination) -> Unit = { destination ->
        when (ChromeLogic.torActionFor(destination)) {
            TorToolbarAction.OPEN_FAVORITES_IN_SPACE -> controller.showFavorites()
            TorToolbarAction.OPEN_SETTINGS_IN_MAIN,
            TorToolbarAction.OPEN_ABOUT_IN_MAIN -> controller.requestSurface(destination)
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IconButton(
            onClick = { controller.goBack(tab) },
            enabled = tab.canGoBack,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = Strings.get("back"),
                tint = if (tab.canGoBack) SentinelText else SentinelMuted.copy(alpha = 0.35f),
            )
        }
        IconButton(
            onClick = { controller.goForward(tab) },
            enabled = tab.canGoForward,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = Strings.get("forward"),
                tint = if (tab.canGoForward) SentinelText else SentinelMuted.copy(alpha = 0.35f),
            )
        }
        TorOmniboxPill(controller, tab, Modifier.weight(1f))
        val blocked = controller.shields.totalFor(tab.id)
        BadgedBox(
            badge = {
                if (blocked > 0) {
                    Badge(containerColor = SentinelGreen) {
                        Text(blocked.toString(), color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            },
        ) {
            IconButton(
                onClick = onShields,
                enabled = tab.hasPage,
                modifier = Modifier.size(36.dp),
            ) {
                // Emerald spec (1.2.0, parity item 2): outline
                // at rest, solid when active — the shared
                // shieldFaceFor bound to the badge's condition,
                // in the shared ToolbarIconTint, as in the main
                // window and on the phone.
                Icon(
                    if (ChromeLogic.shieldFaceFor(blocked) == ShieldFace.SOLID) {
                        Icons.Filled.Shield
                    } else {
                        Icons.Outlined.Shield
                    },
                    contentDescription = Strings.get("shields_title"),
                    tint = ChromeLogic.ToolbarIconTint,
                )
            }
        }
        // The Favorites star (1.2.0, parity item 1): beside the
        // shield, always present, in the shared emerald — it
        // opens the in-space Favorites surface (favorites are
        // navigation here, never created here).
        IconButton(
            onClick = { onDestination(ChromeLogic.StarDestination) },
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                Icons.Filled.Star,
                contentDescription = Strings.get("menu_bookmarks"),
                tint = ChromeLogic.ToolbarIconTint,
            )
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = null,
                    tint = ChromeLogic.ToolbarIconTint,
                )
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                // Exactly the three shared destinations, in the
                // shared order (ChromeLogic.OverflowDestinations)
                // — the Tor menu carries nothing else, as on the
                // phone.
                ChromeLogic.OverflowDestinations.forEach { destination ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                Strings.get(
                                    when (destination) {
                                        ToolbarDestination.FAVORITES -> "menu_bookmarks"
                                        ToolbarDestination.SETTINGS -> "menu_settings"
                                        ToolbarDestination.ABOUT -> "dt_menu_about"
                                    },
                                ),
                            )
                        },
                        onClick = { menu = false; onDestination(destination) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TorOmniboxPill(
    controller: TorWindowController,
    tab: TabState,
    modifier: Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var text by remember(tab.id) { mutableStateOf(tab.url) }
    var focused by remember(tab.id) { mutableStateOf(false) }
    LaunchedEffect(tab.url, focused) {
        if (!focused) text = tab.url
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = SentinelContainer,
        modifier = modifier.height(40.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "TOR",
                style = MaterialTheme.typography.labelSmall,
                color = SentinelGreen,
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (text.isEmpty()) {
                    Text(
                        Strings.get("address_hint"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SentinelMuted,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = SentinelText,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    ),
                    cursorBrush = SolidColor(SentinelGreen),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        controller.submitAddress(tab, text)
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            focused = it.isFocused
                            if (it.isFocused && text != tab.url) text = tab.url
                        },
                )
            }
            when (ChromeLogic.trailingFor(tab.loading, tab.hasPage, alwaysShow = false)) {
                OmniboxTrailing.STOP -> IconButton(
                    onClick = { controller.stop(tab) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = Strings.get("stop"),
                        modifier = Modifier.size(16.dp),
                    )
                }
                OmniboxTrailing.RELOAD -> IconButton(
                    onClick = { controller.reload(tab) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = Strings.get("reload"),
                        modifier = Modifier.size(16.dp),
                    )
                }
                OmniboxTrailing.NONE -> Unit
            }
        }
    }
}

// -- favorites surface (in-space, read-only) ---------------------------

/** The Favorites surface INSIDE Tor space (1.2.0, parity items
 *  1+3) — the same two tabs as the main window's Favorites
 *  panel (the shared FavoritesTabStrip): YOURS as read-only
 *  rows (title, address, folder — no add/remove/import
 *  controls; favorites are managed from normal tabs only) and
 *  RECOMMENDED carrying the bundled Sentinel links. A tap on
 *  either hands the URL to the controller's load funnel on the
 *  selected Tor tab, so it travels through Tor like everything
 *  else in this space. Mirrors the phone's TorFavoritesList. */
@Composable
private fun TorFavoritesSurface(controller: TorWindowController) {
    var favoritesTab by remember { mutableStateOf(FavoritesTab.YOURS) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { controller.hideFavorites() }) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = Strings.get("back"),
                )
            }
            Text(
                Strings.get("bookmarks_title"),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        HorizontalDivider()
        FavoritesTabStrip(favoritesTab) { favoritesTab = it }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (favoritesTab) {
                FavoritesTab.RECOMMENDED -> RecommendedLinkRows(
                    onOpen = { controller.openFavorite(it) },
                )
                FavoritesTab.YOURS -> {
                    val items = controller.favoritesSnapshot()
                    if (items.isEmpty()) {
                        Text(
                            Strings.get("bookmarks_empty"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SentinelMuted,
                        )
                    } else {
                        val groups = items.groupBy { it.folder }
                            .toSortedMap(
                                compareBy<String> { it.isNotEmpty() }
                                    .thenBy { it.lowercase() },
                            )
                        groups.forEach { (folder, favs) ->
                            Text(
                                (folder.ifBlank {
                                    Strings.get("dt_favorites_unfiled")
                                }).uppercase(),
                                style = SentinelSectionLabel,
                                color = SentinelGreen,
                            )
                            favs.forEach { bookmark ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            controller.openFavorite(bookmark.url)
                                        }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            bookmark.title.ifBlank { bookmark.url },
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            bookmark.url,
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
                }
            }
        }
    }
}

// -- shields popover -----------------------------------------------------

@Composable
private fun TorShieldsPanel(controller: TorWindowController, tab: TabState) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(Strings.get("shields_title"), style = MaterialTheme.typography.titleLarge)
        HorizontalDivider()
        Text(
            Strings.get("shields_blocked_label"),
            style = SentinelSectionLabel,
            color = SentinelMuted,
        )
        Text(
            Strings.fmt("shields_blocked_total", controller.shields.totalFor(tab.id)),
            style = MaterialTheme.typography.headlineMedium,
        )
        // Cosmetic filtering (1.5.0): hidden page elements, a
        // separate figure from blocked requests (see Panels).
        val cosmeticHidden = controller.cosmetic.forTab(tab.id)
        if (cosmeticHidden > 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    Strings.get("dt_shields_category_cosmetic"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(cosmeticHidden.toString(), style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                Strings.get("dt_shields_cosmetic_note"),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
        }
        Text(
            Strings.get("shields_counts_note"),
            style = MaterialTheme.typography.bodySmall,
            color = SentinelMuted,
        )
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    Strings.get("shields_tab_protection"),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    Strings.get("shields_not_saved_note"),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
            Switch(
                checked = controller.protectionOn(tab),
                onCheckedChange = { controller.setProtection(tab, it) },
            )
        }
        HorizontalDivider()
        Text(
            Strings.get("dt_cookies_note"),
            style = MaterialTheme.typography.bodySmall,
            color = SentinelMuted,
        )
    }
}

// -- find bar ---------------------------------------------------------------

@Composable
private fun TorFindBar(controller: TorWindowController, tab: TabState) {
    val ui = controller.uiFor(tab.id)
    var query by remember(tab.id) { mutableStateOf(ui.findQuery) }
    Surface(color = SentinelSurfaceVariant) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.width(260.dp)) {
                if (query.isEmpty()) {
                    Text(
                        Strings.get("find_hint"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SentinelMuted,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        ui.findQuery = it
                        controller.findInPage(tab, it, forward = true, next = false)
                    },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = SentinelText,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    ),
                    cursorBrush = SolidColor(SentinelGreen),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = {
                        controller.findInPage(tab, query, forward = true, next = true)
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = { controller.findInPage(tab, query, forward = false, next = true) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowUp,
                    contentDescription = Strings.get("find_previous"),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = { controller.findInPage(tab, query, forward = true, next = true) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = Strings.get("find_next"),
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(
                onClick = { controller.stopFinding(tab) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = Strings.get("close"),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

// -- viewport -----------------------------------------------------------------

@Composable
private fun TorViewport(controller: TorWindowController) {
    val tab = controller.selectedTab ?: return
    val ui = controller.uiFor(tab.id)
    when {
        controller.host.engineState == CefHost.EngineState.FAILED && tab.hasPage ->
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    Strings.get("dt_engine_failed_title"),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    Strings.fmt(
                        "dt_engine_failed_body",
                        controller.host.engineError ?: "",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                )
            }
        ui.error != null && !tab.loading -> Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(Strings.get("error_page_title"), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                Strings.fmt("error_page_body", ui.error ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { controller.reload(tab) }) {
                Text(Strings.get("dt_retry"))
            }
        }
        tab.url.isBlank() -> TorHomeSurface(controller, tab)
        else -> TorCefViewport(controller, tab)
    }
}

@Composable
private fun TorCefViewport(controller: TorWindowController, tab: TabState) {
    val swingPanel = remember(tab.id) { JPanel(BorderLayout()) }
    // Reading browserVersion subscribes this viewport to the
    // browser set: a browser that arrives asynchronously (a
    // private tab's isolated-context browser) recomposes us so
    // SwingPanel's update attaches its component — without the
    // read the attach can be skipped and the tab stays blank.
    @Suppress("UNUSED_VARIABLE") val browserSetVersion = controller.host.browserVersion
    LaunchedEffect(tab.id, controller.host.engineState) {
        if (controller.host.isReady) controller.ensureBrowser(tab)
    }
    // See CefViewport in BrowserWindow.kt: no embedded panel until
    // there is an engine, or it covers the "starting" text.
    val engineReady = controller.host.engineState == CefHost.EngineState.READY
    Box(Modifier.fillMaxSize()) {
        if (engineReady) {
            SwingPanel(
                factory = { swingPanel },
                modifier = Modifier.fillMaxSize(),
                update = { controller.host.attach(tab.id, it) },
            )
        }
        if (!engineReady) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = SentinelGreen)
                Spacer(Modifier.height(12.dp))
                Text(Strings.get("dt_engine_starting"), color = SentinelMuted)
            }
        } else if (tab.loading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                color = SentinelGreen,
            )
        }
    }
}

@Composable
private fun TorHomeSurface(controller: TorWindowController, tab: TabState) {
    val focusManager = LocalFocusManager.current
    var query by remember(tab.id) { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OgreLogoMark(
            size = 120.dp,
            corner = 28.dp,
            reduced = controller.desktopSettings.reduceMotion,
            playOnce = true,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            Strings.get("home_title"),
            style = MaterialTheme.typography.headlineMedium,
            color = ChromeLogic.HomeTitleColor,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            Strings.get("tor_status_connected"),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelGreen,
        )
        Spacer(Modifier.height(22.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = SentinelContainer,
            modifier = Modifier.width(560.dp).height(46.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = SentinelMuted,
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            Strings.get("address_hint"),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SentinelMuted,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = SentinelText,
                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                        ),
                        cursorBrush = SolidColor(SentinelGreen),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = {
                            controller.submitAddress(tab, query)
                            focusManager.clearFocus()
                        }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        // Quick actions (1.3.0, parity item 8): the Tor home
        // gains its tiles — the same 2x2 tile form as the main
        // Home, carrying the TOR SPACE's own action set (the
        // destinations its 3-dot menu carries, plus the space's
        // primary action): New Tor tab and Favorites act
        // in-space; Settings and About hand back to the main
        // window over the surface-request channel, exactly as
        // the menu's entries do. There is deliberately no
        // History tile (Tor tabs write no history — there is
        // nothing honest to show) and no New private tab tile
        // (not a Tor-space concept).
        Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeQuickActionTile(
                    icon = Icons.Filled.VpnKey,
                    label = Strings.get("menu_new_tor_tab"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.newTab() },
                    modifier = Modifier.weight(1f),
                )
                HomeQuickActionTile(
                    icon = Icons.Filled.Star,
                    label = Strings.get("menu_bookmarks"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.showFavorites() },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeQuickActionTile(
                    icon = Icons.Filled.Settings,
                    label = Strings.get("menu_settings"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.requestSurface(ToolbarDestination.SETTINGS) },
                    modifier = Modifier.weight(1f),
                )
                HomeQuickActionTile(
                    icon = Icons.Filled.Info,
                    label = Strings.get("dt_menu_about"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.requestSurface(ToolbarDestination.ABOUT) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// -- status bar / auth ---------------------------------------------------------

@Composable
private fun TorStatusBar(controller: TorWindowController) {
    val tab = controller.selectedTab
    Surface(color = SentinelSurfaceVariant) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = controller.statusText.ifBlank { tab?.url ?: "" },
                style = MaterialTheme.typography.labelSmall,
                color = SentinelMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val blocked = tab?.let { controller.shields.totalFor(it.id) } ?: 0
            if (blocked > 0) {
                Text(
                    Strings.fmt("shields_blocked_total", blocked),
                    style = MaterialTheme.typography.labelSmall,
                    color = SentinelGreen,
                )
            }
        }
    }
}

@Composable
private fun TorAuthDialog(
    host: String,
    onSubmit: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("auth_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    Strings.fmt("auth_body", host),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(Strings.get("auth_username")) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(Strings.get("auth_password")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(username, password) }) {
                Text(Strings.get("auth_sign_in"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Strings.get("cancel")) }
        },
    )
}
