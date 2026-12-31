package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// Scoped network-rule engine for the desktop edition (1.4.0,
// Parity Release C — the network half of the parity audit's NF-1
// decomposition).
//
// Through 1.3.0 the desktop blocked at domain granularity only:
// Blocklist's flat host set. The bundled filter lists (the same
// uBlock Origin 1.76.0 lists the Android edition carries) express
// far more — path-scoped rules (||host/path…), typed rules
// ($script, $image, …), party rules ($third-party), $domain=
// scoping, and scoped exceptions (@@||host/path…) — and every one
// of those was dropped by the old generator. This engine compiles
// them (tools/generate_rules.py -> resources/blocklist/rules.tsv)
// and decides per request, at the granularity the lists wrote:
//
//   - an exception that matches (path, type, party, domain,
//     method) ALLOWS the request — including over the flat host
//     list, which is exactly what a scoped @@ rule means;
//   - an $important block rule beats a non-important exception,
//     and an $important exception beats an $important block
//     (uBlock's precedence, simplified to these two rungs);
//   - otherwise a matching block rule blocks, counted under the
//     host's shield category (fingerprinting / cryptomining
//     services are categories of their own — categories.tsv,
//     derived from the bundled lists' own rules for those
//     services, verified at generation time).
//
// NOT reproduced (the NF-1 residual, named in the About copy):
// cosmetic rules (Release D), scriptlets, $csp/$redirect
// response-shaping ($redirect rules are compiled as blocks —
// the request never reaches the network either way), dynamic
// filtering, generic (non-||) patterns and wildcard hosts.
//
// Rules are indexed by host with the same parent-domain walk as
// Blocklist. The bundled set is 134,170 rules (17 MB of text), and
// two hosts own 80 % of it, so the rules stay what they are in the
// file: bytes, in one array, without the repeated host names. A
// request walks its hosts' rules comparing the pattern's plain
// leading characters with the address; only a rule that survives
// that is turned into an object and decided in full. Nothing is
// decided by the shortcut alone except "this pattern cannot match".
// (Through 1.6.1 every rule was an object with its own strings, 60 MB
// of heap after the first page and several times that while loading,
// and each rule of a visited host kept its compiled regex.)
// ---------------------------------------------------------------------------

object FilterRules {
    /** ShieldCounts category ids for the ETP list categories.
     *  (Category 1 is Blocklist.CATEGORY_DOMAIN.) */
    const val CATEGORY_FINGERPRINTING = 2
    const val CATEGORY_CRYPTOMINING = 3

    enum class ReqType {
        SCRIPT, IMAGE, STYLESHEET, FONT, MEDIA, XHR, SUBDOCUMENT,
        DOCUMENT, OBJECT, PING, WEBSOCKET, OTHER,
    }

    sealed class Decision {
        data class Block(val category: Int) : Decision()
        object AllowByException : Decision()
    }

    private class Rule(
        val exception: Boolean,
        private val regexSource: String,
        val types: Set<ReqType>,
        /** "", "1p" or "3p". */
        val party: String,
        val domainIncludes: List<String>,
        val domainExcludes: List<String>,
        val important: Boolean,
        val matchCase: Boolean,
        val method: String?,
    ) {
        fun matches(target: String, type: ReqType, firstParty: Boolean,
                    pageHost: String, requestMethod: String): Boolean {
            if (types.isNotEmpty() && type !in types) return false
            if (party == "1p" && !firstParty) return false
            if (party == "3p" && firstParty) return false
            if (method != null && !method.equals(requestMethod, ignoreCase = true)) {
                return false
            }
            if (domainExcludes.any { domainMatch(pageHost, it) }) return false
            if (domainIncludes.isNotEmpty() &&
                domainIncludes.none { domainMatch(pageHost, it) }
            ) {
                return false
            }
            // Empty = match-all (host-wide rule with options), and
            // so is a pattern that does not compile.
            if (regexSource.isEmpty()) return true
            val rx = regexFor(regexSource) ?: return true
            val t = if (matchCase) target else target.lowercase()
            return rx.find(t) != null
        }

        private fun domainMatch(host: String, domain: String): Boolean =
            host == domain || host.endsWith(".$domain")
    }

