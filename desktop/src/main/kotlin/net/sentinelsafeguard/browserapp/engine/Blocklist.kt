package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// Domain-level request blocking for the desktop engine.
//
// The list (resources/blocklist/domains.txt) is generated from the
// SAME filter lists the Android edition bundles with uBlock Origin
// 1.76.0 (EasyList, EasyPrivacy, uBlock's own lists, URLHaus) —
// see desktop/tools/generate_blocklist.py for the extraction rules
// and its header for counts and provenance. This file is the flat
// host layer: host-wide rules, applied with the usual subdomain
// walk. Since 1.4.0 the lists' SCOPED rules (paths, types,
// parties, $domain=, scoped exceptions) are compiled separately
// into FilterRules and decided before this layer is consulted;
// this layer remains the fast path for the hosts the lists block
// outright. Neither layer is uBlock Origin; cosmetic filtering
// arrives in Release D and scriptlets are not reproduced — the
// About and Shields copy says so in plain words.
// ---------------------------------------------------------------------------

object Blocklist {
    /** Category id fed into the shared ShieldCounts for blocks
     *  attributed to the flat host list and to scoped rules on
     *  uncategorized hosts (ad & tracker blocking). The ETP list
     *  categories have their own ids in FilterRules. */
    const val CATEGORY_DOMAIN = 1

    private val domains: Set<String> by lazy { load() }

    val size: Int get() = domains.size

    private fun load(): Set<String> {
        val stream = Blocklist::class.java.getResourceAsStream("/blocklist/domains.txt")
            ?: return emptySet()
        val out = HashSet<String>(110_000)
        stream.bufferedReader().useLines { lines ->
            for (line in lines) {
                val s = line.trim()
                if (s.isEmpty() || s.startsWith("#")) continue
                out += s
            }
        }
        return out
    }

    /** True when [host] or any parent domain of it is listed —
     *  the same subdomain semantics as the source rules (a rule
     *  for example.com covers ads.example.com). */
    fun isBlocked(host: String): Boolean {
        var h = host.trim().lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        while (true) {
            if (domains.contains(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }
}
