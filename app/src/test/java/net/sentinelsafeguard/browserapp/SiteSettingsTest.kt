package net.sentinelsafeguard.browserapp

import java.io.File
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.data.SiteCompat
import net.sentinelsafeguard.browserapp.data.SiteOverride
import net.sentinelsafeguard.browserapp.data.SitePolicy
import net.sentinelsafeguard.browserapp.data.SiteSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-site settings, pinned: the resolution order (owner's saved
 * choice > compat rule > default) and the compat rule's host
 * matching — a rule must fire for its site and NEVER for a
 * lookalike host.
 */
class SiteSettingsTest {

    @Test
    fun compatRuleMatchesItsHostAndSubdomainsOnly() {
        assertTrue(SiteCompat.ruleFor("music.youtube.com") != null)
        assertTrue(SiteCompat.ruleFor("www.music.youtube.com") != null)
        assertTrue(SiteCompat.ruleFor("MUSIC.YouTube.COM") != null)
        // Lookalikes must never match.
        assertNull(SiteCompat.ruleFor("music.youtube.com.evil.example"))
        assertNull(SiteCompat.ruleFor("evil-music.youtube.com"))
        assertNull(SiteCompat.ruleFor("notmusic.youtube.com"))
        assertNull(SiteCompat.ruleFor("youtube.com"))
        assertNull(SiteCompat.ruleFor("www.youtube.com"))
    }

    @Test
    fun desktopResolutionOrderIsUserThenCompatThenTab() {
        // Compat host, no saved choice: the rule decides.
        assertTrue(
            SitePolicy.effectiveDesktopMode("music.youtube.com", null, tabValue = false),
        )
        // The owner's explicit OFF beats the rule — this is the
        // Settings "Use standard behavior" path, and it must win.
        assertFalse(
            SitePolicy.effectiveDesktopMode(
                "music.youtube.com",
                SiteOverride(desktopMode = false),
                tabValue = true,
            ),
        )
        // The owner's explicit ON is honored anywhere.
        assertTrue(
            SitePolicy.effectiveDesktopMode(
                "example.com",
                SiteOverride(desktopMode = true),
                tabValue = false,
            ),
        )
        // No rule, no choice: the tab's standing value stands.
        assertFalse(
            SitePolicy.effectiveDesktopMode("example.com", null, tabValue = false),
        )
        assertTrue(
            SitePolicy.effectiveDesktopMode("example.com", null, tabValue = true),
        )
    }

    @Test
    fun desktopSourceNamesWhereTheValueCameFrom() {
        assertEquals(
            SitePolicy.Source.COMPAT,
            SitePolicy.desktopSource("music.youtube.com", null),
        )
        assertEquals(
            SitePolicy.Source.USER,
            SitePolicy.desktopSource(
                "music.youtube.com",
                SiteOverride(desktopMode = false),
            ),
        )
        assertEquals(
            SitePolicy.Source.DEFAULT,
            SitePolicy.desktopSource("example.com", null),
        )
        // A saved ETP choice alone does not make desktop "user".
        assertEquals(
            SitePolicy.Source.COMPAT,
            SitePolicy.desktopSource(
                "music.youtube.com",
                SiteOverride(trackingProtection = false),
            ),
        )
    }

    @Test
    fun protectionDefaultsOnAndOnlyAnExplicitChoiceTurnsItOff() {
        assertTrue(SitePolicy.effectiveTrackingProtection(null))
        assertTrue(SitePolicy.effectiveTrackingProtection(SiteOverride()))
        assertTrue(
            SitePolicy.effectiveTrackingProtection(SiteOverride(desktopMode = true)),
        )
        assertFalse(
            SitePolicy.effectiveTrackingProtection(
                SiteOverride(trackingProtection = false),
            ),
        )
    }

    @Test
    fun storeRoundTripsAndClears() {
        val file = File.createTempFile("site-settings", ".json")
        file.delete()
        val store = SiteSettingsStore(JsonFile(file))
        assertNull(store.overrideFor("music.youtube.com"))
        store.setDesktopMode("music.youtube.com", false)
        store.setTrackingProtection("example.com", false)
        assertEquals(false, store.overrideFor("music.youtube.com")?.desktopMode)
        assertEquals(false, store.overrideFor("example.com")?.trackingProtection)
        // Hosts are stored lowercase; lookups are case-insensitive.
        assertEquals(false, store.overrideFor("MUSIC.YouTube.com")?.desktopMode)
        // A fresh store over the same file sees the same choices.
        val reread = SiteSettingsStore(JsonFile(file))
        assertEquals(false, reread.overrideFor("music.youtube.com")?.desktopMode)
        // Clearing the only field removes the record entirely.
        reread.setDesktopMode("music.youtube.com", null)
        assertNull(reread.overrideFor("music.youtube.com"))
        // Clearing one field keeps the other.
        reread.setDesktopMode("example.com", true)
        reread.setTrackingProtection("example.com", null)
        assertEquals(
            SiteOverride(desktopMode = true),
            reread.overrideFor("example.com"),
        )
        file.delete()
    }
}
