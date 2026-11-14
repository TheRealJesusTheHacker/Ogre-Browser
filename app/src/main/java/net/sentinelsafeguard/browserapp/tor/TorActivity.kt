package net.sentinelsafeguard.browserapp.tor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SettingsStore
import net.sentinelsafeguard.browserapp.engine.AuthChallenge
import net.sentinelsafeguard.browserapp.engine.Downloads
import net.sentinelsafeguard.browserapp.engine.SessionHost
import net.sentinelsafeguard.browserapp.engine.TabHostEvent
import net.sentinelsafeguard.browserapp.tabs.NavTarget
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.ShieldCounts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.OmniboxIndicator
import net.sentinelsafeguard.browserapp.ui.SentinelOmnibox
import net.sentinelsafeguard.browserapp.ui.TorFailureLine
import net.sentinelsafeguard.browserapp.ui.rememberReducedMotion
import net.sentinelsafeguard.browserapp.ui.sentinelInsets
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme
import org.mozilla.geckoview.GeckoView
import org.torproject.jni.TorService
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors

// ---------------------------------------------------------------------------
// The Tor space. Runs in the SEPARATE :tor process
// (android:process=":tor") because GeckoView proxy prefs are
// runtime-global: the only way a Tor tab is proxied while normal
// tabs are not is a second runtime in a second process, pinned to
// the Tor SOCKS proxy before any session exists (TorRuntime).
//
// This activity NEVER touches BrowserRuntime. Its SessionHost is
// built with TorRuntime's provider/clearer and the live TorProxy.
//
// FAIL-CLOSED, live: a receiver watches TorService broadcasts
// while this space is open; if status leaves ON, all sessions
// close immediately, the failed state shows, and closing returns
// to the main process which re-reads the sync file.
// ---------------------------------------------------------------------------

class TorActivity : ComponentActivity() {

    private val tabsState = mutableStateOf<List<TabState>>(emptyList())
    private val selectedState = mutableStateOf<String?>(null)
    private val statusState = mutableStateOf(TorStatus.STARTING)
    private val errorState = mutableStateOf<String?>(null)

    /** 1.1.1: the concrete failed stage + captured error for the
     *  current FAILED state (TorFailure.kt) — set by whichever
     *  path failed FIRST; a later generic completion never
     *  overwrites an earlier concrete capture. */
    private val failureState = mutableStateOf<TorFailureDetail?>(null)

    /** Set when the owner taps "Tor connections" in this space:
     *  the main window opens the connections view on return (the
     *  control connection lives in the MAIN process — this
     *  process's binder casts cannot reach it). */
    @Volatile
    private var openConnectionsRequested = false
    private val authState = mutableStateOf<AuthChallenge?>(null)
    private val fullScreenState = mutableStateOf(false)
    private val shields = ShieldCounts()
    private val shieldsTick = mutableStateOf(0)

    @Volatile
    private var host: SessionHost? = null

    /** Tabs whose session has been created AND had its URL loaded
     *  in this space (crew-2 audit SB2-07): switching to a tab
     *  whose session exists only as a sync-file record must load
     *  its page on first display, exactly once. */
    private val loadedSessions =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    @Volatile
    private var destroyed = false

