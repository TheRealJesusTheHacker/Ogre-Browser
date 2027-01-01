package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.FilterRules
import net.sentinelsafeguard.browserapp.engine.HttpsPolicy
import net.sentinelsafeguard.browserapp.engine.ParamStrip
import net.sentinelsafeguard.browserapp.engine.RequestHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** An address java.net.URI cannot read is still an address. */
class RequestHostTest {
    private val odd = listOf("a=1|2", "a={x}", "a=100%", "a=b c", "a=^", "a=`", "a=<b>")

    @Test
    fun oddCharactersDoNotHideTheHost() {
        for (q in odd) {
            assertEquals(q, "ad.example", RequestHost.of("https://ad.example/x?$q"))
            assertEquals(q, "ad.example", RequestHost.of("wss://ad.example:8443/x?$q"))
        }
        assertEquals("ad_server.example", RequestHost.of("https://ad_server.example/x"))
        assertEquals("ad.example", RequestHost.of("https://bank.com@ad.example/x|"))
        assertEquals("ad.example", RequestHost.of("https://ad.example?x|"))
        assertEquals("[::1]", RequestHost.of("http://[::1]:80/x|"))
    }

    /** These hold other addresses inside them and go nowhere. */
    @Test
    fun whatHasNoHostStillHasNone() {
        for (u in listOf("", "about:blank", "data:text/html,<a href=https://ad.example/>", "blob:https://ad.example/1|2",
            "javascript:open('https://ad.example/')", "https:///x|")) assertEquals(u, "", RequestHost.of(u))
    }

    @Test
    fun theDecisionsFollow() {
        assertTrue(FilterRules.decide("https://s0.2mdn.net/instream/html5/ima3.js?a|b", FilterRules.ReqType.SCRIPT, "www.zdnet.com") ==
            FilterRules.decide("https://s0.2mdn.net/instream/html5/ima3.js?ab", FilterRules.ReqType.SCRIPT, "www.zdnet.com"))
        assertEquals("https://news.example/?a|b", HttpsPolicy.upgradedUrl("http://news.example/?a|b"))
        assertEquals("https://news.example/?a|b", ParamStrip.strip("https://news.example/?a|b&fbclid=1"))
        assertTrue(RequestHost.isOnion("http://abc.onion/?a|b"))
        assertNull(HttpsPolicy.upgradedUrl("http://abc.onion/?a|b"))
        assertFalse(RequestHost.isOnion("https://news.example/?x=.onion|"))
    }

    /** hostOf alone must not come back into a decision. */
    @Test
    fun theEngineAsksOnlyHere() {
        val dir = listOf("src/main/kotlin", "desktop/src/main/kotlin").map(::File).first { it.isDirectory }
        val found = File(dir, "net/sentinelsafeguard/browserapp/engine").listFiles()!!
            .filter { it.name != "RequestHost.kt" && Regex("UrlLogic\\.(hostOf|isOnion)").containsMatchIn(it.readText()) }
        assertEquals(emptyList<File>(), found)
    }
}
