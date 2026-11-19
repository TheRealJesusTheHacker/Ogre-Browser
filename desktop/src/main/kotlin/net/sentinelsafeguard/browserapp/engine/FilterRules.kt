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
// Blocklist; per-host rule lists are short, and each rule's
// regex compiles lazily on first use, so the ~134k compiled
// rules cost nothing for hosts a session never visits.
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

    class Rule(
        val exception: Boolean,
        val host: String,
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
        private val regex: Regex? by lazy {
            if (regexSource.isEmpty()) {
                null // match-all pattern (host-wide rule with options)
            } else {
                runCatching { Regex("^" + regexSource) }.getOrNull()
            }
        }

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
            val rx = regex ?: return true
            val t = if (matchCase) target else target.lowercase()
            return rx.find(t) != null
        }

        private fun domainMatch(host: String, domain: String): Boolean =
            host == domain || host.endsWith(".$domain")
    }

    /** A compiled rule set. Production loads the bundled TSV
     *  resources; tests construct sets from synthetic lines. */
    class RuleSet(ruleLines: List<String>, categoryLines: List<String>) {
        private val byHost: Map<String, List<Rule>>
        private val categories: Map<String, Int>

        val ruleCount: Int

        init {
            val map = HashMap<String, MutableList<Rule>>()
            var n = 0
            for (line in ruleLines) {
                val r = parseRule(line) ?: continue
                map.getOrPut(r.host) { ArrayList() }.add(r)
                n++
            }
            byHost = map
            ruleCount = n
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
            val matching = ArrayList<Rule>()
            var h: String? = host
            while (h != null) {
                byHost[h]?.let { rules ->
                    for (r in rules) {
                        if (r.matches(target, type, firstParty, pageHost, method)) {
                            matching.add(r)
                        }
                    }
                }
                val dot = h.indexOf('.')
                h = if (dot < 0) null else h.substring(dot + 1)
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

        private fun parseRule(line: String): Rule? {
            val s = line.trimEnd('\n')
            if (s.isEmpty() || s.startsWith("#")) return null
            val p = s.split("\t")
            if (p.size < 7) return null
            val types = if (p[3] == "-") {
                emptySet()
            } else {
                p[3].split(",").mapNotNull {
                    runCatching { ReqType.valueOf(it) }.getOrNull()
                }.toSet()
            }
            var includes = emptyList<String>()
            var excludes = emptyList<String>()
            if (p[5] != "-") {
                val parts = p[5].split("|")
                includes = parts.filter { !it.startsWith("~") }
                excludes = parts.filter { it.startsWith("~") }.map { it.substring(1) }
            }
            val flags = if (p[6] == "-") emptyList() else p[6].split(",")
            return Rule(
                exception = p[0] == "E",
                host = p[1],
                regexSource = p[2],
                types = types,
                party = if (p[4] == "-") "" else p[4],
                domainIncludes = includes,
                domainExcludes = excludes,
                important = "i" in flags,
                matchCase = "m" in flags,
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
            readResource("/blocklist/rules.tsv"),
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
