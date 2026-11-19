package net.sentinelsafeguard.browserapp.engine

import org.json.JSONObject

// ---------------------------------------------------------------------------
// Cosmetic filtering for the desktop edition (1.5.0, Parity
// Release D — the cosmetic half of the parity audit's NF-1
// decomposition).
//
// Through 1.4.0 the desktop blocked ad/tracker REQUESTS but hid
// nothing: an ad served first-party stayed fully visible, and a
// blocked ad left its empty box on the page. The bundled filter
// lists (the same uBlock Origin 1.76.0 lists as the network
// generators) carry the hiding half of the work as cosmetic
// rules; tools/generate_cosmetic.py compiles them into the
// resources under /cosmetic/:
//
//   - hide rules (##): plain CSS selectors, hidden with
//     `display:none!important` — generic ones apply to every
//     protected page, host-scoped ones to their hosts (and
//     subdomains; an `name.*` spec is a uBO entity and matches
//     that name under any TLD);
//   - style rules (:style(...) suffixes and #$# rules): plain
//     CSS declarations applied to their selectors;
//   - procedural chains (##^… and operator chains): evaluated
//     IN the page by the bundled engine script
//     (/cosmetic/engine.js) — :has-text/:contains, :has/:not,
//     :xpath, :upward, :matches-css, :matches-attr,
//     :matches-path gates, selector steps after operators, and
//     the :remove()/:style()/:remove-attr()/:remove-class()
//     actions, re-run on DOM mutations;
//   - exceptions (#@#): suppress the hide selector / style
//     selector / procedural chain whose text they name, on the
//     hosts they cover — applied here, at payload assembly.
//
// NOT compiled (the NF-1 residual, counted by the generator and
// named in the About copy): scriptlets (##+js — 10,428 rules),
// chains nesting a procedural operator inside another operator's
// argument (129), and chains using :others() or :watch-attr
// (69). The compiled set is exactly what this engine applies —
// the counts below are read from the bundled data, never
// restated from the lists by hand.
//
// Injection is CefHost's (at frame load start, gated on the
// tab's per-site protection choice — the same switch that gates
// network blocking). The shield badge keeps counting blocked
// REQUESTS only; elements this engine hides are counted in the
// page by the engine script itself and reported separately
// (see CefHostEvents.onCosmeticHidden).
// ---------------------------------------------------------------------------

object CosmeticRules {

    /** One compiled data set. Production loads the bundled TSV
     *  resources; tests construct sets from synthetic lines. */
    class DataSet(
        hideGenericLines: List<String>,
        hideSpecificLines: List<String>,
        styleGenericLines: List<String>,
        styleSpecificLines: List<String>,
        genericNegatedLines: List<String>,
        proceduralLines: List<String>,
        exceptionLines: List<String>,
    ) {
        val genericHide: List<String> = hideGenericLines.clean()
        /** host spec -> selectors (spec may be an entity `x.*`). */
        val specificHide: Map<String, List<String>> =
            hideSpecificLines.rows(2).groupBy({ it[0] }, { it[1] })
        /** selector -> declarations. */
        val genericStyle: Map<String, String> =
            styleGenericLines.rows(2).associate { it[0] to it[1] }
        /** host spec -> (selector, declarations) rows. */
        val specificStyle: Map<String, List<Pair<String, String>>> =
            styleSpecificLines.rows(3).groupBy({ it[0] }, { it[1] to it[2] })
        /** Generic rules carrying only negated domains: they
         *  apply everywhere except the named hosts. */
        val genericNegated: List<NegatedRow> = genericNegatedLines.rows(4)
            .map { NegatedRow(it[0].split(","), it[1], it[2], it[3]) }
        /** scope ("*" = generic) -> (negations, chain JSON). */
        val procedural: Map<String, List<Pair<List<String>, String>>> =
            proceduralLines.rows(3).groupBy({ it[0] }, {
                (if (it[1].isEmpty()) emptyList() else it[1].split(",")) to it[2]
            })
        val exceptions: List<ExceptionRow> = exceptionLines.rows(4)
            .map {
                ExceptionRow(
                    it[0],
                    if (it[1].isEmpty()) emptyList() else it[1].split(","),
                    it[2], it[3],
                )
            }

        val specificHideRows: Int get() = specificHide.values.sumOf { it.size }
        val styleRows: Int
            get() = genericStyle.size + specificStyle.values.sumOf { it.size }
        val proceduralRows: Int get() = procedural.values.sumOf { it.size }
        /** Every compiled cosmetic rule row (hide + style +
         *  procedural; exceptions are rules too but are counted
         *  separately — they un-apply, they do not apply). */
        val totalRows: Int
            get() = genericHide.size + specificHideRows + styleRows +
                proceduralRows + genericNegated.size

        data class NegatedRow(
            val negations: List<String>, val kind: String,
            val a: String, val b: String,
        )

        data class ExceptionRow(
            val scope: String, val negations: List<String>,
            val kind: String, val value: String,
        )

        private fun List<String>.clean(): List<String> = mapNotNull {
            val s = it.trim()
            // Generated-file headers are "# " comments. A line
            // starting with '#' but no space is an ID selector
            // (#AD_300) — data, never a comment.
            if (s.isEmpty() || s.startsWith("# ")) null else s
        }

        private fun List<String>.rows(cols: Int): List<List<String>> =
            filter { it.isNotBlank() && !it.startsWith("# ") }
                // No trim: a trailing TAB is a real (empty) last
                // column — trimming it would drop the row.
                .map { it.removeSuffix("\r").split("\t") }
                .filter { it.size >= cols }
    }

