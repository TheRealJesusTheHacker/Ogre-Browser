package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadRecord
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import net.sentinelsafeguard.browserapp.data.HistoryStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SessionFile
import net.sentinelsafeguard.browserapp.data.SessionPersistence
import net.sentinelsafeguard.browserapp.data.SettingsStore
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.data.SiteSettingsStore
import net.sentinelsafeguard.browserapp.engine.RequestHost
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.CosmeticCounts
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import net.sentinelsafeguard.browserapp.engine.ShortcutAction
import net.sentinelsafeguard.browserapp.tabs.NavTarget
import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.ShieldCounts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.DesktopTorManager
import net.sentinelsafeguard.browserapp.tor.OnionGate
import net.sentinelsafeguard.browserapp.tor.TorCommand
import net.sentinelsafeguard.browserapp.tor.TorProcessHost
import net.sentinelsafeguard.browserapp.tor.TorSessionSync
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.SubScreen
import net.sentinelsafeguard.browserapp.ui.ToolbarDestination
import org.cef.callback.CefAuthCallback
import java.io.File
import javax.swing.SwingUtilities

// ---------------------------------------------------------------------------
// The desktop browser's controller: owns the shared stores and tab
// model (the same classes the Android app runs), the engine host,
// and the Tor manager, and exposes Compose state to the chrome.
// All tab-model mutations happen on the AWT event thread (the
// Compose UI thread); engine callbacks are funneled there.
// ---------------------------------------------------------------------------

enum class Panel {
    NONE, FAVORITES, HISTORY, DOWNLOADS, SETTINGS, ABOUT, SHIELDS, TOR, CONNECTIONS,
}

data class TabUiState(
    var error: String? = null,
    var findOpen: Boolean = false,
    var findQuery: String = "",
    var zoomLevel: Double = 0.0,
    /** Session-only protection choice for private/Tor tabs
     *  (normal tabs persist theirs per site, like the phone). */
    var protectionOverride: Boolean? = null,
)

data class AuthRequest(
    val tabId: String,
    val host: String,
    val realm: String,
    val callback: CefAuthCallback,
)

