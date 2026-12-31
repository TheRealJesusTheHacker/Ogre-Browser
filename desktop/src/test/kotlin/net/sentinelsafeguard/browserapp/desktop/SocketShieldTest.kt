package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import net.sentinelsafeguard.browserapp.engine.HostTable
import net.sentinelsafeguard.browserapp.engine.SocketShield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** WebSockets never reach CEF's handlers; Chromium's own rules
 *  stop them, written from the bundled lists. */
class SocketShieldTest {
    @get:Rule val tmp = TemporaryFolder()

    private val JSONObject.condition get() = getJSONObject("condition")
    private fun JSONObject.action() = getJSONObject("action").getString("type")
    private fun JSONObject.strings(key: String) = optJSONArray(key)?.map { it as String } ?: emptyList()
    private fun rules(json: String) = JSONArray(json).map { it as JSONObject }
    private fun compiled(domains: String, vararg lines: String) =
        rules(SocketShield.listRules(domains.toByteArray(), lines.joinToString("\n").toByteArray()))
    private val sep = "(?:[^a-zA-Z0-9_\\-.%]|\$)"

    private val bundled by lazy {
        rules(SocketShield.listRules(HostTable.resource("/blocklist/domains.txt"), HostTable.resource("/blocklist/rules.tsv")))
    }

    @Test
    fun everyListedHostIsBlockedForSockets() {
        val block = bundled.single { it.action() == "block" && it.getInt("priority") == 1 }
        val lines = String(HostTable.resource("/blocklist/domains.txt")).lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(lines, block.condition.strings("requestDomains"))
        assertTrue(bundled.all { it.condition.strings("resourceTypes") == listOf("websocket", "webtransport") })
    }

    /** One bad rule and Chromium refuses the whole file. */
    @Test
    fun theBundledRulesAreWellFormed() {
        assertEquals(bundled.size, bundled.map { it.getInt("id") }.toSet().size)
        assertTrue("rules: ${bundled.size}", bundled.size in 10..5_000)
        val name = Regex("[a-z0-9._-]+")
        for (r in bundled) {
            for (k in listOf("requestDomains", "initiatorDomains", "excludedInitiatorDomains")) {
                if (!r.condition.has(k)) continue
                assertTrue(r.toString(), r.condition.strings(k).isNotEmpty() && r.condition.strings(k).all(name::matches))
            }
            val f = r.condition.optString("urlFilter")
            if (f.isNotEmpty()) assertTrue(f, f.startsWith("||") && f.all { it.code in 0x21..0x7E })
        }
    }

    @Test
    fun theOneSocketExceptionInTheListsIsKept() {
        val r = bundled.single { it.condition.optString("urlFilter") == "||liveapi.cleverpush.com/websocket" }
        assertEquals("allow", r.action())
        assertEquals(listOf("heise.de"), r.condition.strings("initiatorDomains"))
    }

    @Test
    fun exceptionsKeepTheirScope() {
        val r = compiled(
            "ads.example\nbig.example\n",
            "E\tbig.example\t$sep\t-\t-\t-\t-",
            "E\tads.example\t/a\\.b/.*c$sep\t-\t1p\tone.example|~x.one.example\t-",
            "E\tads.example\t/js\tSCRIPT\t-\t-\t-",
            "E\tunlisted.example\t$sep\t-\t-\t-\t-",
            "E\tads.example\t$sep\t-\t-\tentity.*\t-",
        ).filter { it.action() == "allow" }
        assertEquals(2, r.size)
        val whole = r.single { it.condition.has("requestDomains") }.condition
        assertEquals(listOf("big.example"), whole.strings("requestDomains"))
        val path = r.single { it.condition.has("urlFilter") }.condition
        assertEquals("||ads.example/a.b/*c^", path.getString("urlFilter"))
        assertEquals("firstParty", path.getString("domainType"))
        assertEquals(listOf("one.example"), path.strings("initiatorDomains"))
        assertEquals(listOf("x.one.example"), path.strings("excludedInitiatorDomains"))
    }

    /** block < exception < important block < important exception,
     *  as FilterRules decides. */
    @Test
    fun importantRulesOutrankExceptions() {
        val r = compiled(
            "ads.example\n",
            "E\tads.example\t$sep\t-\t-\t-\t-",
            "B\tads.example\t$sep\t-\t-\tone.example\ti",
            "E\tads.example\t/ok\t-\t-\t-\ti",
        )
        fun at(action: String, test: (JSONObject) -> Boolean) = r.single { it.action() == action && test(it.condition) }.getInt("priority")
        val plain = at("block") { !it.has("initiatorDomains") }
        val exception = at("allow") { it.strings("requestDomains") == listOf("ads.example") }
        val important = at("block") { it.has("initiatorDomains") }
        val importantException = at("allow") { it.has("urlFilter") }
        assertTrue(plain < exception && exception < important && important < importantException)
        assertTrue(importantException < JSONArray(SocketShield.siteRules(setOf("a.example"), emptySet())).getJSONObject(0).getInt("priority"))
    }

