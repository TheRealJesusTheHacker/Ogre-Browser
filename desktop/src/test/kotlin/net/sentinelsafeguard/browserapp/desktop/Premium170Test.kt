package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.ui.graphics.Color
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.ui.hostRange
import net.sentinelsafeguard.browserapp.ui.restingAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Desktop 1.7.0: the look, and an engine that calls nobody.
class Premium170Test {

    private fun source(rel: String) = "src/main/kotlin/net/sentinelsafeguard/browserapp/$rel".let { p ->
        listOf(p, "desktop/$p").map(::File).first { it.isFile }.readText()
    }

    @Test
    fun anUntouchedAddressNamesItsHost() {
        assertEquals("example.com", restingAddress("https://example.com/"))
        assertEquals("example.com/a/b", restingAddress("https://example.com/a/b"))
        assertEquals("", restingAddress(""))
        val shown = restingAddress("https://login.example.com/evil.org?x=1")
        assertEquals("login.example.com", shown.substring(hostRange(shown)!!))
        assertNull(hostRange(""))
    }

    /** Only https may go unsaid: the user must see everything else. */
    @Test
    fun plainHttpStaysSpelledOut() {
        assertEquals("http://example.com/", restingAddress("http://example.com/"))
        val shown = restingAddress("http://example.com/")
        assertEquals("example.com", shown.substring(hostRange(shown)!!))
    }

    /** The part before the @ is not the host. */
    @Test
    fun aNameBeforeTheHostIsNotShownAsTheHost() {
        val shown = restingAddress("https://bank.com@evil.example/")
        val r = hostRange(shown)
        assertTrue(r == null || shown.substring(r) == "evil.example")
    }

    @Test
    fun windowsColorIsBlueGreenRed() {
        assertEquals(0x00332211, DarkFrame.colorRef(Color(0xFF112233)))
    }

    /** Drawn inside the main window, menus end up behind the page. */
    @Test
    fun bothProcessesOpenMenusAsWindows() {
        val main = source("desktop/Main.kt")
        assertTrue(main.indexOf("compose.layers.type") in 1 until main.indexOf("TorChildArgs.isChild"))
        for (w in listOf("desktop/Main.kt", "desktop/TorChildMain.kt")) {
            assertTrue(w, source(w).contains("DarkFrame.install(window)"))
        }
    }

    @Test
    fun theEngineCallsNobodyByItself() {
        val on = CefHost.QUIET_ENGINE.toList()
        for (s in listOf("--disable-background-networking", "--disable-component-update", "--disable-domain-reliability",
            "--disable-sync", "--no-pings", "--gaia-url=https://0.0.0.0/")) assertTrue(s, s in on)
        assertTrue(source("engine/CefHost.kt").contains("builder.addJcefArgs(*QUIET_ENGINE)"))
    }
}
