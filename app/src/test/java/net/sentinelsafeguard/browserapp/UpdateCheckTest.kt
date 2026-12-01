package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.data.UpdateCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The versions-feed update check (1.3.8): parsing follows the
 * site's real feed contract (slug "ogre", Android editions,
 * nullable versionCode = no signal), and evaluation never
 * guesses — a missing code on either side is NoSignal, not a
 * version-name comparison. Mirrors Sentinel Mail's
 * UpdateCheckTest against Ogre's own slug/package/lineage
 * (feed at 1.3.7 / vc16 as this test was written; this build
 * is vc17).
 */
class UpdateCheckTest {

    private val feed = """
        {"schema": 1,
         "productsPage": "https://sentinelsafeguard.net/products",
         "apps": {
           "ogre": {"name": "Ogre Browser",
                    "package": "net.sentinelsafeguard.ogrebrowser",
                    "versionName": "1.3.7", "versionCode": 16,
                    "apkUrl": "https://sentinelsafeguard.net/static/downloads/Ogre-Browser-1.3.7.apk",
                    "file": "Ogre-Browser-1.3.7.apk",
                    "size": 149400000, "sha256": "abc",
                    "notes": "Tor space release.", "date": "2026-11-30"},
           "mail": {"name": "Sentinel Mail App", "package": "net.sentinelsafeguard.mailapp",
                    "versionName": "1.3.0", "versionCode": 8}
         }}
    """.trimIndent()

    @Test
    fun parsesTheOgreEntry() {
        val entry = UpdateCheck.parseFeed(feed)
        assertEquals("1.3.7", entry?.versionName)
        assertEquals(16L, entry?.versionCode)
        assertEquals("https://sentinelsafeguard.net/products", entry?.productsPage)
    }

    @Test
    fun foreignPackageUnderOurSlugIsNotASignal() {
        val hostile = feed.replace(
            "net.sentinelsafeguard.ogrebrowser", "com.example.other",
        )
        assertNull(UpdateCheck.parseFeed(hostile))
    }

    @Test
    fun missingEntryOrGarbageParsesToNull() {
        assertNull(UpdateCheck.parseFeed("""{"schema": 1, "apps": {}}"""))
        assertNull(UpdateCheck.parseFeed("not json"))
        assertNull(UpdateCheck.parseFeed("""{"apps": {"ogre": 42}}"""))
    }

    @Test
    fun newerFeedCodeIsAvailable() {
        val entry = UpdateCheck.parseFeed(feed)
        val result = UpdateCheck.evaluate(entry, myVersionCode = 15L)
        assertTrue(result is UpdateCheck.Result.Available)
        assertEquals(
            "1.3.7",
            (result as UpdateCheck.Result.Available).versionName,
        )
    }

    @Test
    fun sameOrOlderFeedCodeIsCurrent() {
        val entry = UpdateCheck.parseFeed(feed)
        assertEquals(
            UpdateCheck.Result.Current,
            UpdateCheck.evaluate(entry, myVersionCode = 16L),
        )
        assertEquals(
            UpdateCheck.Result.Current,
            UpdateCheck.evaluate(entry, myVersionCode = 17L),
        )
    }

    @Test
    fun nullFeedCodeIsNoSignal() {
        val noCode = feed.replace("\"versionCode\": 16", "\"versionCode\": null")
        val entry = UpdateCheck.parseFeed(noCode)
        assertEquals(
            UpdateCheck.Result.NoSignal,
            UpdateCheck.evaluate(entry, myVersionCode = 15L),
        )
    }

    @Test
    fun missingLocalCodeIsNoSignal() {
        // A build that cannot state its own code must never be
        // told a feed number means anything about it.
        val entry = UpdateCheck.parseFeed(feed)
        assertEquals(
            UpdateCheck.Result.NoSignal,
            UpdateCheck.evaluate(entry, myVersionCode = null),
        )
        assertEquals(
            UpdateCheck.Result.NoSignal,
            UpdateCheck.evaluate(null, myVersionCode = 15L),
        )
    }
}
