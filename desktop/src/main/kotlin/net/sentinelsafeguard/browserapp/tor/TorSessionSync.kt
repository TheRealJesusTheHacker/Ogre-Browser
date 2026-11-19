package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// The pure logic of the main<->Tor-child session hand-off
// (Desktop 1.0.3). The file FORMAT for the tab list itself is the
// shared TorTabSync (the same JSON the Android :tor process
// exchanges); what lives here is the desktop-specific discipline
// around it:
//
// COMMANDS — the parent's browsing actions for Tor tabs (address
// bar submits, reload, back/forward, zoom, window raise) cannot
// cross the process boundary as method calls, so they travel as
// a sequenced command list in tor-commands.json. The child
// applies each sequence number exactly once, in order; a
// re-read of the same file is a no-op.
//
// LIVE MERGE — the child reports its live Tor tabs (URLs/titles
// as navigated, tabs it opened from popups, tabs it closed) in
// tor-session-live.json. The parent merges that report into its
// TabStore under these rules:
//   - the parent is the authority for tabs IT created: a live
//     report updates their url/title, never their existence;
//   - a live tab the parent does not know is ADOPTED (a popup
//     the child opened) — unless the parent closed that id this
//     session (tombstoned): a close the child has not processed
//     yet must not resurrect the tab;
//   - a parent tab missing from the live report is KEPT (the
//     child may simply not have opened it yet);
//   - selection follows the child only when the parent's own
//     selection is already a Tor tab — browsing in the child
//     must never steal the main window's selection away from a
//     normal tab the user is reading.
//
// CHILD STATUS — the child narrates its own lifecycle in
// tor-child-status.json (starting / browsing / failed+detail /
// exited) so the parent's failure surface can quote the child's
// own captured error instead of inventing one.
//
// SURFACE REQUESTS — the child asks the parent to open a
// main-window surface (Settings / About from its 3-dot menu) in
// tor-surface-request.json; see TorSurfaceRequest below.
// ---------------------------------------------------------------------------

data class TorCommand(
    val seq: Long,
    val type: Type,
    val tabId: String,
    val url: String = "",
) {
    enum class Type {
        LOAD_URL, RELOAD, BACK, FORWARD, STOP,
        ZOOM_IN, ZOOM_OUT, ZOOM_RESET,
        FOCUS_TAB, RAISE,
    }
}

object TorCommands {
    fun encode(commands: List<TorCommand>): String {
        val arr = JSONArray()
        for (c in commands) {
            arr.put(
                JSONObject()
                    .put("seq", c.seq)
                    .put("type", c.type.name)
                    .put("tabId", c.tabId)
                    .put("url", c.url),
            )
        }
        return JSONObject().put("commands", arr).toString()
    }

    /** Defensive decode: a missing/corrupt file is an empty
     *  command list, never a crash and never a phantom action. */
    fun decode(json: String): List<TorCommand> = runCatching {
        val arr = JSONObject(json).optJSONArray("commands") ?: return emptyList()
        val out = mutableListOf<TorCommand>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = runCatching {
                TorCommand.Type.valueOf(o.optString("type"))
            }.getOrNull() ?: continue
            val tabId = o.optString("tabId")
            // RAISE is window-scoped and carries no tab; every
            // other command names the tab it acts on.
            if (tabId.isBlank() && type != TorCommand.Type.RAISE) continue
            out += TorCommand(
                seq = o.optLong("seq", -1),
                type = type,
                tabId = tabId,
                url = o.optString("url"),
            )
        }
        out.sortedBy { it.seq }
    }.getOrDefault(emptyList())

    /** The commands a child that has applied up to [lastSeq]
     *  still owes, in application order. */
    fun newSince(commands: List<TorCommand>, lastSeq: Long): List<TorCommand> =
        commands.filter { it.seq > lastSeq }.sortedBy { it.seq }
}

object TorSessionSync {
    data class MergeResult(
        /** The full Tor tab set the parent should hold after the
         *  merge (feed to TabStore.importTorTabs). */
        val tabs: List<TabState>,
        /** The Tor tab the parent should select, or null to
         *  leave the selection alone. */
        val selectedTorId: String?,
    )

