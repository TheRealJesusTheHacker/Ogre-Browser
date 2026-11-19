package net.sentinelsafeguard.browserapp.data

import org.json.JSONArray
import org.json.JSONObject

// ---------------------------------------------------------------------------
// Favorites import / export (1.3.0) — PURE: no Android, no file
// I/O. Callers read a document the owner picked and hand the
// text here; the store decides what is new (BookmarksStore
// .importFavorites). Two import shapes are understood:
//
// - Netscape Bookmark HTML — the export format of Chrome, Edge,
//   Brave, Firefox, Opera and Safari: <DT><A HREF ADD_DATE>
//   entries nested in <DL> lists, folders named by the <H3>
//   that heads each nested list.
// - Firefox JSON backups: a tree of place-container nodes with
//   "children"; bookmarks carry "uri", "title" and a
//   MICROSECOND "dateAdded".
//
// Both parsers skip anything that is not an http(s) URL
// (javascript:, place:, data:, chrome:, about: …), fall back to
// the URL when a title is blank, and dedupe by URL within the
// parse (first occurrence wins). Folder paths join with "/".
//
// Export writes Netscape HTML grouped by folder, so an Ogre
// export re-imported into Ogre (or any browser above) keeps
// each favorite's folder, title and date.
// ---------------------------------------------------------------------------

object FavoritesImport {

