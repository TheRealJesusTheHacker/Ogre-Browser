package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.FilterRules
import net.sentinelsafeguard.browserapp.engine.ParamStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// ---------------------------------------------------------------------------
// Desktop 1.4.0 (Parity Release C — Blocking depth I) pins.
//
// The rule engine's semantics are pinned here against synthetic
// rule sets (path scope, type scope, party, $domain=, scoped
// exceptions, $important precedence, method, category walk) and
// against the REAL bundled data (the lists' own fingerprintjs2
// rule and its domain gating; the category table). ParamStrip is
// pinned for the built-in click ids, the utm_* family, the
// lists' $removeparam directives (name, /regex/, host-scoped),
// and the standing loopback/.onion exemptions. Source pins hold
// the CefHost wiring (rule engine first, Sec-GPC header +
// navigator property, stripping in the navigation funnel) and
// the category plumbing through both controllers and the
// Shields panel — the 1.3.7 lesson: a surface silently missing
// is a defect the suite must catch.
// ---------------------------------------------------------------------------

class BlockingDepth140Test {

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

    private fun rules(vararg lines: String, categories: List<String> = emptyList()) =
        FilterRules.RuleSet(lines.toList(), categories)

    private fun blockCategory(d: FilterRules.Decision?): Int? =
        (d as? FilterRules.Decision.Block)?.category

    // -- rule engine: scope semantics --------------------------------

