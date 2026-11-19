package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.data.Bookmark
import net.sentinelsafeguard.browserapp.data.FavoritesImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure favorites parser/exporter (1.3.0): Netscape HTML
 *  from the Chromium/Firefox family, Firefox JSON backups, and
 *  the export round-trip. Fixtures are trimmed versions of the
 *  real export shapes, including the entries a parser must
 *  REFUSE (non-http schemes) and collapse (duplicate URLs). */
class FavoritesImportTest {

    private val chromeHtml = """
        <!DOCTYPE NETSCAPE-Bookmark-file-1>
        <META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
        <TITLE>Bookmarks</TITLE>
        <H1>Bookmarks</H1>
        <DL><p>
            <DT><H3 ADD_DATE="1700000000">Work &amp; Tools</H3>
            <DL><p>
                <DT><A HREF="https://example.com/a?x=1&amp;y=2" ADD_DATE="1700000100">Alpha &quot;One&quot;</A>
                <DT><A HREF="javascript:alert(1)">Bad scheme</A>
                <DT><A HREF="https://example.com/a?x=1&amp;y=2">Duplicate of Alpha</A>
                <DT><H3 ADD_DATE="1700000050">Inner</H3>
                <DL><p>
                    <DT><A HREF="https://inner.example/page" ADD_DATE="1700000200"></A>
                </DL><p>
            </DL><p>
            <DT><A HREF="https://top.example/" ADD_DATE="1700000300">Top &#39;Site&#39;</A>
        </DL><p>
    """.trimIndent()

    @Test
    fun chromeHtmlNestedFoldersEntitiesAndSkips() {
        val parsed = FavoritesImport.parseNetscapeHtml(chromeHtml)
        // javascript: skipped, the duplicate deduped: 3 survive.
        assertEquals(3, parsed.size)

        val alpha = parsed.first { it.url.startsWith("https://example.com") }
        assertEquals("https://example.com/a?x=1&y=2", alpha.url)
        assertEquals("Alpha \"One\"", alpha.title)
        assertEquals("Work & Tools", alpha.folder)
        assertEquals(1_700_000_100_000L, alpha.addedAtMs)

        val inner = parsed.first { it.url == "https://inner.example/page" }
        // Blank title falls back to the URL; folder path joins.
        assertEquals("https://inner.example/page", inner.title)
        assertEquals("Work & Tools/Inner", inner.folder)
        assertEquals(1_700_000_200_000L, inner.addedAtMs)

        val top = parsed.first { it.url == "https://top.example/" }
        assertEquals("Top 'Site'", top.title)
        assertEquals("", top.folder)
        assertEquals(1_700_000_300_000L, top.addedAtMs)
    }

    @Test
    fun parseDispatchesHtmlAndJsonByShape() {
        assertEquals(
            FavoritesImport.parseNetscapeHtml(chromeHtml),
            FavoritesImport.parse(chromeHtml),
        )
        assertEquals(
            FavoritesImport.parseFirefoxJson(firefoxJson),
            FavoritesImport.parse(firefoxJson),
        )
    }

    private val firefoxJson = """
        {
          "guid": "root________",
          "title": "",
          "type": "text/x-moz-place-container",
          "children": [
            {
              "title": "Reading",
              "type": "text/x-moz-place-container",
              "children": [
                {
                  "uri": "https://read.example/story",
                  "title": "Story",
                  "type": "text/x-moz-place",
                  "dateAdded": 1700000400000000
                },
                {
                  "uri": "place:sort=8",
                  "title": "Most Visited",
                  "type": "text/x-moz-place"
                }
              ]
            },
            {
              "uri": "https://root.example/",
              "title": "",
              "type": "text/x-moz-place",
              "dateAdded": 1700000500000000
            }
          ]
        }
    """.trimIndent()

    @Test
    fun firefoxJsonNestedChildrenMicrosAndPlaceSkipped() {
        val parsed = FavoritesImport.parseFirefoxJson(firefoxJson)
        // place: skipped: 2 survive.
        assertEquals(2, parsed.size)

        val story = parsed.first { it.url == "https://read.example/story" }
        assertEquals("Story", story.title)
        assertEquals("Reading", story.folder)
        // dateAdded is MICROseconds in a Firefox backup.
        assertEquals(1_700_000_400_000L, story.addedAtMs)

        val root = parsed.first { it.url == "https://root.example/" }
        assertEquals("https://root.example/", root.title)
        assertEquals("", root.folder)
        assertEquals(1_700_000_500_000L, root.addedAtMs)
    }

    @Test
    fun exportRoundTripsFolderTitleAndDate() {
        val original = listOf(
            Bookmark(
                url = "https://a.example/?q=1&r=2",
                title = "A & \"B\"",
                addedAtMs = 1_700_001_000_000L,
                folder = "Work/Inner",
            ),
            Bookmark(
                url = "https://b.example/",
                title = "Bee",
                addedAtMs = 1_700_002_000_000L,
                folder = "Work/Inner",
            ),
            Bookmark(
                url = "https://c.example/",
                title = "See's <page>",
                addedAtMs = 1_700_003_000_000L,
            ),
        )
        val html = FavoritesImport.toNetscapeHtml(original)
        assertTrue(html.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
        assertTrue(html.contains("<H3"))
        assertTrue(html.contains("Work/Inner"))

        val back = FavoritesImport.parseNetscapeHtml(html)
        assertEquals(original.size, back.size)
        for (bookmark in original) {
            assertEquals(
                "round-trip changed $bookmark",
                bookmark,
                back.first { it.url == bookmark.url },
            )
        }
    }

    @Test
    fun unparseableInputYieldsAnEmptyList() {
        assertTrue(FavoritesImport.parse("").isEmpty())
        assertTrue(FavoritesImport.parse("   ").isEmpty())
        assertTrue(FavoritesImport.parse("not a bookmark file").isEmpty())
        assertTrue(FavoritesImport.parse("{broken json").isEmpty())
        assertTrue(FavoritesImport.parseNetscapeHtml("<html><body>hi</body></html>").isEmpty())
    }

    @Test
    fun entityDecodingDoesNotDoubleDecode() {
        // "&amp;lt;" is a literal "&lt;" in the source title,
        // never a "<".
        assertEquals("&lt;", FavoritesImport.decodeEntities("&amp;lt;"))
        assertEquals(
            "<a> \"b\" 'c' & d",
            FavoritesImport.decodeEntities("&lt;a&gt; &quot;b&quot; &#39;c&#39; &amp; d"),
        )
    }
}