    /** The generator's pattern for a separator ("^" in the lists).
     *  It ends most rules, so the stored form is one byte. */
    internal const val SEPARATOR = "(?:[^a-zA-Z0-9_\\-.%]|$)"
    private val SEPARATOR_BYTES = SEPARATOR.toByteArray()
    private const val SEP: Byte = 1
    private const val TAB = '\t'.code.toByte()

    // First byte of a stored rule.
    private const val EXCEPTION = 1
    private const val MATCH_CASE = 2
    /** The pattern has a bare "|": its start proves nothing. */
    private const val ALTERNATIVES = 4

    /** The few patterns that get as far as a full match, compiled. */
    private val regexCache = object : LinkedHashMap<String, Regex?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Regex?>) = size > 256
    }

    private fun regexFor(source: String): Regex? = synchronized(regexCache) {
        if (source !in regexCache) regexCache[source] = runCatching { Regex("^$source") }.getOrNull()
        regexCache[source]
    }

    /** A compiled rule set. Production loads the bundled TSV
     *  resources; tests construct sets from synthetic lines.
     *  [text] is the rules file and is reworked in place. */
    class RuleSet(text: ByteArray, categoryLines: List<String>) {
        constructor(ruleLines: List<String>, categoryLines: List<String>) :
            this(ruleLines.joinToString("\n").toByteArray(), categoryLines)

        /** Per host: its name, then its rules, back to back. */
        private val blob: ByteArray
        /** Start of every name and rule in [blob], plus the end. */
        private val starts: IntArray
        /** Host number -> index of its name in [starts]. */
        private val groups: IntArray
        private val hosts: HostTable
        private val categories: Map<String, Int>

        val ruleCount: Int

        init {
            var lines = 0
            HostTable.forEachLine(text) { _, _ -> lines++ }
            val at = IntArray(lines * 2 + 1)
            val names = IntArray(lines + 1)
            val nameEnds = IntArray(lines)
            val tabs = IntArray(7)
            var entries = 0
            var groupCount = 0
            var out = 0
            HostTable.forEachLine(text) { from, to ->
                var n = 0
                for (i in from until to) {
                    if (text[i] == TAB && n < 7) tabs[n++] = i
                }
                if (n >= 6 && text[from] != '#'.code.toByte()) {
                    var kind = 0
                    if (tabs[0] == from + 1 && text[from] == 'E'.code.toByte()) kind = EXCEPTION
                    val flags = String(text, tabs[5] + 1, (if (n > 6) tabs[6] else to) - tabs[5] - 1)
                    if ("m" in flags.split(",")) kind = kind or MATCH_CASE
                    // Everything below writes at or before the place
                    // it reads from: a stored rule is never longer.
                    val host = tabs[0] + 1
                    val hostSize = tabs[1] - host
                    val g = groupCount - 1
                    val sameHost = g >= 0 && java.util.Arrays.equals(
                        text, at[names[g]], nameEnds[g], text, host, tabs[1],
                    )
                    if (!sameHost) {
                        text.copyInto(text, out, host, tabs[1])
                        names[groupCount] = entries
                        at[entries++] = out
                        out += hostSize
                        nameEnds[groupCount++] = out
                    }
                    at[entries++] = out
                    val kindAt = out++
                    var i = tabs[1] + 1
                    while (i < tabs[2]) {
                        if (separatorAt(text, i, tabs[2])) {
                            text[out++] = SEP
                            i += SEPARATOR_BYTES.size
                        } else {
                            if (text[i] == '|'.code.toByte()) kind = kind or ALTERNATIVES
                            // An escaped character travels with its "\".
                            if (text[i] == '\\'.code.toByte() && i + 1 < tabs[2]) text[out++] = text[i++]
                            text[out++] = text[i++]
                        }
                    }
                    text.copyInto(text, out, tabs[2], to)
                    out += to - tabs[2]
                    text[kindAt] = kind.toByte()
                }
            }
            at[entries] = out
            names[groupCount] = entries
            blob = text.copyOf(out)
            starts = at.copyOf(entries + 1)
            groups = names.copyOf(groupCount + 1)
            hosts = HostTable(blob, groupCount)
            for (g in 0 until groupCount) hosts.add(starts[groups[g]], starts[groups[g] + 1])
            ruleCount = entries - groupCount

            val cats = HashMap<String, Int>()
            for (line in categoryLines) {
                val s = line.trim()
                if (s.isEmpty() || s.startsWith("#")) continue
                val parts = s.split("\t")
                if (parts.size == 2) {
                    parts[1].toIntOrNull()?.let { cats[parts[0]] = it }
                }
            }
            categories = cats
        }

        private fun separatorAt(text: ByteArray, from: Int, to: Int): Boolean =
            to - from >= SEPARATOR_BYTES.size && java.util.Arrays.equals(
                text, from, from + SEPARATOR_BYTES.size, SEPARATOR_BYTES, 0, SEPARATOR_BYTES.size,
            )

        /** The shield category for [host] or any parent of it,
         *  or null when the host carries no category. */
        fun categoryFor(hostRaw: String): Int? {
            var h = hostRaw.trim().lowercase().trimEnd('.')
            while (true) {
                categories[h]?.let { return it }
                val dot = h.indexOf('.')
                if (dot < 0) return null
                h = h.substring(dot + 1)
            }
        }

        /** Decide one request. [pageHost] is the host of the
         *  document the request belongs to ("" when unknown —
         *  treated as first-party). Returns null when no rule
         *  speaks to the request (the flat Blocklist may still
         *  block it — the caller decides that next). */
        fun decide(
            url: String, type: ReqType, pageHost: String,
            method: String = "GET",
        ): Decision? {
            val host = net.sentinelsafeguard.browserapp.tabs.UrlLogic.hostOf(url)
            if (host.isEmpty()) return null
            val target = targetOf(url, host)
            val firstParty = pageHost.isEmpty() ||
                host == pageHost ||
                host.endsWith(".$pageHost") ||
                pageHost.endsWith(".$host")
            val lowered = target.lowercase()
            val matching = ArrayList<Rule>()
            val hostBytes = host.toByteArray()
            HostTable.forEachParent(hostBytes) { from ->
                hosts.forEach(hostBytes, from) { g ->
                    for (e in groups[g] + 1 until groups[g + 1]) {
                        if (cannotMatch(e, target, lowered)) continue
                        val rule = parseRule(e)
                        if (rule.matches(target, type, firstParty, pageHost, method)) {
                            matching.add(rule)
                        }
                    }
                }
            }
            if (matching.isEmpty()) return null
            val category = categoryFor(host) ?: Blocklist.CATEGORY_DOMAIN
            if (matching.any { it.exception && it.important }) {
                return Decision.AllowByException
            }
            if (matching.any { !it.exception && it.important }) {
                return Decision.Block(category)
            }
            if (matching.any { it.exception }) return Decision.AllowByException
            if (matching.any { !it.exception }) return Decision.Block(category)
            return null
        }

        /** True only when rule [e]'s pattern is certain not to
         *  match: a plain character it starts with, or the
         *  separator after those, differs from the address. At
         *  anything else — wildcards, classes, quantifiers, the
         *  end of the pattern — the full match decides. */
        private fun cannotMatch(e: Int, target: String, lowered: String): Boolean {
            val kind = blob[starts[e]].toInt()
            if (kind and ALTERNATIVES != 0) return false
            val t = if (kind and MATCH_CASE != 0) target else lowered
            var i = starts[e] + 1
            var j = 0
            while (true) {
                var c = blob[i++].toInt().toChar()
                if (c == '\t') return false
                val separator = c.code == SEP.toInt()
                if (c == '\\') {
                    c = blob[i++].toInt().toChar()
                    if (c.isLetterOrDigit()) return false
                } else if (c in ".[](){}*+?^$") {
                    return false
                }
                if (c.code > 0x7E || blob[i].toInt().toChar() in "*+?{") return false
                if (separator) return j < t.length && isWordCharacter(t[j])
                if (j == t.length || t[j] != c) return true
                j++
            }
        }

        private fun isWordCharacter(c: Char): Boolean =
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_-.%"

        private fun parseRule(e: Int): Rule {
            val kind = blob[starts[e]].toInt()
            // regex, types, party, domains, flags
            val p = String(blob, starts[e] + 1, starts[e + 1] - starts[e] - 1).split("\t")
            val types = if (p[1] == "-") {
                emptySet()
            } else {
                p[1].split(",").mapNotNull {
                    runCatching { ReqType.valueOf(it) }.getOrNull()
                }.toSet()
            }
            var includes = emptyList<String>()
            var excludes = emptyList<String>()
            if (p[3] != "-") {
                val parts = p[3].split("|")
                includes = parts.filter { !it.startsWith("~") }
                excludes = parts.filter { it.startsWith("~") }.map { it.substring(1) }
            }
            val flags = if (p[4] == "-") emptyList() else p[4].split(",")
            return Rule(
                exception = kind and EXCEPTION != 0,
                regexSource = p[0].replace(SEP.toInt().toChar().toString(), SEPARATOR),
                types = types,
                party = if (p[2] == "-") "" else p[2],
                domainIncludes = includes,
                domainExcludes = excludes,
                important = "i" in flags,
                matchCase = kind and MATCH_CASE != 0,
                method = flags.firstOrNull { it.startsWith("method=") }
                    ?.substringAfter("="),
            )
        }

        /** The part of the URL the pattern remainder matches
         *  against: everything after the host (path + query,
         *  fragment excluded) — "" when the URL ends at the host. */
        private fun targetOf(url: String, host: String): String {
            val schemeEnd = url.indexOf("://")
            val start = if (schemeEnd >= 0) schemeEnd + 3 else 0
            val idx = url.indexOf(host, start)
            if (idx < 0) return ""
            var rest = url.substring(idx + host.length)
            // Strip a :port suffix — the pattern space starts at
            // the path, as in the lists' own model.
            if (rest.startsWith(":")) {
                val cut = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
                rest = if (cut < 0) "" else rest.substring(cut)
            }
            val frag = rest.indexOf('#')
            if (frag >= 0) rest = rest.substring(0, frag)
            return rest
        }
    }

    // -- production set (bundled resources) -------------------------------

    private val production: RuleSet by lazy {
        RuleSet(
            HostTable.resource("/blocklist/rules.tsv"),
            readResource("/blocklist/categories.tsv"),
        )
    }

    /** $removeparam directives from the bundled lists:
     *  (scope host or "*", parameter name or /regex/). */
    val removeParamDirectives: List<Pair<String, String>> by lazy {
        readResource("/blocklist/removeparams.tsv").mapNotNull { line ->
            val s = line.trim()
            if (s.isEmpty() || s.startsWith("#")) {
                null
            } else {
                val p = s.split("\t")
                if (p.size == 2) p[0] to p[1] else null
            }
        }
    }

    val ruleCount: Int get() = production.ruleCount

    fun categoryFor(host: String): Int? = production.categoryFor(host)

    fun decide(
        url: String, type: ReqType, pageHost: String, method: String = "GET",
    ): Decision? = production.decide(url, type, pageHost, method)

    private fun readResource(path: String): List<String> {
        val stream = FilterRules::class.java.getResourceAsStream(path)
            ?: return emptyList()
        return stream.bufferedReader().readLines()
    }
}
