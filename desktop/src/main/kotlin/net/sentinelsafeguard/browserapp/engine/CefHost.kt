package net.sentinelsafeguard.browserapp.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.friwi.jcefmaven.CefAppBuilder
import net.sentinelsafeguard.browserapp.desktop.DataDirs
import net.sentinelsafeguard.browserapp.desktop.DefaultBrowserLogic
import net.sentinelsafeguard.browserapp.desktop.OsKind
import net.sentinelsafeguard.browserapp.desktop.StartupPhase
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import org.cef.CefApp
import org.cef.CefClient
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.browser.CefRequestContext
import org.cef.callback.CefAuthCallback
import org.cef.callback.CefBeforeDownloadCallback
import org.cef.callback.CefCallback
import org.cef.callback.CefDownloadItem
import org.cef.callback.CefDownloadItemCallback
import org.cef.callback.CefQueryCallback
import org.cef.callback.CefSchemeHandlerFactory
import org.cef.handler.CefCookieAccessFilter
import org.cef.handler.CefCookieAccessFilterAdapter
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefDownloadHandler
import org.cef.handler.CefKeyboardHandler
import org.cef.handler.CefKeyboardHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRequestContextHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.awt.BorderLayout
import java.awt.Frame
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer

// ---------------------------------------------------------------------------
// The desktop engine host: Chromium via JCEF (CEF 152.0.6 /
// Chromium 152.0.7977.83), windowed rendering, one CefBrowser per
// tab. ONE host class, TWO process modes (Desktop 1.0.3):
//
//   MAIN PROCESS (EngineConfig.main): the browser the user sees.
//     NORMAL  -> the global context (cache on disk — a desktop
//                browser keeps you signed in like the phone does)
//     PRIVATE -> a fresh in-memory request context PER TAB,
//                created on the CEF UI thread (see below),
//                disposed when the tab closes; nothing is written
//                to disk. If the isolated context cannot be
//                created the tab gets NO browser — never a silent
//                fallback to the global context.
//     TOR     -> REFUSED, structurally. Tor browsing lives in
//                the Tor child process; this process has no Tor
//                context, no Tor proxy configuration, and no code
//                path that could load a Tor tab. That absence is
//                the fail-closed wall.
//
//   TOR CHILD PROCESS (EngineConfig.torChild): a separate
//   instance of the app whose engine is launched with
//   --proxy-server=socks5://127.0.0.1:<port> for the WHOLE
//   process and its own user-data directory inside the Tor
//   session directory. Every browser it creates rides the daemon
//   (Chromium's fixed proxy configuration has no direct fallback:
//   a dead proxy means failed loads, never direct ones). It
//   creates TOR tabs only, on its global (proxy-pinned) context.
//
// WHY NO IN-PROCESS TOR CONTEXT ANYMORE: the pinned JCEF binding
// cannot apply dictionary preferences on any OS/thread (the
// proxy preference is a dictionary), and its context operations
// are gated to the CEF UI thread, which app code cannot post to
// (WITHOUT-ME conviction, 2026-11-15). The command-line proxy
// switch needs no preferences at all.
//
// PRIVATE CONTEXTS AND THE UI THREAD: createContext returns null
// when called off the CEF UI thread on Windows (the 1.0.2 defect:
// private tabs silently fell back to the global context there).
// CEF callbacks (onAfterCreated) DO run on that thread — the
// conviction probes proved the thread error disappears inside
// them. So a private context is created inside a bootstrap
// browser's onAfterCreated: asking for a private browser queues
// the request, a throwaway browser is created on the global
// context purely to reach a UI-thread callback, the contexts are
// created there, and only then are the real private browsers
// created — with their contexts, or not at all.
//
// Blocking, HTTPS upgrade, cookie policy and downloads are
// decided in the CEF handlers below; every number the UI shows
// comes from an actual handler event, never from a guess.
// Blocking is two-layer since 1.4.0: the scoped rule engine
// (FilterRules — path/typed/party/domain rules + scoped
// exceptions from the bundled lists) speaks first, the flat
// host list (Blocklist) second; the same handlers strip
// tracking parameters from main-frame addresses (ParamStrip)
// and send the Global Privacy Control signal (Sec-GPC header
// on every request + the navigator property at load start).
// Since 1.5.0 the load handler also injects the cosmetic
// engine (CosmeticRules + /cosmetic/engine.js) into every
// frame of a protected tab: the lists' element-hiding rules
// are applied in the page, and the elements hidden are counted
// by the script itself and reported back over the message
// router — a separate figure from blocked requests.
// ---------------------------------------------------------------------------

enum class ShortcutAction {
    NEW_TAB, CLOSE_TAB, REOPEN_CLOSED, FOCUS_ADDRESS, RELOAD, FIND,
    NEXT_TAB, ZOOM_IN, ZOOM_OUT, ZOOM_RESET,
}

interface CefHostEvents {
    fun onEngineReady()
    fun onTabUrl(tabId: String, url: String)
    fun onTabTitle(tabId: String, title: String)
    fun onTabLoading(tabId: String, loading: Boolean, canGoBack: Boolean, canGoForward: Boolean)
    fun onTabLoadStart(tabId: String)
    fun onTabLoadEnd(tabId: String)
    fun onTabError(tabId: String, message: String)
    fun onTabStatus(tabId: String, text: String)
    /** A request was blocked for [tabId]; [category] is the
     *  shield category it counts under (Blocklist.CATEGORY_DOMAIN
     *  or a FilterRules category — fingerprinting/cryptomining). */
    fun onRequestBlocked(tabId: String, category: Int)

    /** The cosmetic engine's running total of page elements it
     *  has hidden or removed on [tabId]'s current page (1.5.0) —
     *  counted in the page by the engine script itself, reported
     *  per frame and summed by the host. Presentation, NOT
     *  blocked requests: sinks keep it out of ShieldCounts. */
    fun onCosmeticHidden(tabId: String, count: Int) {}
    fun isProtectionOn(tabId: String): Boolean

    /** The hosts whose Shields the user has switched off, for
     *  requests that belong to no tab. Called on any thread. */
    fun unprotectedSites(): Set<String> = emptySet()
    fun onPopup(sourceTabId: String, targetUrl: String)
    fun onAuth(tabId: String, host: String, realm: String, callback: CefAuthCallback)
    fun onShortcut(tabId: String, action: ShortcutAction)
    /** Returns the file the download should be saved to (the sink
     *  creates the store record), or null to refuse it. */
    fun prepareDownload(tabId: String, url: String, suggestedName: String, downloadId: Int): File?
    fun onDownloadProgress(downloadId: Int, received: Long, total: Long, complete: Boolean, canceled: Boolean)

    /** A browser arrived asynchronously (a private tab whose
     *  isolated context was created on the CEF UI thread): the
     *  chrome should re-run its attach pass for the tab. */
    fun onTabBrowserReady(tabId: String)

    /** A private tab's isolated context could NOT be created.
     *  The tab has no browser and loads nothing — the surface
     *  shows the isolation failure rather than browsing the tab
     *  un-isolated. */
    fun onPrivateIsolationFailed(tabId: String)

    /** TOR CHILD only (1.1.1, D-02): the WebRTC leak guard
     *  (webrtc.ip_handling_policy=disable_non_proxied_udp) could
     *  not be applied AND verified on the CEF UI thread. The
     *  guard is fail-closed: no Tor page has loaded or will load
     *  in this process, and the sink must end the Tor session
     *  with this detail on its failure surface. The main process
     *  never receives this — it attempts no such preference. */
    fun onTorWebRtcGuardFailed(detail: String) {}
}

/** Where one process's engine lives, and whether the process is
 *  the Tor child. The Tor child's directories sit inside the Tor
 *  session directory: its user data never touches the main
 *  profile's, in either direction. */
data class EngineConfig(
    val jcefDir: File,
    val cefRoot: File,
    val cefLog: File,
    /** Non-null ONLY in the Tor child process: the engine-wide
     *  proxy switch value ("socks5://127.0.0.1:<port>"). */
    val proxyServer: String?,
    /** Where the WebSocket rules are kept (SocketShield), or null
     *  for an engine without them. The Tor child has none. */
    val socketShieldDir: File? = null,
) {
    val torChild: Boolean get() = proxyServer != null

    companion object {
        fun main(dirs: DataDirs): EngineConfig = EngineConfig(
            jcefDir = dirs.jcefDir,
            cefRoot = dirs.cefRoot,
            cefLog = dirs.cefLog,
            proxyServer = null,
            socketShieldDir = dirs.shieldsDir,
        )

        fun torChild(dirs: DataDirs, socksPort: Int): EngineConfig = EngineConfig(
            jcefDir = dirs.torChildJcefDir,
            cefRoot = dirs.torChildCefRoot,
            cefLog = dirs.torChildCefLog,
            proxyServer = "socks5://127.0.0.1:$socksPort",
        )
    }
}