    @Volatile
    private var torPortUsed: Int = -1

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sentinel-tor-activity").apply { isDaemon = true }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_CLEAR_DATA) {
                // Clear Browsing Data ran in the main process
                // (SB2-03): close every session, wipe the Tor
                // context on THIS process's runtime (the only one
                // that can), drop the tab records, and leave.
                runOnUiThread {
                    host?.closeAllTabs()
                    TorRuntime.clearContext(SessionContexts.TOR_CONTEXT)
                    tabsState.value = emptyList()
                    selectedState.value = null
                    runCatching { File(filesDir, TorSyncFile.FILE_NAME).delete() }
                    runCatching { File(filesDir, TorSyncFile.PORT_FILE_NAME).delete() }
                    finish()
                }
                return
            }
            if (intent?.action != TorService.ACTION_STATUS) {
                if (intent?.action == TorService.ACTION_ERROR) {
                    // 1.1.1: the daemon's message rides under
                    // Intent.EXTRA_TEXT (bytecode-verified) — the
                    // 1.0.x receiver discarded it for a generic
                    // string. Capture it verbatim, stage
                    // SERVICE_START.
                    val daemonError = intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: intent.getStringExtra(TorService.EXTRA_STATUS)
                        ?: "Tor service reported an error with no message"
                    failClosed(
                        getString(R.string.tor_failed_generic),
                        TorFailureDetail(TorFailureStage.SERVICE_START, daemonError),
                    )
                }
                return
            }
            val status = intent.getStringExtra(TorService.EXTRA_STATUS) ?: return
            if (statusState.value == TorStatus.READY && status != TorService.STATUS_ON) {
                failClosed(
                    getString(R.string.tor_failed_proxy_lost),
                    TorFailureDetail(
                        TorFailureStage.SOCKS_PROBE,
                        "Tor status left ON while space was READY (now: $status)",
                    ),
                )
            } else if (status == TorService.STATUS_ON && statusState.value == TorStatus.STARTING) {
                // Runtime creation is the gate; broadcast alone
                // does not create sessions.
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 1.1.1 insets (WS2): edge-to-edge with Emerald Depth
        // bars in THIS process too — the owner's screenshot was
        // taken in this very space, status icons over the header.
        net.sentinelsafeguard.browserapp.ui.applySentinelSystemBars(this)
        Downloads.init(
            net.sentinelsafeguard.browserapp.data.DownloadsStore(
                JsonFile(File(filesDir, "downloads.json")),
            ),
        )
        val (tabs, selected) = TorSyncFile.read(this)
        tabsState.value = tabs
        selectedState.value = selected ?: tabs.lastOrNull()?.id
        if (tabsState.value.isEmpty()) {
            val tab = TabState(
                id = UUID.randomUUID().toString(),
                kind = TabKind.TOR,
                createdAtMs = System.currentTimeMillis(),
            )
            tabsState.value = listOf(tab)
            selectedState.value = tab.id
        }
        val socksPort = intent.getIntExtra(EXTRA_SOCKS_PORT, -1)

        val filter = IntentFilter().apply {
            addAction(TorService.ACTION_STATUS)
            addAction(TorService.ACTION_ERROR)
            addAction(ACTION_CLEAR_DATA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }

        setContent {
            SentinelTheme { TorSpace() }
        }

        io.execute {
            // Connecting state (crew-2 audit SB2-02): a port NUMBER
            // is never trusted on its own — not the intent extra,
            // not tor-port.txt (which a crashed Tor could leave
            // stale). A candidate port is used only after THIS
            // process independently probes it: a live TCP connect
            // to 127.0.0.1:<port> must succeed, and only then is
            // the runtime created with prefs pinned to that port.
            // If no candidate probes live within the deadline, the
            // space fails closed and nothing loads.
            val deadline = System.currentTimeMillis() + 90_000L
            var effectivePort = -1
            while (effectivePort <= 0 && System.currentTimeMillis() < deadline && !destroyed) {
                if (statusState.value == TorStatus.FAILED) break
                val candidates = linkedSetOf<Int>()
                if (socksPort > 0) candidates += socksPort
                runCatching {
                    File(filesDir, TorSyncFile.PORT_FILE_NAME).readText().trim().toInt()
                }.getOrNull()?.let { if (it > 0) candidates += it }
                for (candidate in candidates) {
                    if (probeSocks(candidate)) {
                        effectivePort = candidate
                        break
                    }
                }
                if (effectivePort <= 0) Thread.sleep(500L)
            }
            val runtime = if (effectivePort > 0) {
                TorRuntime.createBlocking(this, effectivePort)
            } else {
                null
            }
            runOnUiThread {
                if (runtime == null) {
                    // 1.1.1: stage-true failure, never the old
                    // conflated tor_failed_prefs for every cause.
                    // No live port after the full probe window is
                    // the SOCKS_PROBE stage (with what was tried);
                    // a created-then-failed runtime carries
                    // TorRuntime's own captured stage (PREFS or
                    // RUNTIME). If the receiver already failed
                    // this space with a concrete capture (e.g. the
                    // daemon's own error broadcast), THAT capture
                    // stands — first concrete failure wins.
                    val detail = when {
                        failureState.value != null -> failureState.value
                        effectivePort <= 0 -> TorFailureDetail(
                            TorFailureStage.SOCKS_PROBE,
                            "no live SOCKS listener on any candidate port " +
                                "within 90s (intent extra=$socksPort)",
                        )
                        else -> TorRuntime.lastFailure
                            ?: TorFailureDetail(
                                TorFailureStage.PREFS,
                                "runtime creation failed without a captured detail",
                            )
                    }
                    failureState.value = detail
                    statusState.value = TorStatus.FAILED
                    errorState.value = getString(R.string.tor_failed_prefs)
                } else {
                    torPortUsed = effectivePort
                    host = SessionHost(
                        appContext = applicationContext,
                        events = { event -> onHostEvent(event) },
                        historyRecorder = { _, _, _ -> /* Tor tabs never record history */ },
                        runtimeProvider = { TorRuntime.get()!! },
                        contextClearer = { contextId -> TorRuntime.clearContext(contextId) },
                        torProxyProvider = { TorRuntime.proxy },
                    )
                    statusState.value = TorStatus.READY
                    // Load the selected tab's page now that the
                    // proxied runtime exists.
                    selectedTab()?.let { tab -> ensureSessionLoaded(tab) }
                    startProbeLoop()
                }
            }
        }
    }

    /** Independent SOCKS liveness probe (SB2-02): a real TCP
     *  connect to the loopback port, 1.5 s cap. */
    private fun probeSocks(port: Int): Boolean {
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
                socket.isConnected
            }
        }.getOrDefault(false)
    }

    /** While this space is READY, re-probe the SOCKS port
     *  periodically (SB2-02/A4): if Tor died without a broadcast
     *  reaching this process, the probe notices and the space
     *  fails closed instead of showing dead sessions as live. */
    private fun startProbeLoop() {
        io.execute {
            while (!destroyed && statusState.value == TorStatus.READY) {
                Thread.sleep(10_000L)
                if (destroyed || statusState.value != TorStatus.READY) break
                val port = torPortUsed
                if (port > 0 && !probeSocks(port)) {
                    failClosed(
                        getString(R.string.tor_failed_proxy_lost),
                        TorFailureDetail(
                            TorFailureStage.SOCKS_PROBE,
                            "periodic probe to 127.0.0.1:$port failed while READY",
                        ),
                    )
                    break
                }
            }
        }
    }

    /** Creates the tab's session on this process's proxied host
     *  and loads its URL the first time only (SB2-07). */
    private fun ensureSessionLoaded(tab: TabState) {
        val h = host ?: return
        val session = runCatching { h.sessionFor(tab) }.getOrNull() ?: return
        if (loadedSessions.add(tab.id) && tab.url.isNotBlank()) {
            runCatching { session.loadUri(tab.url) }
        }
    }

    override fun onPause() {
        writeBack()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        runCatching { unregisterReceiver(receiver) }
        writeBack()
        super.onDestroy()
    }

    private fun writeBack() {
        TorSyncFile.write(this, tabsState.value, selectedState.value)
        setResult(
            RESULT_OK,
            Intent().putExtra(EXTRA_OPEN_CONNECTIONS, openConnectionsRequested),
        )
    }

    /** "Tor connections" tapped in this space: hand back to the
     *  main window, which owns the control connection and opens
     *  the connections view. Tor itself keeps running — leaving
     *  this space never stopped it (the stop rules live in the
     *  main process tray/Settings). */
    private fun openConnections() {
        openConnectionsRequested = true
        writeBack()
        finish()
    }

    private fun selectedTab(): TabState? =
        tabsState.value.firstOrNull { it.id == selectedState.value }

    private fun failClosed(reason: String) = failClosed(reason, null)

    /** Fail closed WITH the stage + captured error (1.1.1). The
     *  FIRST concrete capture wins: a path that already recorded
     *  its detail is never overwritten by a later, less-informed
     *  failure (the 1.0.x io-block completion did exactly that
     *  overwrite, which is part of why the device failure was
     *  unreadable). */
    private fun failClosed(reason: String, detail: TorFailureDetail?) {
        runOnUiThread {
            host?.closeAllTabs()
            if (statusState.value != TorStatus.FAILED || failureState.value == null) {
                failureState.value = detail ?: failureState.value
            }
            statusState.value = TorStatus.FAILED
            errorState.value = reason
        }
    }

    private fun updateTab(id: String, transform: (TabState) -> TabState) {
        tabsState.value = tabsState.value.map { if (it.id == id) transform(it) else it }
    }

    private fun onHostEvent(event: TabHostEvent) {
        when (event) {
            is TabHostEvent.LocationChanged -> updateTab(event.tabId) { it.copy(url = event.url) }
            is TabHostEvent.TitleChanged -> updateTab(event.tabId) { it.copy(title = event.title) }
            is TabHostEvent.ProgressChanged -> updateTab(event.tabId) { it.copy(progress = event.progress) }
            is TabHostEvent.LoadStarted -> {
                shields.reset(event.tabId)
                updateTab(event.tabId) { it.copy(url = event.url, loading = true, progress = 0) }
            }
            is TabHostEvent.LoadStopped -> updateTab(event.tabId) { it.copy(loading = false, progress = 100) }
            is TabHostEvent.BackForwardChanged -> updateTab(event.tabId) {
                it.copy(canGoBack = event.canGoBack, canGoForward = event.canGoForward)
            }
            is TabHostEvent.ContentBlocked -> {
                shields.onBlocked(event.tabId, event.antiTrackingCategory)
                shieldsTick.value++
            }
            is TabHostEvent.LoadError -> updateTab(event.tabId) { it.copy(loading = false) }
            is TabHostEvent.NewTabRequested -> {
                val tab = TabState(
                    id = UUID.randomUUID().toString(),
                    kind = TabKind.TOR,
                    url = event.url,
                    createdAtMs = System.currentTimeMillis(),
                )
                tabsState.value = tabsState.value + tab
                selectedState.value = tab.id
                ensureSessionLoaded(tab)
            }
            is TabHostEvent.CloseRequested -> closeTab(event.tabId)
            is TabHostEvent.FullScreenChanged -> {
                fullScreenState.value = event.fullScreen
                applyFullScreen(event.fullScreen)
            }
            is TabHostEvent.AuthRequested -> authState.value = event.challenge
            // Media events (1.1.0): background playback and its
            // foreground service are a MAIN-process surface in
            // this release (the service, its media session and
            // the focus contract all live there). Tor space does
            // not consume them; while Tor is up, the Tor keeper's
            // own foreground service already holds the app at
            // foreground-service importance. Recorded in
            // PROGRAM-RECORD.md (1.1.0 gaps).
            is TabHostEvent.MediaActivated -> Unit
            is TabHostEvent.MediaDeactivated -> Unit
            is TabHostEvent.MediaPlayback -> Unit
            is TabHostEvent.MediaMetadataChanged -> Unit
            is TabHostEvent.MediaFeaturesChanged -> Unit
            is TabHostEvent.MediaPositionChanged -> Unit
        }
    }

    private fun applyFullScreen(fullScreen: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (fullScreen) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun load(tab: TabState, url: String) {
        if (statusState.value != TorStatus.READY) return
        val h = host ?: return
        loadedSessions.add(tab.id)
        runCatching { h.sessionFor(tab).loadUri(url) }
    }

    private fun submit(raw: String) {
        val tab = selectedTab() ?: return
        val template = SettingsStore(JsonFile(File(filesDir, "settings.json"))).searchEngine.template
        when (val target = UrlLogic.resolveInput(raw, template)) {
            is NavTarget.Url -> load(tab, target.url)
            is NavTarget.Search -> load(tab, UrlLogic.searchUrl(template, target.query))
            NavTarget.None -> Unit
        }
    }

    private fun newTab() {
        val tab = TabState(
            id = UUID.randomUUID().toString(),
            kind = TabKind.TOR,
            createdAtMs = System.currentTimeMillis(),
        )
        tabsState.value = tabsState.value + tab
        selectedState.value = tab.id
    }

    private fun closeTab(id: String) {
        val wasLast = tabsState.value.size == 1
        host?.closeTab(id)
        loadedSessions.remove(id)
        shields.forgetTab(id)
        tabsState.value = tabsState.value.filter { it.id != id }
        if (selectedState.value == id) {
            selectedState.value = tabsState.value.lastOrNull()?.id
        }
        if (wasLast) {
            // Last Tor tab: the shared Tor context is wiped.
            TorRuntime.clearContext(SessionContexts.TOR_CONTEXT)
        }
        if (tabsState.value.isEmpty()) {
            writeBack()
            finish()
        }
    }

    private fun closeSpace() {
        host?.closeAllTabs()
        writeBack()
        finish()
    }

    @Composable
    private fun TorSpace() {
        val reduced = rememberReducedMotion()
        val tabs = tabsState.value
        val selected = tabs.firstOrNull { it.id == selectedState.value }
        val status = statusState.value
        var shieldsOpen by remember { mutableStateOf(false) }
        @Suppress("UNUSED_VARIABLE") val tick = shieldsTick.value

        BackHandler(enabled = selected?.canGoBack == true) {
            selected?.let { host?.peekSession(it.id)?.goBack() }
        }

        // 1.2.1 layout fix (device-convicted): this space never
        // established a content color. MaterialTheme alone does
        // NOT provide LocalContentColor — a Surface or an
        // explicit provider does — and no ancestor here did, so
        // every default-colored text/icon in the space (header
        // title, tab labels, the FAILED/connecting titles, the
        // close and new-tab icons) rendered Color.Black on the
        // near-black Emerald Depth grounds. In the owner's
        // 1.2.0 screenshot they are dark smears — the header
        // reads as clipped and broken, titles invisible. The
        // main window avoids the trap only because its call
        // sites color their text explicitly. Pin the content
        // color to onBackground for the whole space, once, here.
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
        ) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .sentinelInsets(),
        ) {
            if (!fullScreenState.value) {
                // Header: Tor status chip + honest Tor note + close.
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(SentinelContainer)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            stringResource(
                                when (status) {
                                    TorStatus.READY -> R.string.tor_status_connected
                                    TorStatus.STARTING -> R.string.tor_status_connecting
                                    TorStatus.FAILED -> R.string.tor_status_failed
                                    TorStatus.STOPPING -> R.string.tor_status_stopping
                                    TorStatus.OFF -> R.string.tor_status_off
                                },
                            ),
                            color = if (status == TorStatus.READY) SentinelGreen else SentinelAmber,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.tor_space_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.tor_honest_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { closeSpace() }) {
                        Icon(Icons.Filled.Close, stringResource(R.string.tor_close_space))
                    }
                }
                // Tab strip.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { tab ->
                        Row(
                            Modifier.clip(RoundedCornerShape(10.dp))
                                .background(if (tab.id == selectedState.value) SentinelContainer else SentinelSurfaceVariant)
                                .clickable { selectedState.value = tab.id }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tab.title.ifBlank { UrlLogic.hostOf(tab.url).ifBlank { stringResource(R.string.tab_untitled) } },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.width(90.dp),
                            )
                            IconButton(onClick = { closeTab(tab.id) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.Close, stringResource(R.string.tray_close_tab), modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    IconButton(onClick = { newTab() }) {
                        Icon(Icons.Filled.Add, stringResource(R.string.tor_new_tab))
                    }
                }
                // Address bar.
                if (selected != null) {
                    TorAddressBar(
                        tab = selected,
                        shieldsTotal = shields.totalFor(selected.id),
                        reduced = reduced,
                        onShields = { shieldsOpen = true },
                        onSubmit = { submit(it) },
                        onBack = { host?.peekSession(selected.id)?.goBack() },
                        onForward = { host?.peekSession(selected.id)?.goForward() },
                        onReloadOrStop = {
                            val s = host?.peekSession(selected.id)
                            if (selected.loading) s?.stop() else s?.reload()
                        },
                    )
                }
                if (selected?.loading == true) {
                    LinearProgressIndicator(
                        progress = { (selected.progress.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = SentinelGreen,
                        trackColor = SentinelContainer,
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    status == TorStatus.FAILED -> Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Filled.Warning, null, tint = SentinelAmber, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.tor_status_failed), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            errorState.value ?: stringResource(R.string.tor_failed_generic),
                            color = SentinelMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        // 1.1.1: the concrete stage + captured
                        // error under the generic headline.
                        failureState.value?.let { detail ->
                            Spacer(Modifier.height(8.dp))
                            TorFailureLine(detail)
                        }
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = { openConnections() }) {
                            Text(stringResource(R.string.tor_connections_title))
                        }
                        TextButton(onClick = { closeSpace() }) {
                            Text(stringResource(R.string.tor_close_space))
                        }
                    }
                    status != TorStatus.READY -> Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(stringResource(R.string.tor_status_connecting), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.tor_connecting_body), color = SentinelMuted)
                    }
                    selected == null || selected.url.isBlank() -> Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(Icons.Filled.Lock, null, tint = SentinelGreen, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.tor_space_title), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.tor_home_note), color = SentinelMuted)
                        Spacer(Modifier.height(16.dp))
                        // 1.1.1 (WS3): the connections view
                        // lives in the main process (it owns the
                        // control connection) — this hands back
                        // with the request flag set.
                        TextButton(onClick = { openConnections() }) {
                            Text(stringResource(R.string.tor_connections_title))
                        }
                    }
                    else -> TorEngineSurface(tabId = selected.id)
                }
            }
        }
        }

        if (shieldsOpen && selected != null) {
            val ublock by TorRuntime.installer.state.collectAsState()
            AlertDialog(
                onDismissRequest = { shieldsOpen = false },
                title = { Text(stringResource(R.string.shields_title)) },
                text = {
                    Column {
                        Text(stringResource(R.string.shields_blocked_label))
                        Text(
                            stringResource(R.string.shields_blocked_total, shields.totalFor(selected.id)),
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.tor_shields_note) + " " +
                                stringResource(
                                    when (ublock) {
                                        net.sentinelsafeguard.browserapp.engine.ExtensionState.READY -> R.string.shields_ublock_ready
                                        net.sentinelsafeguard.browserapp.engine.ExtensionState.LOADING -> R.string.shields_ublock_loading
                                        net.sentinelsafeguard.browserapp.engine.ExtensionState.FAILED -> R.string.shields_ublock_failed
                                        net.sentinelsafeguard.browserapp.engine.ExtensionState.UNKNOWN -> R.string.shields_ublock_unknown
                                    },
                                ),
                            color = SentinelMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { shieldsOpen = false }) { Text(stringResource(R.string.done)) }
                },
            )
        }

        authState.value?.let { challenge ->
            TorAuthDialog(
                challenge = challenge,
                onAnswer = { user, pass ->
                    authState.value = null
                    host?.respondToAuth(challenge.tabId, user, pass)
                },
            )
        }
        LaunchedEffect(fullScreenState.value) { /* chrome visibility is state-driven above */ }
    }

    @Composable
    private fun TorEngineSurface(tabId: String) {
        val geckoView = remember { GeckoView(this@TorActivity) }
        DisposableEffect(tabId, statusState.value) {
            val tab = tabsState.value.firstOrNull { it.id == tabId }
            val session = if (tab != null && statusState.value == TorStatus.READY) {
                // First display of a restored tab loads its page
                // (SB2-07); later displays reuse the live session.
                ensureSessionLoaded(tab)
                host?.peekSession(tabId)
            } else {
                null
            }
            if (session != null && geckoView.session !== session) {
                geckoView.setSession(session)
            }
            onDispose {
                if (session != null && geckoView.session == session) geckoView.releaseSession()
            }
        }
        AndroidView(factory = { geckoView }, modifier = Modifier.fillMaxSize())
    }

    @Composable
    private fun TorAddressBar(
        tab: TabState,
        shieldsTotal: Int,
        reduced: Boolean,
        onShields: () -> Unit,
        onSubmit: (String) -> Unit,
        onBack: () -> Unit,
        onForward: () -> Unit,
        onReloadOrStop: () -> Unit,
    ) {
        var addressText by remember(tab.id) { mutableStateOf(tab.url) }
        var editing by remember { mutableStateOf(false) }
        LaunchedEffect(tab.url, editing) { if (!editing) addressText = tab.url }
        val isHttp = UrlLogic.classify(tab.url) == net.sentinelsafeguard.browserapp.tabs.SchemeClass.INSECURE
        Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
            // 1.0.1 chrome: the same SentinelOmnibox pill as the
            // main bar. The 1.0.0 Tor bar repeated the starved-
            // field shape (back + forward + a TOR chip + field +
            // shield); the TOR state now lives INSIDE the pill's
            // leading edge, where it also stays the shields entry.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = tab.canGoBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
                IconButton(onClick = onForward, enabled = tab.canGoForward) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.forward))
                }
                SentinelOmnibox(
                    text = if (editing) addressText else addressText.removePrefix("https://"),
                    onTextChange = { editing = true; addressText = it },
                    onSubmit = { onSubmit(addressText); editing = false },
                    indicator = OmniboxIndicator.TOR,
                    indicatorContentDescription = stringResource(R.string.tor_indicator),
                    onIndicatorClick = onShields,
                    trailing = ChromeLogic.trailingFor(
                        loading = tab.loading,
                        hasPage = true,
                        alwaysShow = true,
                    ),
                    onTrailingClick = onReloadOrStop,
                    hint = stringResource(R.string.address_hint),
                    reduced = reduced,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                IconButton(onClick = onShields) {
                    BadgedBox(badge = {
                        if (shieldsTotal > 0) {
                            Badge(containerColor = SentinelGreen) { Text(shieldsTotal.toString()) }
                        }
                    }) {
                        Icon(Icons.Filled.Shield, stringResource(R.string.shields_title))
                    }
                }
            }
            if (isHttp) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Warning, null, tint = SentinelAmber, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.tor_http_note), style = MaterialTheme.typography.bodySmall, color = SentinelMuted)
                }
            }
        }
    }

    @Composable
    private fun TorAuthDialog(
        challenge: AuthChallenge,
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

    companion object {
        const val EXTRA_SOCKS_PORT = "net.sentinelsafeguard.ogrebrowser.TOR_SOCKS_PORT"

        /** Result extra (1.1.1): true when the owner left this
         *  space via "Tor connections" and the main window should
         *  open the connections view on return. */
        const val EXTRA_OPEN_CONNECTIONS =
            "net.sentinelsafeguard.ogrebrowser.OPEN_CONNECTIONS"

        /** Broadcast the main process sends when Clear Browsing
         *  Data runs (SB2-03): an open Tor space closes. Sent with
         *  the package set, to this app only; the receiver is
         *  registered RECEIVER_NOT_EXPORTED. */
        const val ACTION_CLEAR_DATA = "net.sentinelsafeguard.ogrebrowser.action.CLEAR_DATA"
    }
}
