package net.sentinelsafeguard.browserapp.tabs

import java.util.UUID

// ---------------------------------------------------------------------------
// The tab model — pure logic, no Android, no engine. Everything the
// UI and the engine host do with tabs is decided here and unit
// tested here, so the rules (isolation, privacy exclusions, reopen
// order) cannot drift between surfaces.
//
// THREE TAB KINDS, BY CONSTRUCTION:
// - NORMAL: a regular tab. Writes history; can be bookmarked; its
//   engine session lives in the shared "normal" storage context.
// - PRIVATE: an ephemeral tab. Its engine session runs in private
//   mode inside its OWN storage context, writes NOTHING to history
//   or bookmarks (PrivacyRules below is the single gate, and the
//   stores re-check it), and closing the tab wipes its engine
//   storage context (SessionContexts.wipeOnClose).
// - TOR: a tab whose engine session must ride a Tor proxy. THE
//   SEAM IS THIS FILE + SessionContexts: the kind exists, its
//   context id derivation exists, its privacy rules exist (Tor
//   tabs are at least as private as Private), and the engine host
//   refuses to create a Tor session in Phase 1 because there is
//   no Tor process to route it through yet — routing a "Tor tab"
//   over a normal connection would be a lie, so Phase 1 has NO
//   Tor tab button and TabStore refuses TOR tabs until the host
//   reports the Tor transport ready (torTransportReady). Phase 2
//   (tor-android-service) flips that flag and adds the proxy to
//   the session creation path; nothing else changes.
// ---------------------------------------------------------------------------

enum class TabKind { NORMAL, PRIVATE, TOR }

/** What an engine session for a tab kind needs. The host translates
 *  this into GeckoSessionSettings; tests pin the translation inputs. */
data class SessionSpec(
    val usePrivateMode: Boolean,
    val contextId: String,
    /** Phase 2: non-null means "route this session through the Tor
     *  SOCKS proxy at host:port". Always null in Phase 1. */
    val torProxy: TorProxy? = null,
)

data class TorProxy(val host: String, val port: Int) {
    init {
        // Loopback ONLY, by construction: a TorProxy naming any
        // other host would route "Tor" traffic somewhere that is
        // not the on-device Tor process — that object must be
        // unconstructable, not merely unused.
        require(host == "127.0.0.1" || host == "::1" || host == "localhost") {
            "TorProxy host must be loopback, was: $host"
        }
        require(port in 1..65535) { "TorProxy port out of range: $port" }
    }
}

/** Storage/session context ids per tab kind. GeckoView isolates
 *  cookies and site storage per contextId; private tabs each get a
 *  unique context so two private tabs share nothing either. */
object SessionContexts {
    const val NORMAL_CONTEXT = "sentinel-normal"
    const val TOR_CONTEXT = "sentinel-tor"

    fun specFor(kind: TabKind, tabId: String, torProxy: TorProxy? = null): SessionSpec =
        when (kind) {
            TabKind.NORMAL -> SessionSpec(usePrivateMode = false, contextId = NORMAL_CONTEXT)
            TabKind.PRIVATE -> SessionSpec(
                usePrivateMode = true,
                contextId = "sentinel-private-$tabId",
            )
            TabKind.TOR -> SessionSpec(
                usePrivateMode = true,
                contextId = TOR_CONTEXT,
                // Phase 2 supplies the live proxy; a Tor spec without
                // one is not creatable (see TabStore.torTransportReady).
                torProxy = torProxy,
            )
        }

    /** Whether closing a tab of this kind must wipe its engine
     *  storage context. Normal tabs share the standing context
     *  (wiping it would log the user out of everything); private
     *  and Tor contexts die with their tab. */
    fun wipeOnClose(kind: TabKind): Boolean = kind != TabKind.NORMAL

