package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.RecommendedLinks
import net.sentinelsafeguard.browserapp.data.SearchEngine
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.desktop.BrowserController
import net.sentinelsafeguard.browserapp.desktop.Panel
import net.sentinelsafeguard.browserapp.desktop.Strings
import net.sentinelsafeguard.browserapp.engine.Blocklist
import net.sentinelsafeguard.browserapp.engine.CosmeticRules
import net.sentinelsafeguard.browserapp.engine.FilterRules
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.ConnectionsSnapshot
import net.sentinelsafeguard.browserapp.tor.TorFailureStage
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.tor.fetchConnections
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.FavoritesTab
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import org.jetbrains.skia.Image as SkiaImage
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSectionLabel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import java.io.File
import java.text.DateFormat
import java.util.Date

// ---------------------------------------------------------------------------
// The desktop panels: shields, favorites (the shared bookmarks
// store under its 1.1.0 user-facing name), history, downloads,
// settings, about, the Tor status surface, and Tor connections.
// Same stores, same gates, same honesty rules as the phone —
// every claim here is one the desktop engine actually keeps
// (see README.md's capability truth table).
// ---------------------------------------------------------------------------

@Composable
fun PanelSurface(controller: BrowserController, panel: Panel) {
    when (panel) {
        Panel.SHIELDS -> {
            val tab = controller.selectedTab
            PanelShell(controller, Strings.get("shields_title")) {
                if (tab != null) ShieldsPanel(controller, tab)
            }
        }
        Panel.FAVORITES -> PanelShell(controller, Strings.get("bookmarks_title")) {
            FavoritesPanel(controller)
        }
        Panel.HISTORY -> PanelShell(controller, Strings.get("menu_history")) {
            HistoryPanel(controller)
        }
        Panel.DOWNLOADS -> PanelShell(controller, Strings.get("menu_downloads")) {
            DownloadsPanel(controller)
        }
        Panel.SETTINGS -> PanelShell(controller, Strings.get("menu_settings")) {
            SettingsPanel(controller)
        }
        Panel.ABOUT -> PanelShell(controller, Strings.get("dt_menu_about")) {
            AboutPanel(controller)
        }
        Panel.TOR -> PanelShell(controller, Strings.get("tor_settings_section")) {
            TorStatusSurface(controller)
        }
        Panel.CONNECTIONS -> PanelShell(controller, Strings.get("tor_connections_title")) {
            ConnectionsPanel(controller)
        }
        Panel.NONE -> Unit
    }
}

@Composable
private fun PanelShell(
    controller: BrowserController,
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = Look.PanelWidth).fillMaxWidth().padding(top = 18.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.weight(1f))
                SmallIconButton(Icons.Filled.Close, Strings.get("close"), size = 34, icon = 20, tint = SentinelText) {
                    controller.panel = Panel.NONE
                }
            }
            content()
        }
    }
}

@Composable
private fun NoteText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = SentinelSectionLabel,
        color = SentinelGreen,
    )
}

// -- shields -----------------------------------------------------------

