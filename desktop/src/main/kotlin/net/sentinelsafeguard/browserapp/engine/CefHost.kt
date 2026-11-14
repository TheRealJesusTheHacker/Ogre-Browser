package net.sentinelsafeguard.browserapp.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.friwi.jcefmaven.CefAppBuilder
import net.sentinelsafeguard.browserapp.desktop.DataDirs
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.TorContextFactory
import org.cef.CefApp
import org.cef.CefClient
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefRequestContext
import org.cef.callback.CefAuthCallback
import org.cef.callback.CefBeforeDownloadCallback
import org.cef.callback.CefCallback
import org.cef.callback.CefDownloadItem
import org.cef.callback.CefDownloadItemCallback
import org.cef.handler.CefCookieAccessFilter
import org.cef.handler.CefCookieAccessFilterAdapter
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefDownloadHandler
import org.cef.handler.CefKeyboardHandler
import org.cef.handler.CefKeyboardHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefRequestContextHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.cef.network.CefRequest
import org.cef.network.CefResponse
import java.awt.BorderLayout
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JPanel
import javax.swing.SwingUtilities

// ---------------------------------------------------------------------------
// The desktop engine host: Chromium via JCEF (CEF 152.0.6 /
// Chromium 152.0.7977.83), windowed rendering, one CefBrowser per
// tab. Storage contexts mirror the Android isolation model:
//   NORMAL  -> the global context (cache on disk — a desktop
//              browser keeps you signed in like the phone does)
//   PRIVATE -> a fresh in-memory request context PER TAB, disposed
//              when the tab closes; nothing is written to disk
//   TOR     -> the single Tor context, created by the Tor manager
//              ONLY at READY with its SOCKS proxy preference already
//              applied. createBrowser REFUSES a Tor tab without
//              that context — the fail-closed wall, in code.
// Blocking, HTTPS upgrade, cookie policy and downloads are decided
// in the CEF handlers below; every number the UI shows comes from
// an actual handler event, never from a guess.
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
    fun onRequestBlocked(tabId: String)
    fun isProtectionOn(tabId: String): Boolean
    fun onPopup(sourceTabId: String, targetUrl: String)
    fun onAuth(tabId: String, host: String, realm: String, callback: CefAuthCallback)
    fun onShortcut(tabId: String, action: ShortcutAction)
    /** Returns the file the download should be saved to (the sink
     *  creates the store record), or null to refuse it. */
    fun prepareDownload(tabId: String, url: String, suggestedName: String, downloadId: Int): File?
    fun onDownloadProgress(downloadId: Int, received: Long, total: Long, complete: Boolean, canceled: Boolean)
}

