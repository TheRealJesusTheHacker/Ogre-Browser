package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.TorWebRtcGuard
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tor.OnionGate
import net.sentinelsafeguard.browserapp.tor.TorProcessHost
import net.sentinelsafeguard.browserapp.tor.TorSessionWipe
import net.sentinelsafeguard.browserapp.tor.TorStartGeneration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

// ---------------------------------------------------------------------------
// Desktop 1.1.1 Tor fix pins (audit TOR-AUDIT-DESKTOP-1.3.1,
// findings D-01..D-05; D-06's probe pin is SocksProbeTest).
// The pure decisions are pinned directly; the JCEF-bound wiring
// (which no unit JVM here can run) is pinned by source, in the
// same style as Android 1.3.1's SocksProbeTest source pin — the
// shipped code must actually contain the gates the pure logic
// decides.
// ---------------------------------------------------------------------------

class TorFixes111Test {

    // -- D-01: the onion gate decision --------------------------------

    @Test
    fun onionGateRoutesOnionOutsideTorSpace() {
        assertEquals(
            OnionGate.Decision.ROUTE_TO_TOR,
            OnionGate.decide(TabKind.NORMAL, "http://abcxyz.onion/"),
        )
        assertEquals(
            OnionGate.Decision.ROUTE_TO_TOR,
            OnionGate.decide(TabKind.PRIVATE, "https://sub.abcxyz.onion/path?q=1"),
        )
        assertEquals(
            OnionGate.Decision.ROUTE_TO_TOR,
            OnionGate.decide(TabKind.NORMAL, "http://ABCXYZ.ONION/"),
        )
    }

