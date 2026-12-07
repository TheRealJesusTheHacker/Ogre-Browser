package net.sentinelsafeguard.browserapp.desktop

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ---------------------------------------------------------------------------
// Desktop 1.1.0 pins: the Favorites import parser (Netscape HTML,
// Firefox JSON backup, Chromium Bookmarks JSON), its dedupe /
// skip / folder rules, the Netscape export round-trip, and the
// default-browser helper's pure OS logic. Fixtures are inline so
// the suite needs no files.
// ---------------------------------------------------------------------------

class FavoritesImportDesktopTest {

    // -- Netscape HTML -------------------------------------------------

    private val netscapeFixture = """
        <!DOCTYPE NETSCAPE-Bookmark-file-1>
        <TITLE>Bookmarks</TITLE>
        <H1>Bookmarks</H1>
        <DL><p>
            <DT><A HREF="https://example.org/" ADD_DATE="1700000000">Example &amp; Co</A>
            <DT><H3 ADD_DATE="1699999999">News</H3>
            <DL><p>
                <DT><A HREF="https://news.example.com/story" ADD_DATE="1700000100">A Story</A>
                <DT><H3>World</H3>
                <DL><p>
                    <DT><A HREF="https://world.example.net/" ADD_DATE="1700000200">World News</A>
                </DL><p>
            </DL><p>
            <DT><A HREF="ftp://files.example.com/x" ADD_DATE="1700000300">FTP is skipped</A>
            <DT><A HREF="https://example.org/" ADD_DATE="1700000400">Duplicate is skipped</A>
            <DT><A HREF="javascript:void(0)">JS is skipped</A>
        </DL><p>
    """.trimIndent()

    @Test
    fun netscapeParsesLinksTitlesAndDates() {
        val parsed = FavoritesImportDesktop.parseNetscapeHtml(netscapeFixture)
        val example = parsed.first { it.url == "https://example.org/" }
        assertEquals("Example & Co", example.title)
        assertEquals(1_700_000_000_000L, example.addedAtMs)
        assertEquals("", example.folder)
    }

    @Test
    fun netscapePreservesNestedFolders() {
        val parsed = FavoritesImportDesktop.parseNetscapeHtml(netscapeFixture)
        assertEquals("News", parsed.first { it.url == "https://news.example.com/story" }.folder)
        assertEquals("News/World", parsed.first { it.url == "https://world.example.net/" }.folder)
    }

    @Test
    fun netscapeSkipsNonHttpAndDedupesByUrl() {
        val parsed = FavoritesImportDesktop.parseNetscapeHtml(netscapeFixture)
        assertEquals(3, parsed.size)
        assertTrue(parsed.none { it.url.startsWith("ftp:") })
        assertTrue(parsed.none { it.url.startsWith("javascript:") })
        assertEquals(1, parsed.count { it.url == "https://example.org/" })
    }

    // -- Firefox JSON backup --------------------------------------------

