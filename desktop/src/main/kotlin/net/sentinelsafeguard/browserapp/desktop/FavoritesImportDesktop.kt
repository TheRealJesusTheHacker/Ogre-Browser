package net.sentinelsafeguard.browserapp.desktop

import org.json.JSONObject

// ---------------------------------------------------------------------------
// Desktop Favorites import/export (1.1.0) — PURE logic, unit-tested.
//
// "Favorites" is the user-facing name from 1.1.0 on; the on-disk
// store is unchanged (the shared BookmarksStore, file
// stores/bookmarks.json) so every existing bookmark carries over
// as a favorite with no migration.
//
// Three import formats, one model:
//   (i)   Netscape HTML (Firefox/Chrome/Safari export files):
//         <H3> folder nesting, HREF / title / ADD_DATE.
//   (ii)  Firefox JSON backup: nested children, uri/title/dateAdded.
//   (iii) Chromium "Bookmarks" JSON: roots -> bookmark_bar / other /
//         synced, nested children with url/name/date_added.
//         date_added counts MICROSECONDS SINCE 1601-01-01 (the
//         Chromium epoch); it is converted to epoch milliseconds.
//         Firefox's dateAdded counts microseconds since the Unix
//         epoch; Netscape ADD_DATE counts SECONDS since the epoch.
//
// Rules for every format: only http(s) URLs are imported, entries
// are de-duplicated by URL (first occurrence wins), and folder
// paths are preserved as "/" joined paths ("" = no folder).
// The shared Android FavoritesImport (data/FavoritesImport.kt,
// added to sharedMain in the desktop build) covers the phone's
// import; this desktop parser additionally covers the Chromium
// JSON shape and the Netscape EXPORT below.
// ---------------------------------------------------------------------------

data class ImportedFavorite(
    val url: String,
    val title: String,
    val addedAtMs: Long,
    val folder: String = "",
)

data class FavoritesMerge(
    val added: List<ImportedFavorite>,
    val skipped: Int,
)

