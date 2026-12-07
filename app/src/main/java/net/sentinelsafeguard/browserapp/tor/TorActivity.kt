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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.RecommendedLinks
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
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSectionLabel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.FavoritesTab
import net.sentinelsafeguard.browserapp.ui.FavoritesTabRow
import net.sentinelsafeguard.browserapp.ui.OmniboxIndicator
import net.sentinelsafeguard.browserapp.ui.ShieldFace
import net.sentinelsafeguard.browserapp.ui.ToolbarDestination
import net.sentinelsafeguard.browserapp.ui.TorToolbarAction
import net.sentinelsafeguard.browserapp.ui.recommendedTitleRes
import net.sentinelsafeguard.browserapp.ui.SentinelOmnibox
import net.sentinelsafeguard.browserapp.ui.TorFailureLine
import net.sentinelsafeguard.browserapp.ui.rememberReducedMotion
import net.sentinelsafeguard.browserapp.ui.sentinelInsets
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme
import org.mozilla.geckoview.GeckoView
import org.torproject.jni.TorService
import java.io.File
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
//
// RECOVERY (1.3.3): when TorRuntime's ladder proves this
// process's Gecko engine dead (terminal GeckoThread state), the
// space does not show a failure card — it recycles: writeBack,
// relaunch itself with the recovery chain extras, finish, and
// kill its own process, so the relaunched instance is created
// in a fresh :tor process (see performRecycle). One recycle per
// chain; a second death lands on the normal failure card with
// both processes' evidence in the detail.
//
// CONFIGURATION MATRIX (1.3.4): the 1.3.3 ladder executed
// fully on the owner's device and BOTH processes died at the
// identical native-startup point with the profile ABSENT —
// the startup configuration itself is the defect (see
// TorEngineVariantMatrix). This activity now also carries the
// chain's AttemptPlan across recycles: each relaunched
// instance runs the plan's current variant (V1 mkdirs +
// -profile / V2 no -profile argument / V3 minimal settings in
// search mode; the persisted winner's post-wipe retry in
// winner mode), exactly one create per process, until a
// variant reaches RUNNING or the plan is exhausted and the
// failure card carries the whole matrix's evidence.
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

    /** 1.3.5: the toolbar hand-offs — set when the owner taps
     *  Settings or About in this space's 3-dot menu; the main
     *  window opens that sub-screen on return (both screens
     *  live in the MAIN process, exactly like the connections
     *  view above). */
    @Volatile
    private var openSettingsRequested = false

    @Volatile
    private var openAboutRequested = false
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

    /** 1.3.3: this instance's recovery chain (TorEngineRecovery).
     *  Read from the relaunch extras when a previous :tor process
     *  recycled into this one; a fresh chain (new UUID, zero
     *  recycles spent) otherwise. Set in onCreate before the
     *  setup sequence runs. */
    private var recoveryChain: RecoveryChain = RecoveryChain("", 0)

    /** 1.3.3: the previous process's terminal evidence, carried
     *  over a recycle in EXTRA_RECOVERY_EVIDENCE. Appended to
     *  this process's failure detail when this process also
     *  fails, so one card tells both processes' story. */
    private var previousRecoveryEvidence: String = ""

    /** 1.3.4: this instance's startup-configuration plan
     *  (TorEngineVariantMatrix): which variant this process
     *  attempts and what a terminal verdict advances to. Read
     *  from the relaunch extras when a previous :tor process
     *  recycled into this one; built fresh from the persisted
     *  configuration (TorRuntime.readEngineConfig) otherwise.
     *  Set in onCreate before the setup sequence runs. The
     *  default is the canonical search — it is replaced in
     *  onCreate before any use. */
    private var attemptPlan: AttemptPlan =
        TorEngineVariantMatrix.planFor(PersistedEngineConfig.EMPTY)

    /** 1.3.3: recycle latch — a TorActivity instance attempts
     *  the process recycle AT MOST once, whatever path asks. */
    @Volatile
    private var recycleAttempted = false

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
        // 1.3.3: the recovery chain for this Tor open — the
        // relaunch extras when a dead engine's process recycled
        // into this instance, a fresh chain otherwise.
        recoveryChain = RecoveryChain(
            chainId = intent.getStringExtra(EXTRA_CHAIN_ID)?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString(),
            recyclesUsed = intent.getIntExtra(EXTRA_RECYCLES_USED, 0).coerceAtLeast(0),
        )
        previousRecoveryEvidence = intent.getStringExtra(EXTRA_RECOVERY_EVIDENCE) ?: ""
        // 1.3.4: the startup-configuration plan for this Tor
        // open — the relaunch extras when a dead engine's
        // process recycled into this instance (the matrix's
        // verdict chose the next plan), a fresh plan from the
        // persisted configuration otherwise. A garbled extras
        // plan restores as null and falls back to the fresh
        // plan: a corrupt plan must never wedge Tor shut.
        attemptPlan = AttemptPlan.restore(
            idsCsv = intent.getStringExtra(EXTRA_VARIANT_PLAN),
            index = intent.getIntExtra(EXTRA_VARIANT_INDEX, -1),
            fromWinner = intent.getBooleanExtra(EXTRA_PLAN_FROM_WINNER, false),
            corpseCleared = intent.getBooleanExtra(EXTRA_CORPSE_CLEARED, false),
        ) ?: TorEngineVariantMatrix.planFor(TorRuntime.readEngineConfig(this))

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
            // process independently probes it: a live SOCKS5
            // handshake with 127.0.0.1:<port> must succeed (the
            // shared SocksProbe — 1.3.1/F-01; a bare TCP connect
            // proved only that something was listening), and only
            // then is the runtime created with prefs pinned to
            // that port.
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
            val outcome = if (effectivePort > 0) {
                TorRuntime.createBlocking(this, effectivePort, recoveryChain, attemptPlan)
            } else {
                null
            }
            runOnUiThread {
                if (outcome is TorRuntime.CreateOutcome.Recycle) {
                    // 1.3.3: the ladder proved this process's
                    // engine dead and executed its side (forensics
                    // captured, profile wiped if ordered, statics
                    // cleared). No failure card — relaunch in a
                    // fresh process instead (performRecycle).
                    performRecycle(outcome, effectivePort, socksPort)
                } else if (outcome !is TorRuntime.CreateOutcome.Ready) {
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
                    val baseDetail = when {
                        failureState.value != null -> failureState.value
                        effectivePort <= 0 -> TorFailureDetail(
                            TorFailureStage.SOCKS_PROBE,
                            "no live SOCKS listener on any candidate port " +
                                "within 90s (intent extra=$socksPort)",
                        )
                        // 1.3.3: the createBlocking outcome carries
                        // its own stage-true detail (the ladder's
                        // evidence trail rides inside its error);
                        // lastFailure remains the fallback.
                        outcome is TorRuntime.CreateOutcome.Failed -> outcome.detail
                        else -> TorRuntime.lastFailure
                            ?: TorFailureDetail(
                                TorFailureStage.PREFS,
                                "runtime creation failed without a captured detail",
                            )
                    }
                    // 1.3.3: after a recycle, the previous
                    // process's evidence rides this card too —
                    // appended to the rendered detail, so the one
                    // screenshot shows why the first engine died
                    // AND why the recycled one failed.
                    val detail = if (
                        previousRecoveryEvidence.isNotBlank() && baseDetail != null &&
                        !baseDetail.error.contains(previousRecoveryEvidence)
                    ) {
                        baseDetail.copy(
                            error = baseDetail.error +
                                "\nPrevious process evidence: $previousRecoveryEvidence",
                        )
                    } else {
                        baseDetail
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

    /** Independent SOCKS liveness probe (SB2-02): the shared
     *  SOCKS5 handshake probe (SocksProbe — greet 05 01 00,
     *  require the exact 05 00 reply), 1.5 s cap. Since 1.3.1
     *  (audit F-01) this is the same probe the main process
     *  runs: a bare TCP connect is not evidence of Tor. */
    private fun probeSocks(port: Int): Boolean = SocksProbe.probe(port)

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
            Intent()
                .putExtra(EXTRA_OPEN_CONNECTIONS, openConnectionsRequested)
                .putExtra(EXTRA_OPEN_SETTINGS, openSettingsRequested)
                .putExtra(EXTRA_OPEN_ABOUT, openAboutRequested),
        )
    }

    /** 1.3.3: performs the recovery ladder's process recycle.
     *  The engine in THIS :tor process is proven dead and can
     *  never restart here (one-shot GeckoThread), so the space
     *  relaunches itself and then kills its own process; Android
     *  recreates the relaunched activity in a FRESH :tor process
     *  whose GeckoThread is INITIAL again, carrying the same
     *  chain (one recycle now spent) and this process's evidence.
     *
     *  Exact sequence: latch (at most one recycle attempt per
     *  instance) -> writeBack() (tabs sync file + result, exactly
     *  as a normal leave) -> startActivity(relaunch intent:
     *  effective SOCKS port, chain id, recyclesUsed + 1, evidence,
     *  FLAG_ACTIVITY_NEW_TASK) -> finish() -> killProcess(myPid).
     *  Skipped entirely when this instance is destroyed or
     *  already finishing. Runs on the UI thread (called from the
     *  setup completion's runOnUiThread). */
    private fun performRecycle(
        outcome: TorRuntime.CreateOutcome.Recycle,
        effectivePort: Int,
        originalSocksPort: Int,
    ) {
        if (recycleAttempted || destroyed || isFinishing) return
        recycleAttempted = true
        writeBack()
        val nextChain = recoveryChain.withRecycleSpent()
        val relaunch = Intent(this, TorActivity::class.java).apply {
            putExtra(
                EXTRA_SOCKS_PORT,
                if (effectivePort > 0) effectivePort else originalSocksPort,
            )
            putExtra(EXTRA_CHAIN_ID, nextChain.chainId)
            putExtra(EXTRA_RECYCLES_USED, nextChain.recyclesUsed)
            putExtra(EXTRA_RECOVERY_EVIDENCE, outcome.detail.error)
            // 1.3.4: the matrix's next plan rides along — the
            // relaunched process runs exactly the variant the
            // verdict advanced to (or the same plan after a
            // corpse clearing).
            putExtra(EXTRA_VARIANT_PLAN, outcome.nextPlan.encodeIds())
            putExtra(EXTRA_VARIANT_INDEX, outcome.nextPlan.index)
            putExtra(EXTRA_PLAN_FROM_WINNER, outcome.nextPlan.fromWinner)
            putExtra(EXTRA_CORPSE_CLEARED, outcome.nextPlan.corpseCleared)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(relaunch)
        finish()
        android.os.Process.killProcess(android.os.Process.myPid())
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

    /** 1.3.5: Settings / About tapped in this space's toolbar:
     *  the same hand-back as "Tor connections" — those screens
     *  live in the main process, so the request flag rides the
     *  result and the main window opens the screen on return.
     *  Tor keeps running. FAVORITES never reaches here:
     *  ChromeLogic.torActionFor keeps it in this space so a tap
     *  loads through Tor. */
    private fun openInMain(destination: ToolbarDestination) {
        when (ChromeLogic.torActionFor(destination)) {
            TorToolbarAction.OPEN_SETTINGS_IN_MAIN -> openSettingsRequested = true
            TorToolbarAction.OPEN_ABOUT_IN_MAIN -> openAboutRequested = true
            TorToolbarAction.OPEN_FAVORITES_IN_SPACE -> return
        }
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
            // F-05 follow-through (1.3.1 finisher): before the
            // F-05 fix, closing the sessions here also wiped the
            // shared Tor context as a side effect of SessionHost's
            // per-tab wipe. The host no longer wipes the shared
            // context on any single close (that was the defect),
            // so the fail-closed wipe is explicit here — Tor
            // death discards Tor site data, exactly as the
            // CLEAR_DATA path above does explicitly.
            TorRuntime.clearContext(SessionContexts.TOR_CONTEXT)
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
            // This explicit wipe OWNS the Tor context's
            // wipe-on-close (1.3.1, audit F-05): SessionHost no
            // longer wipes the shared context on ANY Tor tab
            // close (SessionContexts.wipeContextOnClose is
            // per-tab contexts only), so closing one of several
            // Tor tabs keeps the survivors' site data, and this
            // last-tab wipe is the one the documented rule and
            // the Settings copy promise.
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

        // 1.3.5: the toolbar's destinations in this space
        // (ChromeLogic.torActionFor pins the split): Favorites
        // opens the in-space read-only list below; Settings and
        // About hand back to the main window.
        var favoritesOpen by remember { mutableStateOf(false) }
        var favorites by remember { mutableStateOf<List<Bookmark>>(emptyList()) }
        val onToolbarDestination: (ToolbarDestination) -> Unit = { destination ->
            when (ChromeLogic.torActionFor(destination)) {
                TorToolbarAction.OPEN_FAVORITES_IN_SPACE -> {
                    // The same bookmarks.json the main process
                    // owns, read fresh at open time and READ-ONLY
                    // here: favorites are created only from
                    // normal tabs, and this space never writes
                    // the file — navigation only.
                    favorites = runCatching {
                        BookmarksStore(JsonFile(File(filesDir, "bookmarks.json"))).all
                    }.getOrDefault(emptyList())
                    favoritesOpen = true
                }
                TorToolbarAction.OPEN_SETTINGS_IN_MAIN,
                TorToolbarAction.OPEN_ABOUT_IN_MAIN,
                -> openInMain(destination)
            }
        }

        BackHandler(enabled = selected?.canGoBack == true) {
            selected?.let { host?.peekSession(it.id)?.goBack() }
        }
        BackHandler(enabled = favoritesOpen) { favoritesOpen = false }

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
                            style = SentinelSectionLabel,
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
                        onFavorites = {
                            onToolbarDestination(ChromeLogic.StarDestination)
                        },
                        onDestination = onToolbarDestination,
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
                    // 1.3.5: the in-space favorites list. Below
                    // FAILED in precedence — a Tor failure always
                    // outranks it — and a tap loads in the
                    // selected Tor tab via load(), which itself
                    // refuses until READY, so an early tap is a
                    // no-op, never a clearnet load.
                    favoritesOpen -> TorFavoritesList(
                        favorites = favorites,
                        onBack = { favoritesOpen = false },
                        onOpen = { url ->
                            favoritesOpen = false
                            selected?.let { load(it, url) }
                        },
                    )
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
                        // F-07 (1.3.1): the -profile fallback is
                        // surfaced, not silent — this dialog is
                        // the Tor space's diagnostics surface (it
                        // already reports the live extension
                        // state), so the profile fact rides it,
                        // shown only once a runtime exists
                        // (READY) and only when the fallback was
                        // actually taken.
                        if (status == TorStatus.READY && !TorRuntime.profileArgumentUsed) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.tor_profile_fallback_note),
                                color = SentinelMuted,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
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

    /** 1.3.5: the favorites list INSIDE Tor space — read-only
     *  rows mirroring the main window's list (title, address,
     *  folder), with no copy/remove/import controls: favorites
     *  are managed from normal tabs only, and this surface is
     *  navigation only. A tap hands the URL to [load] on the
     *  selected Tor tab, so it travels through Tor.
     *  1.3.6: the same two tabs as the main window's Favorites
     *  screen (the shared FavoritesTabRow) — YOURS above, and
     *  RECOMMENDED carrying the bundled Sentinel links; a tap
     *  on a recommendation takes the same [load] path, so it
     *  opens through Tor like everything else in the space. */
    @Composable
    private fun TorFavoritesList(
        favorites: List<Bookmark>,
        onBack: () -> Unit,
        onOpen: (String) -> Unit,
    ) {
        var tab by remember { mutableStateOf(FavoritesTab.YOURS) }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        stringResource(R.string.back),
                    )
                }
                Text(
                    stringResource(R.string.bookmarks_title),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            HorizontalDivider()
            FavoritesTabRow(selected = tab, onSelect = { tab = it })
            if (tab == FavoritesTab.RECOMMENDED) {
                Text(
                    stringResource(R.string.favorites_recommended_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelMuted,
                    modifier = Modifier.padding(12.dp),
                )
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    items(RecommendedLinks.All) { link ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onOpen(link.url) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(recommendedTitleRes(link.key)),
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
                        HorizontalDivider()
                    }
                }
            } else if (favorites.isEmpty()) {
                Text(
                    stringResource(R.string.bookmarks_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                    modifier = Modifier.padding(24.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
                    items(favorites) { favorite ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onOpen(favorite.url) }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    favorite.title.ifBlank { favorite.url },
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    favorite.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SentinelMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (favorite.folder.isNotBlank()) {
                                    Text(
                                        stringResource(
                                            R.string.favorites_in_folder,
                                            favorite.folder,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SentinelMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    @Composable
    private fun TorAddressBar(
        tab: TabState,
        shieldsTotal: Int,
        reduced: Boolean,
        onShields: () -> Unit,
        onFavorites: () -> Unit,
        onDestination: (ToolbarDestination) -> Unit,
        onSubmit: (String) -> Unit,
        onBack: () -> Unit,
        onForward: () -> Unit,
        onReloadOrStop: () -> Unit,
    ) {
        var addressText by remember(tab.id) { mutableStateOf(tab.url) }
        var editing by remember { mutableStateOf(false) }
        var menuOpen by remember { mutableStateOf(false) }
        LaunchedEffect(tab.url, editing) { if (!editing) addressText = tab.url }
        // F-09 (1.3.1): the HTTP warning is onion-aware — the
        // pure TorHttpWarning decision. Clearnet http:// through
        // Tor keeps the "not encrypted end to end" warning
        // verbatim; http://*.onion gets the onion note instead
        // (onion transport is encrypted end to end by the
        // protocol itself, so the old claim was false there).
        val httpWarning = TorHttpWarning.forUrl(tab.url)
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
                        // 1.3.6 (owner design correction):
                        // the same emerald shield as the main
                        // toolbar — OUTLINE at rest, SOLID once
                        // active on this tab (the badge's own
                        // condition; ChromeLogic.shieldFaceFor).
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
                // 1.3.5 (owner order): the same toolbar as the
                // main window — Favorites' own star button beside
                // the shield, and the 3-dot menu carrying
                // Favorites / Settings / About.
                IconButton(onClick = onFavorites) {
                    Icon(Icons.Filled.Star, stringResource(R.string.menu_bookmarks))
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        // 1.3.6 (owner design correction): the
                        // 3-dot overflow button renders emerald,
                        // matching the main toolbar.
                        Icon(
                            Icons.Filled.MoreVert,
                            stringResource(R.string.menu),
                            tint = ChromeLogic.ToolbarIconTint,
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        ChromeLogic.OverflowDestinations.forEach { destination ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            when (destination) {
                                                ToolbarDestination.FAVORITES ->
                                                    R.string.menu_bookmarks
                                                ToolbarDestination.SETTINGS ->
                                                    R.string.menu_settings
                                                ToolbarDestination.ABOUT ->
                                                    R.string.menu_about
                                            },
                                        ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        when (destination) {
                                            ToolbarDestination.FAVORITES ->
                                                Icons.Filled.Star
                                            ToolbarDestination.SETTINGS ->
                                                Icons.Filled.Settings
                                            ToolbarDestination.ABOUT ->
                                                Icons.Filled.Info
                                        },
                                        null,
                                    )
                                },
                                onClick = {
                                    menuOpen = false
                                    onDestination(destination)
                                },
                            )
                        }
                    }
                }
            }
            if (httpWarning != TorHttpWarning.Warning.NONE) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Warning, null, tint = SentinelAmber, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            when (httpWarning) {
                                TorHttpWarning.Warning.ONION_TRANSPORT_ENCRYPTED ->
                                    R.string.tor_onion_note
                                else -> R.string.tor_http_note
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelMuted,
                    )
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

        /** 1.3.3 recovery-ladder extras, set only on the recycle
         *  relaunch (performRecycle): the chain this Tor open
         *  belongs to, how many recycles it has already spent,
         *  and the previous process's terminal evidence text. */
        const val EXTRA_CHAIN_ID = "net.sentinelsafeguard.ogrebrowser.TOR_CHAIN_ID"
        const val EXTRA_RECYCLES_USED = "net.sentinelsafeguard.ogrebrowser.TOR_RECYCLES_USED"
        const val EXTRA_RECOVERY_EVIDENCE =
            "net.sentinelsafeguard.ogrebrowser.TOR_RECOVERY_EVIDENCE"

        /** 1.3.4 configuration-matrix extras, set only on the
         *  recycle relaunch (performRecycle): the AttemptPlan
         *  the relaunched process must run — its variant order
         *  (comma-joined EngineVariant ids), the index it
         *  attempts, whether the plan is a persisted winner's
         *  ladder shape, and whether the chain has already
         *  spent its corpse-clearing recycle. */
        const val EXTRA_VARIANT_PLAN = "net.sentinelsafeguard.ogrebrowser.TOR_VARIANT_PLAN"
        const val EXTRA_VARIANT_INDEX = "net.sentinelsafeguard.ogrebrowser.TOR_VARIANT_INDEX"
        const val EXTRA_PLAN_FROM_WINNER =
            "net.sentinelsafeguard.ogrebrowser.TOR_PLAN_FROM_WINNER"
        const val EXTRA_CORPSE_CLEARED =
            "net.sentinelsafeguard.ogrebrowser.TOR_CORPSE_CLEARED"

        /** Result extra (1.1.1): true when the owner left this
         *  space via "Tor connections" and the main window should
         *  open the connections view on return. */
        const val EXTRA_OPEN_CONNECTIONS =
            "net.sentinelsafeguard.ogrebrowser.OPEN_CONNECTIONS"

        /** Result extras (1.3.5): true when the owner left this
         *  space via the toolbar's Settings / About entries and
         *  the main window should open that sub-screen on
         *  return — the EXTRA_OPEN_CONNECTIONS pattern. */
        const val EXTRA_OPEN_SETTINGS =
            "net.sentinelsafeguard.ogrebrowser.OPEN_SETTINGS"
        const val EXTRA_OPEN_ABOUT =
            "net.sentinelsafeguard.ogrebrowser.OPEN_ABOUT"

        /** Broadcast the main process sends when Clear Browsing
         *  Data runs (SB2-03): an open Tor space closes. Sent with
         *  the package set, to this app only; the receiver is
         *  registered RECEIVER_NOT_EXPORTED. */
        const val ACTION_CLEAR_DATA = "net.sentinelsafeguard.ogrebrowser.action.CLEAR_DATA"
    }
}