    private val firefoxFixture = """
        {
          "title": "", "type": "text/x-moz-place-container", "root": "placesRoot",
          "children": [
            {
              "title": "menu", "type": "text/x-moz-place-container", "root": "bookmarksMenuFolder",
              "children": [
                {"type": "text/x-moz-place", "uri": "https://ff.example.com/",
                 "title": "FF Page", "dateAdded": 1700000000000000},
                {"title": "Dev", "type": "text/x-moz-place-container",
                 "children": [
                   {"type": "text/x-moz-place", "uri": "https://dev.example.com/",
                    "title": "Dev Page", "dateAdded": 1700000100000000},
                   {"type": "text/x-moz-place", "uri": "place:folder=1",
                    "title": "Smart bookmark is skipped"}
                 ]}
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun firefoxParsesNestedChildren() {
        val parsed = FavoritesImportDesktop.parseFirefoxJson(JSONObject(firefoxFixture))
        assertEquals(2, parsed.size)
        val page = parsed.first { it.url == "https://ff.example.com/" }
        assertEquals("FF Page", page.title)
        // dateAdded is MICROseconds since the epoch.
        assertEquals(1_700_000_000_000L, page.addedAtMs)
    }

    @Test
    fun firefoxPreservesFoldersAndSkipsPlaceUrls() {
        val parsed = FavoritesImportDesktop.parseFirefoxJson(JSONObject(firefoxFixture))
        assertEquals("Dev", parsed.first { it.url == "https://dev.example.com/" }.folder)
        assertTrue(parsed.none { it.url.startsWith("place:") })
    }

    // -- Chromium Bookmarks JSON ------------------------------------------

    private val chromiumFixture = """
        {
          "checksum": "abc",
          "roots": {
            "bookmark_bar": {
              "type": "folder", "name": "Bookmarks bar",
              "children": [
                {"type": "url", "name": "Bar Page", "url": "https://bar.example.com/",
                 "date_added": "13344473600000000"},
                {"type": "folder", "name": "Tech",
                 "children": [
                   {"type": "url", "name": "Tech Page", "url": "https://tech.example.com/",
                    "date_added": "13344473700000000"},
                   {"type": "url", "name": "Chrome internal", "url": "chrome://extensions/",
                    "date_added": "13344473700000000"}
                 ]}
              ]
            },
            "other": {
              "type": "folder", "name": "Other bookmarks",
              "children": [
                {"type": "url", "name": "Other Page", "url": "https://other.example.com/",
                 "date_added": "0"}
              ]
            },
            "synced": {"type": "folder", "name": "Mobile bookmarks", "children": []}
          },
          "version": 1
        }
    """.trimIndent()

    @Test
    fun chromiumParsesRootsAndNestedFolders() {
        val parsed = FavoritesImportDesktop.parseChromiumJson(JSONObject(chromiumFixture))
        assertEquals(3, parsed.size)
        assertEquals("", parsed.first { it.url == "https://bar.example.com/" }.folder)
        assertEquals("Tech", parsed.first { it.url == "https://tech.example.com/" }.folder)
        assertEquals("Other Page", parsed.first { it.url == "https://other.example.com/" }.title)
        assertTrue(parsed.none { it.url.startsWith("chrome:") })
    }

    @Test
    fun chromiumConverts1601EpochDates() {
        // 13344473600000000 µs since 1601 == 1700000000000 ms since 1970.
        assertEquals(1_700_000_000_000L, FavoritesImportDesktop.chromiumDateToMs("13344473600000000"))
        assertEquals(0L, FavoritesImportDesktop.chromiumDateToMs("0"))
        assertEquals(0L, FavoritesImportDesktop.chromiumDateToMs("not-a-date"))
        val parsed = FavoritesImportDesktop.parseChromiumJson(JSONObject(chromiumFixture))
        assertEquals(1_700_000_000_000L, parsed.first { it.url == "https://bar.example.com/" }.addedAtMs)
    }

    // -- auto-detection / merge / export -----------------------------------

    @Test
    fun parseAutoDetectsFormats() {
        assertEquals(3, FavoritesImportDesktop.parseAuto(netscapeFixture).size)
        assertEquals(2, FavoritesImportDesktop.parseAuto(firefoxFixture).size)
        assertEquals(3, FavoritesImportDesktop.parseAuto(chromiumFixture).size)
    }

    @Test
    fun mergeCountsAddedAndSkippedAgainstExisting() {
        val parsed = FavoritesImportDesktop.parseNetscapeHtml(netscapeFixture)
        val merge = FavoritesImportDesktop.merge(setOf("https://example.org/"), parsed)
        assertEquals(2, merge.added.size)
        assertEquals(1, merge.skipped)
        assertTrue(merge.added.none { it.url == "https://example.org/" })
    }

    @Test
    fun exportRoundTripsThroughNetscapeParser() {
        val favorites = listOf(
            ImportedFavorite("https://a.example.com/", "A & B", 1_700_000_000_000L, ""),
            ImportedFavorite("https://b.example.com/", "B", 1_700_000_100_000L, "News/World"),
        )
        val html = FavoritesImportDesktop.toNetscapeHtml(favorites)
        assertTrue(html.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
        val back = FavoritesImportDesktop.parseNetscapeHtml(html)
        assertEquals(2, back.size)
        assertEquals("A & B", back.first { it.url == "https://a.example.com/" }.title)
        assertEquals("News/World", back.first { it.url == "https://b.example.com/" }.folder)
        assertEquals(1_700_000_000_000L, back.first { it.url == "https://a.example.com/" }.addedAtMs)
    }
}

class DefaultBrowserLogicTest {

    @Test
    fun osKindClassifiesNames() {
        assertEquals(OsKind.LINUX, DefaultBrowserLogic.osKind("Linux"))
        assertEquals(OsKind.WINDOWS, DefaultBrowserLogic.osKind("Windows 11"))
        assertEquals(OsKind.MAC, DefaultBrowserLogic.osKind("Mac OS X"))
        assertEquals(OsKind.OTHER, DefaultBrowserLogic.osKind("FreeBSD"))
    }

    @Test
    fun linuxCommandsUseThePackagedDesktopFile() {
        assertEquals("ogre-browser.desktop", DefaultBrowserLogic.DESKTOP_FILE)
        assertEquals(
            listOf("xdg-settings", "get", "default-web-browser"),
            DefaultBrowserLogic.linuxGetCommand(),
        )
        assertEquals(
            listOf("xdg-settings", "set", "default-web-browser", "ogre-browser.desktop"),
            DefaultBrowserLogic.linuxSetCommand(),
        )
    }

    @Test
    fun linuxStatusComparesAgainstDesktopFile() {
        val mine = DefaultBrowserLogic.linuxStatus("ogre-browser.desktop\n")
        assertEquals(DefaultState.IS_DEFAULT, mine.state)
        val other = DefaultBrowserLogic.linuxStatus("firefox.desktop")
        assertEquals(DefaultState.NOT_DEFAULT, other.state)
        assertEquals("firefox.desktop", other.reported)
        assertEquals(DefaultState.UNKNOWN, DefaultBrowserLogic.linuxStatus("").state)
        assertEquals(DefaultState.UNKNOWN, DefaultBrowserLogic.linuxStatus(null).state)
    }

    @Test
    fun windowsStatusParsesUserChoiceProgId() {
        val regOut = """

