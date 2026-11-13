package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.BuildConfig
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.SearchEngine
import net.sentinelsafeguard.browserapp.engine.Downloads
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import java.text.DateFormat
import java.util.Date

// ---------------------------------------------------------------------------
// Bookmarks, history, downloads, settings — the first-class list
// surfaces. Each is a working surface: rows open pages, remove
// buttons remove, settings controls write through to the store
// and take effect immediately. The settings privacy section is
// READ-ONLY by design: those protections are the product and are
// not user-disableable; each row is a verifiable fact whose
// implementation lives in engine/BrowserRuntime.kt.
// ---------------------------------------------------------------------------

@Composable
fun ListScreens(
    vm: BrowserViewModel,
    screen: SubScreen,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onTorConnections: () -> Unit = {},
) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Text(
                stringResource(
                    when (screen) {
                        SubScreen.BOOKMARKS -> R.string.bookmarks_title
                        SubScreen.HISTORY -> R.string.history_title
                        SubScreen.DOWNLOADS -> R.string.downloads_title
                        SubScreen.SETTINGS -> R.string.settings_title
                        SubScreen.TOR_CONNECTIONS -> R.string.tor_connections_title
                        SubScreen.NONE -> R.string.app_name
                    },
                ),
                style = MaterialTheme.typography.titleLarge,
            )
        }
        HorizontalDivider()
        when (screen) {
            SubScreen.BOOKMARKS -> BookmarksList(vm, onOpenUrl)
            SubScreen.HISTORY -> HistoryList(vm, onOpenUrl)
            SubScreen.DOWNLOADS -> DownloadsList()
            SubScreen.SETTINGS -> SettingsList(vm, onTorConnections)
            SubScreen.TOR_CONNECTIONS -> TorConnectionsScreen(vm)
            SubScreen.NONE -> Unit
        }
    }
}

@Composable
private fun BookmarksList(vm: BrowserViewModel, onOpenUrl: (String) -> Unit) {
    val bookmarks by vm.bookmarks.collectAsState()
    val reduced = rememberReducedMotion()
    val entrance = rememberListEntrance(active = true, reduced = reduced)
    if (bookmarks.isEmpty()) {
        EmptyNote(stringResource(R.string.bookmarks_empty))
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        itemsIndexed(bookmarks) { index, bookmark ->
            UrlRow(
                title = bookmark.title,
                url = bookmark.url,
                modifier = Modifier.listEntrance(entrance, index),
                onClick = { onOpenUrl(bookmark.url) },
                onRemove = { vm.removeBookmark(bookmark.url) },
            )
        }
    }
}

