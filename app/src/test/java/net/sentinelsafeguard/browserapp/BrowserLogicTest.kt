package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tabs.NavTarget
import net.sentinelsafeguard.browserapp.tabs.PrivacyRules
import net.sentinelsafeguard.browserapp.tabs.SchemeClass
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.ShieldCounts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tab store, URL logic, session contexts, shield aggregation —
 *  the pure rules the whole browser stands on. */
class BrowserLogicTest {

    private fun store(): TabStore {
        var n = 0
        return TabStore(idFactory = { "tab-${n++}" }, clock = { 1000L })
    }

    @Test
    fun openSelectsTheNewTab() {
        val s = store()
        val a = s.open(TabKind.NORMAL)!!
        val b = s.open(TabKind.PRIVATE)!!
        assertEquals(b.id, s.selectedId)
        assertEquals(listOf(a, b), s.tabs)
    }

    @Test
    fun torTabsAreRefusedUntilTheTransportIsReady() {
        val s = store()
        assertNull(s.open(TabKind.TOR))
        assertTrue(s.tabs.isEmpty())
        s.torTransportReady = true
        assertTrue(s.open(TabKind.TOR) != null)
    }

    @Test
    fun closeMovesSelectionToNearestSurvivor() {
        val s = store()
        val a = s.open(TabKind.NORMAL)!!
        val b = s.open(TabKind.NORMAL)!!
        val c = s.open(TabKind.NORMAL)!!
        s.select(b.id)
        s.close(b.id)
        assertEquals(c.id, s.selectedId)
        s.close(c.id)
        assertEquals(a.id, s.selectedId)
        s.close(a.id)
        assertNull(s.selectedId)
    }

    @Test
    fun reopenRestoresLastClosedFirst() {
        val s = store()
        val a = s.open(TabKind.NORMAL, "https://a.example")!!
        val b = s.open(TabKind.NORMAL, "https://b.example")!!
        s.close(a.id)
        s.close(b.id)
        assertEquals(b.id, s.reopenClosed()!!.id)
        assertEquals(a.id, s.reopenClosed()!!.id)
        assertNull(s.reopenClosed())
    }

    @Test
    fun closeAllEphemeralCannotBeReopened() {
        val s = store()
        s.open(TabKind.NORMAL)
        s.open(TabKind.PRIVATE)
        val closed = s.closeAllEphemeral()
        assertEquals(1, closed.size)
        assertFalse(s.canReopenClosed)
        assertEquals(1, s.tabs.size)
        assertEquals(TabKind.NORMAL, s.tabs.single().kind)
    }

    @Test
    fun traySectionsSplitEphemeralFromNormal() {
        val s = store()
        s.open(TabKind.NORMAL)
        s.open(TabKind.PRIVATE)
        s.torTransportReady = true
        s.open(TabKind.TOR)
        val sections = s.traySections()
        assertEquals(2, sections.size)
        assertFalse(sections[0].first)
        assertEquals(1, sections[0].second.size)
        assertTrue(sections[1].first)
        assertEquals(2, sections[1].second.size)
    }

    // -- session contexts -------------------------------------------

    @Test
    fun privateTabsGetUniqueContextsNormalTabsShare() {
        val a = SessionContexts.specFor(TabKind.PRIVATE, "tab-1")
        val b = SessionContexts.specFor(TabKind.PRIVATE, "tab-2")
        assertNotEquals(a.contextId, b.contextId)
        assertTrue(a.usePrivateMode)
        val n1 = SessionContexts.specFor(TabKind.NORMAL, "tab-1")
        val n2 = SessionContexts.specFor(TabKind.NORMAL, "tab-9")
        assertEquals(n1.contextId, n2.contextId)
        assertFalse(n1.usePrivateMode)
    }

    @Test
    fun torSpecCarriesTheProxyOnlyWhenGiven() {
        val bare = SessionContexts.specFor(TabKind.TOR, "tab-1")
        assertNull(bare.torProxy)
        val proxied = SessionContexts.specFor(TabKind.TOR, "tab-1", TorProxy("127.0.0.1", 9050))
        assertEquals(9050, proxied.torProxy!!.port)
        assertTrue(proxied.usePrivateMode)
    }

