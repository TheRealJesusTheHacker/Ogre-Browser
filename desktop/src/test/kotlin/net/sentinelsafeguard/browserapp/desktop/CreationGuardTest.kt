package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CreationGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.event.ActionEvent
import javax.swing.Timer

// A tab must get one Chromium browser however long Chromium takes.
class CreationGuardTest {

    private var now = 0L
    private var asked = 0
    private var onScreen = true

    // Like JCEF's: never started here, ticks are delivered by hand.
    private val timer = Timer(100) { asked++ }.apply { isRepeats = false }
    private val guard = CreationGuard(timer, { onScreen }, { now })

    private fun ticks(n: Int) = repeat(n) {
        now += 100
        timer.actionListeners.forEach { it.actionPerformed(ActionEvent(timer, 0, null)) }
    }

    @Test
    fun slowChromiumIsAskedOnce() {
        ticks(150) // 15 seconds without an answer
        assertEquals(1, asked)
        guard.created = true
        ticks(2) // JCEF's own follow-up work runs as before
        assertEquals(3, asked)
    }

    @Test
    fun aLostRequestIsRepeated() {
        ticks(599)
        assertEquals(1, asked)
        ticks(3)
        assertEquals(2, asked)
    }

    @Test
    fun nothingIsCreatedForAClosedOrHiddenTab() {
        onScreen = false
        ticks(3)
        assertEquals(0, asked)
        onScreen = true
        guard.cancelled = true
        ticks(3)
        assertEquals(0, asked)
    }

    /** The window behind a private tab is never painted on Windows,
     *  and only a paint starts JCEF's timer. */
    @Test
    fun startAsksWithoutAPaintAndOnlyOnce() {
        guard.start()
        assertTrue(timer.isRunning)
        timer.stop()
        ticks(1)
        assertEquals(1, asked)
        timer.stop()
        guard.start()
        assertFalse(timer.isRunning)
    }

    @Test
    fun theBundledJcefStillHasTheTimer() {
        val field = Class.forName("org.cef.browser.CefBrowserWr", false, javaClass.classLoader)
            .getDeclaredField("delayedUpdate_")
        assertEquals(Timer::class.java, field.type)
    }
}