    /** Dispatches on the content shape: a leading "{" or "["
     *  means a Firefox JSON backup; anything else is parsed as
     *  Netscape HTML. Unparseable input yields an empty list —
     *  the UI turns that into its "could not be read" message. */
    fun parse(content: String): List<Bookmark> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return emptyList()
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseFirefoxJson(trimmed)
        } else {
            parseNetscapeHtml(content)
        }
    }

    // -- Netscape HTML ------------------------------------------------

    private val tagPattern = Regex(
        """<(/?)(dl|dt|h3|a)\b([^>]*)>""",
        RegexOption.IGNORE_CASE,
    )

    private fun attr(attrs: String, name: String): String? {
        val m = Regex(
            """\b$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""",
            RegexOption.IGNORE_CASE,
        ).find(attrs) ?: return null
        return m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            ?: m.groupValues.getOrElse(1) { "" }
    }

    fun parseNetscapeHtml(content: String): List<Bookmark> {
        val out = mutableListOf<Bookmark>()
        val seen = mutableSetOf<String>()
        // The folder path of the <DL> lists currently open.
        val folderStack = mutableListOf<String>()
        // A folder name announced by an <H3> whose <DL> has not
        // opened yet; the next <DL> adopts it, its </DL> drops it.
        var pendingFolder: String? = null
        // Whether the <DL> that is currently innermost adopted
        // [pendingFolder] (root and unheaded lists adopt nothing,
        // so their </DL> must not pop a real folder).
        val adopted = mutableListOf<Boolean>()

        val matches = tagPattern.findAll(content).toList()
        for ((index, match) in matches.withIndex()) {
            val closing = match.groupValues[1] == "/"
            val tag = match.groupValues[2].lowercase()
            val attrs = match.groupValues[3]
            // The element's text: everything up to the next tag.
            val textEnd = matches.getOrNull(index + 1)?.range?.first
                ?: content.length
            val rawText = if (closing) "" else content.substring(
                match.range.last + 1,
                minOf(textEnd, content.length),
            )
            val text = decodeEntities(rawText).trim()
            when (tag) {
                "dl" -> if (closing) {
                    if (adopted.removeLastOrNull() == true) {
                        folderStack.removeLastOrNull()
                    }
                } else {
                    val folder = pendingFolder
                    pendingFolder = null
                    if (folder != null) {
                        folderStack += folder
                        adopted += true
                    } else {
                        adopted += false
                    }
                }
                "h3" -> if (!closing) {
                    if (text.isNotBlank()) pendingFolder = text
                }
                "a" -> if (!closing) {
                    val url = attr(attrs, "href")
                        ?.let { decodeEntities(it).trim() }
                        .orEmpty()
                    if (!isHttpUrl(url) || !seen.add(url)) continue
                    val addedSec = attr(attrs, "add_date")?.toLongOrNull() ?: 0L
                    out += Bookmark(
                        url = url,
                        title = text.ifBlank { url },
                        addedAtMs = addedSec * 1000L,
                        folder = folderStack.joinToString("/"),
                    )
                }
            }
        }
        return out
    }

    // -- Firefox JSON ---------------------------------------------------

    fun parseFirefoxJson(content: String): List<Bookmark> {
        val root = runCatching { JSONObject(content) }.getOrNull()
            ?: runCatching {
                // A bare array is not a real Firefox backup shape,
                // but walking it costs nothing and cannot misfire.
                JSONObject().put("children", JSONArray(content))
            }.getOrNull()
            ?: return emptyList()
        val out = mutableListOf<Bookmark>()
        val seen = mutableSetOf<String>()
        walkFirefoxNode(root, folderPath = emptyList(), isRoot = true, seen, out)
        return out
    }

    private fun walkFirefoxNode(
        node: JSONObject,
        folderPath: List<String>,
        isRoot: Boolean,
        seen: MutableSet<String>,
        out: MutableList<Bookmark>,
    ) {
        val uri = node.optString("uri")
        if (uri.isNotBlank()) {
            if (isHttpUrl(uri) && seen.add(uri)) {
                val title = node.optString("title").trim()
                out += Bookmark(
                    url = uri,
                    title = title.ifBlank { uri },
                    // Firefox dateAdded is MICROseconds.
                    addedAtMs = node.optLong("dateAdded") / 1000L,
                    folder = folderPath.joinToString("/"),
                )
            }
            return
        }
        val children = node.optJSONArray("children") ?: return
        val title = node.optString("title").trim()
        val childPath = if (!isRoot && title.isNotBlank()) {
            folderPath + title
        } else {
            folderPath
        }
        for (i in 0 until children.length()) {
            val child = children.optJSONObject(i) ?: continue
            walkFirefoxNode(child, childPath, isRoot = false, seen, out)
        }
    }

    // -- Export ---------------------------------------------------------

    /** Netscape HTML for [bookmarks], grouped by folder (in
     *  first-appearance order; folder-less favorites sit at the
     *  top level). Re-parsing this output with [parseNetscapeHtml]
     *  restores folder, title and date (dates at one-second
     *  precision — the format's own granularity). */
    fun toNetscapeHtml(bookmarks: List<Bookmark>): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        sb.append("<!-- Exported by Ogre Browser. -->\n")
        sb.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        sb.append("<TITLE>Favorites</TITLE>\n")
        sb.append("<H1>Favorites</H1>\n")
        sb.append("<DL><p>\n")
        val byFolder = linkedMapOf<String, MutableList<Bookmark>>()
        for (b in bookmarks) byFolder.getOrPut(b.folder) { mutableListOf() } += b
        for ((folder, entries) in byFolder) {
            if (folder.isBlank()) {
                entries.forEach { appendEntry(sb, it, indent = "    ") }
            } else {
                val folderDate = entries.maxOfOrNull { it.addedAtMs } ?: 0L
                sb.append("    <DT><H3")
                if (folderDate > 0L) sb.append(" ADD_DATE=\"${folderDate / 1000L}\"")
                sb.append(">").append(escapeHtml(folder)).append("</H3>\n")
                sb.append("    <DL><p>\n")
                entries.forEach { appendEntry(sb, it, indent = "        ") }
                sb.append("    </DL><p>\n")
            }
        }
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    private fun appendEntry(sb: StringBuilder, b: Bookmark, indent: String) {
        sb.append(indent).append("<DT><A HREF=\"").append(escapeHtml(b.url)).append("\"")
        if (b.addedAtMs > 0L) sb.append(" ADD_DATE=\"").append(b.addedAtMs / 1000L).append("\"")
        sb.append(">").append(escapeHtml(b.title.ifBlank { b.url })).append("</A>\n")
    }

    // -- shared ---------------------------------------------------------

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)

    /** The minimal entity set bookmark exports actually use.
     *  &amp; decodes LAST, so "&amp;lt;" becomes "&lt;" (a
     *  literal), never "<". */
    fun decodeEntities(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    /** Escapes text/attribute content for the export, & first
     *  (the mirror of [decodeEntities]). */
    fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
