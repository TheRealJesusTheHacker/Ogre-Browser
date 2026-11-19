package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.RelayView
import net.sentinelsafeguard.browserapp.tor.TorConnectionsParsing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tor connections parsing — fixture-pinned against sanitized
 *  control-protocol payloads in the exact shapes the daemon
 *  returns (fingerprints/IPs below are documentation examples,
 *  not real relays). The honesty rule under test: anything the
 *  daemon does not answer stays null (unavailable) — a parser
 *  must never invent a field. */
class TorConnectionsTest {

    private val circuitStatus = """
        12 BUILT BUILD_FLAGS=ONEHOP_TUNNEL,IS_INTERNAL,NEED_CAPACITY PURPOSE=GENERAL ${'$'}AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA~guardone,${'$'}BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB~middleone,${'$'}CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC~exitone TIME_CREATED=2026-11-13T10:00:00.000000
        13 LAUNCHED PURPOSE=HS_CLIENT_REND ${'$'}AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA~guardone
        14 BUILT PURPOSE=GENERAL
    """.trimIndent()

    @Test
    fun circuitStatusParsesHopsInOrderWithPurpose() {
        val circuits = TorConnectionsParsing.parseCircuitStatus(circuitStatus)
        assertEquals(3, circuits.size)
        val built = circuits[0]
        assertEquals("12", built.id)
        assertEquals("BUILT", built.status)
        assertEquals("GENERAL", built.purpose)
        assertEquals(3, built.hops.size)
        assertEquals("guardone", built.hops[0].nickname)
        assertEquals("middleone", built.hops[1].nickname)
        assertEquals("exitone", built.hops[2].nickname)
        assertEquals(
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            built.hops[0].fingerprint,
        )
        // Unanswered at parse time: IP/country stay null.
        assertNull(built.hops[0].ip)
        assertNull(built.hops[0].country)
    }

    @Test
    fun circuitStatusLabelsOnionPurposesVerbatim() {
        val circuits = TorConnectionsParsing.parseCircuitStatus(circuitStatus)
        // The purpose is the daemon's word, carried verbatim —
        // rendezvous circuits are labeled as what they are.
        assertEquals("HS_CLIENT_REND", circuits[1].purpose)
        assertEquals(1, circuits[1].hops.size)
        // A circuit with no path token parses with no hops,
        // never with invented ones.
        assertTrue(circuits[2].hops.isEmpty())
        assertEquals("GENERAL", circuits[2].purpose)
    }

    @Test
    fun circuitStatusToleratesGarbage() {
        assertTrue(TorConnectionsParsing.parseCircuitStatus(null).isEmpty())
        assertTrue(TorConnectionsParsing.parseCircuitStatus("").isEmpty())
        assertTrue(TorConnectionsParsing.parseCircuitStatus("\n\n").isEmpty())
        // A one-token line is skipped, not half-shown.
        assertTrue(TorConnectionsParsing.parseCircuitStatus("junk").isEmpty())
    }

    @Test
    fun streamStatusParsesTargetCircuitAndStatus() {
        val reply = """
            101 SUCCEEDED 12 example.org:443 SOURCE_ADDR=127.0.0.1:51111 PURPOSE=USER
            102 NEW 0 duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczad.onion:443
            103 DETACHED 12 cdn.example.net:80
        """.trimIndent()
        val streams = TorConnectionsParsing.parseStreamStatus(reply)
        assertEquals(3, streams.size)
        assertEquals("example.org:443", streams[0].target)
        assertEquals("12", streams[0].circuitId)
        assertEquals("SUCCEEDED", streams[0].status)
        assertTrue(streams[1].target.endsWith(".onion:443"))
        assertEquals("0", streams[1].circuitId)
        assertTrue(TorConnectionsParsing.parseStreamStatus(null).isEmpty())
        assertTrue(TorConnectionsParsing.parseStreamStatus("1 TWO").isEmpty())
    }

