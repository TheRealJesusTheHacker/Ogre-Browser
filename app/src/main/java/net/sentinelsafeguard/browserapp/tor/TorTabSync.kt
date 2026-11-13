package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// The cross-process Tor tab sync file format — pure logic over
// org.json (the file IO lives in TorSyncFile, Android side).
//
// The main process and the :tor process are separate JVMs; the
// tray's source of truth is the main process's TabStore, and the
// :tor process is the live owner of Tor sessions while it runs.
// They hand the Tor tab list back and forth as JSON:
//   {"tabs":[{"id":..,"kind":"TOR","url":..,"title":..}],"selectedId":..}
//
// Rules pinned here:
// - Only TOR tabs ever serialize; asking to serialize another kind
//   drops it (the file must never smuggle a normal tab into the
//   Tor space or vice versa).
// - Parsing REFUSES a file whose entries claim a non-TOR kind.
// - Merge: current non-TOR tabs are untouched; TOR tabs are
//   replaced by the imported set, by id, no duplicates.
// ---------------------------------------------------------------------------

object TorTabSync {

    fun serialize(tabs: List<TabState>, selectedId: String?): String {
        val arr = JSONArray()
        tabs.filter { it.kind == TabKind.TOR }.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("kind", TabKind.TOR.name)
                    .put("url", t.url)
                    .put("title", t.title),
            )
        }
        return JSONObject()
            .put("tabs", arr)
            .put("selectedId", selectedId ?: JSONObject.NULL)
            .toString()
    }

    /** Returns (tabs, selectedId). Throws on a non-TOR entry —
     *  a corrupt or hostile sync file fails closed, it does not
     *  import foreign tabs into either process. */
    fun parse(json: String): Pair<List<TabState>, String?> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("tabs") ?: JSONArray()
        val out = mutableListOf<TabState>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val kindName = o.optString("kind", TabKind.TOR.name)
            require(kindName == TabKind.TOR.name) {
                "Tor sync file carries a non-TOR tab kind: $kindName"
            }
            val id = o.optString("id")
            if (id.isBlank()) continue
            out += TabState(
                id = id,
                kind = TabKind.TOR,
                url = o.optString("url"),
                title = o.optString("title"),
            )
        }
        val selected = root.optString("selectedId").ifBlank { null }
            ?.takeIf { sel -> out.any { it.id == sel } }
        return out to selected
    }

    /** Merge imported Tor tabs into a current tab list. */
    fun merge(current: List<TabState>, imported: List<TabState>): List<TabState> {
        val tor = imported.filter { it.kind == TabKind.TOR }.distinctBy { it.id }
        return current.filter { it.kind != TabKind.TOR } + tor
    }
}
