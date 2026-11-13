package net.sentinelsafeguard.browserapp.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import net.sentinelsafeguard.browserapp.data.HistoryEntry
import net.sentinelsafeguard.browserapp.data.HistoryStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SearchEngine
import net.sentinelsafeguard.browserapp.data.SettingsStore
import net.sentinelsafeguard.browserapp.engine.AuthChallenge
import net.sentinelsafeguard.browserapp.engine.BrowserRuntime
import net.sentinelsafeguard.browserapp.engine.Downloads
import net.sentinelsafeguard.browserapp.engine.ExtensionState
import net.sentinelsafeguard.browserapp.engine.SessionHost
import net.sentinelsafeguard.browserapp.engine.TabHostEvent
import net.sentinelsafeguard.browserapp.tor.TorManager
import net.sentinelsafeguard.browserapp.tor.TorReadiness
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.tor.TorSyncFile
import net.sentinelsafeguard.browserapp.tor.TorTransportState
import net.sentinelsafeguard.browserapp.tabs.NavTarget
import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.ShieldCounts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import org.mozilla.geckoview.GeckoSession
import java.io.File

// ---------------------------------------------------------------------------
// The browser's state hub. The pure TabStore decides; this class
// applies engine events to it, runs the privacy gate on every
// write path (history/bookmarks — the stores re-check too), and
// exposes one immutable snapshot to Compose.
// ---------------------------------------------------------------------------

data class BrowserUiState(
    val tabs: List<TabState> = emptyList(),
    val selectedId: String? = null,
    val canReopenClosed: Boolean = false,
    val selectedShields: Int = 0,
    val errorByTab: Map<String, String> = emptyMap(),
    val findResult: Pair<Int, Int>? = null,
    val torState: TorTransportState = TorTransportState(),
    val pendingAuth: AuthChallenge? = null,
    val fullScreenTabId: String? = null,
) {
    val selected: TabState? get() = tabs.firstOrNull { it.id == selectedId }
}

class BrowserViewModel(app: Application) : AndroidViewModel(app) {
    private val filesDir: File = app.filesDir

    val bookmarksStore = BookmarksStore(JsonFile(File(filesDir, "bookmarks.json")))
    val historyStore = HistoryStore(JsonFile(File(filesDir, "history.json")))
    val downloadsStore = DownloadsStore(JsonFile(File(filesDir, "downloads.json")))
    val settingsStore = SettingsStore(JsonFile(File(filesDir, "settings.json")))

    private val tabStore = TabStore()
    private val shields = ShieldCounts()
    private val errors = mutableMapOf<String, String>()

    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state

    val torManager = TorManager(app.applicationContext)
    val torStateFlow: StateFlow<TorTransportState> = torManager.state

    private val _pendingAuth = MutableStateFlow<AuthChallenge?>(null)
    val pendingAuth: StateFlow<AuthChallenge?> = _pendingAuth

    private val _fullScreen = MutableStateFlow(false)
    val fullScreen: StateFlow<Boolean> = _fullScreen

    private val _bookmarks = MutableStateFlow(bookmarksStore.all)
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks

    private val _history = MutableStateFlow(historyStore.all)
    val history: StateFlow<List<HistoryEntry>> = _history

    val ublockState: StateFlow<ExtensionState> = BrowserRuntime.ublockState
    val downloadRecords = Downloads.records
    val lastDownloadStarted = Downloads.lastStarted

    val host = SessionHost(
        appContext = app.applicationContext,
        events = { event -> onHostEvent(event) },
        historyRecorder = { kind, url, title ->
            if (historyStore.record(kind, url, title, System.currentTimeMillis())) {
                _history.value = historyStore.all
            }
        },
    )

    init {
        Downloads.init(downloadsStore)
        torManager.onProxyLost = { onTorProxyLost() }
        // Warm the runtime so the first navigation and the uBlock
        // install do not wait on first tap.
        BrowserRuntime.get(app.applicationContext)
        if (tabStore.tabs.isEmpty()) {
            tabStore.open(TabKind.NORMAL)
            publish()
        }
    }

