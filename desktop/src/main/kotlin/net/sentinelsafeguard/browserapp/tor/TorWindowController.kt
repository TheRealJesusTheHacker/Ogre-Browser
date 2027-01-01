package net.sentinelsafeguard.browserapp.tor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadRecord
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SettingsStore
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.data.SiteSettingsStore
import net.sentinelsafeguard.browserapp.desktop.DataDirs
import net.sentinelsafeguard.browserapp.desktop.DesktopSettings
import net.sentinelsafeguard.browserapp.desktop.StartupLog
import net.sentinelsafeguard.browserapp.engine.RequestHost
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.CosmeticCounts
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import net.sentinelsafeguard.browserapp.engine.ShortcutAction
import net.sentinelsafeguard.browserapp.tabs.NavTarget
import net.sentinelsafeguard.browserapp.tabs.ShieldCounts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.ToolbarDestination
import org.cef.callback.CefAuthCallback
import org.json.JSONObject
import java.io.File
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

// ---------------------------------------------------------------------------
// The Tor CHILD process's controller (Desktop 1.0.3).
//
// This process exists for exactly one purpose: Tor browsing.
// Its engine is pinned to the daemon's SOCKS port by a
// --proxy-server command-line switch (EngineConfig.torChild) and
// its profile lives in its own directory inside the Tor session
// directory. It holds no path to a direct connection: if the
// proxy dies, Chromium's loads fail with proxy errors and this
// process tears itself down (the self-guard below) — a Tor tab
// can never complete a load directly.
//
// Boundary discipline with the parent:
//   - The tab SET is the parent's (tor-session.json, written by
//     the parent before this process starts and kept current).
//     Tabs this process creates itself (popups, its own + button)
//     are reported on tor-session-live.json and adopted by the
//     parent; until the parent echoes one back, this process
//     keeps it (see TorSessionSync).
//   - Browsing ACTIONS from the parent (address-bar submits in
//     the main window, reload, back/forward, zoom, focus, raise)
//     arrive as sequenced commands on tor-commands.json and are
//     applied exactly once, in order.
//   - This process narrates itself on tor-child-status.json and
//     exits on: the parent's stop marker, the parent's death,
//     three consecutive failed SOCKS probes, its window closing,
//     or its last Tor tab closing.
//   - On exit it disposes the engine and wipes the session
//     directory (profile AND sync files — all but the final
//     status the parent still has to read, and the parent's
//     log); the parent wipes the rest after observing the
//     exit, so Tor storage dies with the session even if this
//     process dies too hard to clean up (1.1.1, D-04).
//   - Tor tabs write NO history and NO bookmarks (the shared
//     stores refuse non-normal kinds by construction), and Tor
//     space never writes the per-site settings store — a Tor
//     tab's protection choice is session-only, like the phone.
//     The one store this process READS is the favorites store:
//     the in-space Favorites surface (1.2.0) is navigation only
//     — read at open time, never written from here, exactly the
//     phone's Tor-space rule. Downloads ARE recorded (a download
//     is a deliberate act and the file lands in the shared
//     Downloads folder), through the same DownloadsStore the
//     main window reads.
// ---------------------------------------------------------------------------

/** Per-tab UI state owned by this window (the main window's
 *  TabUiState is the same shape; the two processes never share
 *  it — each window owns its own). */
data class TorTabUiState(
    var error: String? = null,
    var findOpen: Boolean = false,
    var findQuery: String = "",
    var zoomLevel: Double = 0.0,
    /** Session-only protection choice (Tor tabs never persist a
     *  per-site choice — see the SiteSettings store's header). */
    var protectionOverride: Boolean? = null,
)

data class TorAuthRequest(
    val tabId: String,
    val host: String,
    val realm: String,
    val callback: CefAuthCallback,
)

