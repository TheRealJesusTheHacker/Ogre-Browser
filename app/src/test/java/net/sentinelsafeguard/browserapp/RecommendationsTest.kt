package net.sentinelsafeguard.browserapp

import java.io.File
import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.RecommendedLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pins for the 1.3.6 Recommendation tab (owner order
 * 2026-11-18, plus ruling #2 the same day): the bundled
 * Sentinel link set that ships with the app inside the
 * Favorites screen. The list below is the owner's, verbatim
 * — a change to it must re-pin here deliberately, in the
 * open. Also pinned: the set never enters the user's own
 * store, the deliberately excluded surface stays out, every
 * entry carries a title in both locales, and the tab rides
 * BOTH spaces' Favorites surfaces through the one shared
 * tab strip.
 */
class RecommendationsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun bundledListIsExactlyTheOwnersEightInOrder() {
        assertEquals(
            listOf(
                "main_site" to "https://sentinelsafeguard.net",
                "products" to "https://sentinelsafeguard.net/products",
                "trust" to "https://sentinelsafeguard.net/trust",
                "command" to "https://command.sentinelsafeguard.net",
                "academy" to "https://academy.sentinelsafeguard.net",
                "demo" to "https://demo.sentinelsafeguard.net",
                "yelp" to "https://www.yelp.com/biz/sentinel-safeguard-liberty",
                "mail" to "https://mail.sentinelsafeguard.net",
            ),
            RecommendedLinks.All.map { it.key to it.url },
        )
    }

    @Test
    fun bundledUrlsAreHttpsAndDistinct() {
        val urls = RecommendedLinks.All.map { it.url }
        assertTrue(urls.all { it.startsWith("https://") })
        assertEquals(urls.size, urls.toSet().size)
        assertEquals(
            RecommendedLinks.All.size,
            RecommendedLinks.All.map { it.key }.toSet().size,
        )
    }

    @Test
    fun excludedSurfacesStayOut() {
        // Owner ruling: no Facebook Page URL (unverified) —
        // and the ONLY mail surface in the set is the estate's
        // own verified Sentinel Mail sign-in (ruling #2).
        val urls = RecommendedLinks.All.map { it.url }
        assertFalse(urls.any { it.contains("facebook") })
        assertEquals(
            listOf("https://mail.sentinelsafeguard.net"),
            urls.filter { it.contains("://mail.") },
        )
    }

    @Test
    fun bundledSetNeverEntersTheUsersOwnStore() {
        // The recommendations are shipped, not saved: a fresh
        // user store is empty and contains none of them, so
        // nothing the user does to their own favorites —
        // remove, import, export — can touch the bundled set,
        // and the bundled set can never appear as user data.
        val store = BookmarksStore(JsonFile(File(tmp.root, "bookmarks.json")))
        assertTrue(store.all.isEmpty())
        for (link in RecommendedLinks.All) {
            assertFalse(store.contains(link.url))
        }
    }

    private fun parseStrings(file: File): Map<String, String> {
        val text = file.readText()
        val out = linkedMapOf<String, String>()
        val re = Regex(
            """<string name="([^"]+)">(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        for (m in re.findAll(text)) out[m.groupValues[1]] = m.groupValues[2]
        return out
    }

    private fun resDir(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("res dir not found from ${File("").absolutePath}")
    }

    @Test
    fun tabLabelAndEveryTitleExistInBothLocales() {
        val res = resDir()
        val en = parseStrings(File(res, "values/strings.xml"))
        val es = parseStrings(File(res, "values-es/strings.xml"))
        assertEquals("Recommendations", en.getValue("favorites_tab_recommendations"))
        assertEquals("Recomendaciones", es.getValue("favorites_tab_recommendations"))
        for (link in RecommendedLinks.All) {
            val name = "rec_${link.key}"
            assertTrue("EN title for ${link.key}", en.containsKey(name))
            assertTrue("ES title for ${link.key}", es.containsKey(name))
        }
        // The product names ride untranslated, as elsewhere.
        assertEquals("Sentinel Mail", en.getValue("rec_mail"))
        assertEquals("Sentinel Mail", es.getValue("rec_mail"))
        assertEquals("Sentinel Command", es.getValue("rec_command"))
        assertEquals("Sentinel Academy", es.getValue("rec_academy"))
    }

    @Test
    fun recommendationTabRidesBothSpaces() {
        // Both Favorites surfaces render the bundled set
        // through the ONE shared tab strip, so the tab's
        // presence in the main window and in Tor space can
        // never drift apart.
        val roots = listOf(File("src/main/java"), File("app/src/main/java"))
        val base = roots.firstOrNull { it.isDirectory }
            ?: error("java dir not found from ${File("").absolutePath}")
        val pkg = "net/sentinelsafeguard/browserapp"
        val main = File(base, "$pkg/ui/ListScreens.kt").readText()
        val tor = File(base, "$pkg/tor/TorActivity.kt").readText()
        for (source in listOf(main, tor)) {
            assertTrue(source.contains("FavoritesTabRow"))
            assertTrue(source.contains("RecommendedLinks"))
            assertTrue(source.contains("FavoritesTab.RECOMMENDED"))
        }
    }
}