            HKEY_CURRENT_USER\Software\Microsoft\Windows\Shell\Associations\UrlAssociations\http\UserChoice
                ProgId    REG_SZ    ChromeHTML

        """.trimIndent()
        assertEquals("ChromeHTML", DefaultBrowserLogic.parseWindowsProgId(regOut))
        val status = DefaultBrowserLogic.windowsStatus(regOut)
        assertEquals(DefaultState.NOT_DEFAULT, status.state)
        assertEquals("ChromeHTML", status.reported)
        assertNull(DefaultBrowserLogic.parseWindowsProgId("ERROR: not found"))
        assertEquals(DefaultState.UNKNOWN, DefaultBrowserLogic.windowsStatus(null).state)
        assertFalse(DefaultBrowserLogic.windowsStatus(regOut).state == DefaultState.IS_DEFAULT)
    }

    @Test
    fun windowsSetGoesThroughSettingsNeverSilently() {
        assertEquals(
            "ms-settings:defaultapps",
            DefaultBrowserLogic.WINDOWS_SETTINGS_URI,
        )
        assertTrue(DefaultBrowserLogic.windowsSettingsCommand().last().startsWith("ms-settings:defaultapps"))
        // Driven through the injectable runner: on Windows the
        // helper opens Settings and reports that the USER must
        // confirm — it never claims a silent set succeeded.
        var ran: List<String>? = null
        val helper = DefaultBrowserHelper(osName = "Windows 11") { cmd -> ran = cmd; "" }
        val result = helper.setAsDefault()
        assertTrue(result is SetDefaultResult.NeedsUserConfirmationInSettings)
        assertEquals(DefaultBrowserLogic.windowsSettingsCommand(), ran)
    }

    @Test
    fun linuxSetVerifiesByReadingBack() {
        var current = "firefox.desktop"
        val helper = DefaultBrowserHelper(osName = "Linux") { cmd ->
            if (cmd.contains("set")) current = "ogre-browser.desktop"
            current
        }
        assertTrue(helper.setAsDefault() is SetDefaultResult.Verified)
        assertEquals(DefaultState.IS_DEFAULT, helper.status().state)
    }
}
