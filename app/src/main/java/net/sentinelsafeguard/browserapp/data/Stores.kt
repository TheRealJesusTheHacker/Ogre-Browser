package net.sentinelsafeguard.browserapp.data

import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.TabKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// ---------------------------------------------------------------------------
// The app's own persistent lists: bookmarks, history, downloads,
// settings. Plain JSON files in the app's private files directory,
// written atomically (temp file + rename). Backup and device
// transfer exclude the whole app (see res/xml), so none of this
// ever leaves the device through Android's machinery.
//
// THE PRIVACY GATE, TWICE: call sites ask PrivacyRules before
// writing, and these stores ask AGAIN on the way in. A private or
// Tor tab's page cannot be recorded even by a buggy call site —
// recordVisit/addBookmark take the tab kind and refuse non-normal
// kinds by construction (pinned in PrivacyRulesTest/StoresTest).
// ---------------------------------------------------------------------------

/** A saved favorite. The type keeps its historical name (the
 *  on-disk file is bookmarks.json and stays so); the user sees
 *  only "Favorites". [folder] (1.3.0) is the imported folder
 *  path ("Work/Inner"), "" for a favorite saved in this app or
 *  at an export's top level. It is written to JSON ONLY when
 *  non-blank, so files written by older versions and files
 *  written for folder-less favorites stay byte-comparable, and
 *  old files (no folder key) load with folder "". */
data class Bookmark(
    val url: String,
    val title: String,
    val addedAtMs: Long,
    val folder: String = "",
)

/** The outcome of [BookmarksStore.importFavorites]: how many
 *  entries were newly added and how many were skipped (already
 *  saved, duplicated inside the import, or unusable). */
data class ImportFavoritesResult(val added: Int, val skipped: Int)
data class HistoryEntry(val url: String, val title: String, val visitedAtMs: Long)
enum class DownloadState { ACTIVE, DONE, FAILED }

data class DownloadRecord(
    val id: String,
    val url: String,
    val fileName: String,
    val startedAtMs: Long,
    val state: DownloadState = DownloadState.ACTIVE,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = -1L,
    val error: String? = null,
)

/** A tiny atomic JSON file store. Not a database on purpose: the
 *  lists are small, and a file the owner could read beats machinery
 *  nobody can audit. */
class JsonFile(
    private val file: File,
    /** Per-writer temp-file tag (1.3.1, audit F-06): when set,
     *  the temp file is "<name>.<tag>.tmp" instead of the shared
     *  "<name>.tmp", so two writers of the same file — above all
     *  the two PROCESSES writing tor-session.json — never share
     *  one temp path (one writer's writeText truncating the
     *  other's temp file mid-rename is how a lost race turned
     *  into a thrown check() or a silently dropped update).
     *  Null (the default, every other store) keeps the
     *  historical shared name and semantics unchanged. */
    private val tempTag: String? = null,
) {
    fun read(): JSONObject {
        if (!file.exists()) return JSONObject()
        return runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }
    }

    fun write(json: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(
            file.parentFile,
            if (tempTag.isNullOrBlank()) file.name + ".tmp" else "${file.name}.$tempTag.tmp",
        )
        tmp.writeText(json.toString())
        // Not File.renameTo: on Windows it refuses to replace an
        // existing file, so there every store kept its first write
        // and threw on all later ones.
        //
        // Windows also refuses while anyone has the old file open.
        // The main and the Tor window poll each other's files, so
        // that happens; a read is over in a moment, so try again
        // instead of losing the write.
        var attempt = 0
        while (true) {
            try {
                Files.move(
                    tmp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
                )
                return
            } catch (e: AccessDeniedException) {
                if (++attempt == REPLACE_ATTEMPTS) throw e
                Thread.sleep(REPLACE_PAUSE_MS)
            }
        }
    }

    private companion object {
        const val REPLACE_ATTEMPTS = 20
        const val REPLACE_PAUSE_MS = 10L
    }
}

class BookmarksStore(private val store: JsonFile) {
    private val items = mutableListOf<Bookmark>()

