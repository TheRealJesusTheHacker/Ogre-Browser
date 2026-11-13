package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.ui.InsetsLogic
import net.sentinelsafeguard.browserapp.ui.InsetsSurface
import org.junit.Assert.assertEquals
import org.junit.Test

/** The insets consumption map (1.1.1, WS2) — the owner's
 *  standing rule pinned as data: a ROOT surface consumes top
 *  (status bar), bottom (navigation bar), and sides (cutout);
 *  sheet content consumes bottom + sides (its frame owns the
 *  top); fullscreen media consumes nothing while the bars are
 *  hidden by the window controller. If a future surface drops
 *  a bar, this test is the tripwire. */
class InsetsLogicTest {

    @Test
    fun rootConsumesEveryBar() {
        assertEquals(
            Triple(true, true, true),
            InsetsLogic.consumption(InsetsSurface.ROOT),
        )
    }

    @Test
    fun sheetContentConsumesBottomAndSidesOnly() {
        assertEquals(
            Triple(false, true, true),
            InsetsLogic.consumption(InsetsSurface.SHEET_CONTENT),
        )
    }

    @Test
    fun fullBleedConsumesNothing() {
        assertEquals(
            Triple(false, false, false),
            InsetsLogic.consumption(InsetsSurface.FULL_BLEED),
        )
    }
}
