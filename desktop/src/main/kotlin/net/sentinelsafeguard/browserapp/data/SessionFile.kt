package net.sentinelsafeguard.browserapp.data

import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tor.TorSyncFile
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------
// The tab session file's IO — DESKTOP TWIN (Parity Release A,
// Slice 0). The Android original (app module, data/SessionFile.kt)
// is bound to android.content.Context, so it is synced into the
// snapshot tree for currency but not compiled here; this twin
// carries the same File-based API and the same launch-read
// unification rules over the shared pure format
// (data/SessionPersistence.kt):
//
// - No session file yet: the session IS the tor-session.json
//   handoff, if one exists.
// - Session file present but CORRUPT: start clean — the Tor
//   handoff does NOT resurrect tabs over a corrupt session file.
// - Session file present and valid, handoff also present: the
//   handoff's Tor slice wins (its writer is the live owner of
//   Tor tabs while Tor space runs).
//
// The wiring that writes/restores the session at launch ships
// in Release B (tab persistence); this twin lands now so the
// shared SessionPersistence pins run against real desktop IO.
// ---------------------------------------------------------------------------

object SessionFile {
    const val FILE_NAME = "tab-session.json"

    fun write(file: File, tabs: List<TabState>, selectedId: String?) {
        writeSerialized(file, SessionPersistence.serialize(tabs, selectedId))
    }

    /** Writes an already-serialized session. A serialization
     *  surprise degrades to an empty session object, never a
     *  crash — the same posture as TorSyncFile.write. */
    fun writeSerialized(file: File, serialized: String) {
        val json = runCatching { JSONObject(serialized) }.getOrElse { JSONObject() }
        runCatching { JsonFile(file).write(json) }
    }

    /** The session file alone: missing/corrupt -> EMPTY. */
    fun read(file: File): PersistedSession {
        if (!file.exists()) return PersistedSession.EMPTY
        val text = runCatching { file.readText() }.getOrNull() ?: return PersistedSession.EMPTY
        return SessionPersistence.parseOrEmpty(text)
    }

    fun readForLaunch(sessionFile: File, torFile: File): PersistedSession {
        if (!sessionFile.exists()) {
            // First launch with persistence (or no session ever
            // written): migrate whatever the Tor handoff kept.
            if (!torFile.exists()) return PersistedSession.EMPTY
            val (torTabs, torSelected) = TorSyncFile.read(torFile)
            return SessionPersistence.withTorHandoff(
                PersistedSession.EMPTY, torTabs, torSelected,
            )
        }
        val text = runCatching { sessionFile.readText() }.getOrNull()
            ?: return PersistedSession.EMPTY
        // Corrupt session file: start clean (parse, not
        // parseOrEmpty, so corruption is distinguishable from a
        // valid-but-empty session and the handoff merge below
        // is skipped).
        val parsed = runCatching { SessionPersistence.parse(text) }
            .getOrElse { return PersistedSession.EMPTY }
        if (!torFile.exists()) return parsed
        val (torTabs, torSelected) = TorSyncFile.read(torFile)
        return SessionPersistence.withTorHandoff(parsed, torTabs, torSelected)
    }

    fun delete(file: File) {
        runCatching { file.delete() }
    }
}
