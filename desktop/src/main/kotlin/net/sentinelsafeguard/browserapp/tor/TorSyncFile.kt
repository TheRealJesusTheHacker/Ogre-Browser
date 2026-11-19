package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.tabs.TabState
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------
// The Tor tab hand-off file's IO — DESKTOP TWIN (Parity Release
// A, Slice 0). The Android original (app module,
// tor/TorSyncFile.kt) is bound to android.content.Context /
// Process / Log, so it is not compiled here; this twin carries
// the File-based half of its API over the shared format
// (tor/TorTabSync.kt — the same JSON the desktop's own
// TorProcessHost hand-off uses, under the same file name).
//
// FAIL-CLOSED AND NON-THROWING, like the original: the write is
// caught whole (a lost write degrades to the previous snapshot,
// which readers already treat defensively), the temp file is
// tagged per writer so two writers never share one .tmp path,
// and a missing/corrupt file reads as an empty hand-off — never
// foreign tabs.
// ---------------------------------------------------------------------------

object TorSyncFile {
    const val FILE_NAME = "tor-session.json"

    fun write(file: File, tabs: List<TabState>, selectedId: String?) {
        val json = runCatching { JSONObject(TorTabSync.serialize(tabs, selectedId)) }
            .getOrElse { JSONObject() }
        runCatching {
            JsonFile(file, tempTag = writerTag()).write(json)
        }
    }

    /** One temp-file tag per writer: process id + thread id is
     *  unique across processes and across the threads inside
     *  each, so no two in-flight writes share a temp. */
    private fun writerTag(): String =
        "p${ProcessHandle.current().pid()}-t${Thread.currentThread().id}"

    /** Defensive read: missing/corrupt -> an empty hand-off. */
    fun read(file: File): Pair<List<TabState>, String?> {
        if (!file.exists()) return emptyList<TabState>() to null
        val text = runCatching { file.readText() }.getOrNull()
            ?: return emptyList<TabState>() to null
        return runCatching { TorTabSync.parse(text) }
            .getOrElse { emptyList<TabState>() to null }
    }
}
