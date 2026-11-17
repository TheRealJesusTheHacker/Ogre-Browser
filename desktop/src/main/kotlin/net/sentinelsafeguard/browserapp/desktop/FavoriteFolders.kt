package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.data.JsonFile
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Desktop folder sidecar for Favorites (1.1.0).
//
// The shared store file (stores/bookmarks.json, the shared
// BookmarksStore) is the source of truth for the favorites
// themselves and is NOT changed by the desktop edition — existing
// data loads exactly as before. Folder assignments made by a
// desktop import live in this small desktop-only sidecar
// (stores/favorite-folders.json, url -> folder path) so the
// Favorites panel and the Netscape export can show and preserve
// folders without forking the shared file format. If the shared
// model later carries a folder field natively, this sidecar is
// redundant-but-harmless and can be retired.
// ---------------------------------------------------------------------------

class FavoriteFolders(private val store: JsonFile) {

    fun folderFor(url: String): String =
        store.read().optString(url, "")

    fun all(): Map<String, String> {
        val json = store.read()
        val out = mutableMapOf<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = json.optString(key, "")
        }
        return out
    }

    fun set(url: String, folder: String) {
        if (folder.isBlank()) return
        store.write(store.read().put(url, folder))
    }

    fun setAll(entries: Map<String, String>) {
        if (entries.isEmpty()) return
        val json = store.read()
        entries.forEach { (url, folder) -> if (folder.isNotBlank()) json.put(url, folder) }
        store.write(json)
    }

    fun remove(url: String) {
        val json = store.read()
        if (json.has(url)) {
            json.remove(url)
            store.write(json)
        }
    }

    companion object {
        fun fromJsonFile(file: java.io.File): FavoriteFolders =
            FavoriteFolders(JsonFile(file))

        /** Builds the sidecar contents from a raw JSON object —
         *  kept separate for plain construction in tests. */
        fun parse(json: JSONObject): Map<String, String> {
            val out = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                out[key] = json.optString(key, "")
            }
            return out
        }
    }
}