    /** Whether the HOST wipes the context when ONE tab of this
     *  kind closes (1.3.1, audit F-05). Only PRIVATE qualifies:
     *  its context is per-tab (sentinel-private-<tabId>), so
     *  wiping on close destroys exactly that tab's data. TOR's
     *  context is SHARED by every Tor tab — a host wipe on any
     *  single Tor close would destroy the surviving Tor tabs'
     *  cookies/storage mid-browsing, contradicting the
     *  documented rule ("site data is wiped when the LAST Tor
     *  tab closes"). The Tor context's wipe-on-close is owned
     *  by TorActivity's explicit last-Tor-tab wipe (and the
     *  clear-data / fail-closed paths, which clear it
     *  explicitly); NORMAL's shared context is never wiped on
     *  close. [wipeOnClose] above stays as the kind-level
     *  statement (a Tor context DOES die with its tabs — at the
     *  last one); this function is the per-close host rule. */
    fun wipeContextOnClose(kind: TabKind): Boolean = kind == TabKind.PRIVATE
}

/** The privacy gate. Every write path (history record, bookmark
 *  add) asks here first, and the stores ask again — a private or
 *  Tor tab's page can never land in a persistent list, even if a
 *  future call site forgets to check. */
object PrivacyRules {
    fun recordsHistory(kind: TabKind): Boolean = kind == TabKind.NORMAL
    fun canBookmark(kind: TabKind): Boolean = kind == TabKind.NORMAL

    /** Kinds whose tabs are listed in the tray's private section. */
    fun isEphemeral(kind: TabKind): Boolean = kind != TabKind.NORMAL
}

data class TabState(
    val id: String,
    val kind: TabKind,
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val desktopMode: Boolean = false,
    val trackingProtection: Boolean = true,
    val createdAtMs: Long = 0L,
) {
    val hasPage: Boolean get() = url.isNotBlank()
}

/** The tab store: an ordered list, a selection, and a closed-tab
 *  stack for reopen. Deliberately boring — the interesting rules
 *  are PrivacyRules and SessionContexts. */
