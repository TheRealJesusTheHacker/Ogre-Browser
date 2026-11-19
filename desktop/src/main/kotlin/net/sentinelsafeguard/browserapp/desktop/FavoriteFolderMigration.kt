package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.data.JsonFile
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------
// One-time favorites folder-model convergence (Desktop 1.2.0,
// parity Slice 0).
//
// Through 1.1.2 the desktop kept import folder assignments in a
// sidecar (stores/favorite-folders.json, url -> folder path)
// because the shared BookmarksStore snapshot it compiled
// predated the store's own folder field. The Slice 0 re-sync to
// Android 1.3.6 gives the shared store the field (written only
// when non-blank, so folder-less favorites keep their exact
// pre-1.3.0 JSON shape), and the sidecar retires: this migration
// folds every sidecar assignment into bookmarks.json itself —
// only into entries that do not already carry a folder — and
// then deletes the sidecar. It runs once, before the
// BookmarksStore is constructed (BrowserController's property
// order guarantees that), and is a no-op on every later launch
// and on installs that never imported with folders.
// ---------------------------------------------------------------------------

object FavoriteFolderMigration {

    const val SIDECAR_NAME = "favorite-folders.json"
    const val BOOKMARKS_NAME = "bookmarks.json"

    /** Returns true when a sidecar was consumed. */
    fun migrate(storesDir: File): Boolean {
        val sidecarFile = File(storesDir, SIDECAR_NAME)
        if (!sidecarFile.isFile) return false
        val sidecar = runCatching {
            JSONObject(sidecarFile.readText())
        }.getOrNull()
        if (sidecar != null && sidecar.length() > 0) {
            val store = JsonFile(File(storesDir, BOOKMARKS_NAME))
            val root = store.read()
            val arr = root.optJSONArray("bookmarks")
            var changed = false
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONObject(i) ?: continue
                    if (entry.optString("folder").isNotBlank()) continue
                    val folder = sidecar.optString(entry.optString("url"), "")
                    if (folder.isNotBlank()) {
                        entry.put("folder", folder)
                        changed = true
                    }
                }
            }
            if (changed) store.write(root)
        }
        // Consumed either way: the store's own field is the one
        // model now, and a leftover sidecar must not re-fold
        // stale assignments over folders the store has since
        // recorded differently.
        runCatching { sidecarFile.delete() }
        return true
    }
}