    @Test
    fun pathScopedRuleBlocksOnlyItsPath() {
        val rs = rules("B\tads.example.com\t/track\\.js\tSCRIPT\t-\t-\t-")
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/track.js",
                    FilterRules.ReqType.SCRIPT, "example.org"),
            ),
        )
        assertNull(
            rs.decide("https://ads.example.com/other.js",
                FilterRules.ReqType.SCRIPT, "example.org"),
        )
    }

    @Test
    fun typeScopedRuleBlocksOnlyItsType() {
        val rs = rules("B\tads.example.com\t\tSCRIPT\t-\t-\t-")
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/anything",
                    FilterRules.ReqType.SCRIPT, "example.org"),
            ),
        )
        assertNull(
            rs.decide("https://ads.example.com/pic.png",
                FilterRules.ReqType.IMAGE, "example.org"),
        )
    }

    @Test
    fun rulesWalkParentDomains() {
        val rs = rules("B\tads.example.com\t\tSCRIPT\t-\t-\t-")
        assertEquals(
            1, blockCategory(
                rs.decide("https://cdn.ads.example.com/x.js",
                    FilterRules.ReqType.SCRIPT, "example.org"),
            ),
        )
    }

    @Test
    fun thirdPartyRuleNeedsThirdPartyRequest() {
        val rs = rules("B\tads.example.com\t\t-\t3p\t-\t-")
        assertNull(
            rs.decide("https://ads.example.com/x",
                FilterRules.ReqType.OTHER, "ads.example.com"),
        )
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/x",
                    FilterRules.ReqType.OTHER, "example.org"),
            ),
        )
    }

    @Test
    fun domainOptionScopesByPage() {
        val rs = rules(
            "B\tads.example.com\t\t-\t-\tgood.example.com\t-",
            "B\tads2.example.com\t\t-\t-\t~bad.example.com\t-",
        )
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/x",
                    FilterRules.ReqType.OTHER, "good.example.com"),
            ),
        )
        assertNull(
            rs.decide("https://ads.example.com/x",
                FilterRules.ReqType.OTHER, "other.example.com"),
        )
        assertNull(
            rs.decide("https://ads2.example.com/x",
                FilterRules.ReqType.OTHER, "bad.example.com"),
        )
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads2.example.com/x",
                    FilterRules.ReqType.OTHER, "fine.example.com"),
            ),
        )
    }

    @Test
    fun scopedExceptionAllowsOnlyItsScope() {
        val rs = rules(
            "B\tads.example.com\t\t-\t-\t-\t-",
            "E\tads.example.com\t/ok\\.js\tSCRIPT\t-\t-\t-",
        )
        assertEquals(
            FilterRules.Decision.AllowByException,
            rs.decide("https://ads.example.com/ok.js",
                FilterRules.ReqType.SCRIPT, "example.org"),
        )
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/no.js",
                    FilterRules.ReqType.SCRIPT, "example.org"),
            ),
        )
    }

    @Test
    fun importantPrecedenceBothDirections() {
        val importantBlock = rules(
            "B\tads.example.com\t\t-\t-\t-\ti",
            "E\tads.example.com\t\t-\t-\t-\t-",
        )
        assertEquals(
            1, blockCategory(
                importantBlock.decide("https://ads.example.com/x",
                    FilterRules.ReqType.OTHER, "example.org"),
            ),
        )
        val importantException = rules(
            "B\tads.example.com\t\t-\t-\t-\t-",
            "E\tads.example.com\t\t-\t-\t-\ti",
        )
        assertEquals(
            FilterRules.Decision.AllowByException,
            importantException.decide("https://ads.example.com/x",
                FilterRules.ReqType.OTHER, "example.org"),
        )
    }

    @Test
    fun methodConstraintIsHonored() {
        val rs = rules("B\tads.example.com\t\tXHR\t-\t-\tmethod=post")
        assertNull(
            rs.decide("https://ads.example.com/x",
                FilterRules.ReqType.XHR, "example.org", method = "GET"),
        )
        assertEquals(
            1, blockCategory(
                rs.decide("https://ads.example.com/x",
                    FilterRules.ReqType.XHR, "example.org", method = "POST"),
            ),
        )
    }

    @Test
    fun categoryComesFromTheHostTable() {
        val rs = rules(
            "B\tfp.example.com\t\t-\t-\t-\t-",
            categories = listOf("fp.example.com\t2", "mine.example.com\t3"),
        )
        assertEquals(2, rs.categoryFor("api.fp.example.com"))
        assertEquals(3, rs.categoryFor("mine.example.com"))
        assertNull(rs.categoryFor("plain.example.com"))
        assertEquals(
            2, blockCategory(
                rs.decide("https://fp.example.com/x",
                    FilterRules.ReqType.OTHER, "example.org"),
            ),
        )
    }

    // -- rule engine: the real bundled data ---------------------------

    @Test
    fun bundledRulesAreLoadedAtScale() {
        assertTrue(
            "rule count was ${FilterRules.ruleCount}",
            FilterRules.ruleCount > 100_000,
        )
    }

    @Test
    fun realPathRuleFiresOnlyInsideItsDomainScope() {
        // uBlock privacy: ||cloudflare.com/ajax/libs/
        // fingerprintjs2/$script,redirect=fingerprint2.js,
        // important,domain=gamebox.gesoten.com — a path-scoped,
        // domain-gated rule in the shipped data.
        val blocked = FilterRules.decide(
            "https://cdnjs.cloudflare.com/ajax/libs/fingerprintjs2/2.1.4/fingerprint2.min.js",
            FilterRules.ReqType.SCRIPT, "gamebox.gesoten.com",
        )
        assertEquals(1, blockCategory(blocked))
        // Same request from any other page: the rule does not
        // speak (its $domain= gate), and cloudflare.com is not
        // in the flat host list either — decide() stays silent.
        assertNull(
            FilterRules.decide(
                "https://cdnjs.cloudflare.com/ajax/libs/fingerprintjs2/2.1.4/fingerprint2.min.js",
                FilterRules.ReqType.SCRIPT, "example.org",
            ),
        )
    }

    @Test
    fun realCategoriesArePresent() {
        assertEquals(2, FilterRules.categoryFor("fpjs.io"))
        assertEquals(2, FilterRules.categoryFor("api.fpjs.io"))
        assertEquals(2, FilterRules.categoryFor("fingerprint.com"))
        assertEquals(3, FilterRules.categoryFor("coinimp.com"))
        assertEquals(3, FilterRules.categoryFor("webminerpool.com"))
        assertNull(FilterRules.categoryFor("example.org"))
    }

    // -- parameter stripping -------------------------------------------

    @Test
    fun stripsClickIdsAndUtmKeepsRealParamsAndFragment() {
        assertEquals(
            "https://example.com/page?q=shoes#sizes",
            ParamStrip.strip(
                "https://example.com/page?utm_source=news&fbclid=abc&q=shoes#sizes",
                emptyList(),
            ),
        )
        assertEquals(
            "https://example.com/",
            ParamStrip.strip("https://example.com/?gclid=1&utm_medium=x", emptyList()),
        )
        assertNull(
            ParamStrip.strip("https://example.com/page?q=shoes", emptyList()),
        )
    }

    @Test
    fun stripsListDirectivesByNameRegexAndScope() {
        val directives = listOf(
            "*" to "custom_track",
            "*" to "/^tk_/",
            "shop.example.com" to "ref_src",
        )
        assertEquals(
            "https://a.example.com/?x=1",
            ParamStrip.strip(
                "https://a.example.com/?custom_track=9&x=1", directives,
            ),
        )
        assertEquals(
            "https://a.example.com/?x=1",
            ParamStrip.strip("https://a.example.com/?tk_src=9&x=1", directives),
        )
        assertEquals(
            "https://shop.example.com/?x=1",
            ParamStrip.strip(
                "https://shop.example.com/?ref_src=9&x=1", directives,
            ),
        )
        // The host-scoped directive does not leak to other hosts.
        assertNull(
            ParamStrip.strip("https://other.example.com/?ref_src=9", directives),
        )
    }

    @Test
    fun strippingSkipsLocalAndOnionAddresses() {
        assertNull(
            ParamStrip.strip("http://127.0.0.1:8080/page?fbclid=1", emptyList()),
        )
        assertNull(
            ParamStrip.strip("http://192.168.1.5/page?fbclid=1", emptyList()),
        )
        assertNull(
            ParamStrip.strip(
                "http://abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdef.onion/page?fbclid=1",
                emptyList(),
            ),
        )
        assertNull(ParamStrip.strip("about:blank", emptyList()))
    }

    @Test
    fun bundledRemoveParamDirectivesAreLoaded() {
        assertTrue(
            "directives were ${FilterRules.removeParamDirectives.size}",
            FilterRules.removeParamDirectives.size > 200,
        )
        // A directive that exists only in the lists' data
        // (uBlock privacy's $removeparam set): __hstc.
        assertEquals(
            "https://example.com/?x=1",
            ParamStrip.strip("https://example.com/?__hstc=9&x=1"),
        )
    }

    // -- wiring pins -----------------------------------------------------

    @Test
    fun cefHostWiresEngineGpcAndStripping() {
        val host = mainSource("engine/CefHost.kt")
        assertTrue(host.contains("FilterRules.decide"))
        assertTrue(host.contains("Sec-GPC"))
        assertTrue(host.contains("globalPrivacyControl"))
        assertTrue(host.contains("ParamStrip.strip"))
        assertTrue(host.contains("onRequestBlocked(countResult.first, countResult.second)"))
    }

    @Test
    fun controllersCountByCategory() {
        val main = mainSource("desktop/BrowserController.kt")
        val tor = mainSource("tor/TorWindowController.kt")
        assertTrue(main.contains("onRequestBlocked(tabId: String, category: Int)"))
        assertTrue(main.contains("shields.onBlocked(tabId, category)"))
        assertTrue(tor.contains("onRequestBlocked(tabId: String, category: Int)"))
        assertTrue(tor.contains("shields.onBlocked(tabId, category)"))
    }

    @Test
    fun shieldsPanelShowsTheNewCategories() {
        val panels = mainSource("ui/Panels.kt")
        assertTrue(panels.contains("dt_shields_category_fingerprinting"))
        assertTrue(panels.contains("dt_shields_category_cryptomining"))
        assertTrue(panels.contains("FilterRules.ruleCount"))
    }

    @Test
    fun copyCarriesNewStringsInBothLocales() {
        val copy = mainSource("desktop/DesktopCopy.kt")
        for (key in listOf(
            "dt_shields_category_fingerprinting",
            "dt_shields_category_cryptomining",
        )) {
            assertEquals(
                "key $key must exist in EN and ES",
                2, copy.split("\"$key\"").size - 1,
            )
        }
        // The engine note now takes the scoped-rule count too.
        assertEquals(2, copy.split("%2\\\$s path-").size - 1 +
            copy.split("%2\\\$s reglas").size - 1)
    }
}