    /** What one page gets: the stylesheet text and the
     *  procedural chains (a JSON array), plus the counts of each
     *  kind that went in — the numbers the tests pin. */
    class Payload(
        val cssText: String,
        val proceduralJson: String,
        val hideSelectors: Int,
        val styleRules: Int,
        val proceduralRules: Int,
    )

    private val production: DataSet by lazy {
        DataSet(
            readResource("/cosmetic/hide-generic.txt"),
            readResource("/cosmetic/hide-specific.tsv"),
            readResource("/cosmetic/style-generic.tsv"),
            readResource("/cosmetic/style-specific.tsv"),
            readResource("/cosmetic/generic-negated.tsv"),
            readResource("/cosmetic/procedural.tsv"),
            readResource("/cosmetic/exceptions.tsv"),
        )
    }

    val data: DataSet get() = production

    val totalCompiledRows: Int get() = production.totalRows

    fun payloadFor(hostRaw: String): Payload = payloadFor(production, hostRaw)

    fun payloadFor(ds: DataSet, hostRaw: String): Payload {
        val host = hostRaw.trim().lowercase().trimEnd('.')
        // Exceptions that cover this host, by kind.
        val excHide = HashSet<String>()
        val excStyle = HashSet<String>()
        val excProc = HashSet<String>()
        for (e in ds.exceptions) {
            if (e.scope != "*" && !hostMatches(host, e.scope)) continue
            if (e.negations.any { hostMatches(host, it) }) continue
            when (e.kind) {
                "H" -> excHide.add(e.value)
                "S" -> excStyle.add(e.value)
                "P" -> excProc.add(e.value)
            }
        }
        val hide = LinkedHashSet<String>()
        for (sel in ds.genericHide) if (sel !in excHide) hide.add(sel)
        for ((spec, sels) in ds.specificHide) {
            if (hostMatches(host, spec)) {
                for (sel in sels) if (sel !in excHide) hide.add(sel)
            }
        }
        val style = LinkedHashMap<String, String>()
        for ((sel, decls) in ds.genericStyle) {
            if (sel !in excStyle) style[sel] = decls
        }
        for ((spec, rows) in ds.specificStyle) {
            if (hostMatches(host, spec)) {
                for ((sel, decls) in rows) {
                    if (sel !in excStyle) style[sel] = decls
                }
            }
        }
        for (row in ds.genericNegated) {
            if (row.negations.any { hostMatches(host, it) }) continue
            when (row.kind) {
                "H" -> if (row.a !in excHide) hide.add(row.a)
                "S" -> if (row.a !in excStyle) style[row.a] = row.b
            }
        }
        val proc = ArrayList<String>()
        for ((scope, rows) in ds.procedural) {
            if (scope != "*" && !hostMatches(host, scope)) continue
            for ((negations, json) in rows) {
                if (negations.any { hostMatches(host, it) }) continue
                if (json !in excProc) proc.add(json)
            }
        }
        val css = StringBuilder()
        for (sel in hide) css.append(sel).append("{display:none!important}\n")
        for ((sel, decls) in style) {
            css.append(sel).append('{').append(decls).append("}\n")
        }
        return Payload(
            cssText = css.toString(),
            proceduralJson = "[" + proc.joinToString(",") + "]",
            hideSelectors = hide.size,
            styleRules = style.size,
            proceduralRules = proc.size,
        )
    }

