package net.sentinelsafeguard.browserapp.data

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tor.TorTabSync
import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Persistent tabs (1.3.1) — the pure serializer/parser for the
// tab session file (SessionFile holds the IO; the format is
// decided and pinned here, Android-free, like TorTabSync).
//
// THE FILE (filesDir/tab-session.json, private app storage):
//   {"version":1,
//    "tabs":[{"id":..,"kind":"NORMAL"|"TOR","url":..,"title":..}],
//    "selectedId":..|null}
// Only id/kind/url/title persist per tab — no scroll position,
// no form state, no loading/progress, nothing else. The copy in
// Settings promises exactly this and no more.
//
// PRIVACY, ENFORCED IN THIS LAYER (not only at call sites):
// - PRIVATE tabs are NEVER serialized: serialize() drops them,
//   so a private tab's address cannot reach the file even from
//   a buggy call site. parse() drops PRIVATE entries too, so a
//   hand-crafted or stale file cannot resurrect one. TabStore
//   .restoreSession drops them a third time.
// - Unknown/future kinds and unknown fields are ignored on
//   parse; a file from a newer version degrades, never crashes.
//
// TOR UNIFICATION (design (b) + delegation): this file is the
// main process's restore source for NORMAL + TOR tabs.
// tor-session.json remains the cross-process handoff to the
// :tor process, derived from the same TabStore state by the
// existing writeTorSync/TorActivity writeBack paths. The two
// files therefore describe the same Tor tabs, and the Tor
// SLICE of this format is not a second dialect: serialize()
// builds Tor entries by literally running TorTabSync.serialize
// and splicing its tab objects in (same fields, same shape),
// and parse() hands every TOR entry back through
// TorTabSync.parse, whose non-TOR refusal and field handling
// govern. On launch, SessionFile.readForLaunch merges a
// present tor-session.json over this file's Tor slice (the
// :tor process is the live owner of Tor tabs while it runs —
// the same rule as TabStore.importTorTabs), which is also the
// 1.3.0 migration: no session file + an existing
// tor-session.json restores exactly the Tor tabs 1.3.0 kept.
// ---------------------------------------------------------------------------

/** A parsed tab session: the tabs to record into TabStore and
 *  the selection (null when the file's selection is absent or
 *  names no surviving tab — TabStore.restoreSession falls back
 *  sanely from there). */
data class PersistedSession(
    val tabs: List<TabState>,
    val selectedId: String?,
) {
    companion object {
        val EMPTY = PersistedSession(emptyList(), null)
    }
}

object SessionPersistence {

    const val VERSION = 1