    @Test
    fun orAddressComesFromNsRouterLine() {
        val ns = """
            r guardone AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA= abcdef 2026-11-13 10:00:00 203.0.113.7 0
            s Fast Guard Running Stable V2Dir Valid
        """.trimIndent()
        assertEquals("203.0.113.7", TorConnectionsParsing.parseOrAddressFromNs(ns))
        assertNull(TorConnectionsParsing.parseOrAddressFromNs("s Fast Running"))
        assertNull(TorConnectionsParsing.parseOrAddressFromNs(null))
    }

    @Test
    fun orAddressComesFromDescriptor() {
        val desc = """
            router exitone 198.51.100.23 9001 0 0
            or-address 198.51.100.23:9001
            or-address [2001:db8::23]:9001
        """.trimIndent()
        assertEquals(
            "198.51.100.23",
            TorConnectionsParsing.parseOrAddressFromDesc(desc),
        )
        assertNull(TorConnectionsParsing.parseOrAddressFromDesc("router x 1.2.3.4"))
        assertNull(TorConnectionsParsing.parseOrAddressFromDesc(null))
    }

    @Test
    fun countryOnlyWhenTheDaemonAnswers() {
        assertEquals("DE", TorConnectionsParsing.parseCountry("de"))
        assertEquals("US", TorConnectionsParsing.parseCountry(" US \n"))
        // The bundled daemon ships no GeoIP data: "??" and
        // empty answers are unavailability, not a country.
        assertNull(TorConnectionsParsing.parseCountry("??"))
        assertNull(TorConnectionsParsing.parseCountry(""))
        assertNull(TorConnectionsParsing.parseCountry(null))
        assertNull(TorConnectionsParsing.parseCountry("ZZZ"))
    }

    @Test
    fun parsePathDropsMalformedFingerprints() {
        // F-10 (1.3.1): a hop whose fingerprint slot is not a
        // 40-hex identity is a malformed daemon reply — dropped,
        // never displayed and never interpolated into a GETINFO
        // key by the fetcher. Well-formed hops keep their order.
        val hops = TorConnectionsParsing.parsePath(
            "\$XYZ~bad,\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA~guardone," +
                "\$GGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGG~nothex",
        )
        assertEquals(1, hops.size)
        assertEquals("guardone", hops[0].nickname)
        assertTrue(TorConnectionsParsing.isFingerprint("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"))
        assertTrue(TorConnectionsParsing.isFingerprint("0123456789abcdef0123456789abcdef01234567"))
        assertFalse(TorConnectionsParsing.isFingerprint("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"))
        assertFalse(TorConnectionsParsing.isFingerprint("GGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGGG"))
        assertFalse(TorConnectionsParsing.isFingerprint(""))
    }

    @Test
    fun ipLiteralValidationForGetInfoKeys() {
        // F-10: only IP-shaped tokens may reach the
        // ip-to-country/<ip> GETINFO key.
        assertTrue(TorConnectionsParsing.isIpLiteral("203.0.113.7"))
        assertTrue(TorConnectionsParsing.isIpLiteral("2001:db8::1"))
        assertFalse(TorConnectionsParsing.isIpLiteral("203.0.113.999"))
        assertFalse(TorConnectionsParsing.isIpLiteral("1.2.3"))
        assertFalse(TorConnectionsParsing.isIpLiteral("example.com"))
        assertFalse(TorConnectionsParsing.isIpLiteral("203.0.113.7/24"))
        assertFalse(TorConnectionsParsing.isIpLiteral("a b"))
        assertFalse(TorConnectionsParsing.isIpLiteral(""))
    }

    @Test
    fun enrichFillsOnlyAnsweredFields() {
        val bare = RelayView("FP", "nick", null, null)
        val withIp = TorConnectionsParsing.enrich(bare, "192.0.2.1", null)
        assertEquals("192.0.2.1", withIp.ip)
        assertNull(withIp.country)
        val full = TorConnectionsParsing.enrich(withIp, null, "NL")
        assertEquals("192.0.2.1", full.ip)
        assertEquals("NL", full.country)
        // A later null never erases an answered field.
        assertEquals("NL", TorConnectionsParsing.enrich(full, null, null).country)
    }
}