class TorWindowController(
    private val dirs: DataDirs,
    private val sessionDir: File,
    private val parentPid: Long,
    private val socksPort: Int,
) : CefHostEvents {

    // The shared stores, over the SAME files the main window
    // uses (JsonFile discipline identical to BrowserController).
    val settings = SettingsStore(JsonFile(File(dirs.storesDir, "settings.json")))
    val siteSettings = SiteSettingsStore(JsonFile(File(dirs.storesDir, "sites.json")))
    val downloads = DownloadsStore(JsonFile(File(dirs.storesDir, "downloads.json")))
    val desktopSettings = DesktopSettings(JsonFile(File(dirs.storesDir, "desktop.json")))

    /** The favorites store, READ-ONLY in this process (1.2.0):
     *  the in-space Favorites surface reads it at open time and
     *  a tap loads through this window's own load funnel — no
     *  code path here calls a mutating method on it, and the
     *  surface offers no add/remove/import affordance. */
    val bookmarks = BookmarksStore(JsonFile(File(dirs.storesDir, "bookmarks.json")))

    val tabStore = TabStore()
    val shields = ShieldCounts()
    /** Elements hidden by cosmetic filtering on the current page
     *  (1.5.0) — separate from [shields]; see CosmeticCounts. */
    val cosmetic = CosmeticCounts()

    /** To this process's own log only: it is part of the session
     *  directory and wiped with it (see StartupLog). */
    val startup = StartupLog(write = ::println)

    val host = CefHost(EngineConfig.torChild(dirs, socksPort), this, startup::mark)

    /** Recomposition trigger for engine/store-driven changes. */
    var tabsTick by mutableStateOf(0)
        private set
    val tabUi = mutableStateMapOf<String, TorTabUiState>()
    var pendingAuth by mutableStateOf<TorAuthRequest?>(null)
        private set
    var statusText by mutableStateOf("")

    /** Whether the in-space Favorites surface is showing
     *  (1.2.0). The list itself is re-read from the store at
     *  open time ([favoritesSnapshot]), so a favorite the main
     *  window added a moment ago is already here. */
    var favoritesOpen by mutableStateOf(false)
        private set

    /** Sequence for surface requests to the parent (each ask is
     *  consumed exactly once — see TorSurfaceRequest). */
    private var surfaceRequestSeq = 0L

    /** Set by the window builder so RAISE commands can bring the
     *  Tor window forward. */
    var frameProvider: () -> java.awt.Frame? = { null }

    /** Tabs created inside this process (popups, + button). The
     *  parent adopts them from the live file; until it echoes one
     *  back in tor-session.json, this process owns its existence. */
    private val childCreated = mutableSetOf<String>()

    @Volatile private var exiting = false
    @Volatile private var lastCommandSeq = 0L
    private var firstSyncIn = true
    private val syncLock = Any()
    private var lastLiveWritten: String? = null

    init {
        tabStore.torTransportReady = true
    }

    fun uiFor(tabId: String): TorTabUiState = tabUi.getOrPut(tabId) { TorTabUiState() }

    val selectedTab: TabState?
        get() {
            @Suppress("UNUSED_EXPRESSION") tabsTick
            return tabStore.selected
        }

    fun tabsSnapshot(): List<TabState> {
        @Suppress("UNUSED_EXPRESSION") tabsTick
        return tabStore.tabs
    }

    private fun bump() {
        tabsTick++
    }

    // -- lifecycle ---------------------------------------------------------

    fun start() {
        writeStatus(TorChildStatus.STARTING, null)
        // Adopt the parent's hand-off BEFORE the engine starts so
        // the first browsers are the parent's tabs. (TorChildMain
        // starts the engine once the window has drawn.)
        syncIn()
        startCommandWatcher()
        startSessionWatcher()
        startSelfGuard()
    }

    /** The ordered, fail-closed exit. [failed] carries the
     *  captured detail the parent mirrors onto its Tor failure
     *  surface. The engine dies first, the profile is wiped,
     *  then the process ends — the daemon outlives this process
     *  only because the PARENT stops it after observing the
     *  exit, never the other way round. */
    fun exit(failed: String?, code: Int) {
        if (exiting) return
        exiting = true
        writeStatus(
            if (failed != null) TorChildStatus.FAILED else TorChildStatus.EXITED,
            failed,
        )
        runCatching { host.disposeAll() }
        // Wipe the session (1.1.1, D-04): the profile AND the
        // sync files — Tor URLs/titles sit in tor-session.json,
        // tor-session-live.json and tor-commands.json in
        // plaintext and must not outlive the session either.
        // The status file just written stays (the parent reads
        // it to observe this exit) and so does the parent-owned
        // child log; the parent wipes the whole directory after
        // reading the status — see TorSessionWipe for the
        // sequencing. Retried: engine files can take a moment
        // to unlock after disposal.
        repeat(6) {
            TorSessionWipe.wipeChildSide(sessionDir)
            val remaining = runCatching { sessionDir.list() }.getOrNull()
                ?.filter { it !in TorSessionWipe.CHILD_KEEP } ?: emptyList()
            if (remaining.isEmpty()) return@repeat
            Thread.sleep(200)
        }
        exitProcess(code)
    }

    /** D-02 (1.1.1): the WebRTC leak guard could not be applied
     *  and verified in this process's engine. Fail-closed: the
     *  session ends FAILED through the status file (the parent's
     *  failure surface shows this detail) and nothing browses —
     *  every browser was parked on about:blank, so no page ever
     *  loaded without the guard. */
    override fun onTorWebRtcGuardFailed(detail: String) {
        onEdt {
            exit(
                failed = "Tor browsing did not start: the WebRTC leak guard " +
                    "(webrtc.ip_handling_policy = disable_non_proxied_udp) " +
                    "could not be applied and verified in the Tor engine " +
                    "($detail). Nothing was loaded — the Tor window never " +
                    "browses without that guard.",
                code = 3,
            )
        }
    }

    private fun writeStatus(state: String, detail: String?) {
        runCatching {
            JsonFile(File(sessionDir, TorProcessHost.STATUS_FILE)).write(
                JSONObject(TorChildStatus.encode(TorChildStatus(state, detail))),
            )
        }
    }

    // -- tabs --------------------------------------------------------------

    fun newTab(url: String = ""): TabState? {
        val tab = tabStore.open(TabKind.TOR, url) ?: return null
        childCreated += tab.id
        if (url.isNotBlank()) {
            tabStore.update(tab.id) { it.copy(url = url) }
            ensureBrowser(tab)
        }
        syncOut()
        bump()
        return tab
    }

    fun closeTab(tabId: String) {
        host.closeBrowser(tabId)
        shields.forgetTab(tabId)
        cosmetic.forgetTab(tabId)
        tabUi.remove(tabId)
        childCreated.remove(tabId)
        tabStore.close(tabId)
        syncOut()
        bump()
        if (tabStore.tabs.none { it.kind == TabKind.TOR }) {
            // Last Tor tab closed in this window: the session's
            // browsing is over (the transport stays READY in the
            // parent; the parent's tabs reopen a fresh child).
            exit(failed = null, code = 0)
        }
    }

    fun selectTab(tabId: String) {
        if (tabStore.select(tabId)) {
            syncOut()
            bump()
        }
    }

    fun ensureBrowser(tab: TabState) {
        if (!host.isReady || host.hasBrowser(tab.id)) return
        if (tab.url.isBlank()) return
        host.createBrowser(tab.id, TabKind.TOR, tab.url)
        bump()
    }

    fun submitAddress(tab: TabState, raw: String) {
        when (val target = UrlLogic.resolveInput(raw, settings.searchEngine.template)) {
            is NavTarget.Url -> load(tab, target.url)
            is NavTarget.Search ->
                load(tab, UrlLogic.searchUrl(settings.searchEngine.template, target.query))
            NavTarget.None -> Unit
        }
    }

    fun load(tab: TabState, url: String) {
        tabStore.update(tab.id) { it.copy(url = url) }
        uiFor(tab.id).error = null
        bump()
        if (!host.isReady) {
            host.ensureStarted()
            return
        }
        if (host.hasBrowser(tab.id)) {
            // Not browser.loadURL: JCEF drops it while the tab's
            // browser is still being created.
            host.navigate(tab.id, url)
        } else {
            ensureBrowser(tabStore.tabs.first { it.id == tab.id })
        }
        syncOut()
    }

    fun reload(tab: TabState) {
        val browser = host.browserFor(tab.id)
        if (browser != null) {
            if (uiFor(tab.id).error != null) {
                uiFor(tab.id).error = null
                browser.loadURL(tab.url)
            } else {
                browser.reload()
            }
        } else if (tab.url.isNotBlank()) {
            load(tab, tab.url)
        }
    }

    fun stop(tab: TabState) {
        host.browserFor(tab.id)?.stopLoad()
    }

    fun goBack(tab: TabState) {
        host.browserFor(tab.id)?.goBack()
    }

    fun goForward(tab: TabState) {
        host.browserFor(tab.id)?.goForward()
    }

    fun zoomIn(tab: TabState) = zoom(tab, +0.25)
    fun zoomOut(tab: TabState) = zoom(tab, -0.25)
    fun zoomReset(tab: TabState) = zoom(tab, 0.0, absolute = true)

    private fun zoom(tab: TabState, delta: Double, absolute: Boolean = false) {
        val ui = uiFor(tab.id)
        ui.zoomLevel = if (absolute) 0.0 else (ui.zoomLevel + delta).coerceIn(-2.0, 3.0)
        host.browserFor(tab.id)?.setZoomLevel(ui.zoomLevel)
        bump()
    }

    fun protectionOn(tab: TabState): Boolean {
        uiFor(tab.id).protectionOverride?.let { return it }
        val host = RequestHost.of(tab.url)
        return SitePolicy.effectiveTrackingProtection(siteSettings.overrideFor(host))
    }

    fun setProtection(tab: TabState, on: Boolean) {
        // Session-only: Tor space never writes the per-site store.
        uiFor(tab.id).protectionOverride = on
        // Cosmetic filtering follows the same switch (1.5.0).
        host.setCosmeticEnabled(tab.id, on)
        bump()
    }

    // -- favorites surface / main-window hand-back (1.2.0) ------------------

    /** Opens the in-space Favorites surface. The list is read
     *  fresh from the store at open time (the phone's Tor-space
     *  rule) — this process never writes the file. */
    fun showFavorites() {
        favoritesOpen = true
        bump()
    }

    fun hideFavorites() {
        favoritesOpen = false
        bump()
    }

    /** The user's favorites as the surface shows them: a fresh
     *  read of the shared store (read-only here). */
    fun favoritesSnapshot(): List<Bookmark> = bookmarks.all

    /** A tap on a favorite or a recommended link: the surface
     *  closes and the URL loads in the selected Tor tab through
     *  THIS controller's load funnel — the Tor-pinned engine is
     *  the only engine in the process, so the page travels
     *  through Tor like everything else in the space. The menu
     *  can never become a load path around the funnel: this is
     *  the funnel. */
    fun openFavorite(url: String) {
        val tab = selectedTab ?: return
        favoritesOpen = false
        load(tab, url)
        bump()
    }

    /** Asks the MAIN window to open a surface that lives there
     *  (Settings / About — ChromeLogic.torActionFor's
     *  OPEN_*_IN_MAIN destinations): a sequenced request on the
     *  session channel, consumed exactly once by the parent,
     *  which opens the panel and raises its window. The request
     *  names a panel and nothing else; it is never a load. */
    fun requestSurface(destination: ToolbarDestination) {
        surfaceRequestSeq += 1
        val request = TorSurfaceRequest(surfaceRequestSeq, destination.name)
        runCatching {
            JsonFile(File(sessionDir, TorProcessHost.REQUEST_FILE)).write(
                JSONObject(TorSurfaceRequest.encode(request)),
            )
        }
    }

    // -- find ---------------------------------------------------------------

    fun openFind(tab: TabState) {
        uiFor(tab.id).findOpen = true
        bump()
    }

    fun findInPage(tab: TabState, query: String, forward: Boolean, next: Boolean) {
        val browser = host.browserFor(tab.id) ?: return
        if (query.isEmpty()) {
            browser.stopFinding(true)
            return
        }
        browser.find(query, forward, false, next)
    }

    fun stopFinding(tab: TabState) {
        host.browserFor(tab.id)?.stopFinding(true)
        uiFor(tab.id).findOpen = false
        bump()
    }

    // -- sync in: parent -> child (session + commands) ---------------------------

    private fun startSessionWatcher() {
        Thread({
            while (!exiting) {
                runCatching { syncIn() }
                Thread.sleep(300)
            }
        }, "ogre-tor-child-session").apply { isDaemon = true; start() }
    }

    /** Adopts the parent's tab set: parent tabs appear (with the
     *  parent's ids), parent-closed tabs close, child-created
     *  tabs the parent hasn't echoed yet survive. For tabs both
     *  sides hold, THIS process's live url/title win — it is the
     *  one actually navigating them. */
    private fun syncIn() {
        val file = File(sessionDir, TorProcessHost.SESSION_FILE)
        if (!file.exists()) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        val (parentTabs, parentSelected) = runCatching { TorTabSync.parse(text) }
            .getOrElse { return }
        val closing: List<String>
        val merged: List<TabState>
        val selection: String?
        synchronized(syncLock) {
            val currentById = tabStore.tabs.associateBy { it.id }
            val parentIds = parentTabs.map { it.id }.toSet()
            // Parent-closed tabs die here — except tabs this
            // process created and the parent hasn't echoed yet.
            closing = TorSessionSync.tabsToCloseInChild(
                tabStore.tabs, parentTabs, childCreated,
            )
            merged = parentTabs.map { p ->
                currentById[p.id]?.let { live ->
                    p.copy(url = live.url, title = live.title)
                } ?: p
            } + tabStore.tabs.filter {
                it.kind == TabKind.TOR && it.id in childCreated && it.id !in parentIds
            }
            childCreated.retainAll { id -> id !in parentIds }
            selection = when {
                firstSyncIn && parentSelected != null &&
                    merged.any { it.id == parentSelected } -> parentSelected
                else -> tabStore.selectedId?.takeIf { sel ->
                    merged.any { it.id == sel }
                }
            }
            firstSyncIn = false
        }
        onEdt {
            closing.forEach { id ->
                host.closeBrowser(id)
                shields.forgetTab(id)
                cosmetic.forgetTab(id)
                tabUi.remove(id)
            }
            tabStore.importTorTabs(merged, selection)
            if (host.isReady) {
                tabStore.tabs.filter { it.kind == TabKind.TOR }
                    .forEach { ensureBrowser(it) }
            }
            bump()
        }
    }

    private fun startCommandWatcher() {
        Thread({
            while (!exiting) {
                runCatching { applyCommands() }
                Thread.sleep(250)
            }
        }, "ogre-tor-child-commands").apply { isDaemon = true; start() }
    }

    private fun applyCommands() {
        val file = File(sessionDir, TorProcessHost.COMMANDS_FILE)
        if (!file.exists()) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        val all = TorCommands.decode(text)
        val fresh = TorCommands.newSince(all, lastCommandSeq)
        if (fresh.isEmpty()) return
        lastCommandSeq = fresh.maxOf { it.seq }
        for (command in fresh) {
            val tab = tabStore.tabs.firstOrNull { it.id == command.tabId }
            when (command.type) {
                TorCommand.Type.LOAD_URL -> {
                    if (tab != null && command.url.isNotBlank()) {
                        onEdt { load(tab, command.url) }
                    }
                }
                TorCommand.Type.RELOAD -> if (tab != null) onEdt { reload(tab) }
                TorCommand.Type.BACK -> if (tab != null) onEdt { goBack(tab) }
                TorCommand.Type.FORWARD -> if (tab != null) onEdt { goForward(tab) }
                TorCommand.Type.STOP -> if (tab != null) onEdt { stop(tab) }
                TorCommand.Type.ZOOM_IN -> if (tab != null) onEdt { zoomIn(tab) }
                TorCommand.Type.ZOOM_OUT -> if (tab != null) onEdt { zoomOut(tab) }
                TorCommand.Type.ZOOM_RESET -> if (tab != null) onEdt { zoomReset(tab) }
                TorCommand.Type.FOCUS_TAB -> if (tab != null) onEdt { selectTab(tab.id) }
                TorCommand.Type.RAISE -> onEdt {
                    frameProvider()?.let { frame ->
                        frame.isVisible = true
                        frame.toFront()
                        frame.requestFocus()
                    }
                }
            }
        }
    }

    // -- sync out: child -> parent (live file) -----------------------------------

    /** Reports this process's live Tor tabs to the parent. The
     *  parent's store is the system of record; this file is how
     *  navigations, popups and child-side closes get there. */
    private fun syncOut() {
        val torTabs = tabStore.tabs.filter { it.kind == TabKind.TOR }
        val text = TorTabSync.serialize(torTabs, tabStore.selectedId)
        synchronized(syncLock) {
            if (text == lastLiveWritten) return
            lastLiveWritten = text
        }
        runCatching {
            JsonFile(File(sessionDir, TorProcessHost.LIVE_FILE)).write(JSONObject(text))
        }
    }

    // -- self-guard: fail-closed watchers -----------------------------------------

    /** The child dies with its proxy, its parent, or its stop
     *  marker — whichever comes first. Three consecutive failed
     *  SOCKS handshakes (2 s apart) mean the daemon is gone or
     *  refusing: the session is over, the failure is narrated to
     *  the parent's surface, and NOTHING in this process can
     *  fall back to a direct route (its engine has none). */
    private fun startSelfGuard() {
        Thread({
            var probeFailures = 0
            while (!exiting) {
                if (File(sessionDir, TorProcessHost.STOP_FILE).exists()) {
                    onEdt { exit(failed = null, code = 0) }
                    return@Thread
                }
                val parentAlive = runCatching {
                    ProcessHandle.of(parentPid).map { it.isAlive }.orElse(false)
                }.getOrDefault(false)
                if (!parentAlive) {
                    exit(failed = null, code = 0)
                    return@Thread
                }
                if (SocksProbe.probe(socksPort)) {
                    probeFailures = 0
                } else {
                    probeFailures += 1
                    if (probeFailures >= 3) {
                        onEdt {
                            exit(
                                failed = "Tor connection lost: the Tor proxy " +
                                    "stopped answering. Nothing was loaded " +
                                    "directly — Tor never falls back.",
                                code = 3,
                            )
                        }
                        return@Thread
                    }
                }
                Thread.sleep(2_000)
            }
        }, "ogre-tor-child-guard").apply { isDaemon = true; start() }
    }

    // -- CefHostEvents -----------------------------------------------------------

    override fun onEngineReady() {
        writeStatus(TorChildStatus.BROWSING, null)
        onEdt {
            tabStore.tabs.filter { it.kind == TabKind.TOR }
                .forEach { ensureBrowser(it) }
            syncOut()
            bump()
        }
    }

    override fun onTabUrl(tabId: String, url: String) {
        onEdt {
            tabStore.update(tabId) { if (it.url == url) it else it.copy(url = url) }
            syncOut()
            bump()
        }
    }

    override fun onTabTitle(tabId: String, title: String) {
        onEdt {
            tabStore.update(tabId) { if (it.title == title) it else it.copy(title = title) }
            syncOut()
            bump()
        }
    }

    override fun onTabLoading(
        tabId: String, loading: Boolean, canGoBack: Boolean, canGoForward: Boolean,
    ) {
        onEdt {
            tabStore.update(tabId) {
                it.copy(loading = loading, canGoBack = canGoBack, canGoForward = canGoForward)
            }
            bump()
        }
    }

    override fun onTabLoadStart(tabId: String) {
        onEdt {
            uiFor(tabId).error = null
            shields.reset(tabId)
            cosmetic.reset(tabId)
            bump()
        }
    }

    override fun onTabLoadEnd(tabId: String) {
        onEdt { bump() }
    }

    override fun onTabError(tabId: String, message: String) {
        onEdt {
            uiFor(tabId).error = message
            tabStore.update(tabId) { it.copy(loading = false) }
            bump()
        }
    }

    override fun onTabStatus(tabId: String, text: String) {
        if (tabStore.selectedId == tabId) {
            statusText = text
        }
    }

    override fun onRequestBlocked(tabId: String, category: Int) {
        shields.onBlocked(tabId, category)
        bump()
    }

    override fun onCosmeticHidden(tabId: String, count: Int) {
        cosmetic.set(tabId, count)
        bump()
    }

    override fun isProtectionOn(tabId: String): Boolean {
        if (tabId == CefHost.UNATTRIBUTED_TAB) return true
        val tab = tabStore.tabs.firstOrNull { it.id == tabId } ?: return true
        return protectionOn(tab)
    }

    override fun onPopup(sourceTabId: String, targetUrl: String) {
        onEdt {
            val tab = tabStore.open(TabKind.TOR, targetUrl) ?: return@onEdt
            childCreated += tab.id
            tabStore.update(tab.id) { it.copy(url = targetUrl) }
            ensureBrowser(tabStore.tabs.first { it.id == tab.id })
            syncOut()
            bump()
        }
    }

    override fun onAuth(tabId: String, host: String, realm: String, callback: CefAuthCallback) {
        onEdt {
            if (pendingAuth != null) {
                callback.cancel()
            } else {
                pendingAuth = TorAuthRequest(tabId, host, realm, callback)
            }
        }
    }

    fun answerAuth(username: String, password: String) {
        val request = pendingAuth ?: return
        pendingAuth = null
        request.callback.Continue(username, password)
    }

    fun dismissAuth() {
        val request = pendingAuth ?: return
        pendingAuth = null
        request.callback.cancel()
    }

    override fun onShortcut(tabId: String, action: ShortcutAction) {
        onEdt {
            val tab = tabStore.tabs.firstOrNull { it.id == tabId }
            when (action) {
                ShortcutAction.NEW_TAB -> newTab()
                ShortcutAction.CLOSE_TAB -> closeTab(tabId)
                ShortcutAction.RELOAD -> tab?.let { reload(it) }
                ShortcutAction.FIND -> tab?.let { openFind(it) }
                ShortcutAction.ZOOM_IN -> tab?.let { zoomIn(it) }
                ShortcutAction.ZOOM_OUT -> tab?.let { zoomOut(it) }
                ShortcutAction.ZOOM_RESET -> tab?.let { zoomReset(it) }
                else -> Unit
            }
        }
    }

    override fun prepareDownload(
        tabId: String, url: String, suggestedName: String, downloadId: Int,
    ): File? {
        // Called on a CEF thread and must answer synchronously —
        // the store write is funneled to the EDT and waited on,
        // exactly like the main window's implementation. Recorded
        // for Tor tabs too: a download is a deliberate act and the
        // saved file lands in the shared Downloads folder.
        var target: File? = null
        val block = {
            val name = dedupeName(
                DownloadProgress.fileNameFor(suggestedName.ifBlank { null }, url),
            )
            val file = File(dirs.downloadsDir, name)
            downloads.add(
                DownloadRecord(
                    id = downloadId.toString(),
                    url = url,
                    fileName = name,
                    startedAtMs = System.currentTimeMillis(),
                    state = DownloadState.ACTIVE,
                ),
            )
            target = file
        }
        if (SwingUtilities.isEventDispatchThread()) block() else {
            SwingUtilities.invokeAndWait(block)
        }
        bump()
        return target
    }

    private fun dedupeName(name: String): String {
        if (!File(dirs.downloadsDir, name).exists()) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 2
        while (true) {
            val candidate = "$base ($n)$ext"
            if (!File(dirs.downloadsDir, candidate).exists()) return candidate
            n++
        }
    }

    override fun onDownloadProgress(
        downloadId: Int, received: Long, total: Long, complete: Boolean, canceled: Boolean,
    ) {
        onEdt {
            downloads.update(downloadId.toString()) {
                it.copy(
                    bytesWritten = received,
                    totalBytes = total,
                    state = when {
                        complete -> DownloadState.DONE
                        canceled -> DownloadState.FAILED
                        else -> DownloadState.ACTIVE
                    },
                    error = if (canceled) "canceled" else it.error,
                )
            }
            bump()
        }
    }

    override fun onTabBrowserReady(tabId: String) {
        // Tor browsers are created synchronously in this process;
        // the event exists for the main process's private tabs.
        bump()
    }

    override fun onPrivateIsolationFailed(tabId: String) {
        // The Tor child never requests private contexts.
    }

    private fun onEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block()
        else SwingUtilities.invokeLater(block)
    }
}
