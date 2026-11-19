package net.sentinelsafeguard.browserapp

import androidx.compose.ui.graphics.Color
import java.io.File
import net.sentinelsafeguard.browserapp.ui.ChromeLogic
import net.sentinelsafeguard.browserapp.ui.FavoritesTab
import net.sentinelsafeguard.browserapp.ui.ShieldFace
import net.sentinelsafeguard.browserapp.ui.SubScreen
import net.sentinelsafeguard.browserapp.ui.ToolbarDestination
import net.sentinelsafeguard.browserapp.ui.TorToolbarAction
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins for the 1.3.5 toolbar upgrade (owner order 2026-11-18):
 * Settings and About ride the top toolbar's 3-dot menu,
 * Favorites rides the menu AND its own star button beside the
 * shield — the same arrangement in the main window and in Tor
 * space. The composables render these decisions; what is
 * pinnable in pure logic is pinned here: the overflow's entry
 * set and order, the star's target, each destination's
 * main-window sub-screen, each destination's Tor-space
 * behavior, and which sub-screen a returning Tor space opens.
 */
class ToolbarLogicTest {

    @Test
    fun overflowCarriesFavoritesSettingsAboutInOrder() {
        assertEquals(
            listOf(
                ToolbarDestination.FAVORITES,
                ToolbarDestination.SETTINGS,
                ToolbarDestination.ABOUT,
            ),
            ChromeLogic.OverflowDestinations,
        )
    }

    @Test
    fun starButtonIsTheDirectFavoritesRoute() {
        assertEquals(ToolbarDestination.FAVORITES, ChromeLogic.StarDestination)
    }

    @Test
    fun destinationsOpenTheirMainWindowSubScreens() {
        assertEquals(
            SubScreen.FAVORITES,
            ChromeLogic.subScreenFor(ToolbarDestination.FAVORITES),
        )
        assertEquals(
            SubScreen.SETTINGS,
            ChromeLogic.subScreenFor(ToolbarDestination.SETTINGS),
        )
        assertEquals(
            SubScreen.ABOUT,
            ChromeLogic.subScreenFor(ToolbarDestination.ABOUT),
        )
    }

    @Test
    fun torSpaceKeepsFavoritesInSpaceAndHandsOffSettingsAndAbout() {
        // Favorites stays in Tor space so a tap loads the
        // favorite in the Tor tab, through Tor. Settings and
        // About live in the main process and hand back — the
        // Tor-connections pattern.
        assertEquals(
            TorToolbarAction.OPEN_FAVORITES_IN_SPACE,
            ChromeLogic.torActionFor(ToolbarDestination.FAVORITES),
        )
        assertEquals(
            TorToolbarAction.OPEN_SETTINGS_IN_MAIN,
            ChromeLogic.torActionFor(ToolbarDestination.SETTINGS),
        )
        assertEquals(
            TorToolbarAction.OPEN_ABOUT_IN_MAIN,
            ChromeLogic.torActionFor(ToolbarDestination.ABOUT),
        )
    }

    @Test
    fun torReturnOpensTheRequestedSubScreen() {
        assertNull(ChromeLogic.subScreenForTorReturn(false, false, false))
        assertEquals(
            SubScreen.TOR_CONNECTIONS,
            ChromeLogic.subScreenForTorReturn(true, false, false),
        )
        assertEquals(
            SubScreen.SETTINGS,
            ChromeLogic.subScreenForTorReturn(false, true, false),
        )
        assertEquals(
            SubScreen.ABOUT,
            ChromeLogic.subScreenForTorReturn(false, false, true),
        )
    }

    @Test
    fun torReturnPriorityOrdersTheImpossible() {
        // At most one request flag is set per Tor-space exit by
        // construction; if several ever arrived, connections
        // (the 1.1.1 original) wins, then settings, then about.
        assertEquals(
            SubScreen.TOR_CONNECTIONS,
            ChromeLogic.subScreenForTorReturn(true, true, true),
        )
        assertEquals(
            SubScreen.SETTINGS,
            ChromeLogic.subScreenForTorReturn(false, true, true),
        )
    }

    @Test
    fun shieldIsOutlineAtRestAndSolidOnceItBlocks() {
        // 1.3.6 (owner design correction 2026-11-18): the
        // shield's face follows its own existing protection
        // indication — the blocked-count badge condition.
        // Nothing blocked (no badge) = outline; anything
        // blocked (badge showing) = solid. The two always
        // agree because they are the same condition.
        assertEquals(ShieldFace.OUTLINE, ChromeLogic.shieldFaceFor(0))
        assertEquals(ShieldFace.SOLID, ChromeLogic.shieldFaceFor(1))
        assertEquals(ShieldFace.SOLID, ChromeLogic.shieldFaceFor(250))
    }

    @Test
    fun toolbarIconTintIsTheEstateEmerald() {
        // The shield and the 3-dot button render the Emerald
        // Depth signal green — the #00E676 the badge and the
        // secure indicator already carry — never the implicit
        // default content color that rendered them dark in
        // the owner's 1.3.5 screenshot.
        assertEquals(SentinelGreen, ChromeLogic.ToolbarIconTint)
        assertEquals(Color(0xFF00E676), ChromeLogic.ToolbarIconTint)
    }

    @Test
    fun favoritesTabsCarryYoursThenRecommended() {
        // 1.3.6 (owner order): the Favorites screen's tabs —
        // the user's own first, the bundled Recommendation
        // tab second — one list both spaces render.
        assertEquals(
            listOf(FavoritesTab.YOURS, FavoritesTab.RECOMMENDED),
            ChromeLogic.FavoritesTabs,
        )
    }

    @Test
    fun aboutMenuLabelIsPinnedInBothLocales() {
        fun parseStrings(file: File): Map<String, String> {
            val text = file.readText()
            val out = linkedMapOf<String, String>()
            val re = Regex(
                """<string name="([^"]+)">(.*?)</string>""",
                RegexOption.DOT_MATCHES_ALL,
            )
            for (m in re.findAll(text)) out[m.groupValues[1]] = m.groupValues[2]
            return out
        }
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        val res = candidates.firstOrNull { it.isDirectory }
            ?: error("res dir not found from ${File("").absolutePath}")
        val en = parseStrings(File(res, "values/strings.xml"))
        val es = parseStrings(File(res, "values-es/strings.xml"))
        assertEquals("About", en.getValue("menu_about"))
        assertEquals("Acerca de", es.getValue("menu_about"))
        // The About screen's header title and the Settings
        // section label are the same established wording.
        assertEquals("About", en.getValue("settings_about_section"))
        assertEquals("Acerca de", es.getValue("settings_about_section"))
    }
}