class TabStore(
    /** Phase 2 flips this when the Tor process is up. While false,
     *  opening a TOR tab is refused (returns null) — the app never
     *  renders a Tor tab it cannot route through Tor. */
    var torTransportReady: Boolean = false,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _tabs = mutableListOf<TabState>()
    val tabs: List<TabState> get() = _tabs.toList()

    var selectedId: String? = null
        private set

    private val closedStack = ArrayDeque<TabState>()

    val selected: TabState? get() = _tabs.firstOrNull { it.id == selectedId }

    fun open(kind: TabKind, url: String = ""): TabState? {
        if (kind == TabKind.TOR && !torTransportReady) return null
        val tab = TabState(
            id = idFactory(),
            kind = kind,
            url = url,
            createdAtMs = clock(),
        )
        _tabs += tab
        selectedId = tab.id
        return tab
    }

    /** Closes a tab; returns the closed tab (its context may need
     *  wiping — SessionContexts.wipeOnClose decides) and moves the
     *  selection to the nearest surviving tab of ANY kind. */
    fun close(id: String): TabState? {
        val idx = _tabs.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val closed = _tabs.removeAt(idx)
        closedStack.addLast(closed)
        if (selectedId == id) {
            selectedId = when {
                _tabs.isEmpty() -> null
                idx < _tabs.size -> _tabs[idx].id
                else -> _tabs.last().id
            }
        }
        return closed
    }

    fun reopenClosed(): TabState? {
        val closed = closedStack.removeLastOrNull() ?: return null
        if (closed.kind == TabKind.TOR && !torTransportReady) return null
        // A reopened tab keeps its kind and last URL but starts as a
        // fresh page state (no stale loading/progress).
        val tab = closed.copy(loading = false, progress = 0)
        _tabs += tab
        selectedId = tab.id
        return tab
    }

    val canReopenClosed: Boolean get() = closedStack.isNotEmpty()

    /** Removes one tab from the closed stack without reopening
     *  it. Tray-level Tor closes are FINAL (crew-2 audit SB2-08):
     *  a Tor tab the user closed from the tray must not be
     *  resurrectable through the reopen button. */
    fun purgeClosed(id: String) {
        closedStack.removeAll { it.id == id }
    }

    fun select(id: String): Boolean {
        if (_tabs.none { it.id == id }) return false
        selectedId = id
        return true
    }

    fun update(id: String, transform: (TabState) -> TabState) {
        val idx = _tabs.indexOfFirst { it.id == id }
        if (idx >= 0) _tabs[idx] = transform(_tabs[idx])
    }

    fun tabsOfKind(kind: TabKind): List<TabState> = _tabs.filter { it.kind == kind }

    /** Imports Tor tabs handed back from the :tor process (the
     *  sync-file merge). Non-TOR entries are ignored; existing TOR
     *  tabs are replaced by the imported set (the :tor process is
     *  the live owner while it runs); other kinds are untouched.
     *  Selection moves only when [selectedTorId] names an imported
     *  tab. Reopening/using a Tor tab still requires the transport
     *  — import records the tabs, it does not fake readiness. */
    fun importTorTabs(imported: List<TabState>, selectedTorId: String? = null) {
        val tor = imported.filter { it.kind == TabKind.TOR }
        _tabs.removeAll { it.kind == TabKind.TOR }
        tor.forEach { t ->
            if (_tabs.none { it.id == t.id }) {
                _tabs += t.copy(loading = false, progress = 0)
            }
        }
        if (selectedTorId != null && _tabs.any { it.id == selectedTorId }) {
            selectedId = selectedTorId
        } else if (selectedId != null && _tabs.none { it.id == selectedId }) {
            selectedId = _tabs.lastOrNull()?.id
        }
    }

    /** Restores a persisted tab session at launch (1.3.1,
     *  SessionPersistence's parsed output). This is a RECORDING
     *  operation, modeled on [importTorTabs]: it replaces the
     *  store's contents and clears the closed stack (a restored
     *  session has no closed-tab history), and it creates NO
     *  engine session and loads NO page — the ViewModel reloads
     *  restored NORMAL tabs through its load path afterwards.
     *  Crucially it does NOT go through [open]: a restored TOR
     *  tab is recorded even while [torTransportReady] is false,
     *  and readiness is left exactly as it was — the tab sits in
     *  the tray as a record until Tor transport is READY and the
     *  user opens Tor space, and [open]/[reopenClosed] keep
     *  refusing TOR until then (fail-closed, unchanged).
     *  PRIVATE entries are dropped here too (the serializer and
     *  parser already refuse them; this is the third gate), and
     *  restored tabs start with a clean page state (no stale
     *  loading/progress). Selection: [restoredSelectedId] when
     *  it names a restored tab, else the last restored tab,
     *  else null. */
    fun restoreSession(restored: List<TabState>, restoredSelectedId: String?) {
        val kept = restored
            .filter { it.kind != TabKind.PRIVATE }
            .distinctBy { it.id }
            .map { it.copy(loading = false, progress = 0) }
        _tabs.clear()
        _tabs += kept
        closedStack.clear()
        selectedId = when {
            restoredSelectedId != null && kept.any { it.id == restoredSelectedId } ->
                restoredSelectedId
            else -> kept.lastOrNull()?.id
        }
    }

    /** Removes every Tor tab (fail-closed teardown in the main
     *  process): returns the removed tabs so contexts can be
     *  accounted for. Closed-stack Tor entries are purged too —
     *  a dead transport must not be resurrectable from reopen. */
    fun removeAllTorTabs(): List<TabState> {
        val removed = _tabs.filter { it.kind == TabKind.TOR }
        _tabs.removeAll(removed.toSet())
        closedStack.removeAll { it.kind == TabKind.TOR }
        if (selectedId != null && _tabs.none { it.id == selectedId }) {
            selectedId = _tabs.lastOrNull()?.id
        }
        return removed
    }

    /** Tray sections: normal tabs together, ephemeral (private +
     *  Tor) together — Tor tabs, when they exist, sit in the
     *  private section by design. */
    fun traySections(): List<Pair<Boolean, List<TabState>>> {
        val normal = _tabs.filter { !PrivacyRules.isEphemeral(it.kind) }
        val ephemeral = _tabs.filter { PrivacyRules.isEphemeral(it.kind) }
        return listOf(false to normal, true to ephemeral).filter { it.second.isNotEmpty() }
    }

    fun closeAllEphemeral(): List<TabState> {
        val closing = _tabs.filter { PrivacyRules.isEphemeral(it.kind) }
        closing.forEach { close(it.id) }
        // "Close all private" is a privacy action: the closed stack
        // must not resurrect them from the tray's reopen button.
        closedStack.removeAll(closing.toSet())
        return closing
    }
}