    /** Serializes [tabs] for the session file. PRIVATE tabs are
     *  dropped here, by construction; blank ids are dropped;
     *  duplicate ids keep their first entry. A [selectedId]
     *  that names no persisted tab is written as null rather
     *  than left dangling. */
    fun serialize(tabs: List<TabState>, selectedId: String?): String {
        val kept = tabs
            .filter { it.kind != TabKind.PRIVATE }
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        // The Tor slice, delegated: TorTabSync decides the exact
        // field shape of a TOR entry; this serializer splices
        // those objects into the session array in tab order.
        val torById = mutableMapOf<String, JSONObject>()
        if (kept.any { it.kind == TabKind.TOR }) {
            val torDoc = JSONObject(TorTabSync.serialize(kept, selectedId))
            val torArr = torDoc.optJSONArray("tabs") ?: JSONArray()
            for (i in 0 until torArr.length()) {
                val o = torArr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotBlank() && !torById.containsKey(id)) torById[id] = o
            }
        }
        val arr = JSONArray()
        kept.forEach { t ->
            when (t.kind) {
                TabKind.TOR -> torById[t.id]?.let { arr.put(it) }
                TabKind.NORMAL -> arr.put(
                    JSONObject()
                        .put("id", t.id)
                        .put("kind", TabKind.NORMAL.name)
                        .put("url", t.url)
                        .put("title", t.title),
                )
                // Unreachable (filtered above); kept exhaustive
                // so a future kind fails to compile in, not out.
                TabKind.PRIVATE -> Unit
            }
        }
        val effectiveSelected = selectedId?.takeIf { sel -> kept.any { it.id == sel } }
        return JSONObject()
            .put("version", VERSION)
            .put("tabs", arr)
            .put("selectedId", effectiveSelected ?: JSONObject.NULL)
            .toString()
    }

    /** Parses a session file. Throws on structurally corrupt
     *  JSON (the file layer catches that as "start clean");
     *  semantically bad ENTRIES never throw — they are dropped:
     *  blank ids, duplicate ids (first wins), PRIVATE entries
     *  (never restored, ever), and unknown/future kinds. TOR
     *  entries are validated by TorTabSync.parse, delegated. */
    fun parse(json: String): PersistedSession {
        val root = JSONObject(json)
        val arr = root.optJSONArray("tabs") ?: return PersistedSession.EMPTY
        // Collect the raw TOR objects and let TorTabSync judge
        // them as a sync document (it refuses non-TOR kinds —
        // impossible here by construction — and applies the
        // same field handling the handoff file gets).
        val torObjects = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("kind") == TabKind.TOR.name) torObjects.put(o)
        }
        val torById = mutableMapOf<String, TabState>()
        if (torObjects.length() > 0) {
            val torDoc = JSONObject()
                .put("tabs", torObjects)
                .put("selectedId", JSONObject.NULL)
                .toString()
            TorTabSync.parse(torDoc).first.forEach { t ->
                if (!torById.containsKey(t.id)) torById[t.id] = t
            }
        }
        val seen = mutableSetOf<String>()
        val out = mutableListOf<TabState>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            // Build the candidate first: dropped entries
            // (PRIVATE, unknown kinds) do not consume their id
            // in the dedupe set — a later legitimate entry with
            // the same id is the one that counts.
            val candidate = when (o.optString("kind")) {
                TabKind.NORMAL.name -> TabState(
                    id = id,
                    kind = TabKind.NORMAL,
                    url = o.optString("url"),
                    title = o.optString("title"),
                )
                TabKind.TOR.name -> torById[id]
                // PRIVATE is dropped, never restored — and so is
                // any kind this version does not know.
                else -> null
            } ?: continue
            if (!seen.add(id)) continue
            out += candidate
        }
        val selected = root.optString("selectedId").ifBlank { null }
            ?.takeIf { sel -> out.any { it.id == sel } }
        return PersistedSession(out, selected)
    }

    /** Defensive parse for the file layer: null, blank, or
     *  corrupt input is an EMPTY session — a bad session file
     *  starts the browser clean, it never crashes it and never
     *  imports foreign tabs. */
    fun parseOrEmpty(json: String?): PersistedSession {
        if (json.isNullOrBlank()) return PersistedSession.EMPTY
        return runCatching { parse(json) }.getOrElse { PersistedSession.EMPTY }
    }

    /** Merges the tor-session.json handoff over a parsed session
     *  (SessionFile.readForLaunch): the handoff's Tor set REPLACES
     *  the session's Tor slice (TorTabSync.merge — the :tor
     *  process is the live owner of Tor tabs while it runs),
     *  NORMAL tabs are untouched, and the selection survives
     *  only if it still names a merged tab, else the handoff's
     *  selection wins if it names one. With an EMPTY base
     *  session this is exactly the 1.3.0 migration. */
    fun withTorHandoff(
        session: PersistedSession,
        torTabs: List<TabState>,
        torSelectedId: String?,
    ): PersistedSession {
        val merged = TorTabSync.merge(session.tabs, torTabs)
        val selected = session.selectedId?.takeIf { sel -> merged.any { it.id == sel } }
            ?: torSelectedId?.takeIf { sel -> merged.any { it.id == sel } }
        return PersistedSession(merged, selected)
    }

    /** Clear-on-exit ("Clear browsing data when the last tab
     *  closes") governs session persistence outright: while it
     *  is ON, no session file is written and nothing is restored
     *  — a feature whose promise is that browsing state is
     *  cleared must not quietly keep a tab session on disk.
     *  The ViewModel wires both halves through here, and
     *  toggling the setting ON deletes any existing file. */
    fun shouldPersist(clearOnExit: Boolean): Boolean = !clearOnExit
    fun shouldRestore(clearOnExit: Boolean): Boolean = !clearOnExit
}