open class CefHost(
    private val config: EngineConfig,
    private val events: CefHostEvents,
    private val onPhase: (StartupPhase) -> Unit = {},
) {

    enum class EngineState { NOT_STARTED, STARTING, READY, FAILED }

    var engineState by mutableStateOf(EngineState.NOT_STARTED)
        private set

    /** Bumped (on the EDT) whenever the live browser set changes.
     *  Viewports read it so a browser that arrives ASYNCHRONOUSLY
     *  (a private tab's, once its isolated context is ready)
     *  still gets attached: without a state read the viewport's
     *  recomposition can be skipped and the component is never
     *  added — the browser then never finishes creating and its
     *  navigation never starts. */
    var browserVersion by mutableStateOf(0)
        private set

    private fun noteBrowserSetChanged() {
        onEdt { browserVersion++ }
    }
    var engineError by mutableStateOf<String?>(null)
        private set

    @Volatile private var app: CefApp? = null
    @Volatile private var client: CefClient? = null
    @Volatile private var disposed = false

    private val browsers = ConcurrentHashMap<String, CefBrowser>()

    /** Last panel each tab's viewport offered to [attach]. A
     *  browser that registers AFTER its tab's viewport composed
     *  (a private tab's isolated-context browser) is attached to
     *  the remembered panel from [createOnContext] directly —
     *  recomposition timing is not load-bearing for attach. */
    private val tabPanels = ConcurrentHashMap<String, JPanel>()
    private val browserTabs = ConcurrentHashMap<CefBrowser, String>()

    /** Fallback identity map keyed by the CEF browser identifier
     *  (assigned at onAfterCreated; createBrowser's return value
     *  still reports -1). The object map above is the primary
     *  lookup — the standalone-JCEF probe of 2026-11-14 proved
     *  callbacks receive the identical CefBrowser object — but a
     *  miss here must never become a fail-open for blocking:
     *  see [tabIdFor] and the ResourceHandler. */
    private val browserTabsById = ConcurrentHashMap<Int, String>()

    /** Resolves a callback's browser to its tab, by object first
     *  and by CEF identifier second. Null = unattributed. */
    private fun tabIdFor(browser: CefBrowser): String? {
        browserTabs[browser]?.let { return it }
        val id = runCatching { browser.identifier }.getOrNull() ?: return null
        if (id < 0) return null
        return browserTabsById[id]
    }
    private val tabKinds = ConcurrentHashMap<String, TabKind>()
    private val privateContexts = ConcurrentHashMap<String, CefRequestContext>()

    // -- private-context UI-thread drain -------------------------------
    // Pending private browsers: tabId -> latest URL asked for.
    // Drained inside a CEF callback (the CEF UI thread), never
    // from app threads.
    private val privatePending = LinkedHashMap<String, String>()

    /** Private tabs waiting for a browser that are still open. */
    private val privateWanted = ConcurrentHashMap.newKeySet<String>()
    private val privateLock = Any()
    @Volatile private var bootstrapBrowser: CefBrowser? = null
    @Volatile private var bootstrapFrame: Frame? = null

    /** Tor child only (1.1.1, D-02): the WebRTC leak-guard
     *  state. Until the guard is APPLIED (preference set AND
     *  read back), Tor browsers are created parked on
     *  about:blank with their real URLs held in [heldTorLoads];
     *  on FAILED no Tor browser is created or kept. The main
     *  process never touches this — normal/private browsing is
     *  direct by design and sets no WebRTC preference. */
    private val torWebRtcGuard = TorWebRtcGuard()
    private val heldTorLoads = ConcurrentHashMap<String, String>()

    private val downloadCallbacks = ConcurrentHashMap<Int, CefDownloadItemCallback>()

    /** Browsers asked for and not yet created by Chromium. */
    private val creating = ConcurrentHashMap<CefBrowser, CreationGuard>()

    /** Every browser is made here, so each is guarded against
     *  JCEF creating it more than once (see CreationGuard). */
    private fun newBrowser(c: CefClient, url: String, context: CefRequestContext?): CefBrowser? {
        val browser = if (context == null) {
            c.createBrowser(url, false, false)
        } else {
            c.createBrowser(url, false, false, context)
        } ?: return null
        CreationGuard.install(browser)?.let { creating[browser] = it }
        return browser
    }

    /** Closes [browser]. One that Chromium is still creating is
     *  closed when it arrives (onAfterCreated): JCEF takes close()
     *  only once, and before that it would reach nothing. */
    private fun close(browser: CefBrowser) {
        val guard = creating[browser]
        if (guard != null) {
            guard.cancelled = true
            if (guard.asked && creating.containsKey(browser)) return
            creating.remove(browser)
        }
        runCatching { browser.close(true) }
    }

    /** Loads [url] in the tab's existing browser — or, when that
     *  is still being created, as soon as it is: JCEF drops a
     *  loadURL that comes earlier. In the Tor child nothing is
     *  loaded, now or on arrival, before the WebRTC guard is
     *  verified: the address joins the held ones. */
    fun navigate(tabId: String, url: String) {
        val browser = browsers[tabId] ?: return
        if (config.torChild && !torWebRtcGuard.mayLoadRealUrl) {
            heldTorLoads[tabId] = url
            return
        }
        heldTorLoads.remove(tabId)
        val guard = creating[browser]
        if (guard != null) {
            guard.nextUrl = url
            if (creating.containsKey(browser)) return
        }
        if (browser.url != url) browser.loadURL(url)
    }

    // -- cosmetic filtering (1.5.0) ------------------------------------------
    // Per-tab injection nonce: minted fresh at every main-frame
    // load start, carried by the injected engine script, and
    // required on its count reports — a report from the previous
    // page (or a stale subframe install) is dropped, never
    // counted. Frame totals are cumulative per frame; the tab
    // figure is their sum.
    private val cosmeticNonceSeq = java.util.concurrent.atomic.AtomicInteger(0)
    private val cosmeticNonces = ConcurrentHashMap<String, Int>()
    private val cosmeticFrameCounts =
        ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    @Volatile private var cosmeticRouter: CefMessageRouter? = null

    open val isReady: Boolean get() = client != null

    companion object {
        /** Bucket tab id for blocked requests whose browser
         *  could not be attributed to a tab. Blocking fails
         *  CLOSED under this bucket instead of letting a listed
         *  domain through on an identity miss. */
        const val UNATTRIBUTED_TAB = "__unattributed"

        /** Profile preference behind Chromium's "Preload pages";
         *  2 is its "never". */
        const val PRELOADING_PREF = "net.network_prediction_options"
        const val PRELOADING_NEVER = 2

        /** Switches that keep the engine from contacting anyone
         *  on its own. */
        internal val QUIET_ENGINE = arrayOf(
            "--disable-background-networking",
            "--disable-component-update",
            "--disable-domain-reliability",
            "--disable-sync",
            "--disable-default-apps",
            "--no-pings",
            // Chromium asks this address which Google accounts are
            // signed in, and has no switch for it. Nowhere is an
            // address too; signing in on Google's own pages does
            // not use it.
            "--gaia-url=https://0.0.0.0/",
        )

        /** Google's clock, its AI-search check, and a connection to
         *  the default search engine before anyone searched. */
        private const val QUIET_FEATURES = "NetworkTimeServiceQuerying,AimEnabled," +
            "AimServerEligibilityEnabled,PreconnectToSearch"

        /** Chromium listens to the last --disable-features only, so
         *  whatever else needs one belongs in here. [shield] is the
         *  extension folder to load, if any. */
        internal fun featureSwitches(shield: File?): Array<String> =
            if (shield == null) {
                arrayOf("--disable-features=$QUIET_FEATURES")
            } else {
                arrayOf(
                    "--disable-features=$QUIET_FEATURES,DisableLoadExtensionCommandLineSwitch",
                    "--load-extension=${shield.absolutePath}",
                    // Chromium reports an extension it cannot load
                    // in a message box, and does not start before
                    // someone has closed it.
                    "--noerrdialogs",
                )
            }

        /** How long the page that applies the sites may take. */
        private const val APPLY_WAIT_MS = 10_000

        /** How long a private tab may wait for its context. */
        private const val PRIVATE_WAIT_MS = 15_000

        /** What else a worker's XHR may have been in its page. */
        private val PASSED_ON = FilterRules.ReqType.values().filter {
            it != FilterRules.ReqType.XHR && it != FilterRules.ReqType.WEBSOCKET
        }
    }

    // -- lifecycle -----------------------------------------------------------

    /** Starts the engine. Idempotent. What runs where, and why:
     *
     *  - Worker thread: unpacking the natives (first run, ~350 MB)
     *    and, on Windows, loading them. Loading is plain
     *    System.load of libcef.dll and friends; no thread rule
     *    applies to it, and on a slow disk it is most of the wait.
     *  - Event thread: the two native calls inside JCEF,
     *    N_PreInitialize and N_Initialize. CEF ties its lifetime
     *    to the thread that initializes it (CefShutdown must run
     *    on the same one), and JCEF picks the event thread:
     *    CefApp itself hops there with invokeAndWait when called
     *    from elsewhere. N_Initialize cannot be moved, so the
     *    window does not respond for its duration.
     *  - Linux keeps the whole build() on the event thread as
     *    before: there it also runs N_Startup (Xlib threading),
     *    and moving that has not been tested. */
    open fun ensureStarted() {
        if (disposed) return
        if (engineState == EngineState.STARTING || engineState == EngineState.READY) return
        engineState = EngineState.STARTING
        engineError = null
        onPhase(StartupPhase.ENGINE_START)
        Thread({
            try {
                val builder = CefAppBuilder()
                // The engine comes from this package or not at all.
                // jcefmaven's default is to download a missing
                // engine from GitHub — over the direct connection,
                // in the Tor child too.
                builder.setMirrors(emptyList())
                builder.setInstallDir(config.jcefDir)
                builder.addJcefArgs("--no-first-run")
                // Chromium's own calls home: component and variation
                // updates, sync, reports. Nobody asked for them, and
                // through 1.6.2 they went out seconds after a start.
                builder.addJcefArgs(*QUIET_ENGINE)
                val sitesOff = events.unprotectedSites()
                val shield = config.socketShieldDir?.let(::SocketShield)
                    ?.takeIf { it.prepare(sitesOff) != null }
                builder.addJcefArgs(*featureSwitches(config.socketShieldDir.takeIf { shield != null }))
                // The Tor child's one and only network route:
                // the whole process is pinned to the daemon's
                // SOCKS port by command line (no preferences —
                // the binding cannot apply those; see header).
                config.proxyServer?.let { builder.addJcefArgs("--proxy-server=$it") }
                val settings = builder.getCefSettings()
                settings.cache_path = File(config.cefRoot, "cache").absolutePath
                settings.root_cache_path = config.cefRoot.absolutePath
                settings.persist_session_cookies = true
                settings.log_file = config.cefLog.absolutePath
                settings.log_severity = CefSettings.LogSeverity.LOGSEVERITY_WARNING
                settings.windowless_rendering_enabled = false
                builder.install()
                onPhase(StartupPhase.ENGINE_UNPACKED)
                if (DefaultBrowserLogic.osKind(System.getProperty("os.name") ?: "") == OsKind.WINDOWS) {
                    builder.build()
                }
                onEdt {
                    // The window closed while the engine loaded.
                    if (disposed) return@onEdt
                    try {
                        val built = builder.build()
                        app = built
                        onPhase(StartupPhase.ENGINE_LOADED)
                        val c = built.createClient()
                        // createClient reports a refused start only
                        // here; without this check the tab would
                        // stay blank under a "ready" engine.
                        check(CefApp.getState() != CefApp.CefAppState.INITIALIZATION_FAILED) {
                            "Chromium did not initialize"
                        }
                        client = c
                        wireHandlers(c)
                        socketShield = shield
                        if (!config.torChild) {
                            for (scheme in listOf("http", "https")) {
                                if (!built.registerSchemeHandlerFactory(scheme, "", WorkerRequests())) {
                                    System.err.println("ogre-engine: $scheme requests of workers are not judged")
                                }
                            }
                        }
                        if (config.torChild) {
                            // D-02 early attempt: pin the WebRTC
                            // leak guard BEFORE any browser exists.
                            // A refusal here is not yet a verdict
                            // (preference sets are thread-gated;
                            // the CEF UI-thread attempt in
                            // onAfterCreated decides) — see
                            // TorWebRtcGuard.
                            torWebRtcGuard.recordEarlyAttempt(attemptTorWebRtcPolicy())
                        }
                        engineState = EngineState.READY
                        if (events.unprotectedSites() != sitesOff) protectionChanged()
                        onPhase(StartupPhase.ENGINE_READY)
                        events.onEngineReady()
                    } catch (t: Throwable) {
                        engineFailed(t)
                    }
                }
            } catch (t: Throwable) {
                // Throwable: a library that does not load is an
                // UnsatisfiedLinkError, not an Exception.
                onEdt { engineFailed(t) }
            }
        }, "ogre-engine-start").apply { isDaemon = true; start() }
    }

    private fun engineFailed(t: Throwable) {
        engineState = EngineState.FAILED
        engineError = t.message ?: t.javaClass.simpleName
        onPhase(StartupPhase.ENGINE_FAILED)
    }

    fun disposeAll() {
        disposed = true
        cosmeticNonces.clear()
        cosmeticFrameCounts.clear()
        runCatching { cosmeticRouter?.dispose() }
        cosmeticRouter = null
        for ((tabId, browser) in browsers.toMap()) {
            close(browser)
            browsers.remove(tabId)
            browserTabs.remove(browser)
            runCatching { browser.identifier }.getOrNull()
                ?.let { browserTabsById.remove(it) }
        }
        bootstrapBrowser?.let { close(it) }
        bootstrapBrowser = null
        bootstrapFrame?.let { runCatching { it.dispose() } }
        bootstrapFrame = null
        applyAgain = false
        afterApply.clear()
        sitesApplied()
        synchronized(privateLock) { privatePending.clear() }
        privateWanted.clear()
        heldTorLoads.clear()
        privateContexts.values.forEach { runCatching { it.dispose() } }
        privateContexts.clear()
        runCatching { app?.dispose() }
        client = null
        app = null
    }

    // -- browsers ------------------------------------------------------------

    /** Creates the browser for a tab. Returns null when the
     *  engine is not up — and:
     *  - MAIN process, TOR tab: ALWAYS null. Tor browsing lives
     *    in the Tor child process; this process cannot load a
     *    Tor tab at all (the fail-closed wall, in code).
     *  - MAIN process, PRIVATE tab with no context yet: null for
     *    now; the isolated context is created on the CEF UI
     *    thread and the browser arrives via
     *    [CefHostEvents.onTabBrowserReady] — or the tab is
     *    reported through [CefHostEvents.onPrivateIsolationFailed]
     *    and loads NOTHING. Never a global-context fallback.
     *  - TOR CHILD process: TOR tabs only, on the process-global
     *    (proxy-pinned) context; any other kind is refused. */
    open fun createBrowser(tabId: String, kind: TabKind, url: String): CefBrowser? {
        val c = client ?: return null
        if (config.torChild) {
            if (kind != TabKind.TOR) return null
            // D-02 fail-closed: a FAILED WebRTC guard means no
            // Tor browser at all; a not-yet-verified guard means
            // the browser is created parked on about:blank with
            // its real URL held until the guard verifies (the
            // held load is released from onAfterCreated, or
            // never released and the session fails — no page
            // load can complete with the guard unapplied).
            if (!torWebRtcGuard.mayCreateBrowser) return null
            if (!torWebRtcGuard.mayLoadRealUrl) {
                heldTorLoads[tabId] = url
                return createOnContext(c, tabId, kind, "about:blank", null)
            }
            return createOnContext(c, tabId, kind, url, null)
        }
        return when (kind) {
            TabKind.NORMAL -> createOnContext(c, tabId, kind, url, null)
            TabKind.TOR -> null
            TabKind.PRIVATE -> {
                val existing = privateContexts[tabId]
                if (existing != null) {
                    createOnContext(c, tabId, kind, url, existing)
                } else {
                    queuePrivateBrowser(tabId, url)
                    null
                }
            }
        }
    }

    private fun createOnContext(
        c: CefClient, tabId: String, kind: TabKind, url: String,
        context: CefRequestContext?,
    ): CefBrowser? {
        val browser = newBrowser(c, url, context) ?: return null
        browsers[tabId] = browser
        browserTabs[browser] = tabId
        tabKinds[tabId] = kind
        noteBrowserSetChanged()
        val panel = tabPanels[tabId]
        if (panel != null) onEdt { attach(tabId, panel) }
        return browser
    }

    fun browserFor(tabId: String): CefBrowser? = browsers[tabId]

    open fun hasBrowser(tabId: String): Boolean = browsers.containsKey(tabId)

    /** Attaches the tab's browser component to [panel] (EDT). */
    fun attach(tabId: String, panel: JPanel) {
        tabPanels[tabId] = panel
        val browser = browsers[tabId] ?: return
        val component = browser.uiComponent ?: return
        if (component.parent !== panel) {
            panel.removeAll()
            panel.add(component, BorderLayout.CENTER)
            panel.revalidate()
            panel.repaint()
        }
    }

    fun closeBrowser(tabId: String) {
        heldTorLoads.remove(tabId)
        cosmeticNonces.remove(tabId)
        cosmeticFrameCounts.remove(tabId)
        synchronized(privateLock) { privatePending.remove(tabId) }
        privateWanted.remove(tabId)
        val browser = browsers.remove(tabId) ?: run {
            // A tab whose private context never arrived still owns
            // a context if one was created for it meanwhile.
            privateContexts.remove(tabId)?.let { runCatching { it.dispose() } }
            return
        }
        browserTabs.remove(browser)
        runCatching { browser.identifier }.getOrNull()
            ?.let { browserTabsById.remove(it) }
        tabKinds.remove(tabId)
        close(browser)
        privateContexts.remove(tabId)?.let { runCatching { it.dispose() } }
        tabPanels.remove(tabId)
        noteBrowserSetChanged()
    }

    fun cancelDownload(downloadId: Int) {
        downloadCallbacks[downloadId]?.let { runCatching { it.cancel() } }
    }

    /** Deletes every cookie in the global (normal) context.
     *  Private contexts are in-memory — closing their tabs is
     *  their wipe; Tor storage lives in the child process's own
     *  session profile, wiped when the session ends. */
    fun clearGlobalCookies() {
        runCatching {
            org.cef.network.CefCookieManager.getGlobalManager()?.deleteCookies("", "")
        }
    }

    // -- cosmetic filtering (1.5.0) ------------------------------------------

    /** Injects the cosmetic engine into [frame] at load start.
     *  The gate is the tab's per-site protection choice — the
     *  same switch that gates network blocking, so the Shields
     *  toggle disables network + cosmetic together. Only http(s)
     *  frames are injected (internal pages have no ads to hide
     *  and no business running list rules). */
    private fun injectCosmetic(browser: CefBrowser, frame: CefFrame) {
        val tabId = tabIdFor(browser) ?: return
        val url = frame.url ?: return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        if (!events.isProtectionOn(tabId)) return
        val nonce = if (frame.isMain) {
            val fresh = cosmeticNonceSeq.incrementAndGet()
            cosmeticNonces[tabId] = fresh
            cosmeticFrameCounts.remove(tabId)
            fresh
        } else {
            cosmeticNonces[tabId] ?: return
        }
        val host = UrlLogic.hostOf(url)
        for (script in CosmeticRules.scriptsFor(host, nonce)) {
            runCatching { frame.executeJavaScript(script, url, 0) }
        }
    }

    /** The Shields toggle, applied to a live page (1.5.0): OFF
     *  removes the injected stylesheet and stops the procedural
     *  engine in the main frame (subframes keep theirs until
     *  they navigate — their next load injects nothing, as
     *  protection is then off); ON re-injects for the tab's
     *  current page. Controllers call this AFTER recording the
     *  new protection state, so the injection gate reads the
     *  new value. */
    fun setCosmeticEnabled(tabId: String, enabled: Boolean) {
        val browser = browsers[tabId] ?: return
        if (!enabled) {
            cosmeticFrameCounts.remove(tabId)
            runCatching {
                browser.executeJavaScript(
                    "if(window.__ogreCosDisable)window.__ogreCosDisable();",
                    browser.url ?: "", 0,
                )
            }
        } else {
            val frame = runCatching { browser.mainFrame }.getOrNull() ?: return
            injectCosmetic(browser, frame)
        }
    }

    /** The cosmetic engine script's count reports. Request
     *  shape: `ogre-cosmetic:<nonce>:<cumulative frame total>`.
     *  The nonce must be the tab's current one — reports from a
     *  previous page are dropped. Anything else is not ours and
     *  is refused (returns false), as the router contract asks. */
    private inner class CosmeticQueryHandler : CefMessageRouterHandlerAdapter() {
        override fun onQuery(
            browser: CefBrowser, frame: CefFrame, queryId: Long,
            request: String, persistent: Boolean, callback: CefQueryCallback,
        ): Boolean {
            if (!request.startsWith("ogre-cosmetic:")) return false
            val parts = request.split(":")
            val nonce = parts.getOrNull(1)?.toIntOrNull()
            val total = parts.getOrNull(2)?.toIntOrNull()
            val tabId = tabIdFor(browser)
            if (nonce == null || total == null || tabId == null ||
                cosmeticNonces[tabId] != nonce
            ) {
                callback.failure(-1, "stale or unattributed report")
                return true
            }
            val frames = cosmeticFrameCounts.getOrPut(tabId) {
                ConcurrentHashMap()
            }
            val frameKey = runCatching { frame.identifier }.getOrNull() ?: "main"
            frames[frameKey] = total
            callback.success("")
            events.onCosmeticHidden(tabId, frames.values.sum())
            return true
        }
    }

    // -- private contexts on the CEF UI thread -------------------------------

    /** Queues a private browser behind its isolated context and
     *  makes sure a UI-thread drain will happen. The drain rides
     *  the next onAfterCreated of any browser; when no browser
     *  exists yet, a throwaway bootstrap browser is created on
     *  the global context — attached to a 1x1 off-screen frame
     *  purely so CEF creates it — whose only job is to BE a
     *  UI-thread callback. */
    private fun queuePrivateBrowser(tabId: String, url: String) {
        privateWanted.add(tabId)
        // One step with the drain's: either that one takes this
        // tab along, or its bootstrap is gone and a new one starts.
        val (waiting, underWay) = synchronized(privateLock) {
            (privatePending.put(tabId, url) != null) to (bootstrapBrowser != null)
        }
        val c = client ?: return
        if (!waiting) armPrivateWatchdog(tabId)
        if (underWay) return
        // Always bootstrap: a live browser's NEXT creation would
        // also drain (onAfterCreated drains unconditionally),
        // but no creation may ever come — the bootstrap browser
        // guarantees a UI-thread callback of our own. It loads
        // about:blank on the global context and is disposed the
        // moment the drain runs; it never navigates anywhere.
        try {
            val browser = newBrowser(c, "about:blank", null) ?: return
            bootstrapBrowser = browser
            bootstrapFrame = offScreen(browser)
        } catch (e: Exception) {
            failAllPendingPrivate()
        }
    }

    /** A window nobody sees, for a browser with no tab of its own. */
    private fun offScreen(browser: CefBrowser, takesFocus: Boolean = true): Frame? {
        val component = browser.uiComponent ?: return null
        val frame = Frame()
        frame.isUndecorated = true
        if (!takesFocus) {
            frame.type = java.awt.Window.Type.UTILITY
            frame.focusableWindowState = false
        }
        frame.setSize(1, 1)
        frame.setLocation(-32_000, -32_000)
        frame.add(component, BorderLayout.CENTER)
        frame.isVisible = true
        // Windows never paints this window, and JCEF waits
        // for a paint: without this no private tab opened.
        creating[browser]?.start() ?: component.repaint()
        return frame
    }

    // -- Shields per site, for what Chromium decides itself ------------------

    @Volatile private var socketShield: SocketShield? = null
    @Volatile private var applyBrowser: CefBrowser? = null
    private var applyFrame: Frame? = null
    private var applyTimer: Timer? = null
    private var applyAgain = false

    /** Page loads that wait for the rules, by tab. */
    private val afterApply = LinkedHashMap<String, String>()

    /** Shields were switched for a site (event thread). */
    fun protectionChanged() {
        val shield = socketShield ?: return
        runCatching { shield.setSites(events.unprotectedSites()) }
            .onFailure { System.err.println("ogre-engine: sites not written: $it") }
        applySites()
    }

    /** Has Chromium take over sites.json, through a page of the
     *  extension that is open only for that moment (event thread). */
    private fun applySites() {
        if (applyBrowser != null) {
            applyAgain = true
            return
        }
        val browser = client?.let { newBrowser(it, SocketShield.APPLY_URL, null) } ?: return loadWaiting()
        applyBrowser = browser
        applyFrame = offScreen(browser, takesFocus = false)
        applyTimer = Timer(APPLY_WAIT_MS) {
            System.err.println("ogre-engine: no answer about the WebSocket rules")
            sitesApplied()
        }.apply { isRepeats = false; start() }
    }

    private fun sitesApplied() {
        val browser = applyBrowser ?: return
        applyTimer?.stop()
        applyBrowser = null
        close(browser)
        applyFrame?.let { runCatching { it.dispose() } }
        applyFrame = null
        if (applyAgain) {
            applyAgain = false
            applySites()
        } else {
            loadWaiting()
        }
    }

    private fun loadWaiting() {
        val waiting = afterApply.toMap()
        afterApply.clear()
        for ((tabId, url) in waiting) browsers[tabId]?.loadURL(url)
    }

    // -- requests without a tab ----------------------------------------------

    /** Requests made by a service worker or a shared worker of a
     *  normal tab reach none of the handlers below: they have no
     *  browser, and JCEF offers no handler for the global context
     *  (a private tab's context has one, see
     *  [ContextResourceHandler]). Chromium does ask here who serves
     *  an address, and only a listed one is answered: refused. For
     *  every other request the answer is "nobody", and Chromium
     *  goes on as if it had not asked. */
    private inner class WorkerRequests : CefSchemeHandlerFactory {
        override fun create(
            browser: CefBrowser?, frame: CefFrame?, schemeName: String?, request: CefRequest?,
        ): CefResourceHandler? {
            if (browser != null || request == null) return null
            val category = judgeWorkerRequest(
                request.url ?: "", request.resourceType, request.method ?: "GET",
                request.referrerURL ?: "", request.firstPartyForCookies ?: "",
            ) ?: return null
            events.onRequestBlocked(UNATTRIBUTED_TAB, category)
            return RefusedRequest()
        }
    }

    private class RefusedRequest : CefResourceHandlerAdapter() {
        override fun processRequest(request: CefRequest?, callback: CefCallback?): Boolean = false
    }

    /** Chromium leaves characters in an address, "|" among them,
     *  that java.net.URI does not take: hostOf is empty then. */
    private fun looseHostOf(url: String): String =
        url.substringAfter("://", "").takeWhile { it !in "/?#" }.substringAfterLast('@').substringBeforeLast(':')

    /** The shield category to count, or null to let the request go.
     *  [referrer] names the worker's page or script; when the page
     *  hides it, only [site] is known, the page's domain without its
     *  subdomain. */
    internal fun judgeWorkerRequest(
        url: String, resourceType: CefRequest.ResourceType?, method: String,
        referrer: String, site: String,
    ): Int? {
        val host = UrlLogic.hostOf(url).ifEmpty { looseHostOf(url) }
        val pageHost = UrlLogic.hostOf(referrer).ifEmpty { UrlLogic.hostOf(site) }
        if (host == pageHost && isLocalAddress(host)) return null
        val type = reqTypeOf(resourceType)
        val category = judge(url, host, type, pageHost, method) ?: return null
        val off = events.unprotectedSites()
        if (pageHost in off) return null
        if (referrer.isEmpty() && off.any { it.endsWith(".$pageHost") }) return null
        // A service worker passes its page's requests on, and each
        // of them arrives as XHR, whatever it was.
        if (type == FilterRules.ReqType.XHR && PASSED_ON.any {
                FilterRules.decide(url, it, pageHost, method) == FilterRules.Decision.AllowByException
            }
        ) {
            return null
        }
        return category
    }

    /** The watchdog running for each waiting private tab. */
    private val privateWatchdogs = HashMap<String, Timer>()

    /** The fail-closed backstop for the UI-thread drain: a tab no
     *  CEF callback has drained within the window is reported as
     *  an isolation failure — it loads NOTHING, and specifically
     *  never falls back to the global context. Every tab has the
     *  whole window: one shared watchdog, started by the first
     *  private tab, used to fail a tab opened just before it
     *  went off. */
    private fun armPrivateWatchdog(tabId: String) {
        val timer = Timer(PRIVATE_WAIT_MS, null)
        timer.isRepeats = false
        timer.addActionListener {
            val stuck = synchronized(privateLock) {
                // Drained, and perhaps asked for again since.
                if (privateWatchdogs[tabId] !== timer) return@addActionListener
                privateWatchdogs.remove(tabId)
                (privatePending.remove(tabId) != null).also { if (it) retireBootstrap() }
            }
            if (stuck) {
                privateWanted.remove(tabId)
                events.onPrivateIsolationFailed(tabId)
            }
        }
        synchronized(privateLock) { privateWatchdogs.put(tabId, timer) }?.stop()
        timer.start()
    }

    private fun failAllPendingPrivate() {
        val stuck = synchronized(privateLock) {
            if (privatePending.isEmpty()) return
            val copy = privatePending.toMap()
            privatePending.clear()
            copy
        }
        stuck.keys.forEach { events.onPrivateIsolationFailed(it) }
    }

    /** Runs INSIDE a CEF callback — the CEF UI thread, the only
     *  thread context creation is accepted on. Creates every
     *  pending private context, then the real browsers on them.
     *  [created] is the browser the callback is for. */
    private fun drainPrivateContexts(created: CefBrowser) {
        val pending = synchronized(privateLock) {
            // The bootstrap has done its one job, also when the tab
            // it was started for is closed by now. Left in place it
            // would never call back again, and the next private tab
            // would wait for it in vain ("isolation failed").
            if (privatePending.isNotEmpty() || created === bootstrapBrowser) retireBootstrap()
            if (privatePending.isEmpty()) return
            val copy = privatePending.toMap()
            privatePending.clear()
            copy
        }
        val c = client ?: run {
            pending.keys.forEach { events.onPrivateIsolationFailed(it) }
            return
        }
        // ONLY the context creation happens here, on the CEF UI
        // thread — it is the one operation the binding gates to
        // this thread. The BROWSERS are created on the Swing EDT
        // (below): creating a browser inside a LifeSpan callback
        // can wedge the callback dispatch in this binding (the
        // 1.0.3 gate caught exactly that — the drain entered,
        // cleared the queue, and never came back, leaving a
        // permanently blank tab), while EDT creation is the path
        // every normal tab in this app has always taken.
        val ready = ArrayList<Triple<String, String, CefRequestContext>>()
        for ((tabId, url) in pending) {
            val context = runCatching {
                CefRequestContext.createContext(ContextResourceHandler(tabId))
            }.getOrNull()
            if (context == null) {
                System.err.println("ogre-private: context creation refused for tab $tabId")
                events.onPrivateIsolationFailed(tabId)
                continue
            }
            disablePreloading(context)
            ready.add(Triple(tabId, url, context))
        }
        if (ready.isNotEmpty()) {
            SwingUtilities.invokeLater {
                for ((tabId, url, context) in ready) {
                    // Closed while its context was made: no browser
                    // for it, on this context or any other.
                    if (!privateWanted.remove(tabId)) {
                        runCatching { context.dispose() }
                        continue
                    }
                    privateContexts[tabId] = context
                    // An address asked for meanwhile replaces the first.
                    val latest = synchronized(privateLock) { privatePending.remove(tabId) } ?: url
                    val browser = createOnContext(c, tabId, TabKind.PRIVATE, latest, context)
                    if (browser == null) {
                        privateContexts.remove(tabId)
                        runCatching { context.dispose() }
                        events.onPrivateIsolationFailed(tabId)
                    } else {
                        events.onTabBrowserReady(tabId)
                    }
                }
            }
        }
    }

    /** Closing is deferred out of the current callback: the drain
     *  may be running inside the bootstrap's own onAfterCreated. */
    private fun retireBootstrap() {
        val boot = bootstrapBrowser ?: return
        bootstrapBrowser = null
        val frame = bootstrapFrame
        bootstrapFrame = null
        SwingUtilities.invokeLater {
            close(boot)
            frame?.let { runCatching { it.dispose() } }
        }
    }

    @Volatile private var preloadingSettled = false

    /** Chromium's own "preload pages" switch, off. Pages can ask
     *  for other pages to be fetched ahead (speculation rules);
     *  those requests reach none of the handlers below, so a
     *  listed host was contacted with protection on. CEF UI
     *  thread only, like every preference. */
    private fun disablePreloading(context: CefRequestContext?) {
        val error = runCatching {
            if (context == null) "no request context"
            else context.setPreference(PRELOADING_PREF, PRELOADING_NEVER)
        }.getOrElse { it.toString() }
        if (error != null) System.err.println("ogre-engine: preloading stays on: $error")
    }

    /** One WebRTC-guard attempt: set the scalar preference on
     *  the global context and READ IT BACK. Returns null only
     *  when the preference is applied AND verified (the set
     *  reported no error and the read-back carries the required
     *  value); any refusal, exception, missing context or
     *  read-back mismatch returns the captured detail. A SCALAR
     *  preference — the class the binding CAN apply. */
    private fun attemptTorWebRtcPolicy(): String? {
        val outcome = runCatching {
            val ctx = CefRequestContext.getGlobalContext()
            when {
                ctx == null -> "no global request context"
                else -> {
                    val error = ctx.setPreference(
                        "webrtc.ip_handling_policy", "disable_non_proxied_udp",
                    )
                    when {
                        error != null -> "refused: $error"
                        ctx.getPreference("webrtc.ip_handling_policy") !=
                            "disable_non_proxied_udp" ->
                            "read-back mismatch: " +
                                ctx.getPreference("webrtc.ip_handling_policy")
                        else -> null
                    }
                }
            }
        }
        return if (outcome.isFailure) {
            "threw ${outcome.exceptionOrNull()?.message ?: "unknown"}"
        } else {
            outcome.getOrNull()
        }
    }

    /** Tor child only: the VERDICT WebRTC-guard attempt, run
     *  from inside a CEF callback (the UI thread), exactly where
     *  the conviction probes proved scalar sets are accepted.
     *  Fail-closed since 1.1.1 (D-02 — through 1.1.0 a refusal
     *  was only printed and browsing continued): on success the
     *  loads held at about:blank are released; on failure every
     *  (parked, never-loaded) browser is closed and the failure
     *  is reported through [CefHostEvents.onTorWebRtcGuardFailed]
     *  so the child ends its session FAILED. The proxy pin
     *  itself is the command line's and does not depend on this
     *  preference — this guard exists because WebRTC could
     *  otherwise speak around the proxy. */
    private fun applyTorChildWebRtcPolicy() {
        if (!config.torChild) return
        if (torWebRtcGuard.state != TorWebRtcGuard.State.PENDING) return
        val error = attemptTorWebRtcPolicy()
        torWebRtcGuard.recordVerdictAttempt(error)
        println(
            "ogre-tor-child: webrtc.ip_handling_policy " +
                if (error == null) {
                    "applied and verified (disable_non_proxied_udp)"
                } else {
                    "FAILED: $error — Tor session will not browse"
                },
        )
        when (torWebRtcGuard.state) {
            TorWebRtcGuard.State.APPLIED -> {
                // Release the held loads (on the EDT — browser
                // calls stay off the callback thread, the same
                // discipline as the private-context drain).
                // Through navigate(): the guard is verified when
                // the FIRST browser arrives, and the others are
                // still being created then. A plain loadURL is
                // dropped there and left every Tor tab but the
                // first one blank.
                onEdt {
                    for ((tabId, url) in heldTorLoads.toMap()) navigate(tabId, url)
                }
            }
            TorWebRtcGuard.State.FAILED -> {
                val detail = torWebRtcGuard.failureDetail ?: error ?: "unknown"
                heldTorLoads.clear()
                // Every browser here is parked on about:blank —
                // nothing has loaded. Close them all so nothing
                // lingers, then hand the failure to the sink,
                // which ends the session through its status file.
                val parked = browsers.keys.toList()
                onEdt { parked.forEach { closeBrowser(it) } }
                events.onTorWebRtcGuardFailed(detail)
            }
            TorWebRtcGuard.State.PENDING -> Unit
        }
    }

    // -- handlers --------------------------------------------------------------

    private fun wireHandlers(client: CefClient) {
        client.addRequestHandler(RequestHandler())
        client.addLifeSpanHandler(LifeSpanHandler())
        client.addLoadHandler(LoadHandler())
        client.addDisplayHandler(DisplayHandler())
        client.addDownloadHandler(DownloadHandler())
        client.addKeyboardHandler(KeyboardHandler())
        // The cosmetic engine's count channel (1.5.0): the
        // injected script reports the elements it hid through
        // window.cefQuery; the router is registered on the
        // client, so browsers on private contexts and in the
        // Tor child get the same channel. Registration failure
        // costs the count only — filtering itself is plain
        // script injection and does not depend on the router.
        runCatching {
            val router = CefMessageRouter.create(CosmeticQueryHandler())
            client.addMessageRouter(router)
            cosmeticRouter = router
        }
        // No context menu customization: CEF's own menu is disabled
        // by not registering a handler in JCEF's windowed mode? The
        // default JCEF behavior shows no native menu unless a
        // CefContextMenuHandler is added — none is.
    }

    /** The blocking decision, shared by the navigation hook and
     *  the resource hook (1.4.0: decided by the scoped rule
     *  engine first, then the flat host list). Tab identity is
     *  used solely to attribute the count and to honor that tab's
     *  per-site protection choice. An identity miss FAILS CLOSED
     *  for a listed request: the block stands and the count lands
     *  in the unattributed bucket (the controller's protection
     *  lookup defaults to ON for an unknown tab). Returns the
     *  (tab id, shield category) to count when the request must
     *  be blocked, or null when it may proceed. */
    private fun blockedCountTab(
        browser: CefBrowser?, url: String?,
        type: FilterRules.ReqType, pageHost: String,
        method: String, topLevelNavigation: Boolean = false,
        ownerTab: String? = null,
    ): Pair<String, Int>? {
        val host = UrlLogic.hostOf(url ?: "")
        if (host.isEmpty()) return null
        val tabId = browser?.let { tabIdFor(it) } ?: ownerTab ?: UNATTRIBUTED_TAB
        if (!events.isProtectionOn(tabId)) return null
        // A TOP-LEVEL navigation to the user's own machine or
        // LAN is never a tracker load, even when the address
        // appears in the list: the bundled list carries 167 IP
        // literals, among them 127.0.0.1 / 0.0.0.0 / 0.0.0.1 —
        // uBlock rules aimed at requests pages make TO such
        // addresses (beacons, local miners), not at the user
        // opening their own local server. Without this, the
        // F2 navigation blocking made every local/LAN page
        // unloadable (proven in the 1.0.1 gate: the local test
        // page itself was the one "blocked" request per load).
        // The exemption is ONLY for the top-level navigation:
        // subresource and sub-frame requests to a listed local
        // address are still blocked, and top-level navigations
        // to listed PUBLIC addresses (domains and IPs) are
        // still blocked. Mirrors HttpsPolicy's standing
        // loopback exemption in this codebase.
        if (topLevelNavigation && isLocalAddress(host)) return null
        // The scoped rule engine speaks first (1.4.0): a scoped
        // exception ALLOWS the request outright — including over
        // the flat host list, which is what @@||host/path means;
        // a scoped block rule blocks at its own granularity,
        // counted under the host's shield category.
        return judge(url ?: "", host, type, pageHost, method)?.let { tabId to it }
    }

    /** The lists' word on one request: its shield category when it
     *  is to be blocked, else null. */
    private fun judge(
        url: String, host: String, type: FilterRules.ReqType, pageHost: String, method: String,
    ): Int? {
        when (val d = FilterRules.decide(url, type, pageHost, method)) {
            is FilterRules.Decision.Block -> return d.category
            FilterRules.Decision.AllowByException -> return null
            null -> Unit
        }
        if (!Blocklist.isBlocked(host)) return null
        return FilterRules.categoryFor(host) ?: Blocklist.CATEGORY_DOMAIN
    }

    /** CEF resource type -> the rule engine's type vocabulary. */
    private fun reqTypeOf(rt: CefRequest.ResourceType?): FilterRules.ReqType =
        when (rt) {
            CefRequest.ResourceType.RT_SCRIPT -> FilterRules.ReqType.SCRIPT
            CefRequest.ResourceType.RT_IMAGE,
            CefRequest.ResourceType.RT_FAVICON,
            -> FilterRules.ReqType.IMAGE
            CefRequest.ResourceType.RT_STYLESHEET ->
                FilterRules.ReqType.STYLESHEET
            CefRequest.ResourceType.RT_FONT_RESOURCE -> FilterRules.ReqType.FONT
            CefRequest.ResourceType.RT_MEDIA -> FilterRules.ReqType.MEDIA
            CefRequest.ResourceType.RT_XHR -> FilterRules.ReqType.XHR
            CefRequest.ResourceType.RT_SUB_FRAME,
            CefRequest.ResourceType.RT_NAVIGATION_PRELOAD_SUB_FRAME,
            -> FilterRules.ReqType.SUBDOCUMENT
            CefRequest.ResourceType.RT_MAIN_FRAME,
            CefRequest.ResourceType.RT_NAVIGATION_PRELOAD_MAIN_FRAME,
            -> FilterRules.ReqType.DOCUMENT
            CefRequest.ResourceType.RT_OBJECT,
            CefRequest.ResourceType.RT_PLUGIN_RESOURCE,
            -> FilterRules.ReqType.OBJECT
            CefRequest.ResourceType.RT_PING -> FilterRules.ReqType.PING
            else -> FilterRules.ReqType.OTHER
        }

    /** Loopback / private / link-local / unique-local hosts:
     *  localhost, 0.0.0.0/8, 127/8, 10/8, 172.16/12, 192.168/16,
     *  169.254/16, ::1, fe80::/10, fc00::/7. */
    private fun isLocalAddress(hostRaw: String): Boolean {
        val host = hostRaw.trim().trim('[', ']').lowercase()
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (host.contains(':')) {
            return host == "::1" || host.startsWith("fe8") || host.startsWith("fe9") ||
                host.startsWith("fea") || host.startsWith("feb") ||
                host.startsWith("fc") || host.startsWith("fd")
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it !in 0..255 }) return false
        return when (nums[0]) {
            0, 10, 127 -> true
            172 -> nums[1] in 16..31
            192 -> nums[1] == 168
            169 -> nums[1] == 254
            else -> false
        }
    }

    /** Request-context handler given to every custom context
     *  (Private tabs): returns the SAME resource handler the
     *  client returns, so subresource blocking does not depend
     *  on CEF's client-vs-context fallback order for
     *  context-bound browsers. (The 2026-11-14 probe proved the
     *  client handler does dispatch for custom contexts too —
     *  this makes the wiring explicit rather than incidental.)
     *
     *  Requests made by a service worker or a shared worker have
     *  no browser and no frame, and reach ONLY this handler. A
     *  private context belongs to exactly one tab, [ownerTab], so
     *  they are judged and counted as that tab's. (Declared
     *  non-null, both made Kotlin throw before the decision, and
     *  the request went out unblocked.) */
    private inner class ContextResourceHandler(
        private val ownerTab: String,
    ) : CefRequestContextHandlerAdapter() {
        override fun getResourceRequestHandler(
            browser: CefBrowser?, frame: CefFrame?, request: CefRequest,
            isNavigation: Boolean, isDownload: Boolean, requestInitiator: String?,
            disableDefaultHandling: BoolRef?,
        ): CefResourceRequestHandler = ResourceHandler(ownerTab, requestInitiator)
    }

    private inner class RequestHandler : CefRequestHandlerAdapter() {
        override fun onBeforeBrowse(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
            userGesture: Boolean, isRedirect: Boolean,
        ): Boolean {
            // D-01 backstop (1.1.1): in the MAIN process an .onion
            // navigation is cancelled outright, whatever path
            // produced it (typed, redirected, sub-frame). This
            // process has no Tor transport: letting the load
            // proceed would resolve the onion name through
            // clearnet DNS. BrowserController.load routes onion
            // URLs to Tor space before they can reach here; this
            // is the engine-side wall behind it. The Tor child
            // (torChild) is exempt — onion is its normal case.
            if (!config.torChild && UrlLogic.isOnion(request.url ?: "")) {
                return true
            }
            // The extension's one page is the browser's own.
            if ((request.url ?: "").startsWith(SocketShield.ORIGIN) && browser !== applyBrowser) {
                return true
            }
            // Listed requests are cancelled before they load —
            // main-frame and sub-frame NAVIGATIONS included
            // (F2: the About/README promise has no navigation
            // exception). Counting here is exclusive with the
            // resource hook for the same navigation: cancelling
            // here pre-empts the resource load entirely. For a
            // main-frame navigation the rule engine's party /
            // $domain context is the destination itself (the
            // initiator is the browser, not a page); for a
            // sub-frame it is the page that embeds it.
            val navType = if (frame.isMain) {
                FilterRules.ReqType.DOCUMENT
            } else {
                FilterRules.ReqType.SUBDOCUMENT
            }
            val navPageHost = if (frame.isMain) {
                UrlLogic.hostOf(request.url ?: "")
            } else {
                UrlLogic.hostOf(browser.url ?: "")
            }
            blockedCountTab(
                browser, request.url, navType, navPageHost,
                request.method ?: "GET", topLevelNavigation = frame.isMain,
            )?.let { (countTab, category) ->
                events.onRequestBlocked(countTab, category)
                return true
            }
            if (frame.isMain && request.method == "GET") {
                // 1.4.0: tracking parameters are stripped from
                // the address before anything loads (ParamStrip
                // — the ETP query-stripping reproduction), then
                // the HTTPS upgrade applies to the stripped form.
                // If the secure version fails the tab shows its
                // error surface — no silent fallback to plain
                // HTTP, and no unstripped load either.
                val raw = request.url ?: ""
                val stripped = ParamStrip.strip(raw)
                val candidate = stripped ?: raw
                val target = HttpsPolicy.upgradedUrl(candidate) ?: candidate
                if (target != raw) {
                    browser.loadURL(target)
                    return true
                }
            }
            val tabId = tabIdFor(browser) ?: return false
            if (frame.isMain && request.method == "GET" && tabKinds[tabId] == TabKind.NORMAL &&
                socketShield?.entered(UrlLogic.hostOf(request.url ?: "")) == true
            ) {
                // A third of a second, once per such host and start.
                val url = request.url
                onEdt {
                    afterApply[tabId] = url
                    applySites()
                }
                return true
            }
            return false
        }

        override fun getResourceRequestHandler(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
            isNavigation: Boolean, isDownload: Boolean, requestInitiator: String?,
            disableDefaultHandling: BoolRef?,
        ): CefResourceRequestHandler = ResourceHandler()

        override fun getAuthCredentials(
            browser: CefBrowser, originUrl: String, isProxy: Boolean,
            host: String, port: Int, realm: String, scheme: String,
            callback: CefAuthCallback,
        ): Boolean {
            val tabId = tabIdFor(browser) ?: return false
            if (isProxy) return false
            events.onAuth(tabId, host, realm, callback)
            return true
        }

        override fun onCertificateError(
            browser: CefBrowser,
            certError: CefLoadHandler.ErrorCode,
            requestUrl: String,
            callback: CefCallback,
        ): Boolean {
            // Never continued: a certificate error blocks the load.
            // (Chromium's own interstitial is not available in CEF;
            // the tab's error surface names the failure.)
            return false
        }
    }

    /** [ownerTab] and [initiator] stand in for the browser and the
     *  page where a worker's request has neither. */
    private inner class ResourceHandler(
        private val ownerTab: String? = null,
        private val initiator: String? = null,
    ) : CefResourceRequestHandlerAdapter() {
        override fun getCookieAccessFilter(
            browser: CefBrowser?, frame: CefFrame?, request: CefRequest,
        ): CefCookieAccessFilter = CookieFilter(ownerTab, initiator)

        override fun onBeforeResourceLoad(
            browser: CefBrowser?, frame: CefFrame?, request: CefRequest,
        ): Boolean {
            // Global Privacy Control (1.4.0): every request in
            // both processes carries the Sec-GPC signal, as the
            // Android edition's runtime sends it. The matching
            // navigator.globalPrivacyControl property is defined
            // at load start (LoadHandler). Header setting is
            // best-effort by design: a binding refusal must never
            // fail a load, so failures are swallowed here and
            // nowhere else.
            runCatching { request.setHeaderByName("Sec-GPC", "1", true) }
            // ROOT CAUSE of the 1.0.0 dead blocking (proven
            // 2026-11-14 with a standalone JCEF probe on the
            // shipped jars): the old guard `if (frame.isMain)
            // return false` exempted nearly everything. In CEF,
            // `frame` here is the DOCUMENT frame that owns the
            // request, not the request's own frame type — every
            // subresource of a normal page (RT_SCRIPT, RT_IMAGE,
            // RT_FAVICON, …) arrives with frame.isMain == true.
            // The probe recorded the tracker subresources of a
            // top-level page reaching this method with isMain=true
            // and resource types RT_SCRIPT/RT_IMAGE, so the guard
            // returned "allow" before the blocklist was ever
            // consulted; only requests inside sub-frames ever
            // reached the check. There is therefore NO frame
            // exemption here at all: the decision is the URL
            // against the scoped rule engine and the flat
            // blocklist (see blockedCountTab), for subresources
            // and — as a backstop to onBeforeBrowse — for
            // navigations (RT_MAIN_FRAME / RT_SUB_FRAME).
            val topLevel = request.resourceType ==
                CefRequest.ResourceType.RT_MAIN_FRAME ||
                request.resourceType ==
                CefRequest.ResourceType.RT_NAVIGATION_PRELOAD_MAIN_FRAME
            // D-01 second backstop (1.1.1): a main-frame onion
            // load that somehow passed onBeforeBrowse is still
            // cancelled here in the main process (see there).
            if (!config.torChild && topLevel && UrlLogic.isOnion(request.url ?: "")) {
                return true
            }
            val pageHost = UrlLogic.hostOf(frame?.url ?: browser?.url ?: initiator ?: "")
            val countResult = blockedCountTab(
                browser, request.url, reqTypeOf(request.resourceType),
                pageHost, request.method ?: "GET",
                topLevelNavigation = topLevel, ownerTab = ownerTab,
            ) ?: return false
            events.onRequestBlocked(countResult.first, countResult.second)
            return true
        }
    }

    /** Third-party cookies are refused while the site's protection
     *  is on; first-party cookies (the cookie's domain is the
     *  page's own host or a parent of it) always pass. */
    private inner class CookieFilter(
        private val ownerTab: String?,
        private val initiator: String?,
    ) : CefCookieAccessFilterAdapter() {
        override fun canSendCookie(
            browser: CefBrowser?, frame: CefFrame?, request: CefRequest, cookie: CefCookie,
        ): Boolean = allowed(browser, cookie)

        override fun canSaveCookie(
            browser: CefBrowser?, frame: CefFrame?, request: CefRequest,
            response: CefResponse, cookie: CefCookie,
        ): Boolean = allowed(browser, cookie)

        private fun allowed(browser: CefBrowser?, cookie: CefCookie): Boolean {
            val tabId = browser?.let { tabIdFor(it) } ?: ownerTab ?: return true
            val pageHost = UrlLogic.hostOf(browser?.url ?: initiator ?: "")
            val domain = cookie.domain.trim().trimStart('.').lowercase()
            if (domain.isEmpty() || pageHost.isEmpty()) return true
            if (pageHost == domain || pageHost.endsWith(".$domain")) return true
            return !events.isProtectionOn(tabId)
        }
    }

    private inner class LifeSpanHandler : CefLifeSpanHandlerAdapter() {
        override fun onBeforePopup(
            browser: CefBrowser, frame: CefFrame, targetUrl: String, targetFrameName: String,
        ): Boolean {
            val tabId = tabIdFor(browser) ?: return false
            // New-window requests become new tabs of the same kind —
            // never dropped, never a bare OS window.
            events.onPopup(tabId, targetUrl)
            return true
        }

        override fun onAfterCreated(browser: CefBrowser) {
            // This callback runs on the CEF UI thread — the only
            // thread engine context operations are accepted on.
            // Pending private contexts are created HERE (see the
            // class header), and the Tor child pins its WebRTC
            // scalar preference here for the same reason.
            val guard = creating.remove(browser)
            guard?.created = true
            if (!preloadingSettled) {
                preloadingSettled = true
                disablePreloading(runCatching { CefRequestContext.getGlobalContext() }.getOrNull())
            }
            drainPrivateContexts(browser)
            applyTorChildWebRtcPolicy()
            if (guard?.cancelled == true) {
                // Its tab was closed while Chromium was at work.
                onEdt { runCatching { browser.close(true) } }
                return
            }
            guard?.nextUrl?.let { url -> onEdt { browser.loadURL(url) } }
            // The CEF identifier exists only from here on; record
            // it as the fallback identity for tabIdFor.
            val tabId = browserTabs[browser] ?: return
            runCatching { browser.identifier }.getOrNull()
                ?.takeIf { it >= 0 }
                ?.let { browserTabsById[it] = tabId }
        }

        override fun onBeforeClose(browser: CefBrowser) {
            val tabId = browserTabs.remove(browser)
            runCatching { browser.identifier }.getOrNull()
                ?.let { browserTabsById.remove(it) }
            if (tabId != null) {
                browsers.remove(tabId)
                tabKinds.remove(tabId)
            }
        }
    }

    private inner class LoadHandler : CefLoadHandlerAdapter() {
        override fun onLoadingStateChange(
            browser: CefBrowser, isLoading: Boolean, canGoBack: Boolean, canGoForward: Boolean,
        ) {
            val tabId = tabIdFor(browser) ?: return
            events.onTabLoading(tabId, isLoading, canGoBack, canGoForward)
        }

        override fun onLoadStart(
            browser: CefBrowser, frame: CefFrame,
            transitionType: CefRequest.TransitionType,
        ) {
            // Cosmetic filtering (1.5.0): EVERY frame gets the
            // engine at load start, gated on the tab's
            // protection state inside injectCosmetic. (Frames
            // that start before the main frame reuse the tab's
            // current nonce; the main frame's start mints the
            // page's nonce and resets the count.)
            injectCosmetic(browser, frame)
            if (!frame.isMain) return
            // Global Privacy Control, page side (1.4.0): define
            // navigator.globalPrivacyControl === true for the
            // document, the property half of the signal whose
            // header half rides every request (ResourceHandler).
            // Best-effort: pages that refuse the definition lose
            // nothing else, and a script error here must never
            // disturb the load.
            runCatching {
                browser.executeJavaScript(
                    "try{Object.defineProperty(Navigator.prototype," +
                        "'globalPrivacyControl'," +
                        "{get:function(){return true;},configurable:true});" +
                        "}catch(e){}",
                    browser.url ?: "", 0,
                )
            }
            val tabId = tabIdFor(browser) ?: return
            events.onTabLoadStart(tabId)
        }

        override fun onLoadEnd(browser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
            if (!frame.isMain) return
            val tabId = tabIdFor(browser) ?: return
            events.onTabLoadEnd(tabId)
        }

        // NOTE: this JCEF build exposes no find-result callback
        // (no CefFindHandler), so find-in-page highlights matches
        // and prev/next navigates them, but the chrome shows no
        // match count — it never invents one.

        override fun onLoadError(
            browser: CefBrowser, frame: CefFrame,
            errorCode: CefLoadHandler.ErrorCode, errorText: String, failedUrl: String,
        ) {
            if (!frame.isMain) return
            // ERR_ABORTED is our own cancellations (HTTPS upgrades,
            // blocked navigations, user stops) — not an error.
            if (errorCode == CefLoadHandler.ErrorCode.ERR_ABORTED) return
            val tabId = tabIdFor(browser) ?: return
            events.onTabError(tabId, "$errorText ($errorCode)")
        }
    }

    private inner class DisplayHandler : CefDisplayHandlerAdapter() {
        override fun onAddressChange(browser: CefBrowser, frame: CefFrame, url: String) {
            if (!frame.isMain) return
            val tabId = tabIdFor(browser) ?: return
            events.onTabUrl(tabId, url)
        }

        override fun onTitleChange(browser: CefBrowser, title: String) {
            if (browser === applyBrowser) {
                if (title.startsWith(SocketShield.REFUSED)) System.err.println("ogre-engine: $title")
                if (title.startsWith("ogre-shields")) onEdt { if (browser === applyBrowser) sitesApplied() }
                return
            }
            val tabId = tabIdFor(browser) ?: return
            events.onTabTitle(tabId, title)
        }

        override fun onStatusMessage(browser: CefBrowser, value: String) {
            val tabId = tabIdFor(browser) ?: return
            events.onTabStatus(tabId, value)
        }
    }

    private inner class DownloadHandler : CefDownloadHandler {
        override fun onBeforeDownload(
            browser: CefBrowser, downloadItem: CefDownloadItem,
            suggestedName: String, callback: CefBeforeDownloadCallback,
        ): Boolean {
            val tabId = tabIdFor(browser) ?: return false
            val target = events.prepareDownload(
                tabId, downloadItem.url ?: "", suggestedName, downloadItem.id,
            ) ?: return false
            callback.Continue(target.absolutePath, false)
            return true
        }

        override fun onDownloadUpdated(
            browser: CefBrowser, downloadItem: CefDownloadItem,
            callback: CefDownloadItemCallback,
        ) {
            downloadCallbacks[downloadItem.id] = callback
            events.onDownloadProgress(
                downloadItem.id,
                downloadItem.receivedBytes,
                downloadItem.totalBytes,
                downloadItem.isComplete,
                downloadItem.isCanceled,
            )
            if (downloadItem.isComplete || downloadItem.isCanceled) {
                downloadCallbacks.remove(downloadItem.id)
            }
        }
    }

    /** Keyboard shortcuts while the page has focus (the AWT canvas
     *  owns the keyboard then, so CEF is where they must be caught;
     *  the Compose chrome catches the same set when IT has focus). */
    private inner class KeyboardHandler : CefKeyboardHandlerAdapter() {
        override fun onKeyEvent(browser: CefBrowser, event: CefKeyboardHandler.CefKeyEvent): Boolean {
            if (event.type != CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_RAWKEYDOWN) {
                return false
            }
            // CEF event-flag values (cef_types.h): this JCEF build
            // exposes modifiers as the raw bitmask without named
            // constants — SHIFT_DOWN = 1<<1, CONTROL_DOWN = 1<<2.
            val ctrl = event.modifiers and 0x04 != 0
            if (!ctrl) return false
            val shift = event.modifiers and 0x02 != 0
            val tabId = tabIdFor(browser) ?: return false
            val action = when (event.windows_key_code) {
                0x54 -> if (shift) ShortcutAction.REOPEN_CLOSED else ShortcutAction.NEW_TAB // T
                0x57 -> ShortcutAction.CLOSE_TAB // W
                0x4C -> ShortcutAction.FOCUS_ADDRESS // L
                0x52 -> ShortcutAction.RELOAD // R
                0x46 -> ShortcutAction.FIND // F
                0x09 -> ShortcutAction.NEXT_TAB // Tab
                0xBB, 0x6B -> ShortcutAction.ZOOM_IN // =/+ and numpad +
                0xBD, 0x6D -> ShortcutAction.ZOOM_OUT // - and numpad -
                0x30, 0x60 -> ShortcutAction.ZOOM_RESET // 0
                else -> return false
            }
            events.onShortcut(tabId, action)
            return true
        }
    }

    private fun onEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block()
        else SwingUtilities.invokeLater(block)
    }
}
