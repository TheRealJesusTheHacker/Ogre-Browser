package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.MainThreadDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 1.2.1 pins for the main-thread discipline behind TorRuntime's
 *  GeckoRuntime.create. The 1.2.0 device failure, verbatim from
 *  the owner's failure card: create was called on the
 *  "sentinel-tor-activity" executor thread and GeckoView threw
 *  IllegalThreadStateException ("Expected thread 2 (\"main\"),
 *  but running on thread 113") — for BOTH the -profile attempt
 *  and the fallback — so Tor never started. These pins hold the
 *  mechanism that replaced the direct call: create is reached
 *  ONLY through MainThreadDispatcher.runOnMain, which either
 *  runs the block on the main thread or does not run it at all. */
class MainThreadDispatcherTest {

    /** A poster that runs each posted Runnable on a fresh thread
     *  named "main" — the stand-in for the process main looper. */
    private fun simMainPoster(): (Runnable) -> Unit = { r -> Thread(r, "main").start() }

    @Test
    fun offMainCallerRunsTheBlockOnTheMainThread() {
        val dispatcher = MainThreadDispatcher(
            isMainThread = { false },
            postToMain = simMainPoster(),
        )
        val ranOn = AtomicReference<String>()
        val result = dispatcher.runOnMain {
            ranOn.set(Thread.currentThread().name)
            42
        }
        assertEquals(42, result)
        assertEquals("main", ranOn.get())
    }

    @Test
    fun onMainCallerRunsInlineAndNeverPosts() {
        val posted = AtomicBoolean(false)
        val dispatcher = MainThreadDispatcher(
            isMainThread = { true },
            postToMain = { posted.set(true) },
        )
        val caller = Thread.currentThread().name
        val ranOn = dispatcher.runOnMain { Thread.currentThread().name }
        assertEquals(caller, ranOn)
        assertTrue("poster must not run when already on the main thread", !posted.get())
    }

    @Test
    fun blockExceptionReachesTheCallerVerbatim() {
        // TorRuntime's RUNTIME capture depends on this: create's
        // real exception (class + message) must reach the caller
        // unchanged, not wrapped or swallowed — for both attempts.
        val dispatcher = MainThreadDispatcher(
            isMainThread = { false },
            postToMain = simMainPoster(),
        )
        val boom = IllegalThreadStateException(
            "Expected thread 2 (\"main\"), but running on thread 113 (\"sentinel-tor-activity\")",
        )
        try {
            dispatcher.runOnMain<Unit> { throw boom }
            fail("runOnMain must rethrow the block's exception")
        } catch (t: IllegalThreadStateException) {
            assertSame(boom, t)
        }
    }

    @Test
    fun unansweredPostTimesOutInsteadOfHanging() {
        val dispatcher = MainThreadDispatcher(
            isMainThread = { false },
            postToMain = { /* the main thread never answers */ },
            timeoutMs = 150,
        )
        val started = System.nanoTime()
        try {
            dispatcher.runOnMain { 1 }
            fail("runOnMain must time out when the posted block never runs")
        } catch (t: IllegalStateException) {
            assertTrue(t.message!!.contains("150"))
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("the wait must be bounded, was ${elapsedMs}ms", elapsedMs < 5_000)
    }
}