/** Address-bar input -> navigation decision. Pure and pinned:
 *  the bar never guesses silently — input is a URL, a search, or
 *  refused (empty). */
sealed interface NavTarget {
    data class Url(val url: String) : NavTarget
    data class Search(val query: String) : NavTarget
    data object None : NavTarget
}

enum class SchemeClass { SECURE, INSECURE, LOCAL, INTERNAL, NONE }

object UrlLogic {
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val HOSTISH = Regex("^[^\\s]+\\.[^\\s]+$")

    fun resolveInput(raw: String, searchTemplate: String): NavTarget {
        val input = raw.trim()
        if (input.isEmpty()) return NavTarget.None
        // Scheme allowlist (crew-2 audit SB2-09): only http, https
        // and about: are navigations. Anything else that merely
        // LOOKS like a scheme — javascript:, data:, intent:,
        // file:, a "host:port" pair — is never handed to the
        // engine as a URL; it falls through to the host check and
        // otherwise becomes a search, which cannot execute.
        if (SCHEME.containsMatchIn(input)) {
            val scheme = input.substringBefore(':').lowercase()
            if (scheme == "http" || scheme == "https" || scheme == "about") {
                return NavTarget.Url(input)
            }
        }
        if (!input.contains(' ')) {
            // Host or host:port (optionally with a path/query):
            // "example.com", "example.com:8080/a", "localhost:8080".
            val authority = input.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = authority.substringBefore(':')
            val portPart = authority.substringAfter(':', "")
            val portOk = !authority.contains(':') ||
                (portPart.isNotEmpty() && portPart.all { it.isDigit() })
            if (portOk && (HOSTISH.matches(host) || host == "localhost")) {
                return NavTarget.Url("https://$input")
            }
        }
        return NavTarget.Search(input)
    }

    fun searchUrl(template: String, query: String): String =
        template.replace("%s", java.net.URLEncoder.encode(query, "UTF-8"))

    /** The security indicator's truth table. `about:` pages are the
     *  app's own (INTERNAL); file/content/localhost are LOCAL;
     *  https (and ws over TLS) is SECURE; plain http is INSECURE —
     *  it can only appear when the user navigated to an http URL
     *  the engine's HTTPS-Only mode could not upgrade or was
     *  explicitly allowed through, so the warning must show. */
    fun classify(url: String): SchemeClass {
        val u = url.trim().lowercase()
        return when {
            u.isEmpty() -> SchemeClass.NONE
            u.startsWith("about:") || u.startsWith("data:text/html") -> SchemeClass.INTERNAL
            u.startsWith("https://") || u.startsWith("wss://") -> SchemeClass.SECURE
            u.startsWith("http://localhost") || u.startsWith("http://127.0.0.1") ||
                u.startsWith("file://") || u.startsWith("content://") -> SchemeClass.LOCAL
            u.startsWith("http://") || u.startsWith("ws://") -> SchemeClass.INSECURE
            else -> SchemeClass.NONE
        }
    }

    fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host ?: "" }.getOrDefault("")

    /** True for .onion addresses (Tor hidden services). */
    fun isOnion(url: String): Boolean {
        val host = hostOf(url.trim())
        return host.equals("onion", ignoreCase = true) ||
            host.lowercase().endsWith(".onion")
    }
}

/** Blocked-count aggregation for the shields panel. Fed ONLY from
 *  the engine's content-blocking callbacks (BlockEvent categories);
 *  this class just adds them up per tab and per category — it has
 *  no way to invent a number, and a tab's counts reset when a new
 *  top-level page starts loading. */
class ShieldCounts {
    private val byTab = mutableMapOf<String, MutableMap<Int, Int>>()

    fun onBlocked(tabId: String, antiTrackingCategory: Int) {
        val m = byTab.getOrPut(tabId) { mutableMapOf() }
        m[antiTrackingCategory] = (m[antiTrackingCategory] ?: 0) + 1
    }

    fun totalFor(tabId: String): Int = byTab[tabId]?.values?.sum() ?: 0

    fun categoriesFor(tabId: String): Map<Int, Int> = byTab[tabId]?.toMap() ?: emptyMap()

    fun reset(tabId: String) {
        byTab.remove(tabId)
    }

    fun forgetTab(tabId: String) {
        byTab.remove(tabId)
    }
}