    init {
        val arr = store.read().optJSONArray("bookmarks") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            items += Bookmark(
                url = o.optString("url"),
                title = o.optString("title"),
                addedAtMs = o.optLong("addedAtMs"),
                // Absent in every pre-1.3.0 file: optString
                // yields "" — exactly the folder-less value.
                folder = o.optString("folder"),
            )
        }
    }

    val all: List<Bookmark> get() = items.toList()
    fun contains(url: String): Boolean = items.any { it.url == url }

    /** Returns false (and writes nothing) for any tab kind that may
     *  not be bookmarked — the store-side privacy gate. */
    fun add(
        kind: TabKind,
        url: String,
        title: String,
        nowMs: Long,
        folder: String = "",
    ): Boolean {
        if (!PrivacyRules.canBookmark(kind)) return false
        if (url.isBlank() || contains(url)) return false
        items.add(0, Bookmark(url, title.ifBlank { url }, nowMs, folder.trim()))
        persist()
        return true
    }

    /** Imports already-parsed favorites (1.3.0): adds only URLs
     *  this store does not already hold, in the order given,
     *  and persists ONCE at the end (never once per entry).
     *  Entries whose URL is blank, or repeats an earlier entry
     *  in the same import, count as skipped. This is NOT the
     *  per-tab privacy gate — importing a file the owner picked
     *  is a deliberate act, like a download; the gate in [add]
     *  (only NORMAL tabs can favorite a page) is unchanged and
     *  still governs pages. Returns the added/skipped counts
     *  the UI reports verbatim. */
    fun importFavorites(entries: List<Bookmark>): ImportFavoritesResult {
        var added = 0
        var skipped = 0
        val seen = items.map { it.url }.toMutableSet()
        for (entry in entries) {
            if (entry.url.isBlank() || !seen.add(entry.url)) {
                skipped++
                continue
            }
            items += Bookmark(
                url = entry.url,
                title = entry.title.ifBlank { entry.url },
                addedAtMs = entry.addedAtMs,
                folder = entry.folder.trim(),
            )
            added++
        }
        if (added > 0) persist()
        return ImportFavoritesResult(added = added, skipped = skipped)
    }

    fun remove(url: String): Boolean {
        val removed = items.removeAll { it.url == url }
        if (removed) persist()
        return removed
    }

    private fun persist() {
        val arr = JSONArray()
        items.forEach {
            val o = JSONObject().put("url", it.url).put("title", it.title)
                .put("addedAtMs", it.addedAtMs)
            // Folder is written only when non-blank (see the
            // Bookmark doc): folder-less favorites keep the
            // exact pre-1.3.0 JSON shape.
            if (it.folder.isNotBlank()) o.put("folder", it.folder)
            arr.put(o)
        }
        store.write(JSONObject().put("bookmarks", arr))
    }
}

class HistoryStore(private val store: JsonFile) {
    private val items = mutableListOf<HistoryEntry>()

    init {
        val arr = store.read().optJSONArray("history") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            items += HistoryEntry(
                url = o.optString("url"),
                title = o.optString("title"),
                visitedAtMs = o.optLong("visitedAtMs"),
            )
        }
    }

    val all: List<HistoryEntry> get() = items.toList()

    /** The store-side privacy gate: non-normal kinds are refused
     *  here even if a call site forgot PrivacyRules. Internal pages
     *  (about:) and repeats of the current top entry are not
     *  recorded either — history is the user's trail of real sites. */
    fun record(kind: TabKind, url: String, title: String, nowMs: Long): Boolean {
        if (!PrivacyRules.recordsHistory(kind)) return false
        if (url.isBlank() || url.startsWith("about:")) return false
        if (items.firstOrNull()?.url == url) {
            // Same page re-notified (redirect chain / title update):
            // refresh the title, do not stack duplicates.
            if (title.isNotBlank() && items.first().title != title) {
                items[0] = items[0].copy(title = title)
                persist()
            }
            return true
        }
        items.add(0, HistoryEntry(url, title.ifBlank { url }, nowMs))
        if (items.size > MAX_ENTRIES) {
            items.subList(MAX_ENTRIES, items.size).clear()
        }
        persist()
        return true
    }

    fun clear() {
        items.clear()
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("url", it.url).put("title", it.title).put("visitedAtMs", it.visitedAtMs))
        }
        store.write(JSONObject().put("history", arr))
    }

    companion object {
        const val MAX_ENTRIES = 2000
    }
}