@Composable
private fun ShieldsPanel(controller: BrowserController, tab: TabState) {
    if (!tab.hasPage) {
        NoteText(Strings.get("shields_none_yet"))
        return
    }
    val total = controller.shields.totalFor(tab.id)
    PanelCard(Strings.get("shields_blocked_label")) {
    Text(
        Strings.fmt("shields_blocked_total", total),
        style = MaterialTheme.typography.headlineMedium,
    )
    val domains = controller.shields.categoriesFor(tab.id)[Blocklist.CATEGORY_DOMAIN] ?: 0
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(Strings.get("dt_shields_category_domains"), style = MaterialTheme.typography.bodyMedium)
        Text(domains.toString(), style = MaterialTheme.typography.bodyMedium)
    }
    // The ETP list categories (1.4.0): rows appear only when the
    // category has actually blocked something on this tab — a
    // zero row would claim a surface the tab never exercised.
    val fingerprinting =
        controller.shields.categoriesFor(tab.id)[FilterRules.CATEGORY_FINGERPRINTING] ?: 0
    if (fingerprinting > 0) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                Strings.get("dt_shields_category_fingerprinting"),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(fingerprinting.toString(), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val cryptomining =
        controller.shields.categoriesFor(tab.id)[FilterRules.CATEGORY_CRYPTOMINING] ?: 0
    if (cryptomining > 0) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                Strings.get("dt_shields_category_cryptomining"),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(cryptomining.toString(), style = MaterialTheme.typography.bodyMedium)
        }
    }
    // Cosmetic filtering (1.5.0): elements hidden or removed in
    // the page, counted by the page itself — a SEPARATE figure
    // from the blocked-request total above, shown only when the
    // engine has actually hidden something on this tab.
    val cosmeticHidden = controller.cosmetic.forTab(tab.id)
    if (cosmeticHidden > 0) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                Strings.get("dt_shields_category_cosmetic"),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(cosmeticHidden.toString(), style = MaterialTheme.typography.bodyMedium)
        }
        NoteText(Strings.get("dt_shields_cosmetic_note"))
    }
    NoteText(Strings.get("shields_counts_note"))
    }
    PanelCard {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(Strings.get("shields_tab_protection"), style = MaterialTheme.typography.bodyLarge)
            Text(
                Strings.get(
                    if (controller.protectionSource(tab) == SitePolicy.Source.USER) {
                        "shields_source_yours"
                    } else {
                        "shields_source_default"
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
            if (tab.kind != TabKind.NORMAL) {
                Text(
                    Strings.get("shields_not_saved_note"),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
        }
        OgreSwitch(
            checked = controller.protectionOn(tab),
            onCheckedChange = { controller.setProtection(tab, it) },
        )
    }
    }
    PanelCard {
    NoteText(Strings.fmt("dt_shields_engine_note", "%,d".format(Blocklist.size), "%,d".format(FilterRules.ruleCount), "%,d".format(CosmeticRules.totalCompiledRows)))
    NoteText(Strings.get("dt_cookies_note"))
    NoteText(Strings.get("dt_https_note"))
    }
}

// -- favorites / history ---------------------------------------------------

/** The Favorites surfaces' tab strip (1.2.0, parity item 3):
 *  ONE strip shared by the main window's Favorites panel and
 *  the Tor window's in-space Favorites surface, so the two can
 *  never drift — YOURS, then RECOMMENDED, the order
 *  ChromeLogic.FavoritesTabs pins. Mirrors the phone's shared
 *  FavoritesTabRow (ui/ListScreens.kt). */
@Composable
fun FavoritesTabStrip(
    selected: FavoritesTab,
    onSelect: (FavoritesTab) -> Unit,
) {
    TabRow(
        selectedTabIndex = ChromeLogic.FavoritesTabs.indexOf(selected),
        containerColor = Color.Transparent,
        divider = { HorizontalDivider(color = Look.Line) },
    ) {
        ChromeLogic.FavoritesTabs.forEach { tab ->
            Tab(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                unselectedContentColor = SentinelMuted,
                text = {
                    Text(
                        Strings.get(
                            when (tab) {
                                FavoritesTab.YOURS -> "bookmarks_title"
                                FavoritesTab.RECOMMENDED ->
                                    "favorites_tab_recommendations"
                            },
                        ),
                    )
                },
            )
        }
    }
}

/** The Recommendation tab's content (1.2.0, parity item 3):
 *  the bundled Sentinel links (data/Recommendations.kt) as
 *  plain rows — a tap opens the link through [onOpen], and
 *  there is NO remove affordance: the set is shipped with the
 *  app, never enters the favorites store, and nothing here can
 *  edit or delete it. Shared by both spaces; each space passes
 *  its own open path (the Tor window's loads through Tor). */
@Composable
fun RecommendedLinkRows(onOpen: (String) -> Unit) {
    NoteText(Strings.get("favorites_recommended_note"))
    RecommendedLinks.All.forEach { link ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onOpen(link.url) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    Strings.get("rec_" + link.key),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    link.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FavoritesPanel(controller: BrowserController) {
    var favoritesTab by remember { mutableStateOf(FavoritesTab.YOURS) }
    FavoritesTabStrip(favoritesTab) { favoritesTab = it }
    when (favoritesTab) {
        FavoritesTab.YOURS -> UserFavoritesPanel(controller)
        FavoritesTab.RECOMMENDED -> RecommendedLinkRows(
            onOpen = { controller.openUrl(it) },
        )
    }
}

@Composable
private fun UserFavoritesPanel(controller: BrowserController) {
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    var status by remember { mutableStateOf("") }
    // Add / remove the current page, right from the surface.
    val tab = controller.selectedTab
    if (tab != null && tab.kind == TabKind.NORMAL && tab.hasPage) {
        Button(onClick = { controller.toggleFavorite(tab); tick++ }) {
            Text(
                Strings.get(
                    if (controller.isFavorite(tab)) "menu_remove_bookmark" else "menu_add_bookmark",
                ),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            val chooser = javax.swing.JFileChooser()
            chooser.dialogTitle = Strings.get("dt_favorites_import")
            if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                val result = runCatching { controller.importFavorites(chooser.selectedFile) }
                status = result.fold(
                    onSuccess = {
                        Strings.fmt("dt_favorites_import_result", it.added.size, it.skipped)
                    },
                    onFailure = { Strings.get("dt_favorites_import_failed") },
                )
                tick++
            }
        }) { Text(Strings.get("dt_favorites_import")) }
        OutlinedButton(onClick = {
            val chooser = javax.swing.JFileChooser()
            chooser.dialogTitle = Strings.get("dt_favorites_export")
            chooser.selectedFile = File("ogre-favorites.html")
            if (chooser.showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                val count = runCatching { controller.exportFavorites(chooser.selectedFile) }
                    .getOrDefault(0)
                status = Strings.fmt("dt_favorites_export_result", count)
            }
        }) { Text(Strings.get("dt_favorites_export")) }
    }
    if (status.isNotBlank()) NoteText(status)
    val items = controller.bookmarks.all
    if (items.isEmpty()) {
        NoteText(Strings.get("bookmarks_empty"))
        return
    }
    // Grouped by folder (the store's own folder field since
    // the 1.2.0 convergence; unfiled first).
    val groups = items.groupBy { it.folder }
        .toSortedMap(compareBy<String> { it.isNotEmpty() }.thenBy { it.lowercase() })
    groups.forEach { (folder, favs) ->
        PanelCard(folder.ifBlank { Strings.get("dt_favorites_unfiled") }) {
        favs.forEach { bookmark ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { controller.openUrl(bookmark.url) }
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
                IconButton(onClick = {
                    controller.bookmarks.remove(bookmark.url)
                    tick++
                }) {
                    Icon(Icons.Filled.Delete, contentDescription = Strings.get("remove"), tint = SentinelMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
        }
    }
}

@Composable
private fun HistoryPanel(controller: BrowserController) {
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    var confirmClear by remember { mutableStateOf(false) }
    val items = controller.history.all
    if (items.isEmpty()) {
        NoteText(Strings.get("history_empty"))
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(onClick = { confirmClear = true }) {
                Text(Strings.get("clear_history"))
            }
        }
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        PanelCard {
        items.forEach { entry ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { controller.openUrl(entry.url) }
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    entry.title.ifBlank { entry.url },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    entry.url,
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    format.format(Date(entry.visitedAtMs)),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = SentinelMuted.copy(alpha = 0.75f),
                )
            }
        }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(Strings.get("clear_history")) },
            text = { Text(Strings.get("clear_history_confirm")) },
            confirmButton = {
                TextButton(onClick = {
                    controller.history.clear()
                    confirmClear = false
                    tick++
                }) { Text(Strings.get("clear_history")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(Strings.get("cancel")) }
            },
        )
    }
}

// -- downloads -------------------------------------------------------------

@Composable
private fun DownloadsPanel(controller: BrowserController) {
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    NoteText(Strings.get("downloads_note"))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        OutlinedButton(onClick = {
            runCatching { java.awt.Desktop.getDesktop().open(controller.dirs.downloadsDir) }
        }) {
            Text(Strings.get("dt_downloads_open_folder"))
        }
    }
    // Live progress: refresh the list while anything is active.
    val anyActive = controller.downloads.all.any { it.state == DownloadState.ACTIVE }
    LaunchedEffect(anyActive) {
        while (anyActive) {
            delay(1_000)
            tick++
        }
    }
    val items = controller.downloads.all
    if (items.isEmpty()) {
        NoteText(Strings.get("downloads_empty"))
        return
    }
    PanelCard {
    items.forEach { record ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(record.fileName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(record.url, style = MaterialTheme.typography.bodySmall, color = SentinelMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (record.state) {
                DownloadState.ACTIVE -> {
                    val pct = DownloadProgress.percent(record.bytesWritten, record.totalBytes)
                    if (pct >= 0) {
                        LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(
                            "$pct% · ${humanBytes(record.bytesWritten)} / ${humanBytes(record.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall, color = SentinelMuted,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(humanBytes(record.bytesWritten), style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
                    }
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { controller.cancelDownload(record.id) }) {
                            Text(Strings.get("dt_download_cancel"))
                        }
                    }
                }
                DownloadState.DONE -> {
                    val file = File(controller.dirs.downloadsDir, record.fileName)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(humanBytes(record.bytesWritten), style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
                        Row {
                            TextButton(
                                onClick = { runCatching { java.awt.Desktop.getDesktop().open(file) } },
                                enabled = file.exists(),
                            ) { Text(Strings.get("dt_download_open")) }
                            IconButton(onClick = { controller.downloads.remove(record.id); tick++ }) {
                                Icon(Icons.Filled.Delete, contentDescription = Strings.get("remove"), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                DownloadState.FAILED -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (record.error == "canceled") {
                                Strings.get("dt_download_canceled")
                            } else {
                                record.error ?: ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelAmber,
                        )
                        IconButton(onClick = { controller.downloads.remove(record.id); tick++ }) {
                            Icon(Icons.Filled.Delete, contentDescription = Strings.get("remove"), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
    }
}

private fun humanBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return if (unit == 0) "${bytes} B" else String.format("%.1f %s", value, units[unit])
}

// -- settings ---------------------------------------------------------------

@Composable
private fun SettingsPanel(controller: BrowserController) {
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    PanelCard(Strings.get("settings_search_section")) {
    Text(Strings.get("settings_search_label"), style = MaterialTheme.typography.bodyMedium, color = SentinelMuted)
    Column {
    SearchEngine.entries.forEach { engine ->
        Row(
            Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    controller.settings.searchEngine = engine
                    tick++
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = controller.settings.searchEngine == engine,
                onClick = {
                    controller.settings.searchEngine = engine
                    tick++
                },
            )
            Text(
                Strings.get(
                    when (engine) {
                        SearchEngine.DUCKDUCKGO -> "search_engine_duckduckgo"
                        SearchEngine.BRAVE -> "search_engine_brave"
                        SearchEngine.STARTPAGE -> "search_engine_startpage"
                        SearchEngine.GOOGLE -> "search_engine_google"
                    },
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
    }
    }
    PanelCard(Strings.get("settings_general_section")) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(Strings.get("settings_clear_on_exit"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        OgreSwitch(
            checked = controller.settings.clearOnExit,
            onCheckedChange = {
                controller.setClearOnExit(it)
                tick++
            },
        )
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(Strings.get("dt_settings_reduce_motion"), style = MaterialTheme.typography.bodyLarge)
            NoteText(Strings.get("dt_settings_reduce_motion_body"))
        }
        OgreSwitch(
            checked = controller.desktopSettings.reduceMotion,
            onCheckedChange = {
                controller.desktopSettings.reduceMotion = it
                tick++
            },
        )
    }
    }
    PanelCard(Strings.get("settings_site_compat_section")) {
    NoteText(Strings.get("dt_settings_site_compat_body"))
    }
    PanelCard(Strings.get("tor_settings_section")) {
    Text(torStatusLabel(controller), style = MaterialTheme.typography.bodyLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        when (controller.tor.state.status) {
            TorStatus.OFF, TorStatus.FAILED -> Button(onClick = { controller.startTor() }) {
                Text(Strings.get("tor_start"))
            }
            else -> OutlinedButton(onClick = { controller.stopTor() }) {
                Text(Strings.get("tor_stop"))
            }
        }
        OutlinedButton(
            onClick = { controller.panel = Panel.CONNECTIONS },
            enabled = controller.tor.ready,
        ) {
            Text(Strings.get("tor_connections_title"))
        }
    }
    }
    PanelCard(Strings.get("dt_default_browser_section")) {
    var defaultStatus by remember { mutableStateOf(controller.defaultBrowser.status()) }
    var defaultNote by remember { mutableStateOf("") }
    Text(
        when (defaultStatus.state) {
            net.sentinelsafeguard.browserapp.desktop.DefaultState.IS_DEFAULT ->
                Strings.get("dt_default_is_default")
            net.sentinelsafeguard.browserapp.desktop.DefaultState.NOT_DEFAULT ->
                Strings.fmt("dt_default_not_default", defaultStatus.reported ?: "")
            net.sentinelsafeguard.browserapp.desktop.DefaultState.UNKNOWN ->
                Strings.get("dt_default_unknown")
        },
        style = MaterialTheme.typography.bodyLarge,
    )
    if (controller.defaultBrowser.osKind == net.sentinelsafeguard.browserapp.desktop.OsKind.WINDOWS) {
        NoteText(Strings.get("dt_default_windows_note"))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            val result = controller.defaultBrowser.setAsDefault()
            defaultStatus = controller.defaultBrowser.status()
            defaultNote = when (result) {
                is net.sentinelsafeguard.browserapp.desktop.SetDefaultResult.Verified ->
                    Strings.get("dt_default_verified")
                is net.sentinelsafeguard.browserapp.desktop.SetDefaultResult.NeedsUserConfirmationInSettings ->
                    Strings.get("dt_default_windows_opened")
                is net.sentinelsafeguard.browserapp.desktop.SetDefaultResult.NotVerified ->
                    Strings.get("dt_default_not_verified")
                is net.sentinelsafeguard.browserapp.desktop.SetDefaultResult.Failed ->
                    result.detail
            }
            tick++
        }) { Text(Strings.get("dt_default_set_action")) }
    }
    if (defaultNote.isNotBlank()) NoteText(defaultNote)
    }
    PanelCard(Strings.get("settings_about_section")) {
    OutlinedButton(onClick = { controller.panel = Panel.ABOUT }) {
        Text(Strings.get("dt_menu_about"))
    }
    }
}

// -- about --------------------------------------------------------------------

// The About screen's product icon is the app icon itself — since
// Desktop 1.1.2 that is the phone launcher icon (owner order
// 2026-11-18: desktop icon matches the phone icon), loaded from
// the same ogre-icon-512.png resource the window icon uses. The
// Ogre head (OgreLogoMark) remains the in-app living mark on the
// Home/Tor heroes; it no longer stands as the product icon here.
private val AppIconArtwork: ImageBitmap by lazy {
    val bytes = Thread.currentThread().contextClassLoader
        .getResourceAsStream("ogre-icon-512.png")?.readBytes()
        ?: error("ogre-icon-512.png missing from desktop resources")
    SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
}

@Composable
private fun AppIconMark() {
    Image(
        bitmap = AppIconArtwork,
        contentDescription = null,
        modifier = Modifier
            .size(96.dp)
            .clip(RoundedCornerShape(24.dp)),
        contentScale = ContentScale.Crop,
    )
}

@Composable
private fun AboutPanel(controller: BrowserController) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppIconMark()
        Spacer(Modifier.height(6.dp))
        Text(Strings.get("home_title"), style = MaterialTheme.typography.headlineSmall)
        Text(
            Strings.fmt("dt_about_version", "1.7.0"),
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelMuted,
        )
    }
    PanelCard {
    AboutRow(Strings.fmt("dt_about_engine", "152.0.7977.83", "152.0.6"))
    AboutRow(Strings.fmt("dt_shields_engine_note", "%,d".format(Blocklist.size), "%,d".format(FilterRules.ruleCount), "%,d".format(CosmeticRules.totalCompiledRows)))
    AboutRow(Strings.get("dt_about_no_etp"))
    AboutRow(Strings.get("dt_about_find_count"))
    AboutRow(Strings.get("dt_about_no_background_media"))
    AboutRow(Strings.get("dt_cookies_note"))
    AboutRow(Strings.get("dt_https_note"))
    AboutRow(Strings.fmt("dt_about_tor", "0.4.9.16"))
    AboutRow(Strings.get("dt_about_webrtc_tor"))
    AboutRow(Strings.fmt("dt_about_data", controller.dirs.root.absolutePath))
    }
    PanelCard(Strings.get("dt_shortcuts_title")) {
    NoteText(Strings.get("dt_shortcuts_body"))
    }
    Text(
        Strings.get("dt_about_copyright"),
        style = MaterialTheme.typography.bodySmall,
        color = SentinelMuted,
    )
}

@Composable
private fun AboutRow(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

// -- Tor status surface ---------------------------------------------------------

@Composable
fun TorStatusSurface(controller: BrowserController) {
    val state = controller.tor.state
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(torStatusLabel(controller), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(10.dp))
        when (state.status) {
            TorStatus.OFF -> {
                NoteText(Strings.get("dt_tor_start_hint"))
                controller.selectedTab?.takeIf { it.kind == TabKind.TOR }?.let {
                    NoteText(Strings.get("dt_tab_tor_pending"))
                }
            }
            TorStatus.STARTING -> {
                NoteText(Strings.get("tor_connecting_body"))
                val b = controller.tor.bootstrap
                if (b >= 0) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { b / 100f }, modifier = Modifier.width(320.dp))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        Strings.fmt("dt_tor_bootstrap_progress", b),
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelMuted,
                    )
                }
            }
            TorStatus.READY -> {
                NoteText(Strings.get("tor_honest_note"))
                // Desktop 1.0.3: Tor browsing lives in the Tor
                // window (second process). The panel reports the
                // window's state and offers open/raise, exactly
                // like the Tor tab's session surface.
                Spacer(Modifier.height(8.dp))
                when (controller.torProcess.windowState) {
                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.RUNNING ->
                        NoteText(Strings.get("dt_tor_window_body"))
                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.STARTING ->
                        NoteText(Strings.get("dt_tor_window_starting"))
                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.FAILED ->
                        Text(
                            Strings.fmt(
                                "dt_tor_window_failed_body",
                                controller.torProcess.failureDetail ?: "",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelAmber,
                        )
                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.NOT_RUNNING ->
                        NoteText(Strings.get("dt_tor_window_closed"))
                }
                if (controller.torProcess.windowState !=
                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.STARTING
                ) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { controller.openTorWindow() }) {
                        Text(
                            Strings.get(
                                if (controller.torProcess.windowState ==
                                    net.sentinelsafeguard.browserapp.tor.TorProcessHost.WindowState.RUNNING
                                ) {
                                    "dt_tor_window_raise"
                                } else {
                                    "dt_tor_window_open"
                                },
                            ),
                        )
                    }
                }
            }
            TorStatus.FAILED -> {
                NoteText(Strings.get("tor_failed_generic"))
                state.failure?.let { failure ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Strings.fmt(
                            "tor_failure_detail",
                            Strings.get(torStageKey(failure.stage)),
                            failure.error,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelAmber,
                    )
                }
            }
            TorStatus.STOPPING -> NoteText(Strings.get("tor_status_stopping"))
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (state.status) {
                TorStatus.OFF, TorStatus.FAILED -> Button(onClick = { controller.startTor() }) {
                    Text(Strings.get("tor_start"))
                }
                TorStatus.STARTING, TorStatus.READY, TorStatus.STOPPING ->
                    OutlinedButton(onClick = { controller.stopTor() }) {
                        Text(Strings.get("tor_stop"))
                    }
            }
            OutlinedButton(
                onClick = { controller.panel = Panel.CONNECTIONS },
                enabled = controller.tor.ready,
            ) {
                Text(Strings.get("tor_connections_title"))
            }
        }
        if (state.status == TorStatus.READY) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = { controller.panel = Panel.NONE }) {
                Text(Strings.get("close"))
            }
        }
    }
}

private fun torStageKey(stage: TorFailureStage): String = when (stage) {
    TorFailureStage.SERVICE_START -> "tor_stage_service_start"
    TorFailureStage.BROADCAST_WAIT -> "tor_stage_broadcast_wait"
    TorFailureStage.SOCKS_PROBE -> "tor_stage_socks_probe"
    TorFailureStage.PREFS -> "tor_stage_prefs"
    TorFailureStage.RUNTIME -> "tor_stage_runtime"
}

// -- Tor connections ---------------------------------------------------------------

@Composable
private fun ConnectionsPanel(controller: BrowserController) {
    var snapshot by remember { mutableStateOf(ConnectionsSnapshot.EMPTY) }
    LaunchedEffect(controller.tor.state.status) {
        snapshot = ConnectionsSnapshot.EMPTY
        while (controller.tor.ready) {
            val control = controller.tor.controlOrNull()
            snapshot = if (control == null) {
                ConnectionsSnapshot.EMPTY
            } else {
                withContext(Dispatchers.IO) {
                    runCatching { fetchConnections(control) }
                        .getOrDefault(ConnectionsSnapshot.EMPTY)
                }
            }
            delay(3_000)
        }
    }
    NoteText(Strings.get("tor_connections_privacy"))
    NoteText(Strings.get("tor_connections_scope"))
    if (!controller.tor.ready) {
        NoteText(Strings.get("tor_connections_waiting"))
        return
    }
    SectionTitle(Strings.get("tor_connections_circuits"))
    if (snapshot.circuits.isEmpty()) {
        NoteText(Strings.get("tor_connections_no_circuits"))
    }
    snapshot.circuits.forEach { circuit ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(
                Strings.fmt("tor_connections_circuit_header", circuit.id, circuit.status),
                style = MaterialTheme.typography.bodyLarge,
            )
            circuit.purpose?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
            }
            circuit.hops.forEachIndexed { index, hop ->
                val role = when {
                    circuit.hops.size == 1 || index == 0 -> Strings.get("tor_hop_entry")
                    index == circuit.hops.lastIndex -> Strings.get("tor_hop_exit")
                    else -> Strings.get("tor_hop_middle")
                }
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 2.dp)) {
                    Text(role, style = MaterialTheme.typography.bodySmall, color = SentinelGreen, modifier = Modifier.width(64.dp))
                    Column {
                        Text(
                            hop.nickname ?: hop.fingerprint.take(16),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            Strings.fmt(
                                "tor_connections_relay_meta",
                                hop.ip ?: Strings.get("tor_connections_unavailable"),
                                hop.country ?: Strings.get("tor_connections_unavailable"),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = SentinelMuted,
                        )
                    }
                }
            }
        }
    }
    SectionTitle(Strings.get("tor_connections_streams"))
    if (snapshot.streams.isEmpty()) {
        NoteText(Strings.get("tor_connections_no_streams"))
    }
    snapshot.streams.forEach { stream ->
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(stream.target, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                Strings.fmt("tor_connections_stream_meta", stream.status, stream.circuitId),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
        }
    }
}