    @Test
    fun onionGateAllowsTorSpaceAndOrdinaryUrls() {
        // Tor space: onion is the normal case.
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.TOR, "http://abcxyz.onion/"),
        )
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.TOR, "https://example.com/"),
        )
        // Ordinary URLs outside Tor space are untouched.
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.NORMAL, "https://example.com/"),
        )
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.PRIVATE, "http://127.0.0.1:8080/local"),
        )
        // "onion" in a path or as a subdomain label is not an
        // onion host.
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.NORMAL, "https://example.com/onion"),
        )
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.NORMAL, "https://onion.example.com/"),
        )
        assertEquals(
            OnionGate.Decision.ALLOW,
            OnionGate.decide(TabKind.NORMAL, ""),
        )
    }

    // -- D-02: the WebRTC guard state ---------------------------------

    @Test
    fun webRtcGuardHoldsLoadsUntilVerified() {
        val guard = TorWebRtcGuard()
        assertEquals(TorWebRtcGuard.State.PENDING, guard.state)
        assertFalse(guard.mayLoadRealUrl)
        assertTrue(guard.mayCreateBrowser)
        // An early (pre-browser, possibly wrong-thread) failure
        // is not a verdict: the guard stays pending for the
        // CEF UI-thread attempt.
        guard.recordEarlyAttempt("refused: thread")
        assertEquals(TorWebRtcGuard.State.PENDING, guard.state)
        assertFalse(guard.mayLoadRealUrl)
        // The verdict attempt succeeds: loads are released.
        guard.recordVerdictAttempt(null)
        assertEquals(TorWebRtcGuard.State.APPLIED, guard.state)
        assertTrue(guard.mayLoadRealUrl)
        assertNull(guard.failureDetail)
    }

    @Test
    fun webRtcGuardEarlySuccessAppliesImmediately() {
        val guard = TorWebRtcGuard()
        guard.recordEarlyAttempt(null)
        assertEquals(TorWebRtcGuard.State.APPLIED, guard.state)
        assertTrue(guard.mayLoadRealUrl)
    }

    @Test
    fun webRtcGuardVerdictFailureIsTerminalAndFailClosed() {
        val guard = TorWebRtcGuard()
        guard.recordEarlyAttempt("refused: thread")
        guard.recordVerdictAttempt("refused: policy locked")
        assertEquals(TorWebRtcGuard.State.FAILED, guard.state)
        assertFalse(guard.mayLoadRealUrl)
        assertFalse(guard.mayCreateBrowser)
        assertEquals("refused: policy locked", guard.failureDetail)
        // Terminal: no later attempt revives or re-fails it.
        guard.recordVerdictAttempt(null)
        assertEquals(TorWebRtcGuard.State.FAILED, guard.state)
        guard.recordEarlyAttempt(null)
        assertEquals(TorWebRtcGuard.State.FAILED, guard.state)
    }

    // -- D-04: the session wipe ----------------------------------------

    private fun populatedSessionDir(): File {
        val dir = Files.createTempDirectory("ogre-tor-session-test").toFile()
        for (name in listOf(
            TorProcessHost.SESSION_FILE,
            TorProcessHost.LIVE_FILE,
            TorProcessHost.COMMANDS_FILE,
            TorProcessHost.STATUS_FILE,
            TorProcessHost.CHILD_LOG,
            TorProcessHost.PORT_FILE,
            TorProcessHost.STOP_FILE,
            "cef.log",
        )) {
            File(dir, name).writeText("x")
        }
        File(dir, "cef").mkdirs()
        File(dir, "cef/cache.bin").writeText("x")
        File(dir, "jcef").mkdirs()
        File(dir, "jcef/native.bin").writeText("x")
        return dir
    }

    @Test
    fun childSideWipeLeavesOnlyStatusAndLog() {
        val dir = populatedSessionDir()
        try {
            TorSessionWipe.wipeChildSide(dir)
            val remaining = dir.list()?.toSet() ?: emptySet()
            assertEquals(
                setOf(TorProcessHost.STATUS_FILE, TorProcessHost.CHILD_LOG),
                remaining,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fullWipeEmptiesTheSessionDirectory() {
        val dir = populatedSessionDir()
        try {
            TorSessionWipe.wipeAll(dir)
            assertTrue(dir.exists())
            assertEquals(0, dir.list()?.size ?: -1)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Windows does not delete a file another process holds open;
     *  the wipe has to outlast the helpers of a crashed child. */
    @Test
    fun wipeOutlastsFilesStillHeldByDyingHelpers() {
        val dir = java.nio.file.Files.createTempDirectory("ogre-wipe-held").toFile()
        val held = File(dir, "cef/Default/History").apply { parentFile.mkdirs(); writeText("tor url") }
        val open = java.io.RandomAccessFile(held, "rw")
        val release = Thread { Thread.sleep(700); open.close() }.apply { start() }
        try {
            TorSessionWipe.wipeAll(dir)
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        } finally {
            release.join()
            dir.deleteRecursively()
        }
    }

    @Test
    fun wipeToleratesAMissingDirectory() {
        val missing = File(
            Files.createTempDirectory("ogre-tor-wipe-test").toFile(),
            "no-such-dir",
        )
        TorSessionWipe.wipeAll(missing)
        TorSessionWipe.wipeChildSide(missing)
    }

    // -- D-05: the start generation ------------------------------------

    @Test
    fun generationSupersedesAcrossStopStart() {
        val gen = TorStartGeneration()
        val first = gen.begin()
        assertTrue(gen.isCurrent(first))
        // stop(): the running worker's generation dies.
        gen.invalidate()
        assertFalse(gen.isCurrent(first))
        // start(): a new generation; the old worker stays stale
        // even though a session is running again (the D-05 race).
        val second = gen.begin()
        assertTrue(gen.isCurrent(second))
        assertFalse(gen.isCurrent(first))
        // And a later stop kills the second worker's claim too.
        gen.invalidate()
        assertFalse(gen.isCurrent(second))
        assertFalse(gen.isCurrent(0L))
    }

    // -- wiring source pins ---------------------------------------------

    private fun source(vararg candidates: String): String {
        val path = candidates.map { File(it) }.firstOrNull { it.isFile }
        assertTrue(
            "none of ${candidates.toList()} found from ${File("").absolutePath}",
            path != null,
        )
        return path!!.readText()
    }

    private fun mainSource(rel: String): String = source(
        "src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
        "desktop/src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
    )

    @Test
    fun d01WiringLoadFunnelAndEngineBackstop() {
        val controller = mainSource("desktop/BrowserController.kt")
        // The funnel asks the gate and routes.
        assertTrue(controller.contains("OnionGate.decide(tab.kind, url)"))
        assertTrue(controller.contains("routeOnionToTor"))
        // The gate runs in load() BEFORE the URL is recorded on
        // the tab (the recording line must come after the gate).
        val loadBody = controller.substringAfter("fun load(tab: TabState, url: String)")
        assertTrue(
            loadBody.indexOf("OnionGate.decide") <
                loadBody.indexOf("tabStore.update(tab.id)"),
        )
        // Engine backstop: the main process cancels onion
        // navigations in onBeforeBrowse; the child is exempt.
        val cefHost = mainSource("engine/CefHost.kt")
        assertTrue(cefHost.contains("!config.torChild && RequestHost.isOnion(request.url"))
    }

    @Test
    fun d02WiringGuardIsVerifiedAndFailClosed() {
        val cefHost = mainSource("engine/CefHost.kt")
        // Apply AND verify: the attempt reads the value back.
        assertTrue(cefHost.contains("attemptTorWebRtcPolicy"))
        assertTrue(cefHost.contains("getPreference(\"webrtc.ip_handling_policy\")"))
        // Held loads while unverified; failure reported out.
        assertTrue(cefHost.contains("heldTorLoads"))
        assertTrue(cefHost.contains("onTorWebRtcGuardFailed"))
        // The child turns the failure into a FAILED exit.
        val child = mainSource("tor/TorWindowController.kt")
        assertTrue(child.contains("override fun onTorWebRtcGuardFailed"))
    }

    @Test
    fun d03WiringChildProbesBeforeTheEngineExists() {
        val childMain = mainSource("desktop/TorChildMain.kt")
        val probeAt = childMain.indexOf("SocksProbe.probe")
        val controllerAt = childMain.indexOf("TorWindowController(")
        assertTrue("child must probe the SOCKS port", probeAt >= 0)
        assertTrue("probe must precede controller/engine creation", probeAt < controllerAt)
    }

    @Test
    fun d04WiringBothProcessesWipeTheSession() {
        val host = mainSource("tor/TorProcessHost.kt")
        // Parent: full wipe on exit-observation and on
        // clearSessionFiles (two call sites of wipeAll).
        assertTrue(
            host.split("TorSessionWipe.wipeAll").size - 1 >= 2,
        )
        val child = mainSource("tor/TorWindowController.kt")
        assertTrue(child.contains("TorSessionWipe.wipeChildSide"))
    }

    @Test
    fun d05WiringManagerGuardsOnGeneration() {
        val manager = mainSource("tor/DesktopTorManager.kt")
        assertTrue(manager.contains("TorStartGeneration"))
        assertTrue(manager.contains("dispatchIfCurrent"))
        assertTrue(manager.contains("generation.invalidate()"))
    }

    @Test
    fun d06WiringSharedCopyNamesTheHandshake() {
        val torLogic = source(
            "../app/src/main/java/net/sentinelsafeguard/browserapp/tor/TorLogic.kt",
            "app/src/main/java/net/sentinelsafeguard/browserapp/tor/TorLogic.kt",
        )
        assertTrue(torLogic.contains("(b) a successful SOCKS5 handshake probe"))
        assertTrue(
            torLogic.contains(
                "\"SOCKS5 handshake probe to 127.0.0.1:\${event.port} failed after READY\"",
            ),
        )
        assertFalse(torLogic.contains("\"TCP probe to 127.0.0.1"))
    }
}
