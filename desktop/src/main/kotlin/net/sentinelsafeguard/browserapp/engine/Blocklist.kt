package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// Domain-level request blocking for the desktop engine.
//
// The list (resources/blocklist/domains.txt) is generated from the
// SAME filter lists the Android edition bundles with uBlock Origin
// 1.76.0 (EasyList, EasyPrivacy, uBlock's own lists, URLHaus) —
// see desktop/tools/generate_blocklist.py for the extraction rules
// and its header for counts and provenance. Only host-wide rules
// are extracted; path-scoped and wildcard rules are not, and the
// runtime claim matches: this blocks REQUESTS to listed domains
// (with the usual subdomain walk), nothing more. It is not uBlock
// Origin and does no cosmetic or scriptlet filtering — the About
// and Shields copy says so in plain words.
// ---------------------------------------------------------------------------

object Blocklist {
    /** Category id fed into the shared ShieldCounts (the desktop
     *  engine has exactly one blocking category: listed domains). */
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
