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

    /** The names stay bytes (see HostTable): as strings the set
     *  held 400,000 objects. */
    private val domains: HostTable by lazy { load() }

    val size: Int get() = domains.size

    private fun load(): HostTable {
        // Generated file: one lower-case name per line, no
        // duplicates (pinned by CompactListsTest).
        val bytes = HostTable.resource("/blocklist/domains.txt")
        val out = HostTable(bytes, 100_000)
        HostTable.forEachLine(bytes) { from, to ->
            if (to > from && bytes[from] != '#'.code.toByte()) out.add(from, to)
        }
        return out
    }

    /** True when [host] or any parent domain of it is listed —
     *  the same subdomain semantics as the source rules (a rule
     *  for example.com covers ads.example.com). */
    fun isBlocked(host: String): Boolean {
        val h = host.trim().lowercase().trimEnd('.').toByteArray()
        if (h.isEmpty()) return false
        HostTable.forEachParent(h) { if (domains.contains(h, it)) return true }
        return false
    }
}
