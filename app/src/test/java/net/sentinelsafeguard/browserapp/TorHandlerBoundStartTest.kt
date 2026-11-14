package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.MainThreadDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** 1.2.2 pins for the Handler-thread discipline behind the Tor
 *  setup chain's GeckoView STARTS — the prefs batch
 *  (GeckoPreferenceController.setGeckoPrefs) and the extension
 *  install (WebExtensionController.ensureBuiltIn).
 *
 *  The owner's 1.2.1 retest (2026-11-14) is the conviction: the
 *  1.2.1 main-thread fix worked — the flow PASSED runtime
 *  creation — and the failure card moved exactly one stage
 *  later: "Failed stage: Tor routing setup — prefs batch could
 *  not start: IllegalThreadStateException: Must be ran on a
 *  thread with a Handler!". Both entry points assert a Handler
 *  thread inside GeckoView (ThreadUtils.assertOnHandlerThread;
 *  bytecode-verified against the shipped GeckoView 160
 *  classes.jar), and the setup sequence runs on TorActivity's
 *  Handler-less "sentinel-tor-activity" executor. Worse, the
 *  install start sat BARE behind the prefs start — prefs fixed
 *  alone, it would have thrown uncaught out of createBlocking
 *  and left the space hanging in STARTING with no card at all.
 *
 *  These pins model GeckoView's rule with a fake start that
 *  throws the device exception verbatim unless it runs on the
 *  simulated Handler thread (a thread named "main"), and hold
 *  the route TorRuntime now takes for every such start:
 *  MainThreadDispatcher (TorRuntime.startOnMainThread). A
 *  source pin then holds the wiring itself — neither start may
 *  exist in TorRuntime.kt outside the routed helper. */
class TorHandlerBoundStartTest {

    /** Simulates a GeckoView Handler-asserting entry point: the
     *  start is legal only on the Handler thread (named "main"
     *  in the sim); from any other thread it throws the exact
     *  exception the owner's phone captured. Records where a
     *  successful start actually ran. */
    private class HandlerBoundStart {
        val startedOn = AtomicReference<String?>(null)

        fun start() {
            val here = Thread.currentThread().name
            if (here != "main") {
                throw IllegalThreadStateException("Must be ran on a thread with a Handler!")
            }
            startedOn.set(here)
        }
    }

    /** The dispatcher wired as TorRuntime wires it: "main" is
     *  the Handler thread; posting runs the block on a fresh
     *  thread of that name. */
    private fun torDispatcher() = MainThreadDispatcher(
        isMainThread = { Thread.currentThread().name == "main" },
        postToMain = { r -> Thread(r, "main").start() },
    )

    /** Runs [block] on a thread named like TorActivity's setup
     *  executor and returns whatever it threw (null on success). */
    private fun onSetupExecutor(block: () -> Unit): Throwable? {
        val thrown = AtomicReference<Throwable?>(null)
        val t = Thread(
            {
                try {
                    block()
                } catch (e: Throwable) {
                    thrown.set(e)
                }
            },
            "sentinel-tor-activity",
        )
        t.start()
        t.join(10_000)
        return thrown.get()
    }

    @Test
    fun convictionDirectStartFromHandlerLessThreadThrowsTheDeviceError() {
        // The sim must actually model the defect: without the
        // route, a start from the setup executor throws the
        // owner's captured error, word for word. (Guards against
        // a vacuous pin that would pass under any wiring.)
        val start = HandlerBoundStart()
        val thrown = onSetupExecutor { start.start() }
        assertTrue(thrown is IllegalThreadStateException)
        assertEquals("Must be ran on a thread with a Handler!", thrown!!.message)
        assertEquals(null, start.startedOn.get())
    }

    @Test
    fun prefsStartFromSetupExecutorIsReroutedToTheHandlerThread() {
        val dispatcher = torDispatcher()
        val start = HandlerBoundStart()
        val thrown = onSetupExecutor { dispatcher.runOnMain { start.start() } }
        assertEquals(null, thrown)
        assertEquals("main", start.startedOn.get())
    }

    @Test
    fun extensionInstallStartUsesTheSameRoute() {
        // ensureBuiltIn carries the same Handler assert as
        // setGeckoPrefs (bytecode-verified); its start must ride
        // the same dispatched route, not a bare call.
        val dispatcher = torDispatcher()
        val install = HandlerBoundStart()
        val thrown = onSetupExecutor { dispatcher.runOnMain { install.start() } }
        assertEquals(null, thrown)
        assertEquals("main", install.startedOn.get())
    }

    @Test
    fun startExceptionOnTheHandlerThreadReachesTheCallerVerbatim() {
        // TorRuntime's PREFS capture ("prefs batch could not
        // start: <class>: <message>") depends on the routed
        // start's exception reaching applyProxyPrefs unchanged —
        // class, message, and instance. Simulate an engine-side
        // refusal thrown by the start itself on the Handler
        // thread.
        val dispatcher = torDispatcher()
        val boom = IllegalStateException("engine refused the batch start")
        val thrown = onSetupExecutor {
            dispatcher.runOnMain<Unit> { throw boom }
        }
        assertSame(boom, thrown)
    }

    @Test
    fun torRuntimeRoutesBothStartsThroughTheDispatcher() {
        // Source pin (IconAndMotionTest pattern): the shipped
        // wiring, not just the mechanism. In TorRuntime.kt —
        //  - setGeckoPrefs occurs exactly once, inside
        //    applyProxyPrefs, inside a startOnMainThread block;
        //  - installer.install( occurs exactly once, inside the
        //    installExtensions helper, itself a startOnMainThread
        //    block;
        //  - installExtensions is what both createBlocking paths
        //    call (fresh create + prefs retry).
        val path = listOf(
            File("src/main/java/net/sentinelsafeguard/browserapp/tor/TorRuntime.kt"),
            File("app/src/main/java/net/sentinelsafeguard/browserapp/tor/TorRuntime.kt"),
        ).firstOrNull { it.isFile }
        assertTrue("TorRuntime.kt not found from ${File("").absolutePath}", path != null)
        val src = path!!.readText()

        assertEquals(
            "setGeckoPrefs must be started exactly once, via the routed block",
            1,
            src.split("GeckoPreferenceController.setGeckoPrefs(").size - 1,
        )
        val prefsFn = src.substring(src.indexOf("private fun applyProxyPrefs"))
            .substringBefore("\n    fun get()")
        assertTrue(
            "applyProxyPrefs must start the batch through startOnMainThread",
            prefsFn.contains("startOnMainThread {") &&
                prefsFn.indexOf("startOnMainThread {") <
                prefsFn.indexOf("GeckoPreferenceController.setGeckoPrefs("),
        )

        assertEquals(
            "installer.install must be called exactly once, inside the routed helper",
            1,
            src.split("installer.install(").size - 1,
        )
        val helperFn = src.substring(src.indexOf("private fun installExtensions"))
            .substringBefore("\n    /** Honors a pending clear-data")
        assertTrue(
            "installExtensions must start the install through startOnMainThread",
            helperFn.contains("startOnMainThread { installer.install(rt) }"),
        )
        assertEquals(
            "both createBlocking paths must call installExtensions",
            2,
            src.split("installExtensions(existing)").size - 1 +
                (src.split("installExtensions(created)").size - 1),
        )
    }
}
