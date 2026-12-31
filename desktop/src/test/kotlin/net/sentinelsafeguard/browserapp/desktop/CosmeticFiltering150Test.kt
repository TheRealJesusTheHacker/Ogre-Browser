package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CosmeticCounts
import net.sentinelsafeguard.browserapp.engine.CosmeticRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// ---------------------------------------------------------------------------
// Desktop 1.5.0 (Parity Release D — Blocking depth II: cosmetic
// filtering) pins.
//
// The compiled cosmetic data is pinned against the REAL bundled
// resources (counts read from the generated files, a real
// YouTube procedural chain, a real domainless #@# exception from
// uBlock's own list, real entity rules) and against synthetic
// data sets for the semantics (host walk, entities, negated
// generics, per-host exceptions, procedural exception by exact
// chain, matches-path gates). The injection scripts are pinned
// for shape (bootstrap tokens, chunking, reconstruction). The
// in-page engine script is pinned for its load-bearing parts
// (mutation observation, the disable hook, the count report
// format). Source pins hold the CefHost wiring (injection at
// load start for every frame, the protection gate, the message
// router, the live-toggle hook), the controllers' separate
// cosmetic counts, both Shields panels' labeled row, and the
// EN/ES copy — the 1.3.7 lesson: a surface silently missing is
// a defect the suite must catch.
// ---------------------------------------------------------------------------

class CosmeticFiltering150Test {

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

    private fun dataSet(
        hideGeneric: List<String> = emptyList(),
        hideSpecific: List<String> = emptyList(),
        styleGeneric: List<String> = emptyList(),
        styleSpecific: List<String> = emptyList(),
        genericNegated: List<String> = emptyList(),
        procedural: List<String> = emptyList(),
        exceptions: List<String> = emptyList(),
    ) = CosmeticRules.DataSet(
        hideGeneric, hideSpecific, styleGeneric, styleSpecific,
        genericNegated, procedural, exceptions,
    )

    // -- compiled data: the real bundled resources -------------------

    @Test
    fun bundledCosmeticCountsArePinned() {
        val ds = CosmeticRules.data
        assertEquals(13941, ds.genericHide.size)
        assertEquals(27630, ds.specificHideRows)
        assertEquals(1263, ds.styleRows)
        assertEquals(4350, ds.proceduralRows)
        assertEquals(17, ds.genericNegated.size)
        assertEquals(1383, ds.exceptions.size)
        assertEquals(47201, ds.totalRows)
        assertEquals(47201, CosmeticRules.totalCompiledRows)
    }

    @Test
    fun realGenericHideReachesEveryHost() {
        val p = CosmeticRules.payloadFor("unrelated.example.org")
        assertTrue(p.cssText.contains("#AD_300{display:none!important}"))
        assertTrue(p.hideSelectors > 13000)
        // Every compiled procedural rule is host-scoped: a host
        // no list names gets none of them.
        assertEquals(0, p.proceduralRules)
    }

    @Test
    fun realDomainlessExceptionSuppressesGlobally() {
        // uBlock's own list carries `#@#.ad-300x250` with no
        // domains — a global unhide. The selector IS in the
        // generic hide data and must never reach a payload.
        assertTrue(CosmeticRules.data.genericHide.contains(".ad-300x250"))
        val p = CosmeticRules.payloadFor("news.example.com")
        assertFalse(p.cssText.contains(".ad-300x250{display:none!important}"))
    }

    @Test
    fun realYouTubeProceduralChainIsServed() {
        val p = CosmeticRules.payloadFor("www.youtube.com")
        assertTrue(p.proceduralRules > 0)
        assertTrue(p.proceduralJson.contains("has-text"))
        assertTrue(p.cssText.contains("ytd-ad-slot-renderer"))
    }

    @Test
    fun realEntityRulesMatchAcrossTlds() {
        assertTrue(CosmeticRules.hostMatches("www.amazon.co.uk", "amazon.*"))
        assertTrue(CosmeticRules.hostMatches("smile.amazon.de", "amazon.*"))
        assertTrue(CosmeticRules.hostMatches("amazon.com", "amazon.*"))
        assertFalse(CosmeticRules.hostMatches("amazon.example.org", "amazon.*"))
        assertFalse(CosmeticRules.hostMatches("notamazon.com", "amazon.*"))
        val p = CosmeticRules.payloadFor("www.amazon.co.uk")
        assertTrue(p.cssText.contains("#desktop-ad-btf{display:none!important}"))
        val movies = CosmeticRules.payloadFor("0123movies.to")
        assertTrue(movies.cssText.contains(".fake_player"))
    }

    // -- payload semantics on synthetic sets --------------------------

