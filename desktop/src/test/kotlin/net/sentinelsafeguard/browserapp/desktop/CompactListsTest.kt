package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.Blocklist
import net.sentinelsafeguard.browserapp.engine.FilterRules
import net.sentinelsafeguard.browserapp.engine.FilterRules.ReqType
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

// The compact filter lists must decide exactly like the plain
// one-object-per-rule engine of 1.6.1. That engine is kept below as
// the reference, and both are asked about addresses made from the
// bundled rules themselves.
class CompactListsTest {

    // -- the 1.6.1 engine, as it was -------------------------------------

    private class PlainRule(line: List<String>) {
        val exception = line[0] == "E"
        private val regex = line[2].takeIf { it.isNotEmpty() }
            ?.let { runCatching { Regex("^$it") }.getOrNull() }
        private val types = if (line[3] == "-") emptySet() else {
            line[3].split(",").mapNotNull { runCatching { ReqType.valueOf(it) }.getOrNull() }.toSet()
        }
        private val party = if (line[4] == "-") "" else line[4]
        private val domains = if (line[5] == "-") emptyList() else line[5].split("|")
        private val includes = domains.filter { !it.startsWith("~") }
        private val excludes = domains.filter { it.startsWith("~") }.map { it.substring(1) }
        private val flags = if (line[6] == "-") emptyList() else line[6].split(",")
        val important = "i" in flags
        private val matchCase = "m" in flags
        private val method = flags.firstOrNull { it.startsWith("method=") }?.substringAfter("=")

        fun matches(target: String, type: ReqType, firstParty: Boolean, page: String, m: String): Boolean {
            if (types.isNotEmpty() && type !in types) return false
            if (party == "1p" && !firstParty) return false
            if (party == "3p" && firstParty) return false
            if (method != null && !method.equals(m, ignoreCase = true)) return false
            if (excludes.any { on(page, it) }) return false
            if (includes.isNotEmpty() && includes.none { on(page, it) }) return false
            val rx = regex ?: return true
            return rx.find(if (matchCase) target else target.lowercase()) != null
        }

        private fun on(host: String, domain: String) = host == domain || host.endsWith(".$domain")
    }

    /** null = no rule speaks, true = block, false = allow. */
    private fun plainDecide(rules: List<PlainRule>, target: String, type: ReqType, first: Boolean, page: String, m: String): Boolean? {
        val hit = rules.filter { it.matches(target, type, first, page, m) }
        return when {
            hit.isEmpty() -> null
            hit.any { it.exception && it.important } -> false
            hit.any { it.important } -> true
            hit.any { it.exception } -> false
            else -> true
        }
    }

    private fun verdict(d: FilterRules.Decision?): Boolean? = when (d) {
        null -> null
        is FilterRules.Decision.Block -> true
        FilterRules.Decision.AllowByException -> false
    }

    private val bundled: Map<String, List<List<String>>> by lazy {
        javaClass.getResourceAsStream("/blocklist/rules.tsv")!!.bufferedReader().readLines()
            .filter { !it.startsWith("#") }.map { it.split("\t") }.groupBy { it[1] }
    }

    private fun parents(host: String): List<String> =
        generateSequence(host) { h -> h.substringAfter('.', "").ifEmpty { null } }.toList()

    /** An address the pattern matches, as far as it is plain. */
    private fun addressFor(pattern: String): String = pattern
        .replace("(?:[^a-zA-Z0-9_\\-.%]|$)", "/").replace(".*", "x1")
        .replace(Regex("\\\\(.)"), "$1").removeSuffix("$")
        .let { if (it.startsWith("/") || it.startsWith("?")) it else "/$it" }

    @Test
    fun decidesLikeThePlainEngineOnTheWholeBundledList() {
        val random = Random(7)
        var asked = 0
        var blocked = 0
        var allowed = 0
        for ((host, lines) in bundled) {
            // Two hosts carry 100,000 rules between them: a sample
            // of addresses there, every rule everywhere else.
            val probes = if (lines.size > 2_000) lines.shuffled(random).take(150) else lines
            val plain = parents(host).flatMap { bundled[it].orEmpty() }
                .let { all -> if (all.size > 2_000) null else all.map(::PlainRule) }
            for (line in probes) {
                val path = addressFor(line[2])
                val variants = listOf(path, path.dropLast(1), path + "z", path.uppercase(), "/other")
                val named = line[5].split("|").first().removePrefix("~")
                val page = listOf("", host, "example.org", named).random(random)
                val type = line[3].split(",").mapNotNull { t -> ReqType.entries.find { it.name == t } }
                    .randomOrNull(random).takeIf { random.nextInt(4) > 0 } ?: ReqType.entries.random(random)
                val method = if (random.nextInt(8) == 0) "POST" else "GET"
                for (v in variants) {
                    val url = "https://$host$v"
                    if (UrlLogic.hostOf(url) != host) continue
                    val target = v.substringBefore('#')
                    val first = page.isEmpty() || host == page || host.endsWith(".$page") || page.endsWith(".$host")
                    // On the two big hosts compile only the rules
                    // whose first letters could fit.
                    val rules = plain ?: parents(host).flatMap { bundled[it].orEmpty() }
                        .filter { it[2].length < 6 || it[2].take(4).any { c -> c in "\\.([*" } || it[2].take(4).equals(v.take(4), true) }
                        .map(::PlainRule)
                    val expected = plainDecide(rules, target, type, first, page, method)
                    assertEquals("$url as $type on '$page' ($method)", expected,
                        verdict(FilterRules.decide(url, type, page, method)))
                    asked++
                    if (expected == true) blocked++
                    if (expected == false) allowed++
                }
            }
        }
        println("compact list check: $asked addresses, $blocked blocked, $allowed allowed by exception")
        assertTrue(asked > 100_000 && blocked > 10_000 && allowed > 500)
    }

