package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.VpnKey
import net.sentinelsafeguard.browserapp.data.DefaultBrowser
import net.sentinelsafeguard.browserapp.desktop.BrowserController
import net.sentinelsafeguard.browserapp.desktop.DefaultBrowserStatus
import net.sentinelsafeguard.browserapp.desktop.DefaultState
import net.sentinelsafeguard.browserapp.desktop.Panel
import net.sentinelsafeguard.browserapp.desktop.Strings
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainerHigh
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelOnGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import java.awt.BorderLayout
import javax.swing.JPanel

// ---------------------------------------------------------------------------
// The desktop chrome: tab strip, the ONE full-width omnibox pill
// (the 1.0.1 owner rule — the bar weight-fills its row, the
// indicator lives INSIDE its leading edge, text never wraps),
// the viewport switch, find bar, and status bar. Structure and
// logic mirror the phone (shared TabStore/ChromeLogic/Stores);
// the layout is desktop-shaped: a real tab strip and keyboard
// shortcuts, not a stretched phone UI.
// ---------------------------------------------------------------------------

@Composable
fun BrowserWindow(controller: BrowserController) {
    // Keep the shared tab store's Tor gate in lockstep with the
    // transport — the fail-closed seam between the two halves.
    LaunchedEffect(controller.tor.state) { controller.syncTorGate() }

    var showClearData by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                handleChromeShortcut(controller, event.key, event.isCtrlPressed, event.isShiftPressed)
            },
    ) {
        TabStrip(controller)
        OmniboxRow(controller, onClearData = { showClearData = true })
        FavoritesBar(controller)
        val selected = controller.selectedTab
        if (selected != null && controller.uiFor(selected.id).findOpen) {
            FindBar(controller, selected)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Viewport(controller)
            ToastOverlay(controller)
        }
        StatusBar(controller)
    }

    controller.pendingAuth?.let { request ->
        AuthDialog(
            host = request.host,
            onSubmit = { u, p -> controller.answerAuth(u, p) },
            onDismiss = { controller.dismissAuth() },
        )
    }

    if (showClearData) {
        AlertDialog(
            onDismissRequest = { showClearData = false },
            title = { Text(Strings.get("clear_data_title")) },
            text = { Text(Strings.get("dt_clear_data_cache_note")) },
            confirmButton = {
                TextButton(onClick = {
                    controller.clearBrowsingData()
                    showClearData = false
                }) { Text(Strings.get("dt_clear_data_action")) }
            },
            dismissButton = {
                TextButton(onClick = { showClearData = false }) {
                    Text(Strings.get("cancel"))
                }
            },
        )
    }
}

private fun handleChromeShortcut(
    controller: BrowserController,
    key: Key,
    ctrl: Boolean,
    shift: Boolean,
): Boolean {
    if (!ctrl) return false
    val tab = controller.selectedTab
    return when {
        key == Key.T && shift -> { controller.reopenClosed(); true }
        key == Key.T -> { controller.newTab(TabKind.NORMAL); true }
        key == Key.W && tab != null -> { controller.closeTab(tab.id); true }
        key == Key.L -> { controller.requestAddressFocus(); true }
        key == Key.R && tab != null -> { controller.reload(tab); true }
        key == Key.F && tab != null -> {
            controller.openFind(tab); true
        }
        key == Key.Tab -> {
            val tabs = controller.tabsSnapshot()
            if (tabs.size > 1 && tab != null) {
                val idx = tabs.indexOf(tab)
                val next = if (shift) {
                    tabs[(idx - 1 + tabs.size) % tabs.size]
                } else {
                    tabs[(idx + 1) % tabs.size]
                }
                controller.selectTab(next.id)
            }
            true
        }
        (key == Key.Equals || key == Key.NumPadAdd) && tab != null -> {
            controller.zoomIn(tab); true
        }
        key == Key.Minus && tab != null -> { controller.zoomOut(tab); true }
        key == Key.Zero && tab != null -> { controller.zoomReset(tab); true }
        else -> false
    }
}

// -- favorites bar ----------------------------------------------------