class DownloadsStore(private val store: JsonFile) {
    private val items = mutableListOf<DownloadRecord>()

    init {
        items += load(reconcileInterrupted = true)
    }

    private fun load(reconcileInterrupted: Boolean): List<DownloadRecord> {
        val out = mutableListOf<DownloadRecord>()
        val arr = store.read().optJSONArray("downloads") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val state = runCatching { DownloadState.valueOf(o.optString("state")) }
                .getOrDefault(DownloadState.FAILED)
            out += DownloadRecord(
                id = o.optString("id"),
                url = o.optString("url"),
                fileName = o.optString("fileName"),
                startedAtMs = o.optLong("startedAtMs"),
                // A download still ACTIVE when the file was read
                // at store creation died with the process: it is
                // recorded FAILED with that reason, never left
                // pretending to run. Reloads during the store's
                // life do NOT reconcile — the other process may
                // legitimately have that download in flight.
                state = if (reconcileInterrupted && state == DownloadState.ACTIVE) {
                    DownloadState.FAILED
                } else {
                    state
                },
                bytesWritten = o.optLong("bytesWritten"),
                totalBytes = o.optLong("totalBytes", -1L),
                error = o.optString("error").ifBlank { null }
                    ?: if (reconcileInterrupted && state == DownloadState.ACTIVE) {
                        "interrupted"
                    } else {
                        null
                    },
            )
        }
        return out
    }

    /** Two processes write this file (main + :tor — a Tor-space
     *  download lands in the same list). Mutations re-read the
     *  file first so one process's write cannot silently erase
     *  the other's records (crew-2 audit SB2-10). */
    private fun reload() {
        val fresh = load(reconcileInterrupted = false)
        items.clear()
        items += fresh
    }

    val all: List<DownloadRecord> get() = items.toList()

    fun add(record: DownloadRecord) {
        reload()
        items.add(0, record)
        persist()
    }

    fun update(id: String, transform: (DownloadRecord) -> DownloadRecord) {
        reload()
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            items[idx] = transform(items[idx])
            persist()
        }
    }

    fun remove(id: String): Boolean {
        reload()
        val removed = items.removeAll { it.id == id }
        if (removed) persist()
        return removed
    }

    private fun persist() {
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject().put("id", it.id).put("url", it.url)
                    .put("fileName", it.fileName).put("startedAtMs", it.startedAtMs)
                    .put("state", it.state.name).put("bytesWritten", it.bytesWritten)
                    .put("totalBytes", it.totalBytes).put("error", it.error ?: ""),
            )
        }
        store.write(JSONObject().put("downloads", arr))
    }
}

enum class SearchEngine(val template: String) {
    DUCKDUCKGO("https://duckduckgo.com/?q=%s"),
    BRAVE("https://search.brave.com/search?q=%s"),
    STARTPAGE("https://www.startpage.com/sp/search?query=%s"),
    GOOGLE("https://www.google.com/search?q=%s"),
}

class SettingsStore(private val store: JsonFile) {
    var searchEngine: SearchEngine
        get() = runCatching {
            SearchEngine.valueOf(store.read().optString("searchEngine", SearchEngine.DUCKDUCKGO.name))
        }.getOrDefault(SearchEngine.DUCKDUCKGO)
        set(value) {
            val json = store.read().put("searchEngine", value.name)
            store.write(json)
        }

    var clearOnExit: Boolean
        get() = store.read().optBoolean("clearOnExit", false)
        set(value) {
            store.write(store.read().put("clearOnExit", value))
        }

    /** Background playback (1.1.0): while on (the default), a
     *  media foreground service keeps the browser alive during
     *  playback with the screen off. While off, no media service
     *  ever starts and playing media pauses when the app leaves
     *  the foreground. The Settings copy states both halves. */
    var backgroundPlayback: Boolean
        get() = store.read().optBoolean("backgroundPlayback", true)
        set(value) {
            store.write(store.read().put("backgroundPlayback", value))
        }

