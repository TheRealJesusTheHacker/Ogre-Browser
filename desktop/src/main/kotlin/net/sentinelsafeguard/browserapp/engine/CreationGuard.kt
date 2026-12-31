package net.sentinelsafeguard.browserapp.engine

import org.cef.browser.CefBrowser
import java.awt.event.ActionEvent
import java.awt.event.ActionListener
import javax.swing.Timer

// ---------------------------------------------------------------------------
// One tab, one Chromium browser.
//
// JCEF (CefBrowserWr, 152.0.6) creates a tab's browser from a 100 ms
// timer, and asks again on every tick until Chromium reports the
// browser created. Chromium answers in its own time: on a busy disk
// that took seconds, and every tick in between made one more
// complete browser for the same tab — its own renderer process,
// loading the page again, invisible, and never closed, because the
// Java object only remembers the last one. One page on this path was
// measured at 15 loads and 16 renderer processes (about 1.5 GB).
//
// The timer is private to JCEF, so it is reached by reflection and
// its listener wrapped: JCEF's own code still does the work, it is
// only not asked a second time while the first request is running.
// If the field is ever renamed, JCEF simply behaves as before
// (CreationGuardTest pins that it is there).
// ---------------------------------------------------------------------------

internal class CreationGuard(
    private val timer: Timer,
    private val canCreate: () -> Boolean,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : ActionListener {

    private val jcef: Array<ActionListener> = timer.actionListeners
    @Volatile private var askedAt: Long? = null
    val asked: Boolean get() = askedAt != null

    /** Asked for while the browser was still being created. */
    @Volatile var nextUrl: String? = null

    /** Set from Chromium's onAfterCreated. */
    @Volatile var created = false

    /** The tab was closed: do not create anything for it anymore. */
    @Volatile var cancelled = false

    init {
        jcef.forEach { timer.removeActionListener(it) }
        timer.addActionListener(this)
    }

    /** Asks for the browser now. JCEF starts its timer only from
     *  the first paint, and a window that is never painted (the
     *  off-screen one behind a private tab) would wait for ever. */
    fun start() {
        if (!asked) timer.restart()
    }

    override fun actionPerformed(e: ActionEvent) {
        if (!created) {
            // Off screen there is no window to put it in; painting
            // the tab again restarts the timer.
            if (cancelled || !canCreate()) return
            val since = askedAt
            if (since != null && nowMs() - since < GIVE_UP_MS) {
                timer.restart()
                return
            }
            askedAt = nowMs()
        }
        jcef.forEach { it.actionPerformed(e) }
    }

    companion object {
        /** No answer for this long means the request was lost. */
        const val GIVE_UP_MS = 60_000L

        fun install(browser: CefBrowser): CreationGuard? = runCatching {
            val field = browser.javaClass.getDeclaredField("delayedUpdate_").apply { isAccessible = true }
            CreationGuard(field.get(browser) as Timer, { browser.uiComponent?.isDisplayable == true })
        }.onFailure { System.err.println("ogre-engine: creation guard not installed: $it") }.getOrNull()
    }
}