/** The favorites bar (1.1.0): a one-row strip of the user's
 *  favorites under the omnibox — click opens, the trailing chip
 *  opens the full Favorites panel. Renders nothing when there
 *  are no favorites yet. */
@Composable
private fun FavoritesBar(controller: BrowserController) {
    val items = controller.bookmarks.all
    if (items.isEmpty()) return
    Row(
        Modifier
            .fillMaxWidth()
            .background(SentinelSurfaceVariant)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEach { fav ->
            Surface(
                shape = RoundedCornerShape(50),
                color = SentinelContainer,
                modifier = Modifier.clickable { controller.openUrl(fav.url) },
            ) {
                Text(
                    text = fav.title.ifBlank { fav.url },
                    style = MaterialTheme.typography.labelMedium,
                    color = SentinelMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        Surface(
            shape = RoundedCornerShape(50),
            color = SentinelContainerHigh,
            modifier = Modifier.clickable { controller.panel = Panel.FAVORITES },
        ) {
            Text(
                text = Strings.get("menu_bookmarks"),
                style = MaterialTheme.typography.labelMedium,
                color = SentinelGreen,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

// -- tab strip ------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TabStrip(controller: BrowserController) {
    val tabs = controller.tabsSnapshot()
    val selectedId = controller.selectedTab?.id
    var newMenu by remember { mutableStateOf(false) }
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
            tabs.forEach { tab -> TabChip(controller, tab, tab.id == selectedId) }
        }
        // The new-tab control: a visible, estate-styled + button
        // that CREATES a tab on click — the same action as Ctrl+T.
        // (Through 1.0.1 the + was a plain icon button whose click
        // only opened a menu, so the strip read as having no
        // new-tab button at all — the owner's 2026-11-15 report.)
        // Long-press keeps the tab-kind menu (Normal / Private /
        // Tor, also in the main menu).
        Box {
            TooltipBox(
                positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(Strings.get("menu_new_tab")) } },
                state = rememberTooltipState(),
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(SentinelContainerHigh)
                        .combinedClickable(
                            onClick = { controller.newTab(TabKind.NORMAL) },
                            onLongClick = { newMenu = true },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = Strings.get("menu_new_tab"),
                        tint = SentinelGreen,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            DropdownMenu(expanded = newMenu, onDismissRequest = { newMenu = false }) {
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_tab")) },
                    onClick = { newMenu = false; controller.newTab(TabKind.NORMAL) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_private_tab")) },
                    onClick = { newMenu = false; controller.newTab(TabKind.PRIVATE) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_tor_tab")) },
                    onClick = { newMenu = false; controller.newTab(TabKind.TOR) },
                )
            }
        }
        val torState = controller.tor.state
        if (torState.status != TorStatus.OFF || tabs.any { it.kind == TabKind.TOR }) {
            Spacer(Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = SentinelContainer,
                modifier = Modifier.clickable { controller.panel = Panel.TOR },
            ) {
                Text(
                    text = torStatusLabel(controller),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (torState.status == TorStatus.READY) SentinelGreen else SentinelMuted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun TabChip(controller: BrowserController, tab: TabState, selected: Boolean) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) SentinelContainerHigh else SentinelContainer,
        modifier = Modifier.clickable { controller.selectTab(tab.id) },
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (tab.kind) {
                TabKind.TOR -> Text(
                    "TOR",
                    style = MaterialTheme.typography.labelSmall,
                    color = SentinelGreen,
                )
                TabKind.PRIVATE -> Icon(
                    Icons.Filled.VisibilityOff,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = SentinelMuted,
                )
                TabKind.NORMAL -> Unit
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = tab.title.ifBlank {
                    UrlLogic.hostOf(tab.url).ifBlank { Strings.get("tab_untitled") }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (selected) SentinelText else SentinelMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(140.dp),
            )
            IconButton(
                onClick = { controller.closeTab(tab.id) },
                modifier = Modifier.size(22.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(13.dp))
            }
        }
    }
}

// -- omnibox --------------------------------------------------------

@Composable
private fun OmniboxRow(controller: BrowserController, onClearData: () -> Unit) {
    val tab = controller.selectedTab ?: return
    var menu by remember { mutableStateOf(false) }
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
            // Desktop 1.6.0: explicit tint — this Row is not a
            // Surface, so the default content color was near-black
            // and both arrows were invisible on the dark bar.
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
        OmniboxPill(controller, tab, Modifier.weight(1f))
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
                onClick = { controller.panel = Panel.SHIELDS },
                enabled = tab.hasPage,
                modifier = Modifier.size(36.dp),
            ) {
                // Emerald spec (1.2.0, parity item 2 — the
                // phone's 1.3.6 owner correction): the shield is
                // emerald OUTLINE at rest and SOLID emerald once
                // it has blocked anything, the face bound to the
                // badge's own condition via the shared
                // ChromeLogic.shieldFaceFor, so face and badge
                // always agree.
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
        // The Favorites star (1.2.0, parity item 1): a
        // NAVIGATION button to the Favorites panel, always
        // present beside the shield in the shared emerald —
        // ChromeLogic.StarDestination names it. (Through 1.1.2
        // this slot held a favorite TOGGLE shown only on normal
        // tabs with a page; add/remove favorite lives in the
        // 3-dot menu now, where the phone keeps it.)
        IconButton(
            onClick = { controller.openToolbarDestination(ChromeLogic.StarDestination) },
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
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_tab")) },
                    onClick = { menu = false; controller.newTab(TabKind.NORMAL) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_private_tab")) },
                    onClick = { menu = false; controller.newTab(TabKind.PRIVATE) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_new_tor_tab")) },
                    onClick = { menu = false; controller.newTab(TabKind.TOR) },
                )
                // The spec's menu order (1.2.0, parity item 1 —
                // the phone's 1.3.5 menu): Forward, then the
                // page-conditional Add/Remove favorite, then the
                // surface destinations. Desktop-only entries
                // (Reopen closed tab, Zoom) stay after Find.
                DropdownMenuItem(
                    text = { Text(Strings.get("forward")) },
                    enabled = tab.canGoForward,
                    onClick = { menu = false; controller.goForward(tab) },
                )
                if (tab.hasPage) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                Strings.get(
                                    if (controller.isFavorite(tab)) {
                                        "menu_remove_bookmark"
                                    } else {
                                        "menu_add_bookmark"
                                    },
                                ),
                            )
                        },
                        onClick = { menu = false; controller.toggleFavorite(tab) },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_bookmarks")) },
                    onClick = {
                        menu = false
                        controller.openToolbarDestination(ToolbarDestination.FAVORITES)
                    },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_history")) },
                    onClick = { menu = false; controller.panel = Panel.HISTORY },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_downloads")) },
                    onClick = { menu = false; controller.panel = Panel.DOWNLOADS },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_find")) },
                    onClick = { menu = false; controller.openFind(tab) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("dt_menu_reopen_closed")) },
                    enabled = controller.tabStore.canReopenClosed,
                    onClick = { menu = false; controller.reopenClosed() },
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(Strings.get("dt_zoom_in")) },
                    onClick = { menu = false; controller.zoomIn(tab) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("dt_zoom_out")) },
                    onClick = { menu = false; controller.zoomOut(tab) },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("dt_zoom_reset")) },
                    onClick = { menu = false; controller.zoomReset(tab) },
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_clear_data")) },
                    onClick = { menu = false; onClearData() },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("menu_settings")) },
                    onClick = {
                        menu = false
                        controller.openToolbarDestination(ToolbarDestination.SETTINGS)
                    },
                )
                DropdownMenuItem(
                    text = { Text(Strings.get("dt_menu_about")) },
                    onClick = {
                        menu = false
                        controller.openToolbarDestination(ToolbarDestination.ABOUT)
                    },
                )
            }
        }
    }
}