class BrowserController(
    val dirs: DataDirs,
    startup: StartupLog? = null,
    engine: (CefHostEvents) -> CefHost = { events ->
        CefHost(EngineConfig.main(dirs), events) { startup?.mark(it) }
    },
) : CefHostEvents, TorProcessHost.Events {

    // -- shared stores (the Android app's own classes) ------------------------
    /** Folder-model convergence (1.2.0, Slice 0): folds any
     *  pre-1.2.0 favorite-folders.json sidecar into the store's
     *  own folder field. Declared BEFORE [bookmarks] so the
     *  migration lands before the store reads its file. */
    @Suppress("unused")
    private val folderMigrationDone = FavoriteFolderMigration.migrate(dirs.storesDir)
    val bookmarks = BookmarksStore(JsonFile(File(dirs.storesDir, "bookmarks.json")))
    val history = HistoryStore(JsonFile(File(dirs.storesDir, "history.json")))
    val downloads = DownloadsStore(JsonFile(File(dirs.storesDir, "downloads.json")))
    val settings = SettingsStore(JsonFile(File(dirs.storesDir, "settings.json")))
    val siteSettings = SiteSettingsStore(JsonFile(File(dirs.storesDir, "sites.json")))
    val desktopSettings = DesktopSettings(JsonFile(File(dirs.storesDir, "desktop.json")))

    val defaultBrowser = DefaultBrowserHelper()

    val tabStore = TabStore()
    val shields = ShieldCounts()
    /** Elements hidden by cosmetic filtering on the current page
     *  (1.5.0) — a separate figure from [shields]; see
     *  CosmeticCounts for why the two never mix. */
    val cosmetic = CosmeticCounts()

    /** The tab session file (1.3.0, parity item 5): the desktop
     *  twin of the phone's filesDir/tab-session.json, living with
     *  the other JSON stores. Written on every tab-model change
     *  through [persistSession]; read once at launch through
     *  [restorePersistedSession]. */
    private val sessionFile = File(dirs.storesDir, SessionFile.FILE_NAME)

    /** The last serialized session actually written — the
     *  coalescing key (the phone's publish() discipline): tab
     *  mutations republish constantly, but only a change to the
     *  persisted projection (id/kind/url/title/selected) writes. */
    private var lastPersistedSessionJson: String? = null

    val host = engine(this)
    val tor = DesktopTorManager(dirs) { onTorTransportLost() }

    /** The Tor child process (Desktop 1.0.3's second-process Tor
     *  design): Tor tabs live THERE, in an engine pinned to the
     *  daemon's SOCKS port with its own profile. This process
     *  holds the tab model, the daemon, and the session files —
     *  and structurally cannot load a Tor tab itself. */
    val torProcess = TorProcessHost(dirs, this)

    /** Tor tabs this window closed this session. A live report
     *  from the child that still carries a tombstoned id is a
     *  close the child has not processed yet — the tab must not
     *  resurrect (see TorSessionSync). */
    private val torTombstones = mutableSetOf<String>()

    /** Set by the window builder so hand-backs from the Tor
     *  window (its Settings / About menu entries) can bring the
     *  main window forward when they open a panel here. */
    var frameProvider: () -> java.awt.Frame? = { null }

    fun raiseWindow() {
        frameProvider()?.let { frame ->
            frame.isVisible = true
            frame.toFront()
            frame.requestFocus()
        }
    }

    // -- Compose-visible state -------------------------------------------------
    var panel by mutableStateOf(Panel.NONE)
    var tabsTick by mutableIntStateOf(0)
        private set
    val tabUi = mutableStateMapOf<String, TabUiState>()
    var pendingAuth by mutableStateOf<AuthRequest?>(null)
    var statusText by mutableStateOf("")
    var addressFocusTick by mutableIntStateOf(0)
        private set
    var toastTick by mutableIntStateOf(0)
        private set
    var toastText by mutableStateOf("")
        private set

    private var pendingTorTab = false

    /** An .onion URL routed to Tor space while the transport
     *  was not READY yet (1.1.1, D-01): it opens as the pending
     *  Tor tab's address the moment READY lands (syncTorGate).
     *  It is never recorded on a non-Tor tab and never reaches
     *  this process's engine. */
    private var pendingOnionUrl: String? = null
    private val pendingLoads = mutableMapOf<String, String>()
    private var windowShown = false

    /** The window has drawn: the engine may start now. */
    fun onWindowShown() {
        windowShown = true
        host.ensureStarted()
    }

    /** A page is waiting for the engine. Before the window has
     *  drawn, the wait is all there is to do — [onWindowShown]
     *  starts the engine, and [onEngineReady] loads the page. */
    private fun loadWhenReady(tabId: String, url: String) {
        pendingLoads[tabId] = url
        if (windowShown) host.ensureStarted()
    }

    init {
        // Consume a clear-data cache wipe before the engine can
        // start (the clear-data copy promises exactly this).
        if (desktopSettings.cacheWipePending) {
            File(dirs.cefRoot, "cache").deleteRecursively()
            desktopSettings.cacheWipePending = false
        }
        // Persistent tabs (1.3.0, parity item 5): restore BEFORE
        // the stale Tor session directory below is wiped — the
        // launch read merges a surviving tor-session-live.json
        // (a crashed run's child write-back) over the session
        // file's Tor slice, exactly as the phone merges its
        // tor-session.json handoff.
        restorePersistedSession()
        // A crashed previous run can leave a Tor session
        // directory behind (sync files, a dead child's profile).
        // Tor storage never outlives its session, so a stale
        // session directory is wiped at startup.
        runCatching { dirs.torSessionDir.deleteRecursively() }
        bump()
    }

    val selectedTab: TabState?
        get() {
            @Suppress("UNUSED_EXPRESSION") tabsTick
            return tabStore.selected
        }

    fun tabsSnapshot(): List<TabState> {
        @Suppress("UNUSED_EXPRESSION") tabsTick
        return tabStore.tabs
    }

    fun uiFor(tabId: String): TabUiState = tabUi.getOrPut(tabId) { TabUiState() }

    private fun bump() {
        tabsTick++
        persistSession()
    }

    // -- persistent tabs (1.3.0, parity item 5) ---------------------
    //
    // The session file mirrors the TabStore's NORMAL + TOR tabs
    // (the shared SessionPersistence format; PRIVATE is dropped
    // by the serializer, the parser, and the store — three
    // layers, as on the phone). bump() is this controller's
    // publish choke point — every tab mutation flows through it
    // (open/close/select/reopen, URL and title updates from
    // engine events, Tor live imports) — so persisting there is
    // write-on-every-change by construction, coalesced by the
    // serialized form: loading/progress/shield republishes do
    // not change the persisted projection and write nothing.

    private fun persistSession() {
        if (!SessionPersistence.shouldPersist(settings.clearOnExit)) {
            // Clear-on-exit ON: no session file is kept at all.
            // The file is deleted when the setting toggles on,
            // again at launch, and at shutdown; this branch
            // simply never writes one.
            lastPersistedSessionJson = null
            return
        }
        val json = SessionPersistence.serialize(tabStore.tabs, tabStore.selectedId)
        if (json == lastPersistedSessionJson) return
        SessionFile.writeSerialized(sessionFile, json)
        lastPersistedSessionJson = json
    }

    /** Launch restore, run in init BEFORE any browser exists:
     *  records the persisted tabs into the TabStore. Restored
     *  NORMAL tabs load through the desktop's own ensure path —
     *  the selected tab's viewport effect creates its browser
     *  with its URL, and selecting any other restored tab does
     *  the same (selectTab -> ensureBrowser) — the desktop's
     *  lazy browser model applied to restored records. Restored
     *  TOR tabs are records only: no load is attempted for them
     *  here; their pages live in the Tor child, spawned by
     *  syncTorGate the moment the transport is READY, carrying
     *  exactly these records. With clear-on-exit ON, nothing
     *  restores and any session file is wiped. With nothing
     *  persisted, the historical fresh start (one blank normal
     *  tab) is unchanged. */
    private fun restorePersistedSession() {
        if (!SessionPersistence.shouldRestore(settings.clearOnExit)) {
            SessionFile.delete(sessionFile)
            lastPersistedSessionJson = null
            tabStore.open(TabKind.NORMAL)
            return
        }
        val persisted = SessionFile.readForLaunch(
            sessionFile,
            File(dirs.torSessionDir, TorProcessHost.LIVE_FILE),
        )
        if (persisted.tabs.isEmpty()) {
            tabStore.open(TabKind.NORMAL)
            return
        }
        tabStore.restoreSession(persisted.tabs, persisted.selectedId)
        if (tabStore.tabs.none { it.kind == TabKind.NORMAL }) {
            // A Tor-only restore still lands the user on a
            // usable browser: add the blank home tab, then put
            // the selection back on the restored choice (a Tor
            // tab record, if that is what was selected).
            val preferred = tabStore.selectedId
            tabStore.open(TabKind.NORMAL)
            if (preferred != null) tabStore.select(preferred)
        }
    }

    /** The clear-on-exit switch (Settings): turning it ON wipes
     *  any persisted tab session immediately — the setting's
     *  promise is that browsing state is cleared, and a session
     *  file kept on disk would quietly break it. Turning it OFF
     *  resumes persistence from the current tabs. (The phone's
     *  setClearOnExit, carried to this controller.) */
    fun setClearOnExit(value: Boolean) {
        settings.clearOnExit = value
        if (value) {
            SessionFile.delete(sessionFile)
            lastPersistedSessionJson = null
        } else {
            persistSession()
        }
    }

    private fun toast(text: String) {
        toastText = text
        toastTick++
    }

    // -- tab actions -------------------------------------------------------------

    fun newTab(kind: TabKind, url: String = ""): TabState? {
        // D-01 (1.1.1): an .onion address asked for in a normal
        // or private tab is routed to Tor space instead — it is
        // never opened as a tab of the requested kind (its name
        // must not reach this process's engine or clearnet DNS).
        if (kind != TabKind.TOR && url.isNotBlank() &&
            OnionGate.decide(kind, url) == OnionGate.Decision.ROUTE_TO_TOR
        ) {
            routeOnionToTor(url)
            return null
        }
        if (kind == TabKind.TOR && !tor.ready) {
            // The shared tab store refuses Tor tabs until the
            // transport is ready (the family's rule). Starting Tor
            // is the real action behind the button: the tab opens
            // itself the moment READY lands (syncTorGate).
            pendingTorTab = true
            tor.start()
            panel = Panel.TOR
            return null
        }
        val tab = tabStore.open(kind, url) ?: return null
        bump()
        panel = Panel.NONE
        if (kind == TabKind.TOR) {
            // The tab's browsing home is the Tor child process:
            // spawn it (or sync the new tab into it).
            syncTorChild()
        } else if (url.isNotBlank()) {
            load(tab, url)
        }
        return tab
    }

    fun closeTab(id: String) {
        val closing = tabStore.tabs.firstOrNull { it.id == id }
        host.closeBrowser(id)
        shields.forgetTab(id)
        cosmetic.forgetTab(id)
        tabUi.remove(id)
        pendingLoads.remove(id)
        tabStore.close(id)
        if (closing?.kind == TabKind.TOR) {
            // Tombstone first (a lagging live report must not
            // resurrect the tab), then the child learns of the
            // close — or exits, when this was the last Tor tab.
            torTombstones += id
            syncTorChildAfterClose()
        }
        if (tabStore.tabs.isEmpty()) tabStore.open(TabKind.NORMAL)
        bump()
    }

    fun closeAllEphemeral() {
        val closing = tabStore.closeAllEphemeral()
        closing.forEach {
            host.closeBrowser(it.id)
            shields.forgetTab(it.id)
            cosmetic.forgetTab(it.id)
            tabUi.remove(it.id)
        }
        if (closing.any { it.kind == TabKind.TOR }) {
            torTombstones += closing.filter { it.kind == TabKind.TOR }.map { it.id }
            syncTorChildAfterClose()
        }
        if (tabStore.tabs.isEmpty()) tabStore.open(TabKind.NORMAL)
        bump()
    }

    /** After Tor tabs close in this window: the child gets the
     *  new tab set, or exits when no Tor tab is left (the
     *  transport stays READY — only the browsing process ends). */
    private fun syncTorChildAfterClose() {
        if (!torProcess.isRunning) return
        if (torTabs().isEmpty()) {
            torProcess.requestExit()
            torProcess.clearSessionFiles()
        } else {
            torProcess.writeSession(torTabs(), tabStore.selectedId)
        }
    }

    fun selectTab(id: String) {
        if (tabStore.select(id)) {
            bump()
            panel = Panel.NONE
            selectedTab?.let { ensureBrowser(it) }
        }
    }

    fun reopenClosed() {
        val tab = tabStore.reopenClosed() ?: return
        bump()
        panel = Panel.NONE
        if (tab.kind == TabKind.TOR) {
            syncTorChild()
        } else if (tab.url.isNotBlank()) {
            load(tab, tab.url)
        }
    }

    fun submitAddress(tab: TabState, raw: String) {
        when (val target = UrlLogic.resolveInput(raw, settings.searchEngine.template)) {
            is NavTarget.Url -> load(tab, target.url)
            is NavTarget.Search -> load(tab, UrlLogic.searchUrl(settings.searchEngine.template, target.query))
            NavTarget.None -> Unit
        }
    }

    /** Hands an .onion URL to Tor space (1.1.1, D-01): with the
     *  transport READY it opens as a Tor tab right away; without
     *  READY, Tor starts and the URL rides the pending-Tor-tab
     *  path, opening the moment READY lands. Either way the
     *  address is never loaded — or even recorded — on the
     *  non-Tor tab that asked for it. */
    private fun routeOnionToTor(url: String) {
        toast(Strings.get("dt_onion_routed_to_tor"))
        if (tor.ready) {
            newTab(TabKind.TOR, url)
        } else {
            pendingOnionUrl = url
            pendingTorTab = true
            tor.start()
            panel = Panel.TOR
        }
        bump()
    }

    fun load(tab: TabState, url: String) {
        // THE load funnel (1.1.1, D-01): every navigation path
        // in this process flows through here — address-bar
        // submit, openUrl (favorites/history rows), reopen,
        // popup adoption, engine-ready replays. An .onion URL
        // in a NORMAL or PRIVATE tab is routed to Tor space
        // FIRST, before the URL is recorded on the tab or any
        // engine object is touched: handed to this process's
        // engine it would resolve through clearnet DNS and leak
        // the hidden-service name (and could never work — this
        // process has no Tor transport). CefHost.onBeforeBrowse
        // carries the same rule as an engine-side backstop.
        if (OnionGate.decide(tab.kind, url) == OnionGate.Decision.ROUTE_TO_TOR) {
            routeOnionToTor(url)
            return
        }
        tabStore.update(tab.id) { it.copy(url = url) }
        bump()
        if (tab.kind == TabKind.TOR) {
            if (!tor.ready) {
                // The URL is recorded on the tab; it reaches the
                // Tor child when (and only when) the transport is
                // READY — the fail-closed gate, unchanged.
                if (tor.state.status == net.sentinelsafeguard.browserapp.tor.TorStatus.OFF) {
                    tor.start()
                }
                return
            }
            // Tor browsing lives in the Tor child process: sync
            // the tab set and send the navigation as a command.
            // This process has no Tor browser and cannot create
            // one — that absence is the wall.
            if (torProcess.isRunning) {
                torProcess.writeSession(torTabs(), tabStore.selectedId)
                torProcess.sendCommand(TorCommand.Type.LOAD_URL, tab.id, url)
            } else {
                spawnTorChild()
            }
            return
        }
        if (!host.isReady) {
            loadWhenReady(tab.id, url)
            return
        }
        ensureBrowser(tab, url)
    }

    /** Creates the tab's browser if it has somewhere to go and the
     *  engine + transport gates allow it. For a TOR tab there is
     *  no browser to create in this process — "ensuring" it means
     *  the Tor child is running with the current tab set (the
     *  fail-closed wall: not READY -> nothing happens at all). */
    fun ensureBrowser(tab: TabState, urlOverride: String? = null) {
        // D-01: selection, reopen and engine-ready replays reach
        // the engine through here without passing load() — the
        // same onion gate applies to the effective URL, so a
        // non-Tor tab can never be given a browser for an onion
        // address by any path.
        val effectiveUrl = urlOverride ?: tab.url
        if (effectiveUrl.isNotBlank() &&
            OnionGate.decide(tab.kind, effectiveUrl) == OnionGate.Decision.ROUTE_TO_TOR
        ) {
            routeOnionToTor(effectiveUrl)
            return
        }
        if (tab.kind == TabKind.TOR) {
            if (!tor.ready) return
            if (torProcess.isRunning) {
                torProcess.writeSession(torTabs(), tabStore.selectedId)
                torProcess.sendCommand(TorCommand.Type.FOCUS_TAB, tab.id)
            } else {
                spawnTorChild()
            }
            bump()
            return
        }
        if (host.hasBrowser(tab.id)) {
            val url = urlOverride ?: tab.url
            if (url.isNotBlank()) host.navigate(tab.id, url)
            return
        }
        val url = urlOverride ?: tab.url
        if (url.isBlank()) return
        if (!host.isReady) {
            loadWhenReady(tab.id, url)
            return
        }
        host.createBrowser(tab.id, tab.kind, url)
        bump()
    }

    fun reload(tab: TabState) {
        if (tab.kind == TabKind.TOR) {
            torProcess.sendCommand(TorCommand.Type.RELOAD, tab.id)
            return
        }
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
        if (tab.kind == TabKind.TOR) {
            torProcess.sendCommand(TorCommand.Type.STOP, tab.id)
            return
        }
        host.browserFor(tab.id)?.stopLoad()
    }

    fun goBack(tab: TabState) {
        if (tab.kind == TabKind.TOR) {
            torProcess.sendCommand(TorCommand.Type.BACK, tab.id)
            return
        }
        host.browserFor(tab.id)?.goBack()
    }

    fun goForward(tab: TabState) {
        if (tab.kind == TabKind.TOR) {
            torProcess.sendCommand(TorCommand.Type.FORWARD, tab.id)
            return
        }
        host.browserFor(tab.id)?.goForward()
    }

    // -- bookmarks / protection ---------------------------------------------------

    /** Opens a toolbar destination (1.2.0, parity item 1): the
     *  star beside the shield and the 3-dot menu's surface
     *  entries route through the SHARED mapping
     *  (ChromeLogic.subScreenFor — the same one the phone's pins
     *  hold), translated to this window's Panel state. */
    fun openToolbarDestination(destination: ToolbarDestination) {
        panel = when (ChromeLogic.subScreenFor(destination)) {
            SubScreen.FAVORITES -> Panel.FAVORITES
            SubScreen.SETTINGS -> Panel.SETTINGS
            SubScreen.ABOUT -> Panel.ABOUT
            else -> panel
        }
        bump()
    }

    fun isBookmarked(tab: TabState): Boolean = bookmarks.contains(tab.url)
    fun isFavorite(tab: TabState): Boolean = isBookmarked(tab)

    fun toggleBookmark(tab: TabState) {
        if (tab.url.isBlank()) return
        if (bookmarks.contains(tab.url)) {
            bookmarks.remove(tab.url)
        } else {
            bookmarks.add(tab.kind, tab.url, tab.title, System.currentTimeMillis())
        }
        bump()
    }

    fun toggleFavorite(tab: TabState) = toggleBookmark(tab)

    /** Imports favorites from a Netscape HTML, Firefox JSON or
     *  Chromium Bookmarks file (see FavoritesImportDesktop for
     *  the desktop parser — a superset of the shared parser).
     *  The STORE side is the shared one (1.2.0 convergence):
     *  parsed entries land through BookmarksStore.importFavorites
     *  with their folder paths in the store's own folder field,
     *  deduped against the library and within the file, persisted
     *  once. Returns the added entries + skipped count the panel
     *  reports. */
    fun importFavorites(file: File): FavoritesMerge {
        val parsed = FavoritesImportDesktop.parseAuto(file.readText())
        val existing = bookmarks.all.map { it.url }.toSet()
        val result = bookmarks.importFavorites(
            parsed.map { Bookmark(it.url, it.title, it.addedAtMs, it.folder) },
        )
        val added = parsed.filter { it.url !in existing }
            .distinctBy { it.url }
        bump()
        return FavoritesMerge(added, result.skipped)
    }

    /** Exports all favorites as a Netscape HTML bookmark file
     *  (folders preserved from the store's folder field);
     *  returns the number exported. */
    fun exportFavorites(file: File): Int {
        val favorites = bookmarks.all.map {
            ImportedFavorite(it.url, it.title, it.addedAtMs, it.folder)
        }
        file.writeText(FavoritesImportDesktop.toNetscapeHtml(favorites))
        return favorites.size
    }

    fun protectionOn(tab: TabState): Boolean {
        uiFor(tab.id).protectionOverride?.let { return it }
        val host = RequestHost.of(tab.url)
        return SitePolicy.effectiveTrackingProtection(siteSettings.overrideFor(host))
    }

    fun protectionSource(tab: TabState): SitePolicy.Source {
        if (uiFor(tab.id).protectionOverride != null) return SitePolicy.Source.USER
        val host = RequestHost.of(tab.url)
        return if (siteSettings.overrideFor(host)?.trackingProtection != null) {
            SitePolicy.Source.USER
        } else {
            SitePolicy.Source.DEFAULT
        }
    }

    fun setProtection(tab: TabState, on: Boolean) {
        if (tab.kind == TabKind.NORMAL) {
            val host = RequestHost.of(tab.url)
            if (host.isNotBlank()) {
                siteSettings.setTrackingProtection(host, on)
                unprotected = sitesWithShieldsOff()
                this.host.protectionChanged()
            }
        } else {
            uiFor(tab.id).protectionOverride = on
        }
        // Cosmetic filtering follows the same switch (1.5.0):
        // apply it to the live page now that the new state is
        // recorded. (A Tor tab has no browser in this process —
        // the call is a no-op there; the Tor window's own
        // controller drives its host.)
        host.setCosmeticEnabled(tab.id, on)
        bump()
    }

    // -- Tor gate -------------------------------------------------------------------

    fun torTabs(): List<TabState> = tabStore.tabs.filter { it.kind == TabKind.TOR }

    /** Spawns the Tor child pinned to the live daemon's port,
     *  carrying the current Tor tab set. READY is the only door:
     *  no READY, no child, no Tor browsing — fail-closed. */
    private fun spawnTorChild() {
        if (!tor.ready) return
        val port = tor.socksPort
        if (port !in 1..65535) return
        torProcess.spawn(torTabs(), tabStore.selectedId, port)
    }

    /** Makes sure the Tor child exists for the current tab set:
     *  spawn it, or sync the set into the running child. */
    fun syncTorChild() {
        if (!tor.ready) return
        if (torProcess.isRunning) {
            torProcess.writeSession(torTabs(), tabStore.selectedId)
        } else {
            spawnTorChild()
        }
    }

    /** The Tor session surface's action: open the Tor window, or
     *  bring the running one forward. */
    fun openTorWindow() {
        if (!tor.ready) return
        if (torProcess.isRunning) {
            torProcess.raise()
        } else {
            spawnTorChild()
        }
        bump()
    }

    /** Called from the chrome whenever the Tor state changes:
     *  keeps the shared tab store's transport gate in sync and
     *  opens the pending Tor tab the moment READY lands. */
    fun syncTorGate() {
        val wasReady = tabStore.torTransportReady
        tabStore.torTransportReady = tor.ready
        if (tor.ready && !wasReady) {
            if (pendingTorTab) {
                pendingTorTab = false
                // A routed .onion URL (D-01) becomes the pending
                // tab's address; a plain pending Tor tab opens
                // blank as before.
                val onionUrl = pendingOnionUrl
                pendingOnionUrl = null
                tabStore.open(TabKind.TOR, onionUrl ?: "")?.let { bump() }
            }
            // Tor tabs exist (pending, restored, or recorded
            // URLs from before READY): their browsing home is
            // the Tor child — spawn it now, and only now.
            if (torTabs().isNotEmpty()) spawnTorChild()
        }
        bump()
    }

    private fun onTorTransportLost() {
        // Runs on the Tor manager's own thread, inside its
        // teardown path: exit the child HERE, before the daemon
        // finishes stopping — the browsing process dies with or
        // before its proxy, never after it. (Blocking this
        // thread briefly is the correct price; the UI thread
        // only takes the state change.) The Tor TabStates stay
        // in the strip showing the transport surface — they hold
        // no browser in this process and load nothing.
        torProcess.requestExit()
        torProcess.clearSessionFiles()
        onEdt {
            tabStore.torTransportReady = false
            bump()
        }
    }

    fun startTor() {
        tor.start()
    }

    fun stopTor() {
        pendingTorTab = false
        pendingOnionUrl = null
        // Ordered teardown, fail-closed: the Tor child exits
        // FIRST (stop marker, bounded wait, destroy ladder),
        // the session hand-off is cleared, and only then does
        // the daemon stop. There is no moment where a live Tor
        // browser faces a dead proxy.
        torProcess.requestExit()
        torProcess.clearSessionFiles()
        tor.stop()
        tabStore.torTransportReady = false
        bump()
    }

    // -- TorProcessHost.Events ------------------------------------------------

    override fun onTorWindowRunning() {
        onEdt { bump() }
    }

    override fun onTorWindowExited(exitCode: Int?) {
        // The Tor tabs stay in the strip; the session surface
        // offers to reopen the window. The transport is the
        // manager's business and is untouched by the window's
        // exit.
        onEdt { bump() }
    }

    override fun onTorWindowFailed(detail: String) {
        // The detail is the child's own captured error, mirrored
        // by TorProcessHost.failureDetail onto the session
        // surface. Nothing was loaded — the child either never
        // started or tore its session down.
        onEdt { bump() }
    }

    /** The Tor window's Settings / About hand-back (1.2.0,
     *  parity item 1): the child named a toolbar destination
     *  whose behavior is OPEN_*_IN_MAIN (ChromeLogic.torActionFor).
     *  The name is resolved through the shared destination ->
     *  sub-screen -> panel path, never trusted raw — an unknown
     *  name opens nothing — and this window comes forward, since
     *  the user is standing in the Tor window when they ask. */
    override fun onTorSurfaceRequest(destination: String) {
        val target = runCatching { ToolbarDestination.valueOf(destination) }
            .getOrNull() ?: return
        if (target == ToolbarDestination.FAVORITES) return
        onEdt {
            openToolbarDestination(target)
            raiseWindow()
        }
    }

    override fun onTorLiveTabs(tabs: List<TabState>, selectedId: String?) {
        onEdt {
            val merged = TorSessionSync.mergeLive(
                parentTorTabs = torTabs(),
                liveTabs = tabs,
                liveSelectedId = selectedId,
                tombstones = torTombstones,
                syncSelection = tabStore.selected?.kind == TabKind.TOR,
            )
            // A tombstone is spent once the child stops
            // reporting the tab (it has processed the close).
            val liveIds = tabs.map { it.id }.toSet()
            torTombstones.retainAll { it in liveIds }
            tabStore.importTorTabs(merged.tabs, merged.selectedTorId)
            bump()
        }
    }

    // -- clear data / shutdown --------------------------------------------------------

    fun clearBrowsingData() {
        history.clear()
        host.clearGlobalCookies()
        // Private tabs close with their storage (in-memory
        // contexts — closing IS the wipe). Tor stops: stopTor
        // exits the Tor child first and its profile is wiped
        // with the session, then the ephemeral tabs close here.
        stopTor()
        closeAllEphemeral()
        desktopSettings.cacheWipePending = true
        toast(Strings.get("clear_data_done"))
        bump()
    }

    fun shutdown() {
        if (settings.clearOnExit) {
            history.clear()
            runCatching { host.clearGlobalCookies() }
            desktopSettings.cacheWipePending = true
            // Clear-on-exit (1.3.0): the persisted tab session is
            // browsing state too — no file outlives a run the
            // setting governed. (Persistence was already
            // suppressed while ON; this covers a file written
            // before a mid-run toggle.)
            SessionFile.delete(sessionFile)
            lastPersistedSessionJson = null
        } else {
            // Backstop flush (the phone's onStop/onCleared twin):
            // normally a no-op — bump() already persisted every
            // change — but a final state can never be lost to an
            // unusual exit path.
            persistSession()
        }
        // The Tor child exits before the daemon dies (the same
        // ordering as stopTor — the browsing process never
        // outlives its proxy).
        torProcess.requestExit()
        torProcess.clearSessionFiles()
        tor.shutdown()
        host.disposeAll()
    }

    // -- CefHostEvents ------------------------------------------------------------------

    override fun onEngineReady() {
        val loads = pendingLoads.toMap()
        pendingLoads.clear()
        for ((tabId, url) in loads) {
            tabStore.tabs.firstOrNull { it.id == tabId }?.let { ensureBrowser(it, url) }
        }
        bump()
    }

    override fun onTabBrowserReady(tabId: String) {
        // A private tab's browser arrived asynchronously (its
        // isolated context was created on the CEF UI thread):
        // the bump makes the chrome re-run its attach pass.
        onEdt { bump() }
    }

    override fun onPrivateIsolationFailed(tabId: String) {
        // Fail-closed, never a fallback: the tab gets NO browser
        // and shows why, instead of browsing un-isolated on the
        // global context (the 1.0.2 Windows defect).
        onEdt {
            uiFor(tabId).error = Strings.get("dt_private_isolation_failed")
            tabStore.update(tabId) { it.copy(loading = false) }
            bump()
        }
    }

    override fun onTabUrl(tabId: String, url: String) {
        onEdt {
            tabStore.update(tabId) { if (it.url == url) it else it.copy(url = url) }
            bump()
        }
    }

    override fun onTabTitle(tabId: String, title: String) {
        onEdt {
            tabStore.update(tabId) { if (it.title == title) it else it.copy(title = title) }
            recordHistory(tabId)
            bump()
        }
    }

    override fun onTabLoading(tabId: String, loading: Boolean, canGoBack: Boolean, canGoForward: Boolean) {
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
        onEdt {
            recordHistory(tabId)
            bump()
        }
    }

    private fun recordHistory(tabId: String) {
        val tab = tabStore.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.url.isBlank()) return
        // The store itself refuses non-normal kinds — the gate is
        // in PrivacyRules, enforced again inside HistoryStore.
        history.record(tab.kind, tab.url, tab.title, System.currentTimeMillis())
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

    fun findInPage(tab: TabState, query: String, forward: Boolean, next: Boolean) {
        if (tab.kind == TabKind.TOR) {
            // Find for a Tor tab happens in the Tor window (its
            // own find bar): bring the window forward instead of
            // pretending this process can search a page it does
            // not hold.
            openTorWindow()
            return
        }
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

    override fun onRequestBlocked(tabId: String, category: Int) {
        shields.onBlocked(tabId, category)
        bump()
    }

    override fun onCosmeticHidden(tabId: String, count: Int) {
        cosmetic.set(tabId, count)
        bump()
    }

    override fun isProtectionOn(tabId: String): Boolean {
        val tab = tabStore.tabs.firstOrNull { it.id == tabId } ?: return true
        return protectionOn(tab)
    }

    /** Read on the engine's threads, so never changed in place. */
    @Volatile private var unprotected = sitesWithShieldsOff()

    private fun sitesWithShieldsOff(): Set<String> =
        siteSettings.allOverrides().filterValues { it.trackingProtection == false }.keys

    override fun unprotectedSites(): Set<String> = unprotected

    override fun onPopup(sourceTabId: String, targetUrl: String) {
        onEdt {
            val source = tabStore.tabs.firstOrNull { it.id == sourceTabId } ?: return@onEdt
            // D-01: a popup to an .onion address from a non-Tor
            // tab is routed to Tor space, never adopted as a
            // same-kind tab (adoption records the URL before
            // load() could gate it).
            if (OnionGate.decide(source.kind, targetUrl) == OnionGate.Decision.ROUTE_TO_TOR) {
                routeOnionToTor(targetUrl)
                return@onEdt
            }
            if (source.kind == TabKind.TOR && !tor.ready) return@onEdt
            val tab = tabStore.open(source.kind, targetUrl) ?: return@onEdt
            bump()
            load(tab, targetUrl)
        }
    }

    override fun onAuth(tabId: String, host: String, realm: String, callback: CefAuthCallback) {
        onEdt {
            if (pendingAuth != null) {
                callback.cancel()
            } else {
                pendingAuth = AuthRequest(tabId, host, realm, callback)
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
                ShortcutAction.NEW_TAB -> newTab(TabKind.NORMAL)
                ShortcutAction.CLOSE_TAB -> closeTab(tabId)
                ShortcutAction.REOPEN_CLOSED -> reopenClosed()
                ShortcutAction.FOCUS_ADDRESS -> addressFocusTick++
                ShortcutAction.RELOAD -> tab?.let { reload(it) }
                ShortcutAction.FIND -> tab?.let { uiFor(it.id).findOpen = true; bump() }
                ShortcutAction.NEXT_TAB -> {
                    val tabs = tabStore.tabs
                    if (tabs.size > 1 && tab != null) {
                        val next = tabs[(tabs.indexOf(tab) + 1) % tabs.size]
                        selectTab(next.id)
                    }
                }
                ShortcutAction.ZOOM_IN -> tab?.let { zoom(it, +0.25) }
                ShortcutAction.ZOOM_OUT -> tab?.let { zoom(it, -0.25) }
                ShortcutAction.ZOOM_RESET -> tab?.let { zoom(it, 0.0, absolute = true) }
            }
        }
    }

    fun requestAddressFocus() {
        addressFocusTick++
    }

    fun openFind(tab: TabState) {
        uiFor(tab.id).findOpen = true
        bump()
    }

    fun zoomIn(tab: TabState) = zoom(tab, +0.25)
    fun zoomOut(tab: TabState) = zoom(tab, -0.25)
    fun zoomReset(tab: TabState) = zoom(tab, 0.0, absolute = true)

    private fun zoom(tab: TabState, delta: Double, absolute: Boolean = false) {
        val ui = uiFor(tab.id)
        ui.zoomLevel = if (absolute) 0.0 else (ui.zoomLevel + delta).coerceIn(-2.0, 3.0)
        if (tab.kind == TabKind.TOR) {
            torProcess.sendCommand(
                when {
                    absolute -> TorCommand.Type.ZOOM_RESET
                    delta > 0 -> TorCommand.Type.ZOOM_IN
                    else -> TorCommand.Type.ZOOM_OUT
                },
                tab.id,
            )
        } else {
            host.browserFor(tab.id)?.setZoomLevel(ui.zoomLevel)
        }
        bump()
    }

    override fun prepareDownload(
        tabId: String, url: String, suggestedName: String, downloadId: Int,
    ): File? {
        // Called on a CEF thread and must answer synchronously —
        // the store write is funneled to the EDT and waited on.
        var target: File? = null
        val block = {
            val tab = tabStore.tabs.firstOrNull { it.id == tabId }
            val name = dedupeName(DownloadProgress.fileNameFor(suggestedName.ifBlank { null }, url))
            val file = File(dirs.downloadsDir, name)
            // Recorded for EVERY tab kind: a download is a
            // deliberate act and the saved file lands in the
            // shared Downloads folder regardless — the record
            // matches the file's existence (the Android edition's
            // SB2-06 disposition, and its copy says so there too).
            downloads.add(
                DownloadRecord(
                    id = downloadId.toString(),
                    url = url,
                    fileName = name,
                    startedAtMs = System.currentTimeMillis(),
                    state = DownloadState.ACTIVE,
                ),
            )
            if (tab != null) toast(Strings.fmt("download_started", name))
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

    fun cancelDownload(recordId: String) {
        recordId.toIntOrNull()?.let { host.cancelDownload(it) }
    }

    /** Opens a URL in the current tab when it may take it, else in
     *  a new normal tab (bookmarks/history rows). */
    fun openUrl(url: String) {
        val selected = selectedTab
        if (selected != null && selected.kind == TabKind.NORMAL) {
            panel = Panel.NONE
            load(selected, url)
        } else {
            newTab(TabKind.NORMAL, url)
        }
    }

    private fun onEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block()
        else SwingUtilities.invokeLater(block)
    }
}