@Composable
private fun HistoryList(vm: BrowserViewModel, onOpenUrl: (String) -> Unit) {
    val history by vm.history.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val reduced = rememberReducedMotion()
    val entrance = rememberListEntrance(active = true, reduced = reduced)
    Column(Modifier.fillMaxSize()) {
        if (history.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { confirmClear = true }) {
                    Text(stringResource(R.string.clear_history))
                }
            }
        }
        if (history.isEmpty()) {
            EmptyNote(stringResource(R.string.history_empty))
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
                itemsIndexed(history) { index, entry ->
                    UrlRow(
                        title = entry.title,
                        url = entry.url,
                        modifier = Modifier.listEntrance(entrance, index),
                        onClick = { onOpenUrl(entry.url) },
                        onRemove = null,
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.clear_history)) },
            text = { Text(stringResource(R.string.clear_history_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.clearHistory()
                }) { Text(stringResource(R.string.clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun DownloadsList() {
    val records by Downloads.records.collectAsState()
    val reduced = rememberReducedMotion()
    val entrance = rememberListEntrance(active = true, reduced = reduced)
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text(
            stringResource(R.string.downloads_note),
            style = MaterialTheme.typography.bodySmall,
            color = SentinelMuted,
        )
        Spacer(Modifier.height(10.dp))
        if (records.isEmpty()) {
            EmptyNote(stringResource(R.string.downloads_empty))
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                itemsIndexed(records) { index, record ->
                    Row(
                        Modifier.fillMaxWidth().listEntrance(entrance, index)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                record.fileName,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when (record.state) {
                                    DownloadState.ACTIVE -> {
                                        val pct = DownloadProgress.percent(
                                            record.bytesWritten, record.totalBytes,
                                        )
                                        if (pct >= 0) {
                                            stringResource(
                                                R.string.download_status_running,
                                                "$pct%",
                                            )
                                        } else {
                                            stringResource(
                                                R.string.download_bytes_unknown_total,
                                                formatBytes(record.bytesWritten),
                                            )
                                        }
                                    }
                                    DownloadState.DONE -> stringResource(R.string.download_status_done) +
                                        " — " + formatBytes(record.bytesWritten)
                                    DownloadState.FAILED -> stringResource(
                                        R.string.download_status_failed,
                                        record.error ?: "",
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (record.state == DownloadState.FAILED) SentinelAmber else SentinelMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                UrlLogic.hostOf(record.url),
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelMuted,
                                maxLines = 1,
                            )
                        }
                        IconButton(onClick = { Downloads.remove(record.id) }) {
                            Icon(Icons.Filled.Close, stringResource(R.string.remove))
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SettingsList(vm: BrowserViewModel, onTorConnections: () -> Unit = {}) {
    val reduced = rememberReducedMotion()
    val torState by vm.torStateFlow.collectAsState()
    val playbackDiag by
        net.sentinelsafeguard.browserapp.media.PlaybackDiagnostics.snapshot.collectAsState()
    var searchEngine by remember { mutableStateOf(vm.settingsStore.searchEngine) }
    var clearOnExit by remember { mutableStateOf(vm.settingsStore.clearOnExit) }
    var backgroundPlayback by remember { mutableStateOf(vm.settingsStore.backgroundPlayback) }
    var musicDesktopChoice by remember { mutableStateOf(vm.siteDesktopChoice("music.youtube.com")) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            SectionLabel(stringResource(R.string.settings_privacy_section))
            PrivacyRow(stringResource(R.string.settings_etp_row))
            PrivacyRow(stringResource(R.string.settings_cookies_row))
            PrivacyRow(stringResource(R.string.settings_https_row))
            PrivacyRow(stringResource(R.string.settings_gpc_row))
            PrivacyRow(stringResource(R.string.settings_fpp_row))
            PrivacyRow(stringResource(R.string.settings_qps_row))
            PrivacyRow(stringResource(R.string.settings_telemetry_row))
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.tor_settings_section))
            Text(
                stringResource(R.string.tor_settings_body),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            // 1.1.1: Settings > Tor carries the failure stage +
            // captured error when Tor is FAILED, and the entry
            // to the connections view.
            if (torState.status == net.sentinelsafeguard.browserapp.tor.TorStatus.FAILED) {
                torState.failure?.let { detail ->
                    Spacer(Modifier.height(8.dp))
                    TorFailureLine(detail)
                }
            }
            TextButton(onClick = onTorConnections) {
                Text(stringResource(R.string.tor_connections_title))
            }
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.settings_search_section))
            Text(
                stringResource(R.string.settings_search_label),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(6.dp))
        }
        item {
            // Playback (1.1.0): the background-playback toggle
            // and its honest body — the service is bounded by
            // active media, and the copy says so.
            SectionLabel(stringResource(R.string.settings_media_section))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_background_playback),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = backgroundPlayback,
                    onCheckedChange = {
                        backgroundPlayback = it
                        vm.setBackgroundPlayback(it)
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
                )
            }
            Text(
                stringResource(R.string.settings_background_playback_body),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            // 1.1.1 (WS4): the playback diagnostics line — the
            // media service's live state + its last transition
            // with its reason, captured at runtime (in-memory
            // only; the copy says so).
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(
                    when (playbackDiag.serviceState) {
                        net.sentinelsafeguard.browserapp.media.PlaybackServiceState.RUNNING ->
                            R.string.playback_diag_running
                        net.sentinelsafeguard.browserapp.media.PlaybackServiceState.STARTING ->
                            R.string.playback_diag_starting
                        net.sentinelsafeguard.browserapp.media.PlaybackServiceState.STOPPED ->
                            R.string.playback_diag_stopped
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (playbackDiag.lastTransition.isNotBlank()) {
                Text(
                    stringResource(R.string.playback_diag_last, playbackDiag.lastTransition),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                )
            }
            Text(
                stringResource(R.string.playback_diag_note),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(18.dp))
            // Site compatibility (1.1.0): every built-in rule is
            // named here with its reason and its current state;
            // the owner's choice overrides a rule and the rule
            // can be restored — nothing hidden, nothing locked.
            SectionLabel(stringResource(R.string.settings_site_compat_section))
            Text(
                stringResource(R.string.settings_site_compat_body),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.settings_site_compat_music),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(
                    when (musicDesktopChoice) {
                        null -> R.string.site_compat_state_rule
                        true -> R.string.site_compat_state_yours
                        false -> R.string.site_compat_state_standard
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
            )
            when (musicDesktopChoice) {
                null -> TextButton(onClick = {
                    vm.setSiteDesktopChoice("music.youtube.com", false)
                    musicDesktopChoice = false
                }) { Text(stringResource(R.string.site_compat_use_standard)) }
                true -> TextButton(onClick = {
                    vm.setSiteDesktopChoice("music.youtube.com", null)
                    musicDesktopChoice = null
                }) { Text(stringResource(R.string.site_compat_clear_choice)) }
                false -> TextButton(onClick = {
                    vm.setSiteDesktopChoice("music.youtube.com", null)
                    musicDesktopChoice = null
                }) { Text(stringResource(R.string.site_compat_restore_rule)) }
            }
            Spacer(Modifier.height(18.dp))
        }
        items(SearchEngine.entries) { engine ->
            Row(
                Modifier.fillMaxWidth()
                    .clickable {
                        searchEngine = engine
                        vm.setSearchEngine(engine)
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = searchEngine == engine,
                    onClick = {
                        searchEngine = engine
                        vm.setSearchEngine(engine)
                    },
                    colors = RadioButtonDefaults.colors(selectedColor = SentinelGreen),
                )
                Text(
                    stringResource(
                        when (engine) {
                            SearchEngine.DUCKDUCKGO -> R.string.search_engine_duckduckgo
                            SearchEngine.BRAVE -> R.string.search_engine_brave
                            SearchEngine.STARTPAGE -> R.string.search_engine_startpage
                            SearchEngine.GOOGLE -> R.string.search_engine_google
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        item {
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.settings_general_section))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.settings_clear_on_exit),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = clearOnExit,
                    onCheckedChange = {
                        clearOnExit = it
                        vm.setClearOnExit(it)
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = SentinelGreen),
                )
            }
            Spacer(Modifier.height(18.dp))
            SectionLabel(stringResource(R.string.settings_about_section))
            OgreLogoMark(size = 72.dp, corner = 16.dp, reduced = reduced)
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.settings_about_body, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyMedium,
                color = SentinelMuted,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = SentinelGreen,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun PrivacyRow(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = null,
            tint = SentinelGreen,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun UrlRow(
    title: String,
    url: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val context = LocalContext.current
    Row(
        modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title.ifBlank { url },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                url,
                style = MaterialTheme.typography.bodySmall,
                color = SentinelMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { copyToClipboard(context, url) }) {
            Icon(Icons.Filled.ContentCopy, stringResource(R.string.copy_address))
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Close, stringResource(R.string.remove))
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun EmptyNote(text: String) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = SentinelMuted)
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

internal fun formatTime(ms: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