@Composable
private fun OmniboxPill(controller: BrowserController, tab: TabState, modifier: Modifier) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var text by remember(tab.id) { mutableStateOf(tab.url) }
    var focused by remember(tab.id) { mutableStateOf(false) }
    LaunchedEffect(tab.url, focused) {
        if (!focused) text = tab.url
    }
    LaunchedEffect(controller.addressFocusTick) {
        if (controller.addressFocusTick > 0) focusRequester.requestFocus()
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
            OmniboxIndicatorIcon(tab)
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
                    textStyle = TextStyle(color = SentinelText, fontSize = MaterialTheme.typography.bodyMedium.fontSize),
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
                    Icon(Icons.Filled.Close, contentDescription = Strings.get("stop"), modifier = Modifier.size(16.dp))
                }
                OmniboxTrailing.RELOAD -> IconButton(
                    onClick = { controller.reload(tab) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = Strings.get("reload"), modifier = Modifier.size(16.dp))
                }
                OmniboxTrailing.NONE -> Unit
            }
        }
    }
}

@Composable
private fun OmniboxIndicatorIcon(tab: TabState) {
    when (ChromeLogic.indicatorFor(tab.kind, tab.url)) {
        OmniboxIndicator.TOR -> Text(
            "TOR",
            style = MaterialTheme.typography.labelSmall,
            color = SentinelGreen,
        )
        OmniboxIndicator.SECURE -> Icon(
            Icons.Filled.Lock, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelGreen,
        )
        OmniboxIndicator.INSECURE -> Icon(
            Icons.Filled.Warning, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelAmber,
        )
        OmniboxIndicator.LOCAL -> Icon(
            Icons.Filled.Computer, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelMuted,
        )
        OmniboxIndicator.INTERNAL -> Icon(
            Icons.Filled.Info, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelMuted,
        )
        OmniboxIndicator.PRIVATE -> Icon(
            Icons.Filled.VisibilityOff, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelMuted,
        )
        OmniboxIndicator.SEARCH -> Icon(
            Icons.Filled.Search, contentDescription = null,
            modifier = Modifier.size(15.dp), tint = SentinelMuted,
        )
    }
}