    private fun publish() {
        _state.value = BrowserUiState(
            tabs = tabStore.tabs,
            selectedId = tabStore.selectedId,
            canReopenClosed = tabStore.canReopenClosed,
            selectedShields = tabStore.selectedId?.let { shields.totalFor(it) } ?: 0,
            errorByTab = errors.toMap(),
            findResult = _state.value.findResult,
            torState = torManager.state.value.copy(),
            pendingAuth = _pendingAuth.value,
            fullScreenTabId = if (_fullScreen.value) tabStore.selectedId else null,
        )
    }

    // -- navigation -------------------------------------------------

    fun submitAddress(raw: String) {
        val tab = tabStore.selected ?: return
        val template = settingsStore.searchEngine.template
        when (val target = UrlLogic.resolveInput(raw, template)) {
            is NavTarget.Url -> load(tab, target.url)
            is NavTarget.Search -> load(tab, UrlLogic.searchUrl(template, target.query))
            NavTarget.None -> Unit
        }
    }

    fun openUrl(url: String, kind: TabKind = TabKind.NORMAL) {
        val tab = tabStore.open(kind, url) ?: return
        publish()
        load(tab, url)
    }

    fun handleViewIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val scheme = data.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") {
            openUrl(data.toString())
        }
    }

    private fun load(tab: TabState, url: String) {
        // TOR tabs are NEVER loaded in the main process (crew-2
        // audit SB2-01): every navigation path funnels through
        // here — address submit, reopen, list-surface opens — so
        // this single guard closes the whole class. Before this
        // guard, reopening a closed TOR tab (or submitting an
        // address with a TOR tab selected) reached SessionHost in
        // this process, whose proxy check then threw. A TOR tab's
        // page loads only in Tor space, on the Tor runtime.
        if (tab.kind == TabKind.TOR) return
        errors.remove(tab.id)
        host.sessionFor(tabStore.tabs.first { it.id == tab.id }).loadUri(url)
        publish()
    }

    fun reloadOrStop() {
        val tab = tabStore.selected ?: return
        val session = host.peekSession(tab.id) ?: return
        if (tab.loading) session.stop() else session.reload()
    }

    fun goBack() {
        val tab = tabStore.selected ?: return
        host.peekSession(tab.id)?.goBack()
    }

    fun goForward() {
        val tab = tabStore.selected ?: return
        host.peekSession(tab.id)?.goForward()
    }

    // -- tabs --------------------------------------------------------

    fun newTab(kind: TabKind) {
        tabStore.open(kind)
        publish()
    }

    fun selectTab(id: String) {
        if (tabStore.select(id)) publish()
    }

    fun closeTab(id: String) {
        val closed = tabStore.close(id) ?: return
        host.closeTab(id)
        shields.forgetTab(id)
        errors.remove(id)
        if (tabStore.tabs.isEmpty()) {
            if (settingsStore.clearOnExit) {
                BrowserRuntime.clearEngineData(getApplication()) { }
                historyStore.clear()
                _history.value = historyStore.all
            }
            // A browser with no tabs keeps one blank normal tab —
            // the tray's "no tabs" state is reachable only before
            // first open, never as a dead end.
            tabStore.open(TabKind.NORMAL)
        }
        publish()
    }

    fun reopenClosed() {
        val tab = tabStore.reopenClosed() ?: return
        publish()
        if (tab.url.isNotBlank()) load(tab, tab.url)
    }

    fun closeAllPrivate() {
        val closing = tabStore.closeAllEphemeral()
        closing.forEach {
            host.closeTab(it.id)
            shields.forgetTab(it.id)
        }
        if (tabStore.tabs.isEmpty()) tabStore.open(TabKind.NORMAL)
        publish()
    }

    fun sessionForSelected(): GeckoSession? {
        val tab = tabStore.selected ?: return null
        // TOR tabs are hosted ONLY in the :tor process. The main
        // process never creates a Gecko session for one.
        if (tab.kind == TabKind.TOR) return null
        if (tab.url.isBlank()) return null
        return host.sessionFor(tab)
    }

    // -- Tor ------------------------------------------------------------

    fun startTor() {
        torManager.start()
        publish()
    }

    fun stopTor() {
        torManager.stop()
        tabStore.torTransportReady = false
        publish()
    }

    /** Syncs the TorManager readiness flag into the pure store —
     *  called by the UI layer whenever the tor flow changes. */
    fun syncTorReadiness() {
        val ready = torManager.state.value.isReady
        if (tabStore.torTransportReady != ready) tabStore.torTransportReady = ready
        publish()
    }

    /** Creates (or returns the existing) Tor tab record in the
     *  main store. NO session is created here — the caller writes
     *  the sync file and launches TorActivity. Returns null while
     *  the transport is not READY. */
    fun newTorTab(url: String = ""): TabState? {
        syncTorReadiness()
        val tab = tabStore.open(TabKind.TOR, url) ?: return null
        publish()
        return tab
    }

    fun torTabs(): List<TabState> = tabStore.tabsOfKind(TabKind.TOR)

    /** Writes the sync file the :tor process will read. */
    fun writeTorSync(selectedId: String?) {
        TorSyncFile.write(getApplication(), tabStore.tabsOfKind(TabKind.TOR), selectedId)
    }

    /** Re-reads the sync file after TorActivity returns and merges
     *  it into the store. */
    fun importTorSync() {
        val (tabs, selected) = TorSyncFile.read(getApplication())
        tabStore.importTorTabs(tabs, selected)
        publish()
    }

    fun closeTorTabFromTray(id: String) {
        tabStore.tabs.firstOrNull { it.id == id } ?: return
        tabStore.close(id)
        // Tray close is FINAL (SB2-08): purge the closed-stack
        // entry the close just pushed, or the tray's reopen button
        // could resurrect a Tor tab the user deliberately closed.
        tabStore.purgeClosed(id)
        writeTorSync(tabStore.selectedId)
        publish()
        // If that was the last Tor tab, wipe the shared Tor context
        // at next Tor space open is handled there; if Tor is not
        // running there is no Tor runtime here to wipe with — the
        // main process NEVER wipes the Tor context (wrong runtime).
    }

    private fun onTorProxyLost() {
        // FAIL-CLOSED: every Tor tab record stays in the tray as a
        // record, but its transport is dead — readiness drops so
        // reopen is refused, and TorActivity (if open) closes its
        // own sessions from its own broadcast receiver.
        tabStore.torTransportReady = false
        publish()
    }

    fun torSocksPort(): Int = torManager.currentSocksPort()

    // -- auth / fullscreen ----------------------------------------------

    fun answerAuth(username: String?, password: String?) {
        val challenge = _pendingAuth.value ?: return
        _pendingAuth.value = null
        host.respondToAuth(challenge.tabId, username, password)
        publish()
    }

    fun uBlockOptionsUrl(): String? = BrowserRuntime.installer.optionsPageUrl()
    fun uBlockVersion(): String? = BrowserRuntime.installer.extensionVersion()

    /** Filter-list info read from the bundled extension's OWN
     *  assets/assets.json at runtime — real shipped data (list
     *  titles the bundle declares as filter content), not a
     *  hardcoded claim. Null when the file cannot be read. */
    fun uBlockListsSummary(): String? = runCatching {
        val text = getApplication<Application>().assets
            .open("extensions/ublock-origin/assets/assets.json")
            .bufferedReader().readText()
        val root = org.json.JSONObject(text)
        val titles = mutableListOf<String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = root.optJSONObject(key) ?: continue
            if (entry.optString("content") == "filters") {
                entry.optString("title").takeIf { it.isNotBlank() }?.let { titles += it }
            }
        }
        if (titles.isEmpty()) null else titles.sorted().joinToString(", ")
    }.getOrNull()

    // -- page actions -------------------------------------------------

    fun toggleBookmark() {
        val tab = tabStore.selected ?: return
        if (!PrivacyRules.canBookmark(tab.kind) || tab.url.isBlank()) return
        if (bookmarksStore.contains(tab.url)) {
            bookmarksStore.remove(tab.url)
        } else {
            bookmarksStore.add(tab.kind, tab.url, tab.title, System.currentTimeMillis())
        }
        _bookmarks.value = bookmarksStore.all
    }

    fun isBookmarked(url: String): Boolean = bookmarksStore.contains(url)

    fun removeBookmark(url: String) {
        if (bookmarksStore.remove(url)) _bookmarks.value = bookmarksStore.all
    }

    fun clearHistory() {
        historyStore.clear()
        _history.value = historyStore.all
    }

    fun toggleTabProtection() {
        val tab = tabStore.selected ?: return
        val updated = tab.copy(trackingProtection = !tab.trackingProtection)
        tabStore.update(tab.id) { updated }
        host.setTrackingProtection(updated, updated.trackingProtection)
        publish()
    }

    fun toggleDesktopMode() {
        val tab = tabStore.selected ?: return
        val updated = tab.copy(desktopMode = !tab.desktopMode)
        tabStore.update(tab.id) { updated }
        host.setDesktopMode(updated, updated.desktopMode)
        publish()
    }

    fun tabShieldsTotal(tabId: String): Int = shields.totalFor(tabId)

    // -- find in page --------------------------------------------------

    private var lastFindQuery: String = ""

    fun findInPage(query: String) {
        val tab = tabStore.selected ?: return
        val session = host.peekSession(tab.id) ?: return
        lastFindQuery = query
        if (query.isBlank()) {
            session.finder.clear()
            setFindResult(null)
            return
        }
        session.finder.find(query, GeckoSession.FINDER_FIND_FORWARD).accept { result ->
            if (result != null) {
                setFindResult(if (result.found) result.current to result.total else 0 to 0)
            }
        }
    }

    /** Stepping re-runs the finder on the last query — GeckoView's
     *  finder advances to the next/previous match for a repeated
     *  query, which is the engine's own stepping contract. */
    fun findNext(backwards: Boolean) {
        val tab = tabStore.selected ?: return
        val session = host.peekSession(tab.id) ?: return
        if (lastFindQuery.isBlank()) return
        val flags = if (backwards) {
            GeckoSession.FINDER_FIND_FORWARD or GeckoSession.FINDER_FIND_BACKWARDS
        } else {
            GeckoSession.FINDER_FIND_FORWARD
        }
        session.finder.find(lastFindQuery, flags).accept { result ->
            if (result != null) {
                setFindResult(if (result.found) result.current to result.total else 0 to 0)
            }
        }
    }

    fun clearFind() {
        val tab = tabStore.selected ?: return
        host.peekSession(tab.id)?.finder?.clear()
        lastFindQuery = ""
        setFindResult(null)
    }

    private fun setFindResult(result: Pair<Int, Int>?) {
        _state.value = _state.value.copy(findResult = result)
    }

    // -- data ----------------------------------------------------------

    fun clearBrowsingData(onDone: (Boolean) -> Unit) {
        // Full per-context shape (crew-2 audit SB2-03). The old
        // version cleared only the main runtime's default data +
        // the history list; it never reached per-private contexts
        // of OPEN private tabs, the Tor context (another process's
        // runtime), Tor tab records, or the Tor sync/port files —
        // while the dialog copy implied a complete clear.
        // (a)+(b) Close every ephemeral tab in THIS process:
        // host.closeTab wipes each private tab's own engine
        // context on close; Tor tab records are removed and their
        // closed-stack entries purged.
        val closing = tabStore.closeAllEphemeral()
        closing.forEach {
            host.closeTab(it.id)
            shields.forgetTab(it.id)
            errors.remove(it.id)
        }
        tabStore.removeAllTorTabs()
        if (tabStore.tabs.isEmpty()) tabStore.open(TabKind.NORMAL)
        // (c)+(d) The Tor context itself lives in the :tor
        // process. Delete both Tor files here, leave the wipe
        // marker TorRuntime honors before the first load on its
        // next creation, and — if Tor space is open right now —
        // broadcast so it closes its sessions, wipes the context
        // on its own runtime immediately, and leaves.
        runCatching {
            File(filesDir, TorSyncFile.FILE_NAME).delete()
            File(filesDir, TorSyncFile.PORT_FILE_NAME).delete()
            File(filesDir, TorSyncFile.WIPE_FILE_NAME).writeText("pending")
        }
        runCatching {
            val app = getApplication<Application>()
            app.sendBroadcast(
                Intent(net.sentinelsafeguard.browserapp.tor.TorActivity.ACTION_CLEAR_DATA)
                    .setPackage(app.packageName),
            )
        }
        publish()
        // (a) The main runtime's engine data + the history list.
        // (e) Bookmarks, downloaded files and the downloads LIST
        // are kept — the dialog copy says exactly that.
        BrowserRuntime.clearEngineData(getApplication()) { ok ->
            if (ok) {
                historyStore.clear()
                _history.value = historyStore.all
            }
            onDone(ok)
        }
    }

    fun setSearchEngine(engine: SearchEngine) {
        settingsStore.searchEngine = engine
    }

    fun setClearOnExit(value: Boolean) {
        settingsStore.clearOnExit = value
    }

    // -- engine events ---------------------------------------------------

    private fun onHostEvent(event: TabHostEvent) {
        when (event) {
            is TabHostEvent.LocationChanged -> {
                tabStore.update(event.tabId) { it.copy(url = event.url) }
                // History title refresh rides the recorder on
                // title change too (below).
            }
            is TabHostEvent.TitleChanged -> {
                tabStore.update(event.tabId) { it.copy(title = event.title) }
                val tab = tabStore.tabs.firstOrNull { it.id == event.tabId }
                if (tab != null && tab.url.isNotBlank()) {
                    historyStore.record(tab.kind, tab.url, event.title, System.currentTimeMillis())
                    _history.value = historyStore.all
                }
            }
            is TabHostEvent.ProgressChanged ->
                tabStore.update(event.tabId) { it.copy(progress = event.progress) }
            is TabHostEvent.LoadStarted -> {
                shields.reset(event.tabId)
                errors.remove(event.tabId)
                tabStore.update(event.tabId) {
                    it.copy(url = event.url, loading = true, progress = 0)
                }
            }
            is TabHostEvent.LoadStopped ->
                tabStore.update(event.tabId) { it.copy(loading = false, progress = 100) }
            is TabHostEvent.BackForwardChanged ->
                tabStore.update(event.tabId) {
                    it.copy(canGoBack = event.canGoBack, canGoForward = event.canGoForward)
                }
            is TabHostEvent.ContentBlocked -> {
                shields.onBlocked(event.tabId, event.antiTrackingCategory)
            }
            is TabHostEvent.LoadError -> {
                errors[event.tabId] = event.category
                tabStore.update(event.tabId) { it.copy(loading = false) }
            }
            is TabHostEvent.AuthRequested -> {
                _pendingAuth.value = event.challenge
                publish()
                return
            }
            is TabHostEvent.FullScreenChanged -> {
                _fullScreen.value = event.fullScreen
                publish()
                return
            }
            is TabHostEvent.NewTabRequested -> {
                val from = tabStore.tabs.firstOrNull { it.id == event.fromTabId } ?: return
                if (from.kind == TabKind.TOR) return // Tor new-window is handled in Tor space
                val tab = tabStore.open(from.kind, event.url) ?: return
                publish()
                load(tab, event.url)
                return
            }
            is TabHostEvent.CloseRequested -> {
                closeTab(event.tabId)
                return
            }
        }
        publish()
    }
}