    @Test
    fun hostWalkCoversSubdomainsNotStrangers() {
        val ds = dataSet(hideSpecific = listOf("example.com\t.ad-banner"))
        assertTrue(
            CosmeticRules.payloadFor(ds, "www.example.com")
                .cssText.contains(".ad-banner{display:none!important}"),
        )
        assertFalse(
            CosmeticRules.payloadFor(ds, "notexample.com")
                .cssText.contains(".ad-banner"),
        )
        assertFalse(
            CosmeticRules.payloadFor(ds, "example.com.evil.org")
                .cssText.contains(".ad-banner"),
        )
    }

    @Test
    fun perHostExceptionSuppressesOnlyThere() {
        val ds = dataSet(
            hideGeneric = listOf(".ad-global"),
            hideSpecific = listOf("example.com\t.ad-local"),
            exceptions = listOf("example.com\t\tH\t.ad-local"),
        )
        val on = CosmeticRules.payloadFor(ds, "example.com")
        assertFalse(on.cssText.contains(".ad-local"))
        assertTrue(on.cssText.contains(".ad-global{display:none!important}"))
        val off = CosmeticRules.payloadFor(ds, "other.org")
        assertTrue(off.cssText.contains(".ad-global{display:none!important}"))
    }

    @Test
    fun negatedGenericAppliesExceptOnNegatedHosts() {
        val ds = dataSet(
            genericNegated = listOf("bank.example\tH\t.trust-badge\t"),
        )
        assertTrue(
            CosmeticRules.payloadFor(ds, "shop.example.org")
                .cssText.contains(".trust-badge{display:none!important}"),
        )
        assertFalse(
            CosmeticRules.payloadFor(ds, "bank.example")
                .cssText.contains(".trust-badge"),
        )
        assertFalse(
            CosmeticRules.payloadFor(ds, "www.bank.example")
                .cssText.contains(".trust-badge"),
        )
    }

    @Test
    fun proceduralExceptionMatchesByExactChain() {
        val chain = "{\"a\":\"hide\",\"steps\":[{\"c\":\"root\",\"sel\":\".ad\"}]}"
        val ds = dataSet(
            procedural = listOf("example.com\t\t$chain"),
            exceptions = listOf("example.com\t\tP\t$chain"),
        )
        assertEquals(0, CosmeticRules.payloadFor(ds, "example.com").proceduralRules)
        val ds2 = dataSet(procedural = listOf("example.com\t\t$chain"))
        assertEquals(1, CosmeticRules.payloadFor(ds2, "example.com").proceduralRules)
        assertTrue(
            CosmeticRules.payloadFor(ds2, "example.com")
                .proceduralJson.contains("\"a\":\"hide\""),
        )
    }

    @Test
    fun styleRulesRenderAsDeclarations() {
        val ds = dataSet(
            styleSpecific = listOf("example.com\t.promo\theight: 0 !important;"),
        )
        val p = CosmeticRules.payloadFor(ds, "example.com")
        assertTrue(p.cssText.contains(".promo{height: 0 !important;}"))
        assertEquals(1, p.styleRules)
        assertEquals(0, p.hideSelectors)
    }

    // -- injection scripts ---------------------------------------------

    @Test
    fun scriptsCarryNonceAndRebuildThePayload() {
        val ds = dataSet(
            hideGeneric = listOf(".ad-a", ".ad-b"),
            procedural = listOf(
                "example.com\t\t{\"a\":\"remove\",\"steps\":[{\"c\":\"root\",\"sel\":\".x\"}]}",
            ),
        )
        val scripts = CosmeticRules.scriptsFor(ds, "example.com", 42)
        assertTrue(scripts.first().contains("__ogreCosPush"))
        assertTrue(scripts.first().contains("NONCE = 42"))
        assertTrue(scripts.first().contains("MutationObserver"))
        val pushes = scripts.drop(1)
        assertTrue(pushes.all { it.startsWith("__ogreCosPush(") })
        assertTrue(pushes.last().startsWith("__ogreCosPush(1,"))
        assertTrue(pushes.last().contains("remove"))
        val cssPush = pushes.first()
        assertTrue(cssPush.contains(".ad-a{display:none!important}"))
    }

    @Test
    fun engineScriptPins() {
        val engine = javaClass.getResourceAsStream("/cosmetic/engine.js")!!
            .bufferedReader().readText()
        assertTrue(engine.contains("ogre-cosmetic:"))
        assertTrue(engine.contains("window.cefQuery"))
        assertTrue(engine.contains("__ogreCosDisable"))
        assertTrue(engine.contains("MutationObserver"))
        assertTrue(engine.contains("querySelectorAll('*')"))
        assertTrue(engine.contains("matches-css-after"))
        assertTrue(engine.contains("document.evaluate"))
    }

