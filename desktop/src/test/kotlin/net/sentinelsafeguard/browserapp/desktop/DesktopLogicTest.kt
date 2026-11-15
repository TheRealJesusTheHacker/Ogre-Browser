package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.Blocklist
import net.sentinelsafeguard.browserapp.engine.HttpsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// ---------------------------------------------------------------------------
// Desktop-only logic pins: the domain blocklist (generated from
// the Android tree's bundled filter lists) and the HTTPS upgrade
// policy the JCEF host enforces. Shared-model behavior is pinned
// by the reused Android suites; this file pins only what the
// desktop edition itself adds.
// ---------------------------------------------------------------------------

class DesktopLogicTest {

    @Test
    fun blocklistShipsTheBundledLists() {
        // The generated list carries the phone lists' host-wide
        // rules (uBlock's bundled set): tens of thousands of
        // hosts, not a token sample.
        assertTrue("blocklist size was ${Blocklist.size}", Blocklist.size > 50_000)
    }

    @Test
    fun blocklistBlocksKnownTrackers() {
        assertTrue(Blocklist.isBlocked("google-analytics.com"))
        assertTrue(Blocklist.isBlocked("doubleclick.net"))
        assertTrue(Blocklist.isBlocked("pagead2.googlesyndication.com"))
    }

    @Test
    fun blocklistBlocksSubdomainsByParentWalk() {
        assertTrue(Blocklist.isBlocked("www.google-analytics.com"))
        assertTrue(Blocklist.isBlocked("sb.scorecardresearch.com"))
    }

    @Test
    fun blocklistLeavesOrdinarySitesAlone() {
        assertFalse(Blocklist.isBlocked("example.org"))
        assertFalse(Blocklist.isBlocked("mozilla.org"))
        assertFalse(Blocklist.isBlocked("duckduckgo.com"))
        assertFalse(Blocklist.isBlocked("wikipedia.org"))
        assertFalse(Blocklist.isBlocked(""))
    }

    @Test
    fun httpsUpgradesRemoteHttp() {
        assertEquals(
            "https://example.com/page",
            HttpsPolicy.upgradedUrl("http://example.com/page"),
        )
        assertTrue(HttpsPolicy.shouldUpgrade("http://example.com/"))
    }

    @Test
    fun httpsLeavesLocalAndOnionAlone() {
        assertNull(HttpsPolicy.upgradedUrl("http://localhost:8080/"))
        assertNull(HttpsPolicy.upgradedUrl("http://127.0.0.1:9000/x"))
        assertNull(HttpsPolicy.upgradedUrl("http://example.onion/"))
        assertNull(HttpsPolicy.upgradedUrl("http://abcdefghijklmnop.onion/path"))
    }

    @Test
    fun httpsLeavesHttpsAndInternalAlone() {
        assertNull(HttpsPolicy.upgradedUrl("https://example.com/"))
        assertNull(HttpsPolicy.upgradedUrl("about:blank"))
        assertNull(HttpsPolicy.upgradedUrl(""))
    }

    // -- Tor payload platform pins (1.0.2) --------------------------
    // Through 1.0.1 the desktop shipped the LINUX Tor bundle in the
    // Windows package and Tor could never start there (CreateProcess
    // error=193). These pins hold the per-platform payload contract
    // the build provisions and the runtime extracts.

    @Test
    fun torPayloadWindowsIsTheWindowsExpertBundle() {
        assertEquals(
            "tor-expert-bundle-windows-x86_64-16.0.1",
            net.sentinelsafeguard.browserapp.tor.TorPayload.bundleMarker(true),
        )
        assertEquals(
            "tor/tor.exe",
            net.sentinelsafeguard.browserapp.tor.TorPayload.binaryRel(true),
        )
        // The Windows tor.exe is statically linked (import table:
        // system DLLs + UCRT only), so the bundle ships no DLLs —
        // the payload is the exe plus the GeoIP data.
        assertEquals(
            listOf("tor/tor.exe", "data/geoip", "data/geoip6"),
            net.sentinelsafeguard.browserapp.tor.TorPayload.payloadFiles(true),
        )
    }

    @Test
    fun torPayloadLinuxIsTheLinuxExpertBundle() {
        assertEquals(
            "tor-expert-bundle-linux-x86_64-16.0.1",
            net.sentinelsafeguard.browserapp.tor.TorPayload.bundleMarker(false),
        )
        assertEquals(
            "tor/tor",
            net.sentinelsafeguard.browserapp.tor.TorPayload.binaryRel(false),
        )
        assertEquals(
            listOf(
                "tor/tor",
                "tor/libcrypto.so.3",
                "tor/libssl.so.3",
                "tor/libevent-2.1.so.7",
                "data/geoip",
                "data/geoip6",
            ),
            net.sentinelsafeguard.browserapp.tor.TorPayload.payloadFiles(false),
        )
    }
}
