package net.sentinelsafeguard.browserapp.tor

import android.content.Context
import android.os.Process
import android.util.Log
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.tabs.TabState
import org.json.JSONObject
import java.io.File

// The sync file's IO: filesDir/tor-session.json, written with the
// app's existing atomic JsonFile pattern (temp + rename), read
// defensively — a missing/corrupt file is an empty Tor tab list,
// never a crash and never foreign tabs (TorTabSync.parse refuses
// non-TOR kinds, and that refusal is caught here as empty).
object TorSyncFile {
    const val FILE_NAME = "tor-session.json"
    const val PORT_FILE_NAME = "tor-port.txt"

    /** Set by Clear Browsing Data in the main process (crew-2
     *  audit SB2-03): the Tor engine context lives in the :tor
     *  process's runtime, which the main process cannot clear
     *  directly. TorRuntime honors this marker — clearing the
     *  Tor session context BEFORE the first page load — the next
     *  time it hands out its runtime, then deletes the marker. */
    const val WIPE_FILE_NAME = "tor-wipe-pending"

    /** Writes the handoff. FAIL-CLOSED AND NON-THROWING
     *  (1.3.1, audit F-06): this file is written by TWO
     *  processes (main and :tor, the latter from onPause/
     *  onDestroy), and JsonFile.write's rename check() can
     *  throw on a lost race — an exception escaping a lifecycle
     *  callback is a crash, while a lost write here degrades to
     *  the previous snapshot, which the readers already treat
     *  defensively. So the whole write is caught and logged,
     *  never thrown. The temp file is tagged per writer
     *  (process + thread) so the two processes never share one
     *  .tmp path in the first place. */
    fun write(context: Context, tabs: List<TabState>, selectedId: String?) {
        val file = File(context.filesDir, FILE_NAME)
        val json = runCatching { JSONObject(TorTabSync.serialize(tabs, selectedId)) }
            .getOrElse { JSONObject() }
        runCatching {
            JsonFile(file, tempTag = writerTag()).write(json)
        }.onFailure { e ->
            Log.w(TAG, "tor sync write failed (keeping previous snapshot)", e)
        }
    }

    /** One temp-file tag per writer: process id + thread id is
     *  unique across the two processes and across the threads
     *  inside each, so no two in-flight writes share a temp. */
    private fun writerTag(): String =
        "p${Process.myPid()}-t${Thread.currentThread().id}"

    private const val TAG = "TorSyncFile"

    fun read(context: Context): Pair<List<TabState>, String?> =
        read(File(context.filesDir, FILE_NAME))

    /** File-based read (1.3.1): SessionFile's launch merge reads
     *  the handoff through this same defensive path — one reader
     *  for the format, so the two callers can never drift on
     *  what a corrupt handoff means (empty, never foreign tabs). */
    fun read(file: File): Pair<List<TabState>, String?> {
        if (!file.exists()) return emptyList<TabState>() to null
        val text = runCatching { file.readText() }.getOrNull() ?: return emptyList<TabState>() to null
        return runCatching { TorTabSync.parse(text) }
            .getOrElse { emptyList<TabState>() to null }
    }
}