    @Test
    fun wipeOnCloseOnlyForEphemeralKinds() {
        assertFalse(SessionContexts.wipeOnClose(TabKind.NORMAL))
        assertTrue(SessionContexts.wipeOnClose(TabKind.PRIVATE))
        assertTrue(SessionContexts.wipeOnClose(TabKind.TOR))
    }

    @Test
    fun hostWipesContextOnCloseOnlyForPerTabContexts() {
        // 1.3.1 (audit F-05): SessionHost.closeTab consults
        // wipeContextOnClose, NOT wipeOnClose. PRIVATE contexts
        // are per-tab (unique contextId per tab — pinned above),
        // so the host wipe destroys only the closing tab's data.
        // TOR's context is the SHARED TOR_CONTEXT for every Tor
        // tab: a host wipe on one close would log every
        // surviving Tor tab out mid-browsing. The Tor context is
        // wiped by TorActivity's explicit last-Tor-tab wipe
        // only. NORMAL's shared context is never wiped on close.
        assertFalse(SessionContexts.wipeContextOnClose(TabKind.NORMAL))
        assertTrue(SessionContexts.wipeContextOnClose(TabKind.PRIVATE))
        assertFalse(SessionContexts.wipeContextOnClose(TabKind.TOR))
        // The kind-level statement is unchanged: Tor site data
        // still dies with its tabs — at the LAST one, via the
        // owner's explicit wipe.
        assertTrue(SessionContexts.wipeOnClose(TabKind.TOR))
    }

    // -- privacy rules ------------------------------------------------

    @Test
    fun onlyNormalTabsRecordOrBookmark() {
        assertTrue(PrivacyRules.recordsHistory(TabKind.NORMAL))
        assertFalse(PrivacyRules.recordsHistory(TabKind.PRIVATE))
        assertFalse(PrivacyRules.recordsHistory(TabKind.TOR))
        assertTrue(PrivacyRules.canBookmark(TabKind.NORMAL))
        assertFalse(PrivacyRules.canBookmark(TabKind.PRIVATE))
        assertFalse(PrivacyRules.canBookmark(TabKind.TOR))
    }

    // -- URL logic ------------------------------------------------------

    @Test
    fun inputResolution() {
        val t = "https://duckduckgo.com/?q=%s"
        assertEquals(NavTarget.None, UrlLogic.resolveInput("   ", t))
        assertEquals(
            NavTarget.Url("https://example.com/a"),
            UrlLogic.resolveInput("https://example.com/a", t),
        )
        assertEquals(
            NavTarget.Url("https://example.com"),
            UrlLogic.resolveInput("example.com", t),
        )
        assertEquals(
            NavTarget.Url("about:config"),
            UrlLogic.resolveInput("about:config", t),
        )
        assertTrue(UrlLogic.resolveInput("two words", t) is NavTarget.Search)
        assertTrue(UrlLogic.resolveInput("singleword", t) is NavTarget.Search)
    }

    @Test
    fun schemeClassificationTruthTable() {
        assertEquals(SchemeClass.SECURE, UrlLogic.classify("https://example.com"))
        assertEquals(SchemeClass.SECURE, UrlLogic.classify("wss://example.com"))
        assertEquals(SchemeClass.INSECURE, UrlLogic.classify("http://example.com"))
        assertEquals(SchemeClass.INSECURE, UrlLogic.classify("ws://example.com"))
        assertEquals(SchemeClass.LOCAL, UrlLogic.classify("http://localhost:8080/x"))
        assertEquals(SchemeClass.LOCAL, UrlLogic.classify("http://127.0.0.1/x"))
        assertEquals(SchemeClass.LOCAL, UrlLogic.classify("file:///sdcard/x.html"))
        assertEquals(SchemeClass.INTERNAL, UrlLogic.classify("about:blank"))
        assertEquals(SchemeClass.NONE, UrlLogic.classify(""))
        assertEquals(SchemeClass.NONE, UrlLogic.classify("ftp://example.com"))
    }