    /** The lists name 127.0.0.1. A page the user runs there may
     *  still talk to itself. */
    @Test
    fun aLocalPageKeepsItsOwnSockets() {
        val r = compiled("127.0.0.1\n0.0.0.0\nads.example\n").single { it.action() == "allow" }
        assertEquals("firstParty", r.condition.getString("domainType"))
        assertEquals(setOf("127.0.0.1", "0.0.0.0"), r.condition.strings("requestDomains").toSet())
    }

    /** Shields are chosen per exact host; Chromium's rules take
     *  subdomains along unless told otherwise. */
    @Test
    fun shieldsOffForASiteLeavesItsSubdomainsProtected() {
        val r = rules(SocketShield.siteRules(setOf("example.com", "off.example.com", "[::1]"), setOf("mail.example.com", "other.org")))
        assertEquals(listOf("example.com", "off.example.com"), r.flatMap { it.condition.strings("topDomains") })
        assertEquals(setOf("www.example.com", "mail.example.com"), r[0].condition.strings("excludedTopDomains").toSet())
        assertEquals(listOf("www.off.example.com"), r[1].condition.strings("excludedTopDomains"))
        assertEquals("[]", SocketShield.siteRules(emptySet(), setOf("a.example")))
    }

    @Test
    fun aProtectedSubdomainOfAnOpenSiteIsNoticedOnce() {
        val s = SocketShield(tmp.newFolder())
        assertNotNull(s.prepare(setOf("example.com")))
        assertFalse(s.entered("example.com"))
        assertFalse(s.entered("other.org"))
        assertFalse(s.entered("notexample.com"))
        assertTrue(s.entered("mail.example.com"))
        assertFalse(s.entered("mail.example.com"))
    }

    @Test
    fun theFilesAreWrittenOncePerListAndTheSitesEveryTime() {
        val dir = File(tmp.newFolder(), "shields")
        assertEquals(dir, SocketShield(dir).prepare(emptySet()))
        val list = File(dir, "list.json")
        assertTrue(list.length() > 1_000_000)
        list.setLastModified(1_000_000_000_000)
        SocketShield(dir).prepare(setOf("example.com"))
        assertEquals(1_000_000_000_000, list.lastModified())
        assertTrue(File(dir, "sites.json").readText().contains("example.com"))
        // Chromium stops the start with a message box when it finds
        // a damaged file, so a damaged file is never left to it.
        list.writeText("x".repeat(list.length().toInt()))
        File(dir, "manifest.json").delete()
        SocketShield(dir).prepare(emptySet())
        assertTrue(rules(list.readText()).size > 1)
        assertTrue(File(dir, "manifest.json").isFile)
        assertEquals("[]", File(dir, "sites.json").readText())
    }

    /** The switch takes a list separated by commas. */
    @Test
    fun aFolderTheSwitchCannotNameIsNotUsed() {
        assertNull(SocketShield(File(tmp.root, "Smith, John/shields")).prepare(emptySet()))
        assertNull(SocketShield(File(tmp.newFile("a file"), "shields")).prepare(emptySet()))
    }

    @Test
    fun theExtensionAsksForNothingElse() {
        val dir = tmp.newFolder()
        SocketShield(dir).prepare(emptySet())
        val m = JSONObject(File(dir, "manifest.json").readText())
        assertEquals(listOf("declarativeNetRequest"), m.strings("permissions"))
        for (k in listOf("host_permissions", "background", "content_scripts", "web_accessible_resources", "externally_connectable")) {
            assertFalse(k, m.has(k))
        }
        assertFalse(dir.listFiles()!!.any { it.isFile && it.name.endsWith(".js") && it.readText().contains("http") })
    }

    /** Chromium listens to the last --disable-features only. */
    @Test
    fun featuresAreSwitchedOffInOneSwitch() {
        val dir = tmp.newFolder()
        for (shield in listOf(null, dir)) {
            val all = CefHost.QUIET_ENGINE.toList() + CefHost.featureSwitches(shield)
            val features = all.single { it.startsWith("--disable-features=") }.substringAfter("=").split(",")
            assertTrue(features.containsAll(listOf("NetworkTimeServiceQuerying", "AimEnabled", "AimServerEligibilityEnabled", "PreconnectToSearch")))
            assertEquals(shield != null, "DisableLoadExtensionCommandLineSwitch" in features)
            assertEquals(if (shield == null) emptyList<String>() else listOf("--load-extension=${dir.absolutePath}"),
                all.filter { it.startsWith("--load-extension") })
            assertEquals(shield != null, "--noerrdialogs" in all)
        }
    }

    @Test
    fun theTorChildLoadsNoExtension() {
        val dirs = DataDirs.forRoot(tmp.newFolder())
        assertEquals(dirs.shieldsDir, EngineConfig.main(dirs).socketShieldDir)
        assertNull(EngineConfig.torChild(dirs, 9050).socketShieldDir)
    }
}