object FavoritesImportDesktop {

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)

    /** De-dupe by URL (first wins) and drop non-http(s) entries. */
    fun dedupe(input: List<ImportedFavorite>): List<ImportedFavorite> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<ImportedFavorite>()
        for (fav in input) {
            if (!isHttpUrl(fav.url)) continue
            if (!seen.add(fav.url)) continue
            out += fav.copy(title = fav.title.ifBlank { fav.url })
        }
        return out
    }

    /** Splits [parsed] into the favorites not already present in
     *  [existingUrls] and a skipped count (duplicates + non-http). */
    fun merge(existingUrls: Set<String>, parsed: List<ImportedFavorite>): FavoritesMerge {
        val clean = dedupe(parsed)
        val skippedByParse = parsed.size - clean.size
        val added = clean.filter { it.url !in existingUrls }
        return FavoritesMerge(added, skippedByParse + (clean.size - added.size))
    }

    /** Format sniffing: a JSON text with a "roots" object is a
     *  Chromium Bookmarks file; any other JSON is treated as a
     *  Firefox backup; anything else is Netscape HTML. */
    fun parseAuto(text: String): List<ImportedFavorite> {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null) {
                return if (json.has("roots")) parseChromiumJson(json)
                else parseFirefoxJson(json)
            }
        }
        return parseNetscapeHtml(trimmed)
    }

    // -- (i) Netscape HTML ------------------------------------------------

    private val tokenRegex = Regex(
        """<H3\b[^>]*>(.*?)</H3>|<A\b([^>]*)>(.*?)</A>|<DL\b[^>]*>|</DL\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val hrefRegex = Regex("""HREF\s*=\s*"([^"]*)"|HREF\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val addDateRegex = Regex("""ADD_DATE\s*=\s*"(\d+)"|ADD_DATE\s*=\s*'(\d+)'""", RegexOption.IGNORE_CASE)

    fun parseNetscapeHtml(text: String): List<ImportedFavorite> {
        val out = mutableListOf<ImportedFavorite>()
        val stack = mutableListOf<String?>()
        var pendingFolder: String? = null
        for (match in tokenRegex.findAll(text)) {
            val token = match.value
            when {
                token.startsWith("<H3", ignoreCase = true) -> {
                    pendingFolder = unescapeHtml(match.groupValues[1].trim())
                }
                token.startsWith("<DL", ignoreCase = true) -> {
                    stack.add(pendingFolder)
                    pendingFolder = null
                }
                token.startsWith("</DL", ignoreCase = true) -> {
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }
                token.startsWith("<A", ignoreCase = true) -> {
                    val attrs = match.groupValues[2]
                    val hrefMatch = hrefRegex.find(attrs) ?: continue
                    val url = unescapeHtml(
                        hrefMatch.groupValues[1].ifEmpty { hrefMatch.groupValues[2] },
                    ).trim()
                    if (!isHttpUrl(url)) continue
                    val dateMatch = addDateRegex.find(attrs)
                    val rawDate = dateMatch?.let {
                        it.groupValues[1].ifEmpty { it.groupValues[2] }
                    }?.toLongOrNull() ?: 0L
                    out += ImportedFavorite(
                        url = url,
                        title = unescapeHtml(match.groupValues[3].trim()),
                        addedAtMs = netscapeDateToMs(rawDate),
                        folder = stack.filterNotNull().joinToString("/"),
                    )
                }
            }
        }
        return dedupe(out)
    }

    /** ADD_DATE is seconds since the epoch; a value far too large
     *  to be seconds is assumed to already be milliseconds. */
    fun netscapeDateToMs(raw: Long): Long = when {
        raw <= 0L -> 0L
        raw > 100_000_000_000L -> raw
        else -> raw * 1000L
    }

    // -- (ii) Firefox JSON backup ------------------------------------------

    fun parseFirefoxJson(root: JSONObject): List<ImportedFavorite> {
        val out = mutableListOf<ImportedFavorite>()
        fun walk(node: JSONObject, folder: String) {
            val type = node.optString("type")
            if (type == "text/x-moz-place") {
                val url = node.optString("uri").trim()
                if (isHttpUrl(url)) {
                    out += ImportedFavorite(
                        url = url,
                        title = node.optString("title"),
                        // Firefox dateAdded: microseconds since epoch.
                        addedAtMs = node.optLong("dateAdded") / 1000L,
                        folder = folder,
                    )
                }
                return
            }
            val title = node.optString("title")
            // The backup's root node carries a title like
            // "menu"/"" plumbing in some exports; a titled container
            // below the root is a real folder, the root itself is not.
            val childFolder = when {
                folder.isEmpty() && node.optString("root").isNotEmpty() -> ""
                title.isBlank() -> folder
                folder.isEmpty() -> title
                else -> "$folder/$title"
            }
            val children = node.optJSONArray("children") ?: return
            for (i in 0 until children.length()) {
                children.optJSONObject(i)?.let { walk(it, childFolder) }
            }
        }
        walk(root, "")
        return dedupe(out)
    }

    // -- (iii) Chromium "Bookmarks" JSON ------------------------------------

    /** Microseconds between the Chromium epoch (1601-01-01) and
     *  the Unix epoch, expressed in milliseconds. */
    const val CHROMIUM_EPOCH_OFFSET_MS: Long = 11_644_473_600_000L

    fun chromiumDateToMs(dateAdded: String): Long {
        val micros = dateAdded.toLongOrNull() ?: return 0L
        if (micros <= 0L) return 0L
        val ms = micros / 1000L - CHROMIUM_EPOCH_OFFSET_MS
        return if (ms > 0L) ms else 0L
    }

    fun parseChromiumJson(root: JSONObject): List<ImportedFavorite> {
        val out = mutableListOf<ImportedFavorite>()
        val roots = root.optJSONObject("roots") ?: return emptyList()
        fun walk(node: JSONObject, folder: String) {
            when (node.optString("type")) {
                "url" -> {
                    val url = node.optString("url").trim()
                    if (isHttpUrl(url)) {
                        out += ImportedFavorite(
                            url = url,
                            title = node.optString("name"),
                            addedAtMs = chromiumDateToMs(node.optString("date_added")),
                            folder = folder,
                        )
                    }
                }
                "folder" -> {
                    val name = node.optString("name")
                    val childFolder = when {
                        name.isBlank() -> folder
                        folder.isEmpty() -> name
                        else -> "$folder/$name"
                    }
                    val children = node.optJSONArray("children") ?: return
                    for (i in 0 until children.length()) {
                        children.optJSONObject(i)?.let { walk(it, childFolder) }
                    }
                }
            }
        }
        // The roots themselves (bookmark_bar / other / synced) are
        // containers, not user folders: their children start at "".
        for (key in listOf("bookmark_bar", "other", "synced")) {
            val rootNode = roots.optJSONObject(key) ?: continue
            val children = rootNode.optJSONArray("children") ?: continue
            for (i in 0 until children.length()) {
                children.optJSONObject(i)?.let { walk(it, "") }
            }
        }
        return dedupe(out)
    }

    // -- Netscape HTML export ------------------------------------------------

    fun toNetscapeHtml(favorites: List<ImportedFavorite>): String {
        val sb = StringBuilder()
        sb.appendLine("<!DOCTYPE NETSCAPE-Bookmark-file-1>")
        sb.appendLine("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">")
        sb.appendLine("<TITLE>Bookmarks</TITLE>")
        sb.appendLine("<H1>Bookmarks</H1>")
        sb.appendLine("<DL><p>")
        writeLevel(sb, dedupe(favorites), depth = 0, indent = "    ")
        sb.appendLine("</DL><p>")
        return sb.toString()
    }

    private fun writeLevel(
        sb: StringBuilder,
        favorites: List<ImportedFavorite>,
        depth: Int,
        indent: String,
    ) {
        val pad = indent.repeat(depth + 1)
        // Direct entries at this depth: their folder path has
        // exactly `depth` components, all consumed by ancestors.
        val direct = favorites.filter { folderParts(it.folder).size == depth }
        for (fav in direct) appendEntry(sb, pad, fav)
        val subNames = favorites
            .map { folderParts(it.folder) }
            .filter { it.size > depth }
            .map { it[depth] }
            .distinct()
        for (name in subNames) {
            val folderFavs = favorites.filter { folderParts(it.folder).getOrNull(depth) == name }
            val anyDate = folderFavs.maxOfOrNull { it.addedAtMs } ?: 0L
            sb.appendLine("$pad<DT><H3 ADD_DATE=\"${anyDate / 1000L}\">${escapeHtml(name)}</H3>")
            sb.appendLine("$pad<DL><p>")
            writeLevel(sb, folderFavs, depth + 1, indent)
            sb.appendLine("$pad</DL><p>")
        }
    }

    private fun appendEntry(sb: StringBuilder, pad: String, fav: ImportedFavorite) {
        sb.appendLine(
            "$pad<DT><A HREF=\"${escapeHtml(fav.url)}\" ADD_DATE=\"${fav.addedAtMs / 1000L}\">" +
                "${escapeHtml(fav.title.ifBlank { fav.url })}</A>",
        )
    }

    fun folderParts(folder: String): List<String> =
        if (folder.isBlank()) emptyList() else folder.split('/').filter { it.isNotBlank() }

    // -- HTML entities ---------------------------------------------------------

    fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun unescapeHtml(raw: String): String {
        var out = raw
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
        out = Regex("""&#(\d+);""").replace(out) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 1..0x10FFFF }
                ?.let { Character.toChars(it).concatToString() } ?: m.value
        }
        // &amp; last, so "&amp;lt;" unescapes to "&lt;", not "<".
        return out.replace("&amp;", "&")
    }
}
