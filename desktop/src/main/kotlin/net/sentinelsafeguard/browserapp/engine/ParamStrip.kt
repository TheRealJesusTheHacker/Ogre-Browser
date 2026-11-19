package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// Query-parameter stripping for the desktop edition (1.4.0,
// Parity Release C). The Android edition gets this from
// GeckoView's ETP query-parameter stripping; the desktop engine
// reproduces it in the single navigation funnel (CefHost's
// onBeforeBrowse, which both processes share): before a
// main-frame GET navigation loads, known tracking parameters are
// removed from the address — click ids (fbclid, gclid, msclkid,
// …), the utm_* family, and every $removeparam directive in the
// bundled filter lists (232 of them, compiled into
// blocklist/removeparams.tsv by tools/generate_rules.py; a
// directive is either a parameter name or a /regex/ matched
// against the raw "name=value" pair, host-scoped or global).
//
// Only the address changes — the page is then loaded from the
// stripped URL, exactly as the reference behaves. Loopback /
// LAN addresses and .onion are exempt, the same standing
// exemptions as the rest of the engine (a local app's own query
// strings are not web tracking). Non-navigation requests are
// never rewritten: a subresource's query string is the page's
// business, and the rule engine judges it as-is.
// ---------------------------------------------------------------------------

object ParamStrip {

    /** Click-id / tracker parameter names stripped everywhere,
     *  on top of the lists' own $removeparam directives. (The
     *  utm_* family is stripped by prefix, below.) */
    val BUILT_IN: Set<String> = setOf(
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid",
        "twclid", "ttclid", "igshid", "li_fat_id", "mc_cid",
        "mc_eid", "y_mclid", "yclid", "rb_clickid", "s_cid",
        "vero_id", "wickedid", "zanpid",
    )

    private const val PREFIX = "utm_"

    /** Returns the stripped URL, or null when nothing would
     *  change (or the URL is out of scope). [directives] are the
     *  (scope, name-or-/regex/) pairs from the bundled lists. */
    fun strip(
        url: String,
        directives: List<Pair<String, String>> = FilterRules.removeParamDirectives,
    ): String? {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null
        }
        val host = net.sentinelsafeguard.browserapp.tabs.UrlLogic.hostOf(url)
        if (host.isEmpty() || host.endsWith(".onion") || isLocal(host)) {
            return null
        }
        val q = url.indexOf('?')
        if (q < 0) return null
        val fragIdx = url.indexOf('#', q)
        val queryEnd = if (fragIdx >= 0) fragIdx else url.length
        val query = url.substring(q + 1, queryEnd)
        if (query.isEmpty()) return null
        val applicable = directives.filter { (scope, _) ->
            scope == "*" || host == scope || host.endsWith(".$scope")
        }
        val regexes = applicable.mapNotNull { (_, v) ->
            if (v.length > 2 && v.startsWith("/") && v.endsWith("/")) {
                runCatching { Regex(v.substring(1, v.length - 1)) }.getOrNull()
            } else {
                null
            }
        }
        val names = applicable.mapNotNull { (_, v) ->
            if (v.startsWith("/")) null else v.lowercase()
        }.toSet()
        val kept = ArrayList<String>()
        var dropped = false
        for (pair in query.split('&')) {
            val name = pair.substringBefore('=')
            val lname = name.lowercase()
            val drop = lname in BUILT_IN || lname.startsWith(PREFIX) ||
                lname in names || regexes.any { it.containsMatchIn(pair) }
            if (drop) {
                dropped = true
            } else {
                kept.add(pair)
            }
        }
        if (!dropped) return null
        val out = StringBuilder(url.substring(0, q))
        if (kept.isNotEmpty()) {
            out.append('?').append(kept.joinToString("&"))
        }
        if (fragIdx >= 0) out.append(url.substring(fragIdx))
        return out.toString()
    }

    /** Loopback / private / link-local hosts — mirrors the
     *  engine's standing local exemption (CefHost.isLocalAddress
     *  applies the same ranges to top-level navigations). */
    private fun isLocal(hostRaw: String): Boolean {
        val host = hostRaw.trim().trim('[', ']').lowercase()
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (host.contains(':')) {
            return host == "::1" || host.startsWith("fe8") ||
                host.startsWith("fe9") || host.startsWith("fea") ||
                host.startsWith("feb") || host.startsWith("fc") ||
                host.startsWith("fd")
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it !in 0..255 }) return false
        return when (nums[0]) {
            0, 10, 127 -> true
            172 -> nums[1] in 16..31
            192 -> nums[1] == 168
            169 -> nums[1] == 254
            else -> false
        }
    }
}