    /** A pattern that is no valid regex used to match every address
     *  of its host; now its plain start can still rule it out. The
     *  bundled list must therefore not contain one. */
    @Test
    fun everyBundledPatternCompiles() {
        val patterns = bundled.values.flatten().map { it[2] }.toSet()
        assertEquals(emptyList<String>(), patterns.filter { runCatching { Regex("^$it") }.isFailure })
    }

    @Test
    fun oddPatternsStillGetTheFullMatch() {
        val patterns = listOf(
            "", "/a|/b", "/ab*c", "/ab?c", "/a+", "/a{2}", ".*/x", "/[ab]/", "/a\\.b", "/a\\|b",
            "/a(?:[^a-zA-Z0-9_\\-.%]|$)", "/a(?:[^a-zA-Z0-9_\\-.%]|$)*c", "/a$", "/\\d", "/é", "/a\\\\|/b",
        )
        val paths = listOf(
            "", "/", "/a", "/b", "/ac", "/abc", "/abbc", "/aa", "/aaa", "/x", "/q/x", "/a/", "/a.b", "/axb",
            "/a%7Cb", "/a?c", "/a//c", "/ab", "/7", "/A", "/é", "/a%",
        )
        for (pattern in patterns) for (flag in listOf("-", "m", "i")) for (kind in listOf("B", "E")) {
            val line = "$kind\texample.com\t$pattern\t-\t-\t-\t$flag"
            val compact = FilterRules.RuleSet(listOf("B\tother.com\t/z\t-\t-\t-\t-", line, "# note", "short"), emptyList())
            assertEquals(2, compact.ruleCount)
            val plain = listOf(PlainRule(line.split("\t")))
            for (path in paths) {
                val url = "https://www.example.com$path"
                if (UrlLogic.hostOf(url).isEmpty()) continue
                assertEquals("pattern '$pattern' ($flag) on '$path'",
                    plainDecide(plain, path, ReqType.OTHER, true, "", "GET"),
                    verdict(compact.decide(url, ReqType.OTHER, "")))
            }
        }
    }

    @Test
    fun rulesOfOneHostNeedNotStandTogether() {
        val rules = FilterRules.RuleSet(listOf(
            "B\ta.com\t/one\t-\t-\t-\t-", "B\tb.com\t/two\t-\t-\t-\t-", "B\ta.com\t/three\t-\t-\t-\t-",
        ), emptyList())
        for (path in listOf("one", "three")) {
            assertEquals(true, verdict(rules.decide("https://a.com/$path", ReqType.OTHER, "")))
        }
        assertNull(rules.decide("https://a.com/two", ReqType.OTHER, ""))
        assertNull(rules.decide("https://com/one", ReqType.OTHER, ""))
    }

    @Test
    fun blocklistHoldsExactlyTheBundledNames() {
        val names = javaClass.getResourceAsStream("/blocklist/domains.txt")!!.bufferedReader().readLines()
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        // What the loader relies on.
        assertTrue(names.all { it == it.trim().lowercase() })
        assertEquals(names.size, names.toSet().size)
        assertEquals(names.size, Blocklist.size)
        val set = names.toSet()
        for (name in names) {
            assertTrue(name, Blocklist.isBlocked(name))
            assertTrue(name, Blocklist.isBlocked(" Sub.${name.uppercase()}. "))
            // Neighbours of a listed name.
            for (near in listOf("x$name", name.drop(1), name.substringAfter('.'))) {
                val expected = parents(near.trimEnd('.')).any { it in set }
                assertEquals(near, expected, Blocklist.isBlocked(near))
            }
        }
        assertFalse(Blocklist.isBlocked("."))
    }
}
