package net.sentinelsafeguard.browserapp.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Desktop 1.6.0: the first window never opens past the screen edge.
class WindowFit160Test {

    @Test
    fun bigScreenKeepsPreferredSizeFloating() {
        val d = WindowFit.decide(1280f, 860f, 2560f, 1400f)
        assertEquals(1280f, d.width)
        assertEquals(860f, d.height)
        assertFalse(d.maximized)
    }

    @Test
    fun smallScreenOpensMaximizedAndNeverOversized() {
        // The CI runner's 1024x768 display (taskbar excluded).
        val d = WindowFit.decide(1280f, 860f, 1024f, 720f)
        assertTrue(d.maximized)
        assertTrue(d.width <= 1024f * WindowFit.MAX_FRACTION)
        assertTrue(d.height <= 720f * WindowFit.MAX_FRACTION)
    }

    @Test
    fun laptopAt150PercentScalingIsMaximized() {
        // 1920x1080 @150% -> 1280x~690 usable dp.
        assertTrue(WindowFit.decide(1280f, 860f, 1280f, 690f).maximized)
    }

    @Test
    fun unknownScreenFallsBackToPreferred() {
        val d = WindowFit.decide(1180f, 820f, 0f, 0f)
        assertEquals(1180f, d.width)
        assertFalse(d.maximized)
    }
}
