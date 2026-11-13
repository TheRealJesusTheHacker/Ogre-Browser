package net.sentinelsafeguard.browserapp

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.OmniboxIndicator
import net.sentinelsafeguard.browserapp.ui.OmniboxTrailing
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins for the 1.0.1 premium chrome (owner visual report
 * 2026-11-13). The layout itself is composable code — what is
 * pinnable in pure logic is pinned here: the indicator truth
 * table, the trailing-affordance rule, the omnibox height band,
 * and the home title's color token (1.0.0's title shipped with
 * NO color and rendered black on the near-black page).
 */
class ChromeLogicTest {

    @Test
    fun torTabsAlwaysReadTor() {
        assertEquals(OmniboxIndicator.TOR, ChromeLogic.indicatorFor(TabKind.TOR, "https://example.com"))
        assertEquals(OmniboxIndicator.TOR, ChromeLogic.indicatorFor(TabKind.TOR, "http://plain.example"))
        assertEquals(OmniboxIndicator.TOR, ChromeLogic.indicatorFor(TabKind.TOR, ""))
    }

    @Test
    fun schemeTruthTableDrivesTheIndicator() {
        assertEquals(OmniboxIndicator.SECURE, ChromeLogic.indicatorFor(TabKind.NORMAL, "https://example.com"))
        assertEquals(OmniboxIndicator.INSECURE, ChromeLogic.indicatorFor(TabKind.NORMAL, "http://example.com"))
        assertEquals(OmniboxIndicator.LOCAL, ChromeLogic.indicatorFor(TabKind.NORMAL, "http://localhost:8080/x"))
        assertEquals(OmniboxIndicator.INTERNAL, ChromeLogic.indicatorFor(TabKind.NORMAL, "about:blank"))
        assertEquals(OmniboxIndicator.SECURE, ChromeLogic.indicatorFor(TabKind.PRIVATE, "https://example.com"))
    }

    @Test
    fun blankTabsReadSearchOrPrivateNeverLock() {
        assertEquals(OmniboxIndicator.SEARCH, ChromeLogic.indicatorFor(TabKind.NORMAL, ""))
        assertEquals(OmniboxIndicator.PRIVATE, ChromeLogic.indicatorFor(TabKind.PRIVATE, ""))
    }

    @Test
    fun trailingAffordanceRule() {
        assertEquals(OmniboxTrailing.STOP, ChromeLogic.trailingFor(loading = true, hasPage = true, alwaysShow = false))
        assertEquals(OmniboxTrailing.STOP, ChromeLogic.trailingFor(loading = true, hasPage = false, alwaysShow = true))
        assertEquals(OmniboxTrailing.RELOAD, ChromeLogic.trailingFor(loading = false, hasPage = true, alwaysShow = false))
        assertEquals(OmniboxTrailing.RELOAD, ChromeLogic.trailingFor(loading = false, hasPage = false, alwaysShow = true))
        assertEquals(OmniboxTrailing.NONE, ChromeLogic.trailingFor(loading = false, hasPage = false, alwaysShow = false))
    }

    @Test
    fun omniboxHeightSitsInTheChromeBand() {
        assertEquals(52.dp, ChromeLogic.OmniboxHeight)
        assertTrue(ChromeLogic.OmniboxHeight >= 48.dp)
        assertTrue(ChromeLogic.OmniboxHeight <= 52.dp)
    }

    @Test
    fun homeTitleColorIsTheOnBackgroundToken() {
        // The exact regression: an unset Text color rendered
        // black (#000000) on the #060806 page. The title now
        // names the theme's on-background text token.
        assertEquals(SentinelText, ChromeLogic.HomeTitleColor)
        assertEquals(Color(0xFFE6EDE6), ChromeLogic.HomeTitleColor)
    }
}
