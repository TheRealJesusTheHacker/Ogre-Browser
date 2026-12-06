package net.sentinelsafeguard.browserapp.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.FavoritesImport
import net.sentinelsafeguard.browserapp.data.ImportFavoritesResult
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import net.sentinelsafeguard.browserapp.data.HistoryEntry
import net.sentinelsafeguard.browserapp.data.HistoryStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SearchEngine
import net.sentinelsafeguard.browserapp.data.SessionFile
import net.sentinelsafeguard.browserapp.data.SessionPersistence
import net.sentinelsafeguard.browserapp.data.SettingsStore
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.data.SiteSettingsStore
import net.sentinelsafeguard.browserapp.engine.AuthChallenge
import net.sentinelsafeguard.browserapp.engine.BrowserRuntime
import net.sentinelsafeguard.browserapp.engine.Downloads
import net.sentinelsafeguard.browserapp.engine.ExtensionState
import net.sentinelsafeguard.browserapp.engine.SessionHost
import net.sentinelsafeguard.browserapp.engine.TabHostEvent
import net.sentinelsafeguard.browserapp.media.MediaPlaybackController
import net.sentinelsafeguard.browserapp.tor.OnionGate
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
    val siteSettingsStore = SiteSettingsStore(JsonFile(File(filesDir, "site-settings.json")))

    private val tabStore = TabStore()
    private val shields = ShieldCounts()
    private val errors = mutableMapOf<String, String>()

    /** The last serialized tab session actually written to the
     *  session file (1.3.1), for the write-coalescing compare in
     *  persistSession. Null = nothing written yet in this
     *  process (or persistence was wiped). Declared here, BEFORE
     *  the init block, because restore runs from init and writes
     *  it — a declaration below init would be re-initialized
     *  after init ran and silently forget the first write. */
    private var lastPersistedSessionJson: String? = null

    /** Restored NORMAL tabs whose page has not been loaded yet
     *  (1.3.9 lazy restore). Launch loads only the selected tab;
     *  every other restored tab keeps its url/title record and
     *  loads the first time it becomes selected (publish() is the
     *  single choke point every selection change flows through).
     *  A tab leaves this set when it loads or closes. Declared
     *  before init for the same reason as the field above. */
    private val pendingRestoreLoads = mutableSetOf<String>()

    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state

    val torManager = TorManager(app.applicationContext)
    val torStateFlow: StateFlow<TorTransportState> = torManager.state

    private val _pendingAuth = MutableStateFlow<AuthChallenge?>(null)
    val pendingAuth: StateFlow<AuthChallenge?> = _pendingAuth

    /** F-04 (1.3.1): an .onion URL that the load funnel refused
     *  in a non-Tor tab and rerouted to the Tor flow — the URL
     *  awaiting the UI's Tor entry (BrowserScreen's
     *  requestNewTorTab mechanism: start Tor, make the Tor tab
     *  for this URL, open Tor space). A URL is a request, not
     *  state: the UI consumes it exactly once via
     *  [consumeOnionTorRequest]. Null = no reroute pending. */
    private val _onionTorRequests = MutableStateFlow<String?>(null)
    val onionTorRequests: StateFlow<String?> = _onionTorRequests

    /** Takes the pending onion reroute, if any, and clears it —
     *  the UI calls this once per emitted URL. */
    fun consumeOnionTorRequest(): String? {
        val url = _onionTorRequests.value
        _onionTorRequests.value = null
        return url
    }

    private val _fullScreen = MutableStateFlow(false)
    val fullScreen: StateFlow<Boolean> = _fullScreen

    // -- update check (1.3.8, owner UPDATE STANDARD) -------------
    // State for the Settings/About update section. The check
    // itself lives in data/UpdateCheck.kt (Mail's pattern); the
    // auto-check runs once per process when Settings or About is
    // opened — never at launch, never from Tor space (see the
    // UpdateCheck doc for the privacy shape).
    private val _updateResult =
        MutableStateFlow<net.sentinelsafeguard.browserapp.data.UpdateCheck.Result?>(null)
    val updateResult: StateFlow<
        net.sentinelsafeguard.browserapp.data.UpdateCheck.Result?> = _updateResult

    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking

    private var updateAutoChecked = false

    /** Run the versions-feed check. [manual] = false is the
     *  once-per-process auto-check; the Settings button always
     *  runs. Never downloads, never installs — an Available
     *  result hands the user the products page, nothing more. */
    suspend fun checkForUpdates(manual: Boolean) {
        if (_updateChecking.value) return
        if (!manual && updateAutoChecked) return
        updateAutoChecked = true
        _updateChecking.value = true
        try {
            _updateResult.value =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        net.sentinelsafeguard.browserapp.data.UpdateCheck.fetch(
                            net.sentinelsafeguard.browserapp.BuildConfig.VERSION_CODE
                                .toLong(),
                        )
                    }.getOrElse { e ->
                        net.sentinelsafeguard.browserapp.data.UpdateCheck.Result.Failed(
                            e.message ?: "check failed",
                        )
                    }
                }
        } finally {
            _updateChecking.value = false
        }
    }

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

    // Background media playback (1.1.0): the controller consumes
    // the engine's media-session events (below), runs the pure
    // MediaLogic decisions, and drives the foreground service,
    // the hub, and audio focus. Its controls land back on this
    // host's per-tab engine media sessions.
    val mediaController = MediaPlaybackController(
        context = app.applicationContext,
        host = object : MediaPlaybackController.HostControls {
            override fun play(tabId: String) = host.mediaPlay(tabId)
            override fun pause(tabId: String) = host.mediaPause(tabId)
            override fun stop(tabId: String) = host.mediaStop(tabId)
            override fun next(tabId: String) = host.mediaNextTrack(tabId)
            override fun previous(tabId: String) = host.mediaPreviousTrack(tabId)
            override fun seekTo(tabId: String, positionSec: Double) =
                host.mediaSeekTo(tabId, positionSec)
            override fun seekForward(tabId: String) = host.mediaSeekForward(tabId)
            override fun seekBackward(tabId: String) = host.mediaSeekBackward(tabId)
            override fun focusChange(tabId: String, geckoChange: Int) =
                host.mediaFocusChange(tabId, geckoChange)
            override fun artwork(tabId: String) = host.mediaArtwork(tabId)
        },
        enabled = { settingsStore.backgroundPlayback },
        pageTitle = { tabId ->
            tabStore.tabs.firstOrNull { it.id == tabId }?.let { tab ->
                tab.title.ifBlank { UrlLogic.hostOf(tab.url) }
            } ?: ""
        },
    )

    /** Bumps when media first activates — the UI asks for
     *  notification permission at that moment, in context. */
    val mediaActivationCount: StateFlow<Int> = mediaController.activationCount

    /** The last host whose per-site settings were applied per
     *  tab — resolution runs on host CHANGE, not per event. */
    private val appliedSiteHost = mutableMapOf<String, String>()

    init {
        Downloads.init(downloadsStore)
        torManager.onProxyLost = { onTorProxyLost() }
        // Warm the runtime so the first navigation and the uBlock
        // install do not wait on first tap.
        BrowserRuntime.get(app.applicationContext)
        restorePersistedSession()
    }

    // -- persistent tabs (1.3.1) ------------------------------------
    //
    // The session file (SessionFile/SessionPersistence) mirrors
    // the TabStore's NORMAL + TOR tabs. publish() is the single
    // choke point every tab mutation in this class flows through
    // (open/close/select/reopen, URL and title updates from host
    // events, Tor import/close), so persisting there is
    // write-on-every-change by construction. Writes are
    // coalesced by comparing the SERIALIZED form: progress,
    // loading and shield updates republish constantly but do not
    // change the persisted projection (id/kind/url/title/
    // selected), so they write nothing. MainActivity.onStop and
    // onCleared flush as backstops; a normal close therefore
    // cannot lose the last state.

    private fun persistSession() {
        if (!SessionPersistence.shouldPersist(settingsStore.clearOnExit)) {
            // Clear-on-exit ON: no session file is kept at all.
            // The file is deleted when the setting is toggled on
            // and again at launch; this branch simply never
            // writes one.
            lastPersistedSessionJson = null
            return
        }
        val json = SessionPersistence.serialize(tabStore.tabs, tabStore.selectedId)
        if (json == lastPersistedSessionJson) return
        SessionFile.writeSerialized(getApplication(), json)
        lastPersistedSessionJson = json
    }

    /** Backstop flush for lifecycle edges (MainActivity.onStop,
     *  onCleared): writes the current session if the serialized
     *  form moved since the last write — normally a no-op,
     *  because publish() already persisted every change. */
    fun flushPersistedSession() {
        persistSession()
    }

    /** Launch restore, run BEFORE any session creation: records
     *  the persisted tabs into the TabStore, then reloads the
     *  restored NORMAL tabs through the existing [load] flow.
     *  Restored TOR tabs are records only — no load is attempted
     *  for them here (and [load] refuses TOR outright): their
     *  pages load only inside Tor space, after Tor transport is
     *  READY, via the TorSync handoff, exactly as in 1.3.0.
     *  With clear-on-exit ON, nothing restores and any session
     *  file is wiped. With nothing persisted, the historical
     *  fresh start (one blank normal tab) is unchanged. */
    private fun restorePersistedSession() {
        if (!SessionPersistence.shouldRestore(settingsStore.clearOnExit)) {
            SessionFile.delete(getApplication())
            lastPersistedSessionJson = null
            tabStore.open(TabKind.NORMAL)
            publish()
            return
        }
        val persisted = SessionFile.readForLaunch(getApplication())
        if (persisted.tabs.isEmpty()) {
            tabStore.open(TabKind.NORMAL)
            publish()
            return
        }
        tabStore.restoreSession(persisted.tabs, persisted.selectedId)
        if (tabStore.tabs.none { it.kind == TabKind.NORMAL }) {
            // A Tor-only restore (the pure 1.3.0 migration shape)
            // still lands the user on a usable browser: add the
            // blank home tab, then put the selection back on the
            // restored choice (a Tor tab record, if that is what
            // was selected).
            val preferred = tabStore.selectedId
            tabStore.open(TabKind.NORMAL)
            if (preferred != null) tabStore.select(preferred)
        }
        // Restored NORMAL tabs load LAZILY (1.3.9): they are
        // queued here and publish() loads a queued tab the moment
        // it is selected — so launch with many saved tabs starts
        // exactly one engine session instead of one per tab. TOR
        // tabs are deliberately excluded — load() would refuse
        // them anyway; PRIVATE tabs cannot exist here (dropped by
        // parser and store alike).
        tabStore.tabs
            .filter { it.kind == TabKind.NORMAL && it.url.isNotBlank() }
            .forEach { pendingRestoreLoads += it.id }
        publish()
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
        persistSession()
        loadSelectedIfPendingRestore()
    }

    /** Lazy restore (1.3.9): if the selected tab was restored but
     *  never loaded, load it now. The id leaves the set BEFORE
     *  load(), whose own publish() re-enters here and finds
     *  nothing to do. */
    private fun loadSelectedIfPendingRestore() {
        val tab = tabStore.selected ?: return
        if (!pendingRestoreLoads.remove(tab.id)) return
        if (tab.kind == TabKind.NORMAL && tab.url.isNotBlank()) load(tab, tab.url)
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
        // .onion outside Tor space (1.3.1, audit F-04): an onion
        // address in a NORMAL or PRIVATE tab must NEVER reach
        // this process's unproxied runtime — the engine would
        // resolve the .onion name through clearnet DNS, leaking
        // exactly what the user meant to keep private (in a
        // PRIVATE tab, breaking its whole promise), and it could
        // never work anyway. The pure OnionGate decides; on
        // ROUTE_TO_TOR the load is refused here and the URL is
        // handed to the Tor flow via onionTorRequests (the UI
        // runs its existing requestNewTorTab mechanism with it).
        // This check sits at the same single funnel as the TOR
        // guard above, so every navigation path — address
        // submit, openUrl, VIEW intents, list-surface opens,
        // reopen, session restore, new-window requests — is
        // covered, and it runs BEFORE resolveSiteSettings and
        // sessionFor, so no session is created and no DNS lookup
        // for the onion name ever starts in this process.
        if (OnionGate.decide(tab.kind, url) == OnionGate.Decision.ROUTE_TO_TOR) {
            _onionTorRequests.value = url
            return
        }
        errors.remove(tab.id)
        // Per-site settings resolve BEFORE the session is asked
        // for, so a session is never created with the wrong
        // desktop/protection posture for the site it is about
        // to load.
        resolveSiteSettings(tab.id, url)
        host.sessionFor(tabStore.tabs.first { it.id == tab.id }).loadUri(url)
        publish()
    }

    /** Applies the effective per-site settings for [url]'s host
     *  to the tab (and to its live session, if one exists).
     *  Runs on host CHANGE only — redirects within a host and
     *  repeat events are no-ops. NORMAL tabs resolve saved
     *  choices + compat rules + defaults; PRIVATE tabs resolve
     *  compat rules + defaults only and never touch the store;
     *  TOR tabs are Tor space's business entirely. */
    private fun resolveSiteSettings(tabId: String, url: String) {
        val tab = tabStore.tabs.firstOrNull { it.id == tabId } ?: return
        val siteHost = UrlLogic.hostOf(url)
        if (siteHost.isBlank()) return
        if (appliedSiteHost[tabId] == siteHost) return
        appliedSiteHost[tabId] = siteHost
        var updated = tab
        when (tab.kind) {
            TabKind.NORMAL -> {
                val saved = siteSettingsStore.overrideFor(siteHost)
                val desktop = SitePolicy.effectiveDesktopMode(siteHost, saved, tab.desktopMode)
                val etp = SitePolicy.effectiveTrackingProtection(saved)
                if (desktop != tab.desktopMode) updated = updated.copy(desktopMode = desktop)
                if (etp != tab.trackingProtection) {
                    updated = updated.copy(trackingProtection = etp)
                }
            }
            TabKind.PRIVATE -> {
                val desktop = SitePolicy.effectiveDesktopMode(siteHost, null, tab.desktopMode)
                if (desktop != tab.desktopMode) updated = updated.copy(desktopMode = desktop)
            }
            TabKind.TOR -> return
        }
        if (updated != tab) {
            val desktopChanged = updated.desktopMode != tab.desktopMode
            val etpChanged = updated.trackingProtection != tab.trackingProtection
            tabStore.update(tabId) { updated }
            if (host.peekSession(tabId) != null) {
                if (desktopChanged) host.setDesktopMode(updated, updated.desktopMode)
                if (etpChanged) host.setTrackingProtection(updated, updated.trackingProtection)
            }
            publish()
        }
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
        pendingRestoreLoads.remove(id)
        host.closeTab(id)
        mediaController.onTabClosed(id)
        appliedSiteHost.remove(id)
        shields.forgetTab(id)
        errors.remove(id)
        if (tabStore.tabs.isEmpty()) {
            if (settingsStore.clearOnExit) {
                BrowserRuntime.clearEngineData(getApplication()) { }
                historyStore.clear()
                _history.value = historyStore.all
                // Clear-on-exit (1.3.1): the persisted tab
                // session is browsing state too — wipe it here
                // so nothing from this run restores. (Persistence
                // is already suppressed while the setting is ON;
                // this delete covers a file written before the
                // setting was toggled mid-run.)
                SessionFile.delete(getApplication())
                lastPersistedSessionJson = null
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
            mediaController.onTabClosed(it.id)
            appliedSiteHost.remove(it.id)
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

    /** Writes the sync file the :tor process will read.
     *  [extraTorUrl] (F-04): an .onion URL rerouted from a
     *  non-Tor tab while Tor was not READY — no Tor tab record
     *  can exist for it yet (TabStore refuses TOR until the
     *  transport is ready), so a fresh record for exactly that
     *  URL rides the sync file and TorActivity opens it in Tor
     *  space; the main store imports it back on return. */
    fun writeTorSync(selectedId: String?, extraTorUrl: String = "") {
        val tabs = tabStore.tabsOfKind(TabKind.TOR).toMutableList()
        var selected = selectedId
        if (extraTorUrl.isNotBlank() && tabs.none { it.url == extraTorUrl }) {
            val tab = TabState(
                id = java.util.UUID.randomUUID().toString(),
                kind = TabKind.TOR,
                url = extraTorUrl,
                createdAtMs = System.currentTimeMillis(),
            )
            tabs += tab
            selected = tab.id
        }
        TorSyncFile.write(getApplication(), tabs, selected)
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

    /** 1.1.1 (WS3): one Tor connections snapshot from the local
     *  control connection. Blocking control reads run on IO;
     *  the result is live state for the connections screen only
     *  — it is never stored anywhere. */
    suspend fun fetchTorConnections():
        net.sentinelsafeguard.browserapp.tor.ConnectionsSnapshot =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            net.sentinelsafeguard.browserapp.tor.TorConnectionFetcher.fetch(torManager)
        }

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

    /** Favorites import (1.3.0): parses a document the owner
     *  picked (Netscape HTML from any major browser, or a
     *  Firefox JSON backup) with the pure parser and merges it
     *  into the store — only new URLs are added. The counts are
     *  the UI's result message, verbatim. An empty result with
     *  zero parsed entries reads as an unreadable file there. */
    fun importFavorites(content: String): ImportFavoritesResult {
        val entries = FavoritesImport.parse(content)
        val result = bookmarksStore.importFavorites(entries)
        if (result.added > 0) _bookmarks.value = bookmarksStore.all
        return result
    }

    /** Favorites export (1.3.0): the whole list as Netscape
     *  HTML, folders preserved — the UI writes it to the
     *  document the owner picked. */
    fun exportFavoritesHtml(): String =
        FavoritesImport.toNetscapeHtml(bookmarksStore.all)

    /** Persists the default-browser Home banner dismissal. */
    fun setDefaultBrowserPromptDismissed(value: Boolean) {
        settingsStore.defaultBrowserPromptDismissed = value
    }

    fun clearHistory() {
        historyStore.clear()
        _history.value = historyStore.all
    }

    /** Tracking protection for the CURRENT SITE (1.1.0: per-site
     *  since this release). For a NORMAL tab the choice is saved
     *  for the site and reapplied on every future visit; for a
     *  PRIVATE tab it applies to this tab only and is never
     *  written anywhere. Applies live to the session either way. */
    fun setSiteProtection(enabled: Boolean) {
        val tab = tabStore.selected ?: return
        if (tab.kind == TabKind.TOR) return
        if (tab.kind == TabKind.NORMAL) {
            UrlLogic.hostOf(tab.url).takeIf { it.isNotBlank() }
                ?.let { siteSettingsStore.setTrackingProtection(it, enabled) }
        }
        val updated = tab.copy(trackingProtection = enabled)
        tabStore.update(tab.id) { updated }
        host.setTrackingProtection(updated, enabled)
        publish()
    }

    /** Desktop site for the CURRENT SITE, same persistence shape
     *  as [setSiteProtection]. Applying it reloads the session
     *  in the new user-agent mode (the host's existing path). */
    fun setSiteDesktopMode(enabled: Boolean) {
        val tab = tabStore.selected ?: return
        if (tab.kind == TabKind.TOR) return
        if (tab.kind == TabKind.NORMAL) {
            UrlLogic.hostOf(tab.url).takeIf { it.isNotBlank() }
                ?.let { siteSettingsStore.setDesktopMode(it, enabled) }
        }
        val updated = tab.copy(desktopMode = enabled)
        tabStore.update(tab.id) { updated }
        host.setDesktopMode(updated, enabled)
        publish()
    }

    /** Where the selected tab's desktop-site value came from —
     *  the site panel says it out loud ("your saved choice" /
     *  "a compatibility rule" / the plain default). */
    fun desktopSourceFor(tab: TabState): SitePolicy.Source {
        val siteHost = UrlLogic.hostOf(tab.url)
        if (siteHost.isBlank()) return SitePolicy.Source.DEFAULT
        val saved = if (tab.kind == TabKind.NORMAL) {
            siteSettingsStore.overrideFor(siteHost)
        } else {
            null
        }
        return SitePolicy.desktopSource(siteHost, saved)
    }

    /** True when the selected tab's protection value is the
     *  owner's saved choice for this site (vs the default). */
    fun protectionIsSavedChoice(tab: TabState): Boolean {
        if (tab.kind != TabKind.NORMAL) return false
        val siteHost = UrlLogic.hostOf(tab.url)
        if (siteHost.isBlank()) return false
        return siteSettingsStore.overrideFor(siteHost)?.trackingProtection != null
    }

    /** Writes (or clears, with null) the owner's desktop-site
     *  choice for an arbitrary host — the Settings compatibility
     *  section's remove/restore acts here — then re-resolves the
     *  selected tab if it is showing that host. */
    fun setSiteDesktopChoice(siteHost: String, value: Boolean?) {
        siteSettingsStore.setDesktopMode(siteHost, value)
        val tab = tabStore.selected ?: return
        if (UrlLogic.hostOf(tab.url) == siteHost) {
            appliedSiteHost.remove(tab.id)
            resolveSiteSettings(tab.id, tab.url)
            publish()
        }
    }

    fun siteDesktopChoice(siteHost: String): Boolean? =
        siteSettingsStore.overrideFor(siteHost)?.desktopMode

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
            mediaController.onTabClosed(it.id)
            appliedSiteHost.remove(it.id)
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
        // (f) Persistent tabs (1.3.1): the publish below also
        // persists the session, and the store at this point holds
        // no private or Tor tabs — so the session file's Tor
        // records are removed by the same write, exactly as the
        // dialog copy promises ("Tor tab records are removed").
        // NORMAL tabs are still open and stay in the session:
        // the copy does not close them, and the persisted session
        // mirrors the tabs the user can still see in the tray.
        publish()
        // (a) The main runtime's engine data + the history list.
        // (e) Favorites, downloaded files and the downloads LIST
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
        if (value) {
            // Turning clear-on-exit ON wipes any persisted tab
            // session immediately (1.3.1): the setting's promise
            // is that browsing state is cleared, and a session
            // file kept on disk would quietly break it. Turning
            // it OFF resumes persistence from the current tabs.
            SessionFile.delete(getApplication())
            lastPersistedSessionJson = null
        } else {
            persistSession()
        }
    }

    fun setBackgroundPlayback(value: Boolean) {
        settingsStore.backgroundPlayback = value
        mediaController.onEnabledChanged()
    }

    /** The main activity left the foreground. With Background
     *  playback ON this is deliberately a no-op — keeping media
     *  alive in the background is the feature. With it OFF, the
     *  controller pauses whatever is playing (its copy in
     *  Settings states exactly this). */
    fun onAppBackgrounded() {
        mediaController.pauseAllPlaying()
    }

    override fun onCleared() {
        // Final backstop flush (1.3.1): if the process is being
        // torn down with the ViewModel, the last tab state is on
        // disk before anything else releases.
        flushPersistedSession()
        mediaController.release()
        super.onCleared()
    }

    // -- engine events ---------------------------------------------------

    private fun onHostEvent(event: TabHostEvent) {
        when (event) {
            is TabHostEvent.LocationChanged -> {
                tabStore.update(event.tabId) { it.copy(url = event.url) }
                // A navigation (or redirect chain) that lands on
                // a DIFFERENT host re-resolves the per-site
                // settings for the tab.
                resolveSiteSettings(event.tabId, event.url)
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
            is TabHostEvent.MediaActivated -> {
                mediaController.onActivated(event.tabId)
                return
            }
            is TabHostEvent.MediaDeactivated -> {
                mediaController.onDeactivated(event.tabId)
                return
            }
            is TabHostEvent.MediaPlayback -> {
                mediaController.onPlayState(event.tabId, event.playing)
                return
            }
            is TabHostEvent.MediaMetadataChanged -> {
                mediaController.onMetadata(
                    event.tabId, event.title, event.artist, event.album,
                )
                return
            }
            is TabHostEvent.MediaFeaturesChanged -> {
                mediaController.onFeatures(event.tabId, event.features)
                return
            }
            is TabHostEvent.MediaPositionChanged -> {
                mediaController.onPosition(
                    event.tabId,
                    event.positionSec,
                    event.durationSec,
                    event.playbackRate,
                )
                return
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