    /** Host-spec matching, shared by specific rules, negations
     *  and exception scopes: a plain spec matches itself and its
     *  subdomains. An entity spec `name.*` matches the hosts
     *  whose REGISTRABLE domain's first label is `name` — the
     *  name under any TLD, subdomains included: the label just
     *  before a one-label TLD (smile.amazon.de), or just before
     *  a common two-label public suffix (www.amazon.co.uk).
     *  A name appearing as a mere subdomain label does NOT
     *  match (amazon.example.org is example.org's subdomain,
     *  not the amazon entity). The two-label set is the common
     *  second-level labels — an approximation of the public
     *  suffix list, stated as such. */
    fun hostMatches(host: String, specRaw: String): Boolean {
        val spec = specRaw.trim().lowercase().trimEnd('.')
        if (spec.isEmpty()) return false
        if (spec.endsWith(".*")) {
            val name = spec.dropLast(2)
            val labels = host.split('.')
            if (labels.size >= 2 && labels[labels.size - 2] == name) return true
            if (labels.size >= 3 && labels[labels.size - 3] == name &&
                labels[labels.size - 2] in TWO_LABEL_SUFFIX
            ) return true
            return false
        }
        return host == spec || host.endsWith(".$spec")
    }

    /** Second-level labels that commonly sit under a two-label
     *  public suffix (co.uk, com.au, org.uk, ac.jp, …). */
    private val TWO_LABEL_SUFFIX = setOf(
        "ac", "co", "com", "edu", "go", "gov", "me", "ne", "net", "or", "org",
    )

    // -- injection scripts ------------------------------------------------

    private const val CHUNK = 32768

    private val engineTemplate: String by lazy {
        CosmeticRules::class.java.getResourceAsStream("/cosmetic/engine.js")
            ?.bufferedReader()?.readText() ?: ""
    }

    /** The ordered scripts CefHost executes in a frame: the
     *  engine bootstrap, then the payload in chunks (stylesheet
     *  text first, the procedural JSON last — the engine starts
     *  when every chunk has arrived). */
    fun scriptsFor(host: String, nonce: Int): List<String> =
        scriptsFor(production, host, nonce)

    fun scriptsFor(ds: DataSet, host: String, nonce: Int): List<String> {
        val payload = payloadFor(ds, host)
        val cssChunks = payload.cssText.chunked(CHUNK)
        val bootstrap = engineTemplate
            .replace("__NONCE__", nonce.toString())
            .replace("__CSSN__", cssChunks.size.toString())
        val out = ArrayList<String>(cssChunks.size + 2)
        out.add(bootstrap)
        for (chunk in cssChunks) {
            out.add("__ogreCosPush(0," + JSONObject.quote(chunk) + ");")
        }
        out.add("__ogreCosPush(1," + JSONObject.quote(payload.proceduralJson) + ");")
        return out
    }

    private fun readResource(path: String): List<String> {
        val stream = CosmeticRules::class.java.getResourceAsStream(path)
            ?: return emptyList()
        return stream.bufferedReader().readLines()
    }
}