    /** Default-browser Home banner dismissal (1.3.0): once the
     *  owner dismisses the banner it stays dismissed (the
     *  Settings section still shows the live status and the
     *  set-default action). Becoming the default also hides the
     *  banner — that half is computed live, not stored. */
    var defaultBrowserPromptDismissed: Boolean
        get() = store.read().optBoolean("defaultBrowserPromptDismissed", false)
        set(value) {
            store.write(store.read().put("defaultBrowserPromptDismissed", value))
        }
}

/** Download progress truth — pure, so the downloads UI can only
 *  ever show numbers the fetcher actually reported. */
object DownloadProgress {
    /** Percent complete, or -1 when the total is unknown (the UI
     *  then shows bytes only — never a guessed percentage). */
    fun percent(written: Long, total: Long): Int =
        if (total <= 0L) -1 else ((written * 100L) / total).toInt().coerceIn(0, 100)

    /** Hard cap on a saved-file name: long enough for real
     *  names, short enough that no filesystem refuses it. */
    const val MAX_FILE_NAME_LENGTH = 128

    /** The saved-file name for a download: the server's suggested
     *  name (Content-Disposition) when there is one, else the
     *  URL's last path segment, else a neutral default. The
     *  result is sanitized by [sanitizeFileName] — a server does
     *  not get to choose where on the device a file lands, and
     *  traversal names ("..", "../../x", encoded or not) can
     *  never survive (crew-2 audit SB2-05). */
    fun fileNameFor(suggested: String?, url: String): String {
        val s = suggested?.trim()?.substringAfterLast('/')?.substringAfterLast('\\').orEmpty()
        if (s.isNotEmpty()) return sanitizeFileName(s)
        // Only the URL's PATH can name the file — a bare authority
        // ("https://x.example/") is a host, not a filename, and
        // falls back to "download".
        val path = url.substringAfter("://", url).substringAfter('/', "")
        val tail = path.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        return sanitizeFileName(tail)
    }

    /** Makes any candidate name safe to hand to MediaStore as a
     *  DISPLAY_NAME or to File(dir, name) on the pre-Q fallback:
     *  no path separators ever, no "." / ".." / all-dots names,
     *  no leading dots (hidden files), no trailing dots/spaces,
     *  and at most [MAX_FILE_NAME_LENGTH] chars with the
     *  extension preserved when it fits. */
    fun sanitizeFileName(raw: String): String {
        var name = raw.trim()
            .substringAfterLast('/').substringAfterLast('\\')
            .trim().trimStart('.').trimEnd('.', ' ').trim()
        if (name.isBlank() || name.all { it == '.' }) return "download"
        // Belt and braces: a separator can never appear in the
        // result, whatever the input shape was.
        name = name.replace('/', '_').replace('\\', '_')
        if (name.length > MAX_FILE_NAME_LENGTH) {
            val dot = name.lastIndexOf('.')
            val ext = if (dot > 0 && name.length - dot <= 11) name.substring(dot) else ""
            name = name.substring(0, MAX_FILE_NAME_LENGTH - ext.length).trimEnd('.', ' ') + ext
            if (name.isBlank() || name.all { it == '.' }) return "download"
        }
        return name
    }

    /** The filename inside a Content-Disposition header, or null. */
    fun fromContentDisposition(header: String?): String? {
        if (header == null) return null
        val star = Regex("filename\\*=(?:UTF-8''|utf-8'')([^;]+)").find(header)
        if (star != null) {
            return runCatching {
                // RFC 5987: '+' in a filename* value is a literal
                // plus, not a space — protect it from URLDecoder.
                val encoded = star.groupValues[1].trim().trim('"').replace("+", "%2B")
                java.net.URLDecoder.decode(encoded, "UTF-8")
            }.getOrNull()
        }
        val plain = Regex("filename=\"?([^\";]+)\"?").find(header)
        return plain?.groupValues?.get(1)?.trim()
    }
}
