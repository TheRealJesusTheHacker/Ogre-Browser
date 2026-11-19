package net.sentinelsafeguard.browserapp

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EN/ES string parity, programmatic (the family pattern): the two
 * locale files must carry the SAME key set, and every shared key
 * must carry the SAME format placeholders (%1$s, %2$d, …) in both —
 * a translated string that drops a placeholder crashes at runtime
 * in exactly the locale nobody tested.
 */
class StringsParityTest {

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("res dir not found from ${File("").absolutePath}")
    }

    private fun parseStrings(file: File): Map<String, String> {
        val text = file.readText()
        val out = linkedMapOf<String, String>()
        val re = Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        for (m in re.findAll(text)) out[m.groupValues[1]] = m.groupValues[2]
        return out
    }

    private fun placeholders(value: String): List<String> =
        Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.sorted().toList()

    @Test
    fun englishAndSpanishCarryTheSameKeys() {
        val en = parseStrings(File(resDir(), "values/strings.xml"))
        val es = parseStrings(File(resDir(), "values-es/strings.xml"))
        assertTrue("EN strings parsed (${en.size})", en.size > 50)
        assertEquals("key sets differ", en.keys, es.keys)
    }

    @Test
    fun downloadAndClearDataCopyDisclosesWhatTheCodeDoes() {
        // Crew-2 audit SB2-03/SB2-06: the in-app copy is part of
        // the security surface — it must state the deliberate-
        // download record and the Tor clear-data shape, in both
        // locales, word-for-word against the behavior.
        val en = parseStrings(File(resDir(), "values/strings.xml"))
        val es = parseStrings(File(resDir(), "values-es/strings.xml"))
        assertTrue(en.getValue("downloads_note").contains("private or Tor tabs"))
        assertTrue(en.getValue("private_tab_note").contains("download"))
        assertTrue(en.getValue("tor_settings_body").contains("Downloads started in Tor space"))
        assertTrue(en.getValue("tor_settings_body").contains("tab tray"))
        assertTrue(en.getValue("clear_data_body").contains("Tor tabs are closed"))
        assertTrue(es.getValue("downloads_note").contains("Tor"))
        assertTrue(es.getValue("downloads_note").contains("privadas"))
        assertTrue(es.getValue("private_tab_note").contains("descargues"))
        assertTrue(es.getValue("tor_settings_body").contains("Descargas"))
        assertTrue(es.getValue("clear_data_body").contains("Tor"))
    }

    @Test
    fun backgroundPlaybackAndCompatCopyDiscloseTheirBounds() {
        // 1.1.0: the background-playback copy must state the
        // service's boundary (runs only while media is active)
        // in both locales — a service that "keeps the browser
        // alive" without its bounds stated would read as an
        // always-on service, which it is not. The compat entry
        // must name the behavior it answers (the app-store
        // bounce), not just the site.
        val en = parseStrings(File(resDir(), "values/strings.xml"))
        val es = parseStrings(File(resDir(), "values-es/strings.xml"))
        assertTrue(
            en.getValue("settings_background_playback_body")
                .contains("never runs when nothing has played"),
        )
        assertTrue(
            es.getValue("settings_background_playback_body")
                .contains("Nunca funciona cuando no se ha reproducido nada"),
        )
        assertTrue(
            en.getValue("settings_site_compat_music").contains("app-store page"),
        )
        assertTrue(
            es.getValue("settings_site_compat_music")
                .contains("tienda de aplicaciones"),
        )
    }

    @Test
    fun favoritesRenameAndNewCopyArePinned() {
        // 1.3.0 deliberate pin: the renamed surfaces must SAY
        // Favorites/Favoritos. No earlier pin asserted the old
        // Bookmark/Marcadores wording (the copy pins above were
        // re-checked and still hold verbatim), so this pin is
        // additive, not a weakening. The guidance string is
        // EXCLUDED from the no-old-word sweep on purpose: it
        // names the other browsers' own term
        // ("favorites/bookmarks") because that is what their
        // export menus call it, and it must carry the honest
        // limit — Android gives this app no direct read of
        // another browser's private data.
        val en = parseStrings(File(resDir(), "values/strings.xml"))
        val es = parseStrings(File(resDir(), "values-es/strings.xml"))
        assertEquals("Favorites", en.getValue("menu_bookmarks"))
        assertEquals("Add to Favorites", en.getValue("menu_add_bookmark"))
        assertEquals("Remove favorite", en.getValue("menu_remove_bookmark"))
        assertEquals("Favorites", en.getValue("bookmarks_title"))
        assertEquals("Favoritos", es.getValue("menu_bookmarks"))
        assertEquals("Quitar favorito", es.getValue("menu_remove_bookmark"))
        assertEquals("Favoritos", es.getValue("bookmarks_title"))
        for (key in listOf(
            "menu_bookmarks", "menu_add_bookmark", "menu_remove_bookmark",
            "bookmarks_title", "bookmarks_empty", "clear_history_confirm",
            "clear_data_body", "private_tab_note",
        )) {
            assertFalse("EN $key still says bookmark", en.getValue(key).contains("ookmark"))
            assertFalse("ES $key still says marcador", es.getValue(key).contains("arcador"))
        }
        assertTrue(en.getValue("favorites_import_guidance").contains("private data"))
        assertTrue(en.getValue("favorites_import_guidance").contains("export"))
        assertTrue(es.getValue("favorites_import_guidance").contains("datos privados"))
        assertEquals(
            "Set Ogre Browser as default",
            en.getValue("default_browser_set_button"),
        )
        assertEquals(
            "Establecer Ogre Browser como predeterminado",
            es.getValue("default_browser_set_button"),
        )
    }

    @Test
    fun placeholdersMatchAcrossLocales() {
        val en = parseStrings(File(resDir(), "values/strings.xml"))
        val es = parseStrings(File(resDir(), "values-es/strings.xml"))
        for ((key, value) in en) {
            assertEquals(
                "placeholder mismatch for $key",
                placeholders(value),
                placeholders(es[key] ?: ""),
            )
        }
    }
}