    @Test
    fun adversarialInputsNeverBecomeUnsafeNavigations() {
        // Crew-2 audit SB2-09: scheme tricks and host:port shapes.
        val t = "https://duckduckgo.com/?q=%s"
        // Non-allowlisted schemes are searches, never navigations.
        assertTrue(UrlLogic.resolveInput("javascript:alert(1)", t) is NavTarget.Search)
        assertTrue(UrlLogic.resolveInput("data:text/html,<b>x</b>", t) is NavTarget.Search)
        assertTrue(UrlLogic.resolveInput("intent://scan/#Intent;end", t) is NavTarget.Search)
        assertTrue(UrlLogic.resolveInput("file:///etc/passwd", t) is NavTarget.Search)
        assertTrue(UrlLogic.resolveInput("ftp://example.com/f", t) is NavTarget.Search)
        // Host:port is a host, not a scheme.
        assertEquals(
            NavTarget.Url("https://example.com:8080/a"),
            UrlLogic.resolveInput("example.com:8080/a", t),
        )
        assertEquals(
            NavTarget.Url("https://localhost:8080"),
            UrlLogic.resolveInput("localhost:8080", t),
        )
        assertEquals(
            NavTarget.Url("https://example.com:8080"),
            UrlLogic.resolveInput("example.com:8080", t),
        )
        // A non-numeric "port" is not an authority.
        assertTrue(UrlLogic.resolveInput("example.com:abc", t) is NavTarget.Search)
        // Allowlisted schemes still navigate verbatim.
        assertEquals(NavTarget.Url("https:example.com"), UrlLogic.resolveInput("https:example.com", t))
        assertEquals(NavTarget.Url("http://"), UrlLogic.resolveInput("http://", t))
        // Unicode hosts and very long input do not crash.
        assertEquals(
            NavTarget.Url("https://münchen.de"),
            UrlLogic.resolveInput("münchen.de", t),
        )
        val long = "a".repeat(10_000)
        assertTrue(UrlLogic.resolveInput(long, t) is NavTarget.Search)
        assertEquals("", UrlLogic.hostOf(long))
        assertEquals("", UrlLogic.hostOf("http://"))
        assertEquals("", UrlLogic.hostOf("://"))
        assertEquals(SchemeClass.NONE, UrlLogic.classify("javascript:alert(1)"))
    }

    @Test
    fun purgeClosedRemovesOnlyThatEntry() {
        val s = store()
        val a = s.open(TabKind.NORMAL, "https://a.example")!!
        val b = s.open(TabKind.NORMAL, "https://b.example")!!
        s.close(a.id)
        s.close(b.id)
        assertTrue(s.canReopenClosed)
        s.purgeClosed(b.id)
        assertEquals(a.id, s.reopenClosed()!!.id)
        assertNull(s.reopenClosed())
    }

    @Test
    fun searchUrlEncodesTheQuery() {
        val u = UrlLogic.searchUrl("https://duckduckgo.com/?q=%s", "a b&c")
        assertTrue(u.startsWith("https://duckduckgo.com/?q="))
        assertFalse(u.contains(" "))
        assertFalse(u.contains("&c"))
    }

    // -- shields -------------------------------------------------------

    @Test
    fun shieldCountsAggregateAndReset() {
        val counts = ShieldCounts()
        counts.onBlocked("t1", 2)
        counts.onBlocked("t1", 2)
        counts.onBlocked("t1", 4)
        counts.onBlocked("t2", 2)
        assertEquals(3, counts.totalFor("t1"))
        assertEquals(1, counts.totalFor("t2"))
        assertEquals(mapOf(2 to 2, 4 to 1), counts.categoriesFor("t1"))
        counts.reset("t1")
        assertEquals(0, counts.totalFor("t1"))
        assertEquals(1, counts.totalFor("t2"))
        counts.forgetTab("t2")
        assertEquals(0, counts.totalFor("t2"))
    }
}
