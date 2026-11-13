package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.tor.TorEvent
import net.sentinelsafeguard.browserapp.tor.TorFailureDetail
import net.sentinelsafeguard.browserapp.tor.TorFailureStage
import net.sentinelsafeguard.browserapp.tor.TorReadiness
import net.sentinelsafeguard.browserapp.tor.TorStatus
import net.sentinelsafeguard.browserapp.tor.TorTabSync
import net.sentinelsafeguard.browserapp.tor.TorTransportState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Tor readiness, fail-closed, sync, and proxy validation — the
 *  pure rules the Tor feature's safety stands on. */
class TorLogicTest {

    private fun torTab(id: String, url: String = "") =
        TabState(id = id, kind = TabKind.TOR, url = url, title = "t-$id")

    // -- readiness ---------------------------------------------------

    @Test
    fun readyRequiresBroadcastOnAndSuccessfulProbe() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        assertEquals(TorStatus.STARTING, s.status)
        // Probe alone is not ready.
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(true, 9050))
        assertFalse(s.isReady)
        // Broadcast ON after a good probe completes readiness.
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        assertTrue(s.isReady)
        assertEquals(9050, s.socksPort)
    }

    @Test
    fun broadcastOnAloneIsNotReady() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        assertFalse(s.isReady)
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(true, 9150))
        assertTrue(s.isReady)
    }

    @Test
    fun probeFailureAfterReadyIsFailClosed() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(true, 9050))
        assertTrue(s.isReady)
        val ready = s
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(false, 9050))
        assertFalse(s.isReady)
        assertEquals(TorStatus.FAILED, s.status)
        assertTrue(TorReadiness.leftReady(ready, s))
        assertEquals(
            listOf("a", "b"),
            TorReadiness.torTabIdsToClose(listOf(torTab("a"), torTab("b"))),
        )
    }

    @Test
    fun leavingReadyOnOffBroadcastIsDetected() {
        var s = TorTransportState(status = TorStatus.READY, broadcastStatus = "ON", probeOk = true, socksPort = 9050)
        val off = TorReadiness.reduce(s, TorEvent.Broadcast("OFF"))
        assertEquals(TorStatus.OFF, off.status)
        assertTrue(TorReadiness.leftReady(s, off))
        val err = TorReadiness.reduce(s, TorEvent.Error("boom"))
        assertEquals(TorStatus.FAILED, err.status)
        assertTrue(TorReadiness.leftReady(s, err))
        val stopping = TorReadiness.reduce(s, TorEvent.Broadcast("STOPPING"))
        assertTrue(TorReadiness.leftReady(s, stopping))
    }

    @Test
    fun invalidProbePortIsIgnored() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(true, -1))
        assertFalse(s.isReady)
    }

    // -- TorProxy validation ------------------------------------------

    @Test
    fun torProxyRefusesNonLoopbackAndBadPorts() {
        TorProxy("127.0.0.1", 9050)
        TorProxy("localhost", 1)
        TorProxy("::1", 65535)
        try {
            TorProxy("192.168.1.10", 9050)
            fail("non-loopback TorProxy must be unconstructable")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            TorProxy("example.com", 9050)
            fail("remote-host TorProxy must be unconstructable")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            TorProxy("127.0.0.1", 0)
            fail("port 0 must be refused")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            TorProxy("127.0.0.1", 70000)
            fail("port >65535 must be refused")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun torSpecPathRefusesRemoteProxy() {
        // SessionContexts.specFor is the path a session is built
        // through; a remote TorProxy cannot even reach it.
        try {
            net.sentinelsafeguard.browserapp.tabs.SessionContexts.specFor(
                TabKind.TOR, "t1", TorProxy("10.0.0.2", 9050),
            )
            fail("specFor with a remote proxy must throw")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // -- UrlLogic onion -------------------------------------------------

    @Test
    fun onionDetection() {
        assertTrue(UrlLogic.isOnion("http://abcxyz.onion/page"))
        assertTrue(UrlLogic.isOnion("https://sub.abc.onion/"))
        assertFalse(UrlLogic.isOnion("https://example.com/onion"))
        assertFalse(UrlLogic.isOnion("https://onion.example.com/"))
        assertFalse(UrlLogic.isOnion(""))
    }

    // -- TorTabSync -----------------------------------------------------

    @Test
    fun syncRoundTripPreservesTorTabsOnly() {
        val tabs = listOf(
            torTab("a", "http://x.onion/").copy(title = "X"),
            TabState(id = "n1", kind = TabKind.NORMAL, url = "https://example.com"),
            torTab("b", "https://y.example"),
        )
        val json = TorTabSync.serialize(tabs, "b")
        val (parsed, selected) = TorTabSync.parse(json)
        assertEquals(listOf("a", "b"), parsed.map { it.id })
        assertTrue(parsed.all { it.kind == TabKind.TOR })
        assertEquals("X", parsed.first().title)
        assertEquals("b", selected)
    }

    @Test
    fun syncParseRefusesNonTorKinds() {
        val hostile = """{"tabs":[{"id":"x","kind":"NORMAL","url":"https://e.example","title":""}], "selectedId":"x"}"""
        try {
            TorTabSync.parse(hostile)
            fail("non-TOR entries must be refused")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun syncMergeReplacesTorAndKeepsOthers() {
        val current = listOf(
            TabState(id = "n1", kind = TabKind.NORMAL, url = "https://a.example"),
            torTab("old", "https://old.example"),
        )
        val imported = listOf(torTab("new", "https://new.example"))
        val merged = TorTabSync.merge(current, imported)
        assertEquals(listOf("n1", "new"), merged.map { it.id })
        // Duplicate imported ids collapse.
        val dup = TorTabSync.merge(current, imported + imported)
        assertEquals(2, dup.size)
    }

    @Test
    fun syncParseHandlesEmptyAndMissingTabs() {
        // A wiped or truncated sync file parses to an empty Tor
        // list (TorSyncFile additionally catches corrupt JSON and
        // maps it to empty — a bad file never becomes foreign tabs).
        val (tabs, selected) = TorTabSync.parse("{}")
        assertTrue(tabs.isEmpty())
        assertNull(selected)
        val (tabs2, _) = TorTabSync.parse("""{"tabs":[],"selectedId":null}""")
        assertTrue(tabs2.isEmpty())
    }

    @Test
    fun syncParseDropsUnknownSelection() {
        val json = TorTabSync.serialize(listOf(torTab("a")), "missing")
        val (_, selected) = TorTabSync.parse(json)
        assertNull(selected)
    }

    // -- TabStore Tor reopen ---------------------------------------------

    @Test
    fun reopenTorTabAfterTransportDropsIsRefused() {
        var n = 0
        val store = TabStore(
            torTransportReady = true,
            idFactory = { "tab-${n++}" },
            clock = { 1L },
        )
        val tor = store.open(TabKind.TOR, "http://x.onion/")!!
        store.close(tor.id)
        assertTrue(store.canReopenClosed)
        store.torTransportReady = false
        assertNull(store.reopenClosed())
    }

    @Test
    fun importTorTabsReplacesSetAndSelects() {
        var n = 0
        val store = TabStore(idFactory = { "tab-${n++}" }, clock = { 1L })
        store.open(TabKind.NORMAL)
        store.importTorTabs(listOf(torTab("t1", "https://a.example"), torTab("t2")), "t2")
        assertEquals("t2", store.selectedId)
        assertEquals(2, store.tabsOfKind(TabKind.TOR).size)
        // Non-TOR imports are ignored by the store import.
        store.importTorTabs(listOf(TabState(id = "bad", kind = TabKind.NORMAL)))
        assertEquals(0, store.tabsOfKind(TabKind.TOR).size)
        assertEquals(1, store.tabs.size)
    }

    @Test
    fun removeAllTorTabsPurgesClosedStack() {
        var n = 0
        val store = TabStore(
            torTransportReady = true,
            idFactory = { "tab-${n++}" },
            clock = { 1L },
        )
        val tor = store.open(TabKind.TOR)!!
        store.open(TabKind.NORMAL)
        val removed = store.removeAllTorTabs()
        assertEquals(listOf(tor.id), removed.map { it.id })
        assertTrue(store.tabs.none { it.kind == TabKind.TOR })
        store.torTransportReady = true
        // A removed Tor tab is not in the closed stack (it was
        // removed, not closed) — reopen yields nothing Tor.
        val reopened = store.reopenClosed()
        assertTrue(reopened == null || reopened.kind != TabKind.TOR)
    }

    // -- failure detail (1.1.1): stage + captured error -----------

    @Test
    fun errorEventCarriesItsStageAndCapturedError() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        val detail = TorFailureDetail(
            TorFailureStage.SERVICE_START,
            "Unable to start tor: file not found",
        )
        s = TorReadiness.reduce(s, TorEvent.Error("daemon said no", detail))
        assertEquals(TorStatus.FAILED, s.status)
        assertEquals(detail, s.failure)
        assertEquals(
            "stage=service-start error=Unable to start tor: file not found",
            s.failure!!.describe(),
        )
    }

    @Test
    fun errorEventWithoutDetailDefaultsToServiceStartStage() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.Error("boom"))
        assertEquals(TorStatus.FAILED, s.status)
        assertEquals(TorFailureStage.SERVICE_START, s.failure!!.stage)
        assertEquals("boom", s.failure!!.error)
    }

    @Test
    fun probeFailureAfterReadyIsStagedAsSocksProbe() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(true, 9050))
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        assertTrue(s.isReady)
        s = TorReadiness.reduce(s, TorEvent.ProbeResult(false, 9050))
        assertEquals(TorStatus.FAILED, s.status)
        assertEquals(TorFailureStage.SOCKS_PROBE, s.failure!!.stage)
    }

    @Test
    fun failureClearsOnNewStartAndOnReady() {
        var s = TorTransportState()
        s = TorReadiness.reduce(s, TorEvent.Error("boom"))
        assertTrue(s.failure != null)
        s = TorReadiness.reduce(s, TorEvent.StartRequested)
        assertNull(s.failure)
        s = TorReadiness.reduce(s, TorEvent.Error("boom"))
        s = TorReadiness.reduce(s, TorEvent.Broadcast("ON"))
        assertNull(s.failure)
    }

    @Test
    fun failureStageKeysAreStable() {
        assertEquals("service-start", TorFailureDetail.stageKey(TorFailureStage.SERVICE_START))
        assertEquals("broadcast-wait", TorFailureDetail.stageKey(TorFailureStage.BROADCAST_WAIT))
        assertEquals("socks-probe", TorFailureDetail.stageKey(TorFailureStage.SOCKS_PROBE))
        assertEquals("prefs", TorFailureDetail.stageKey(TorFailureStage.PREFS))
        assertEquals("runtime", TorFailureDetail.stageKey(TorFailureStage.RUNTIME))
    }
}