    /** A <style> added before the parser made <html> becomes the
     *  document's root and the page never appears. */
    @Test
    fun engineNeverBecomesTheRootOfThePage() {
        val engine = javaClass.getResourceAsStream("/cosmetic/engine.js")!!
            .bufferedReader().readLines()
            .filterNot { it.trimStart().startsWith("//") }.joinToString("\n")
        assertFalse(Regex("documentElement\\s*\\|\\|").containsMatchIn(engine))
        assertFalse(Regex("\\bdocument\\.(append|prepend|appendChild|insertBefore)\\b").containsMatchIn(engine))
        // Everything that touches the page starts behind the wait.
        assertTrue(engine.contains("whenRooted(applyAll);"))
        assertEquals(1, Regex("(?<!function )\\bapplyAll\\b").findAll(engine).count())
        assertTrue(engine.contains("st.wait.observe(document, { childList: true });"))
    }

    // -- counts sink -----------------------------------------------------

    @Test
    fun cosmeticCountsReplaceResetForget() {
        val c = CosmeticCounts()
        c.set("t1", 3)
        c.set("t1", 7)
        assertEquals(7, c.forTab("t1"))
        c.set("t1", 0)
        assertEquals(0, c.forTab("t1"))
        c.set("t2", 5)
        c.reset("t2")
        assertEquals(0, c.forTab("t2"))
        c.set("t3", 2)
        c.forgetTab("t3")
        assertEquals(0, c.forTab("t3"))
    }

    // -- wiring source pins ----------------------------------------------

    @Test
    fun cefHostInjectsCosmeticAtLoadStartBehindProtection() {
        val host = mainSource("engine/CefHost.kt")
        val loadStart = host.substringAfter("override fun onLoadStart")
        assertTrue(loadStart.contains("injectCosmetic(browser, frame)"))
        assertTrue(
            loadStart.indexOf("injectCosmetic(browser, frame)") <
                loadStart.indexOf("if (!frame.isMain) return"),
        )
        assertTrue(host.contains("events.isProtectionOn(tabId)"))
        assertTrue(host.contains("CefMessageRouter.create"))
        assertTrue(host.contains("fun setCosmeticEnabled"))
        assertTrue(host.contains("onCosmeticHidden(tabId, frames.values.sum())"))
        assertTrue(host.contains("fun onCosmeticHidden(tabId: String, count: Int) {}"))
    }

    @Test
    fun controllersKeepCosmeticSeparateFromShieldCounts() {
        val main = mainSource("desktop/BrowserController.kt")
        val tor = mainSource("tor/TorWindowController.kt")
        for (src in listOf(main, tor)) {
            assertTrue(src.contains("val cosmetic = CosmeticCounts()"))
            assertTrue(src.contains("override fun onCosmeticHidden"))
            assertTrue(src.contains("cosmetic.reset(tabId)"))
            assertTrue(src.contains("host.setCosmeticEnabled(tab.id, on)"))
        }
        // Cosmetic reports never feed the blocked-request counts.
        assertFalse(main.contains("cosmetic.onBlocked"))
        assertFalse(main.contains("shields.set("))
    }

    @Test
    fun panelsShowTheLabeledCosmeticRow() {
        val panels = mainSource("ui/Panels.kt")
        assertTrue(panels.contains("controller.cosmetic.forTab(tab.id)"))
        assertTrue(panels.contains("dt_shields_category_cosmetic"))
        assertTrue(panels.contains("dt_shields_cosmetic_note"))
        assertTrue(panels.contains("CosmeticRules.totalCompiledRows"))
        assertTrue(panels.contains("\"1.6.2\""))
        val torWindow = mainSource("ui/TorBrowserWindow.kt")
        assertTrue(torWindow.contains("controller.cosmetic.forTab(tab.id)"))
        assertTrue(torWindow.contains("dt_shields_category_cosmetic"))
    }

    @Test
    fun copyTellsTheFullTruthInBothLanguages() {
        val copy = mainSource("desktop/DesktopCopy.kt")
        // Both languages carry the new keys (EN + ES = 2 each).
        assertEquals(2, copy.split("dt_shields_category_cosmetic").size - 1)
        assertEquals(2, copy.split("dt_shields_cosmetic_note").size - 1)
        assertTrue(copy.contains("%3\\\$s cosmetic rules"))
        // The 1.4.0 "not yet" claims are gone, in both languages
        // (the ES strings live in the file as \u escapes).
        assertFalse(copy.contains("does no cosmetic filtering yet"))
        assertFalse(copy.contains("next release's work"))
        assertFalse(copy.contains("no hace filtrado cosm"))
        // The residual is named precisely.
        assertTrue(copy.contains("scriptlets and dynamic filtering"))
        assertTrue(copy.contains("\\\$redirect and \\\$csp rule options"))
        assertTrue(copy.contains(":others()"))
        assertTrue(copy.contains(":watch-attr"))
    }
}
