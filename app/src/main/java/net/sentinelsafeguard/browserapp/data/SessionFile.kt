package net.sentinelsafeguard.browserapp.data

import android.content.Context
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tor.TorSyncFile
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------
// The tab session file's IO: filesDir/tab-session.json, written
// with the app's existing atomic JsonFile pattern (temp +
// rename), read defensively — a missing or corrupt file is an
// empty session, never a crash (SessionPersistence is the pure
// format layer; this file only moves bytes).
//
// LAUNCH READ (readForLaunch) — the unification rules:
// - No session file yet (every 1.3.0 user): the session IS the
//   tor-session.json handoff, if one exists — the Tor tabs
//   1.3.0 kept in the tray migrate into the first 1.3.1 launch
//   untouched, and the first session write then persists them
//   in the unified file.
// - Session file present but CORRUPT: start clean. The Tor
//   handoff does NOT resurrect tabs over a corrupt session
//   file — "corrupt -> clean" is the pinned rule.
// - Session file present and valid, tor-session.json also
//   present: the handoff's Tor slice wins (the :tor process is
//   the live owner of Tor tabs while it runs; if the main
//   process died while Tor space was open, the handoff is the
//   fresher Tor record). In steady state the two files agree,
//   so the merge is an identity. Clear Browsing Data deletes
//   the handoff file, so nothing merges back after a clear.
// ---------------------------------------------------------------------------

object SessionFile {
    const val FILE_NAME = "tab-session.json"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun write(context: Context, tabs: List<TabState>, selectedId: String?) =
        write(file(context), tabs, selectedId)

    fun write(file: File, tabs: List<TabState>, selectedId: String?) {
        writeSerialized(file, SessionPersistence.serialize(tabs, selectedId))
    }

    fun writeSerialized(context: Context, serialized: String) =
        writeSerialized(file(context), serialized)

    /** Writes an already-serialized session (the ViewModel
     *  coalesces writes by comparing serialized forms, so this
     *  is the hot path). A serialization surprise degrades to
     *  an empty session object, never a crash — the same
     *  posture as TorSyncFile.write. */
    fun writeSerialized(file: File, serialized: String) {
        val json = runCatching { JSONObject(serialized) }.getOrElse { JSONObject() }
        runCatching { JsonFile(file).write(json) }
    }

    fun read(context: Context): PersistedSession = read(file(context))

    /** The session file alone: missing/corrupt -> EMPTY. */
    fun read(file: File): PersistedSession {
        if (!file.exists()) return PersistedSession.EMPTY
        val text = runCatching { file.readText() }.getOrNull() ?: return PersistedSession.EMPTY
        return SessionPersistence.parseOrEmpty(text)
    }

    fun readForLaunch(context: Context): PersistedSession =
        readForLaunch(file(context), File(context.filesDir, TorSyncFile.FILE_NAME))

    fun readForLaunch(sessionFile: File, torFile: File): PersistedSession {
        if (!sessionFile.exists()) {
            // First 1.3.1 launch (or no session ever written):
            // migrate whatever the 1.3.0 Tor handoff kept.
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

    fun delete(context: Context) = delete(file(context))

    fun delete(file: File) {
        runCatching { file.delete() }
    }
}
