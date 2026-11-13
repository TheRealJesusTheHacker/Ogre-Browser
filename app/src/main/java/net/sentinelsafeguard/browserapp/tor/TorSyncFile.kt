package net.sentinelsafeguard.browserapp.tor

import android.content.Context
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

    fun write(context: Context, tabs: List<TabState>, selectedId: String?) {
        val file = File(context.filesDir, FILE_NAME)
        val json = runCatching { JSONObject(TorTabSync.serialize(tabs, selectedId)) }
            .getOrElse { JSONObject() }
        JsonFile(file).write(json)
    }

    fun read(context: Context): Pair<List<TabState>, String?> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList<TabState>() to null
        val text = runCatching { file.readText() }.getOrNull() ?: return emptyList<TabState>() to null
        return runCatching { TorTabSync.parse(text) }
            .getOrElse { emptyList<TabState>() to null }
    }
}