class CefHost(
    private val dirs: DataDirs,
    private val events: CefHostEvents,
) : TorContextFactory {

    enum class EngineState { NOT_STARTED, STARTING, READY, FAILED }

    var engineState by mutableStateOf(EngineState.NOT_STARTED)
        private set
    var engineError by mutableStateOf<String?>(null)
        private set

    @Volatile private var app: CefApp? = null
    @Volatile private var client: CefClient? = null

    private val browsers = ConcurrentHashMap<String, CefBrowser>()
    private val browserTabs = ConcurrentHashMap<CefBrowser, String>()
    private val tabKinds = ConcurrentHashMap<String, TabKind>()
    private val privateContexts = ConcurrentHashMap<String, CefRequestContext>()
    private val downloadCallbacks = ConcurrentHashMap<Int, CefDownloadItemCallback>()

    @Volatile
    private var torContext: CefRequestContext? = null

    val isReady: Boolean get() = client != null

    // -- lifecycle -----------------------------------------------------------

    /** Starts the engine: natives extraction on a worker thread
     *  (first run unpacks ~350 MB), CEF initialization itself on
     *  the AWT event thread, where JCEF requires it. Idempotent. */
    fun ensureStarted() {
        if (engineState == EngineState.STARTING || engineState == EngineState.READY) return
        engineState = EngineState.STARTING
        engineError = null
        Thread({
            try {
                val builder = CefAppBuilder()
                builder.setInstallDir(dirs.jcefDir)
                builder.addJcefArgs("--no-first-run")
                val settings = builder.getCefSettings()
                settings.cache_path = File(dirs.cefRoot, "cache").absolutePath
                settings.root_cache_path = dirs.cefRoot.absolutePath
                settings.persist_session_cookies = true
                settings.log_file = dirs.cefLog.absolutePath
                settings.log_severity = CefSettings.LogSeverity.LOGSEVERITY_WARNING
                settings.windowless_rendering_enabled = false
                builder.install()
                onEdt {
                    try {
                        val built = builder.build()
                        app = built
                        val c = built.createClient()
                        client = c
                        wireHandlers(c)
                        engineState = EngineState.READY
                        events.onEngineReady()
                    } catch (e: Exception) {
                        engineState = EngineState.FAILED
                        engineError = e.message ?: e.javaClass.simpleName
                    }
                }
            } catch (e: Exception) {
                onEdt {
                    engineState = EngineState.FAILED
                    engineError = e.message ?: e.javaClass.simpleName
                }
            }
        }, "ogre-engine-start").apply { isDaemon = true; start() }
    }

    fun disposeAll() {
        for ((tabId, browser) in browsers.toMap()) {
            runCatching { browser.close(true) }
            browsers.remove(tabId)
            browserTabs.remove(browser)
        }
        privateContexts.values.forEach { runCatching { it.dispose() } }
        privateContexts.clear()
        runCatching { app?.dispose() }
        client = null
        app = null
    }

    // -- browsers ------------------------------------------------------------

    /** Creates the browser for a tab. Returns null when the engine
     *  is not up — and, for TOR tabs, when no Tor context exists.
     *  That refusal is the fail-closed wall: a Tor tab without the
     *  proxied context gets NO browser and loads NOTHING. */
    fun createBrowser(tabId: String, kind: TabKind, url: String): CefBrowser? {
        val c = client ?: return null
        val context: CefRequestContext? = when (kind) {
            TabKind.NORMAL -> null
            TabKind.PRIVATE -> privateContexts.computeIfAbsent(tabId) {
                CefRequestContext.createContext(object : CefRequestContextHandlerAdapter() {})
            }
            TabKind.TOR -> torContext ?: return null
        }
        val browser = if (context == null) {
            c.createBrowser(url, false, false)
        } else {
            c.createBrowser(url, false, false, context)
        } ?: return null
        browsers[tabId] = browser
        browserTabs[browser] = tabId
        tabKinds[tabId] = kind
        return browser
    }

    fun browserFor(tabId: String): CefBrowser? = browsers[tabId]

    fun hasBrowser(tabId: String): Boolean = browsers.containsKey(tabId)

    /** Attaches the tab's browser component to [panel] (EDT). */
    fun attach(tabId: String, panel: JPanel) {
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
        val browser = browsers.remove(tabId) ?: return
        browserTabs.remove(browser)
        tabKinds.remove(tabId)
        runCatching { browser.close(true) }
        privateContexts.remove(tabId)?.let { runCatching { it.dispose() } }
    }

    fun closeAllTorBrowsers() {
        val torTabs = tabKinds.filterValues { it == TabKind.TOR }.keys.toList()
        torTabs.forEach { closeBrowser(it) }
    }

    fun cancelDownload(downloadId: Int) {
        downloadCallbacks[downloadId]?.let { runCatching { it.cancel() } }
    }

    /** Deletes every cookie in the global (normal) context.
     *  Private and Tor contexts are in-memory — closing their
     *  tabs is their wipe, and clear-data does exactly that. */
    fun clearGlobalCookies() {
        runCatching {
            org.cef.network.CefCookieManager.getGlobalManager()?.deleteCookies("", "")
        }
    }

    // -- TorContextFactory ----------------------------------------------------

    override fun createTorContext(proxy: TorProxy): Pair<CefRequestContext?, String?> {
        val context = runCatching {
            CefRequestContext.createContext(object : CefRequestContextHandlerAdapter() {})
        }.getOrNull() ?: return null to "engine returned no request context"
        // The proxy preference is applied NOW, before any browser
        // can be created on this context — a Tor browser on it can
        // only ever reach the network through the daemon's SOCKS
        // port (Chromium's fixed_servers mode never falls back to
        // a direct connection), and DNS rides the proxy.
        val proxyPref = mapOf<String, Any>(
            "mode" to "fixed_servers",
            "server" to "socks5://${proxy.host}:${proxy.port}",
        )
        context.setPreference("proxy", proxyPref)?.let { error ->
            runCatching { context.dispose() }
            return null to "proxy preference refused: $error"
        }
        // WebRTC must not leak the real address around the proxy.
        context.setPreference("webrtc.ip_handling_policy", "disable_non_proxied_udp")
            ?.let { error ->
                runCatching { context.dispose() }
                return null to "WebRTC preference refused: $error"
            }
        torContext = context
        return context to null
    }

    override fun disposeTorContext(context: CefRequestContext) {
        if (torContext == context) torContext = null
        runCatching { context.dispose() }
    }

    // -- handlers --------------------------------------------------------------

    private fun wireHandlers(client: CefClient) {
        client.addRequestHandler(RequestHandler())
        client.addLifeSpanHandler(LifeSpanHandler())
        client.addLoadHandler(LoadHandler())
        client.addDisplayHandler(DisplayHandler())
        client.addDownloadHandler(DownloadHandler())
        client.addKeyboardHandler(KeyboardHandler())
        // No context menu customization: CEF's own menu is disabled
        // by not registering a handler in JCEF's windowed mode? The
        // default JCEF behavior shows no native menu unless a
        // CefContextMenuHandler is added — none is.
    }

    private inner class RequestHandler : CefRequestHandlerAdapter() {
        override fun onBeforeBrowse(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
            userGesture: Boolean, isRedirect: Boolean,
        ): Boolean {
            if (frame.isMain && request.method == "GET") {
                val upgraded = HttpsPolicy.upgradedUrl(request.url ?: "")
                if (upgraded != null) {
                    // Upgrade before anything loads; if the secure
                    // version fails the tab shows its error surface
                    // — no silent fallback to plain HTTP.
                    browser.loadURL(upgraded)
                    return true
                }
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
            val tabId = browserTabs[browser] ?: return false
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

    private inner class ResourceHandler : CefResourceRequestHandlerAdapter() {
        override fun getCookieAccessFilter(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
        ): CefCookieAccessFilter = CookieFilter()

        override fun onBeforeResourceLoad(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
        ): Boolean {
            if (frame.isMain) return false
            val tabId = browserTabs[browser] ?: return false
            if (!events.isProtectionOn(tabId)) return false
            val host = UrlLogic.hostOf(request.url ?: "")
            if (host.isEmpty()) return false
            if (Blocklist.isBlocked(host)) {
                events.onRequestBlocked(tabId)
                return true
            }
            return false
        }
    }

    /** Third-party cookies are refused while the site's protection
     *  is on; first-party cookies (the cookie's domain is the
     *  page's own host or a parent of it) always pass. */
    private inner class CookieFilter : CefCookieAccessFilterAdapter() {
        override fun canSendCookie(
            browser: CefBrowser, frame: CefFrame, request: CefRequest, cookie: CefCookie,
        ): Boolean = allowed(browser, cookie)

        override fun canSaveCookie(
            browser: CefBrowser, frame: CefFrame, request: CefRequest,
            response: CefResponse, cookie: CefCookie,
        ): Boolean = allowed(browser, cookie)

        private fun allowed(browser: CefBrowser, cookie: CefCookie): Boolean {
            val tabId = browserTabs[browser] ?: return true
            val pageHost = UrlLogic.hostOf(browser.url ?: "")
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
            val tabId = browserTabs[browser] ?: return false
            // New-window requests become new tabs of the same kind —
            // never dropped, never a bare OS window.
            events.onPopup(tabId, targetUrl)
            return true
        }

        override fun onBeforeClose(browser: CefBrowser) {
            val tabId = browserTabs.remove(browser)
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
            val tabId = browserTabs[browser] ?: return
            events.onTabLoading(tabId, isLoading, canGoBack, canGoForward)
        }

        override fun onLoadStart(
            browser: CefBrowser, frame: CefFrame,
            transitionType: CefRequest.TransitionType,
        ) {
            if (!frame.isMain) return
            val tabId = browserTabs[browser] ?: return
            events.onTabLoadStart(tabId)
        }

        override fun onLoadEnd(browser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
            if (!frame.isMain) return
            val tabId = browserTabs[browser] ?: return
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
            val tabId = browserTabs[browser] ?: return
            events.onTabError(tabId, "$errorText ($errorCode)")
        }
    }

    private inner class DisplayHandler : CefDisplayHandlerAdapter() {
        override fun onAddressChange(browser: CefBrowser, frame: CefFrame, url: String) {
            if (!frame.isMain) return
            val tabId = browserTabs[browser] ?: return
            events.onTabUrl(tabId, url)
        }

        override fun onTitleChange(browser: CefBrowser, title: String) {
            val tabId = browserTabs[browser] ?: return
            events.onTabTitle(tabId, title)
        }

        override fun onStatusMessage(browser: CefBrowser, value: String) {
            val tabId = browserTabs[browser] ?: return
            events.onTabStatus(tabId, value)
        }
    }

    private inner class DownloadHandler : CefDownloadHandler {
        override fun onBeforeDownload(
            browser: CefBrowser, downloadItem: CefDownloadItem,
            suggestedName: String, callback: CefBeforeDownloadCallback,
        ): Boolean {
            val tabId = browserTabs[browser] ?: return false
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
            val tabId = browserTabs[browser] ?: return false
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