// -- find bar ---------------------------------------------------------

@Composable
private fun FindBar(controller: BrowserController, tab: TabState) {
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
                    textStyle = TextStyle(color = SentinelText, fontSize = MaterialTheme.typography.bodyMedium.fontSize),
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
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = Strings.get("find_previous"), modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = { controller.findInPage(tab, query, forward = true, next = true) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = Strings.get("find_next"), modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = { controller.stopFinding(tab) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = Strings.get("close"), modifier = Modifier.size(16.dp))
            }
        }
    }
}

// -- viewport ---------------------------------------------------------

@Composable
private fun Viewport(controller: BrowserController) {
    val panel = controller.panel
    if (panel != Panel.NONE) {
        PanelSurface(controller, panel)
        return
    }
    val tab = controller.selectedTab ?: return
    val ui = controller.uiFor(tab.id)
    when {
        tab.kind == TabKind.TOR && !controller.tor.ready ->
            TorStatusSurface(controller)
        tab.kind == TabKind.TOR ->
            // READY: the tab's pages live in the Tor window (the
            // second process). This window NEVER renders a Tor
            // page itself — it shows the session surface.
            TorSessionSurface(controller, tab)
        controller.host.engineState == net.sentinelsafeguard.browserapp.engine.CefHost.EngineState.FAILED && tab.hasPage ->
            MessageSurface(
                title = Strings.get("dt_engine_failed_title"),
                body = Strings.fmt("dt_engine_failed_body", controller.host.engineError ?: ""),
            )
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
            Button(onClick = { controller.reload(tab) }) { Text(Strings.get("dt_retry")) }
        }
        tab.url.isBlank() -> HomeSurface(controller, tab)
        else -> CefViewport(controller, tab)
    }
}

/** The main window's surface for a Tor tab whose transport is
 *  READY (Desktop 1.0.3): the tab browses in the Tor window — a
 *  separate process pinned to the Tor proxy — so this surface
 *  reports the window's state and offers the one action that
 *  makes sense here (open / raise it). It renders no web content
 *  and holds no fallback: if the Tor window failed, this surface
 *  says so with the child's own captured detail, and the tab
 *  loads nothing anywhere. */