    fun mergeLive(
        parentTorTabs: List<TabState>,
        liveTabs: List<TabState>,
        liveSelectedId: String?,
        tombstones: Set<String>,
        syncSelection: Boolean,
    ): MergeResult {
        val liveById = liveTabs.filter { it.kind == TabKind.TOR }.associateBy { it.id }
        val out = mutableListOf<TabState>()
        val parentIds = HashSet<String>()
        for (tab in parentTorTabs) {
            parentIds += tab.id
            val live = liveById[tab.id]
            out += if (live != null) {
                tab.copy(url = live.url, title = live.title)
            } else {
                tab
            }
        }
        for (live in liveTabs) {
            if (live.kind != TabKind.TOR) continue
            if (live.id in parentIds) continue
            if (live.id in tombstones) continue
            out += live
            parentIds += live.id
        }
        val selected = if (
            syncSelection && liveSelectedId != null &&
            out.any { it.id == liveSelectedId }
        ) {
            liveSelectedId
        } else {
            null
        }
        return MergeResult(out, selected)
    }

    /** The child-side mirror of the tombstone rule: Tor tabs the
     *  parent's session file no longer carries are closed in the
     *  child — EXCEPT ids the child created itself (popups) that
     *  the parent has not echoed back yet. [childCreated] tracks
     *  those; once the parent adopts a popup it appears in the
     *  session file and leaves this set. */
    fun tabsToCloseInChild(
        childTabs: List<TabState>,
        sessionTabs: List<TabState>,
        childCreated: Set<String>,
    ): List<String> {
        val sessionIds = sessionTabs.map { it.id }.toSet()
        return childTabs
            .filter { it.id !in sessionIds && it.id !in childCreated }
            .map { it.id }
    }
}

data class TorChildStatus(
    val state: String,
    val detail: String? = null,
) {
    companion object {
        const val STARTING = "starting"
        const val BROWSING = "browsing"
        const val FAILED = "failed"
        const val EXITED = "exited"

        fun encode(status: TorChildStatus): String =
            JSONObject()
                .put("state", status.state)
                .put("detail", status.detail ?: JSONObject.NULL)
                .toString()

        fun parse(text: String): TorChildStatus? = runCatching {
            val o = JSONObject(text)
            val state = o.optString("state")
            if (state.isBlank()) return null
            TorChildStatus(state, o.optString("detail").ifBlank { null })
        }.getOrNull()
    }
}

// ---------------------------------------------------------------------------
// SURFACE REQUESTS — the child's half of the toolbar hand-back
// (Desktop 1.2.0, parity item 1). The Tor window's 3-dot menu
// carries the same three destinations as the phone's
// (ChromeLogic.OverflowDestinations); Favorites opens inside
// the Tor window, but Settings and About live in the MAIN
// window (ChromeLogic.torActionFor: OPEN_SETTINGS_IN_MAIN /
// OPEN_ABOUT_IN_MAIN). The child therefore writes a sequenced
// request to tor-surface-request.json; the parent polls it,
// consumes each sequence number exactly once, opens the panel
// and raises its own window. A request is never a load path:
// it names a main-window panel and nothing else, and the
// parent maps the name through ChromeLogic.subScreenFor, so
// an unknown or corrupt file is ignored, never acted on.
// ---------------------------------------------------------------------------

data class TorSurfaceRequest(
    val seq: Long,
    /** A ChromeLogic.ToolbarDestination name (SETTINGS / ABOUT). */
    val destination: String,
) {
    companion object {
        fun encode(request: TorSurfaceRequest): String =
            JSONObject()
                .put("seq", request.seq)
                .put("destination", request.destination)
                .toString()

        /** Defensive decode: a missing/corrupt file is no
         *  request, never a phantom panel. */
        fun parse(text: String): TorSurfaceRequest? = runCatching {
            val o = JSONObject(text)
            val destination = o.optString("destination")
            if (destination.isBlank() || !o.has("seq")) return null
            TorSurfaceRequest(o.optLong("seq"), destination)
        }.getOrNull()
    }
}