@Composable
private fun TorSessionSurface(controller: BrowserController, tab: TabState) {
    val host = controller.torProcess
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OgreLogoMark(
            size = 96.dp,
            corner = 24.dp,
            reduced = controller.desktopSettings.reduceMotion,
            playOnce = false,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            Strings.get("dt_tor_window_title"),
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(Modifier.height(8.dp))
        when (host.windowState) {
            net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.FAILED -> {
                Text(
                    Strings.get("dt_tor_window_failed_title"),
                    style = MaterialTheme.typography.titleMedium,
                    color = SentinelAmber,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Strings.fmt(
                        "dt_tor_window_failed_body",
                        host.failureDetail ?: "",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                    modifier = Modifier.width(560.dp),
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { controller.openTorWindow() }) {
                    Text(Strings.get("dt_retry"))
                }
            }
            net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.RUNNING -> {
                Text(
                    Strings.get("dt_tor_window_body"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                    modifier = Modifier.width(560.dp),
                )
                if (tab.url.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tab.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelGreen,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(560.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Button(onClick = { controller.openTorWindow() }) {
                    Text(Strings.get("dt_tor_window_raise"))
                }
            }
            net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.STARTING -> {
                CircularProgressIndicator(color = SentinelGreen)
                Spacer(Modifier.height(10.dp))
                Text(
                    Strings.get("dt_tor_window_starting"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                )
            }
            net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.NOT_RUNNING -> {
                Text(
                    Strings.get("dt_tor_window_closed"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                    modifier = Modifier.width(560.dp),
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { controller.openTorWindow() }) {
                    Text(Strings.get("dt_tor_window_open"))
                }
            }
        }
    }
}

@Composable
private fun CefViewport(controller: BrowserController, tab: TabState) {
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
    // Until the engine is up there is nothing to embed, and an
    // embedded panel would cover the "starting" text: AWT content
    // always draws above Compose content.
    val engineReady = controller.host.engineState == CefHost.EngineState.READY
    Box(Modifier.fillMaxSize().background(SentinelText.copy(alpha = 0f))) {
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
private fun HomeSurface(controller: BrowserController, tab: TabState) {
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
            Strings.get("home_tagline"),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelMuted,
        )
        if (tab.kind == TabKind.PRIVATE) {
            Spacer(Modifier.height(10.dp))
            Text(
                Strings.get("private_tab_note"),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
                modifier = Modifier.width(520.dp),
            )
        }
        if (tab.kind == TabKind.TOR) {
            Spacer(Modifier.height(10.dp))
            Text(
                Strings.get("tor_status_connected"),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelGreen,
            )
        }
        // The default-browser banner (1.3.0, parity item 10):
        // the phone's Home offer, under the SHARED decision
        // (DefaultBrowser.shouldShowHomeBanner) — shown only
        // when Ogre is not the default and the owner has not
        // dismissed it; never while default, never again after
        // dismissal. The platform facts come from the desktop's
        // own helper (the Settings section's machinery): the
        // status is read once per window session and refreshed
        // after a set attempt, exactly as the Settings panel
        // keeps its own copy.
        // Reading the status runs a system tool (reg.exe,
        // xdg-settings): never on the event thread, where it held
        // back the first frame. The banner waits for the answer.
        var defaultStatus by remember { mutableStateOf<DefaultBrowserStatus?>(null) }
        LaunchedEffect(Unit) {
            defaultStatus = withContext(Dispatchers.IO) { controller.defaultBrowser.status() }
        }
        var bannerDismissed by remember {
            mutableStateOf(controller.desktopSettings.defaultBrowserBannerDismissed)
        }
        val knownStatus = defaultStatus
        if (knownStatus != null && DefaultBrowser.shouldShowHomeBanner(
                isDefault = knownStatus.state == DefaultState.IS_DEFAULT,
                dismissed = bannerDismissed,
            )
        ) {
            Spacer(Modifier.height(16.dp))
            // Desktop 1.6.0 polish: the phone's banner card — icon,
            // sentence, quiet "Not now" and one emerald primary
            // action. Every Text is colored explicitly (this Column
            // paints its own background; see the 1.0.0 title bug).
            Column(
                Modifier.width(560.dp).clip(RoundedCornerShape(16.dp))
                    .background(SentinelSurfaceVariant)
                    .border(1.dp, SentinelContainerHigh, RoundedCornerShape(16.dp))
                    .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Language, null, tint = SentinelGreen, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        Strings.get("home_default_browser_banner"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SentinelText,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = {
                        controller.desktopSettings.defaultBrowserBannerDismissed = true
                        bannerDismissed = true
                    }) {
                        Text(Strings.get("not_now"), style = MaterialTheme.typography.bodyMedium, color = SentinelMuted)
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = {
                            controller.defaultBrowser.setAsDefault()
                            defaultStatus = controller.defaultBrowser.status()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SentinelGreen,
                            contentColor = SentinelOnGreen,
                        ),
                        shape = RoundedCornerShape(percent = 50),
                    ) {
                        Text(Strings.get("default_browser_set_short"), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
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
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = SentinelMuted)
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
                        textStyle = TextStyle(color = SentinelText, fontSize = MaterialTheme.typography.bodyMedium.fontSize),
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
        // Quick actions (1.3.0, parity item 8): the phone's
        // tile form — a 2x2 grid of icon tiles with the family
        // press motion — replacing the row of text buttons this
        // surface carried through 1.2.0. Same four actions, same
        // order as the phone: New private tab / New Tor tab /
        // Favorites / History.
        Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeQuickActionTile(
                    icon = Icons.Filled.VisibilityOff,
                    label = Strings.get("menu_new_private_tab"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.newTab(TabKind.PRIVATE) },
                    modifier = Modifier.weight(1f),
                )
                HomeQuickActionTile(
                    icon = Icons.Filled.VpnKey,
                    label = Strings.get("menu_new_tor_tab"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.newTab(TabKind.TOR) },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeQuickActionTile(
                    icon = Icons.Filled.Star,
                    label = Strings.get("menu_bookmarks"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.panel = Panel.FAVORITES },
                    modifier = Modifier.weight(1f),
                )
                HomeQuickActionTile(
                    icon = Icons.Filled.History,
                    label = Strings.get("menu_history"),
                    reduced = controller.desktopSettings.reduceMotion,
                    onClick = { controller.panel = Panel.HISTORY },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // Favorites on Home (1.3.0, parity item 4): the first
        // five favorites as tappable rows — tapping one opens
        // it in this tab — on non-ephemeral tabs only: a
        // private or Tor home never displays the saved list
        // (the phone's rule, PrivacyRules.isEphemeral).
        val homeFavorites = controller.bookmarks.all
        if (!PrivacyRules.isEphemeral(tab.kind) && homeFavorites.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Column(Modifier.width(560.dp)) {
                Text(
                    Strings.get("bookmarks_title"),
                    style = MaterialTheme.typography.titleMedium,
                    color = ChromeLogic.HomeTitleColor,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                homeFavorites.take(5).forEach { favorite ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { controller.load(tab, favorite.url) }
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
    }
}

@Composable
private fun MessageSurface(title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = SentinelMuted)
    }
}

// -- status bar / toast / auth -----------------------------------------

@Composable
private fun StatusBar(controller: BrowserController) {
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
private fun ToastOverlay(controller: BrowserController) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(controller.toastTick) {
        if (controller.toastTick > 0) {
            visible = true
            delay(2_600)
            visible = false
        }
    }
    if (visible && controller.toastText.isNotBlank()) {
        Box(Modifier.fillMaxSize().padding(bottom = 18.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = RoundedCornerShape(50), color = SentinelContainerHigh) {
                Text(
                    controller.toastText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun AuthDialog(host: String, onSubmit: (String, String) -> Unit, onDismiss: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Strings.get("auth_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(Strings.fmt("auth_body", host), style = MaterialTheme.typography.bodyMedium)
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

@Composable
fun torStatusLabel(controller: BrowserController): String = when (controller.tor.state.status) {
    TorStatus.OFF -> Strings.get("tor_status_off")
    TorStatus.STARTING -> {
        val b = controller.tor.bootstrap
        if (b >= 0) Strings.fmt("dt_tor_bootstrap_progress", b) else Strings.get("tor_status_connecting")
    }
    TorStatus.READY -> Strings.get("tor_status_connected")
    TorStatus.FAILED -> Strings.get("tor_status_failed")
    TorStatus.STOPPING -> Strings.get("tor_status_stopping")
}
