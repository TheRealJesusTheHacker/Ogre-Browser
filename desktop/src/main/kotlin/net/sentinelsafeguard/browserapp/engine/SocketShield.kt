package net.sentinelsafeguard.browserapp.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.JarURLConnection
import java.util.zip.CRC32

// ---------------------------------------------------------------------------
// WebSockets to listed hosts (and WebTransport, their successor).
//
// CEF asks the handlers in CefHost about every request except these:
// a page could open wss://tracker.example with protection on. Only
// Chromium itself can refuse them, through the rules it lets an
// extension declare. So a small extension is written into the profile
// from the bundled lists and named on the command line. It is data:
// two rule files, no background script, no access to any page, nothing
// a page can load or ask. Its rules are in force before the first
// page loads.
//
//   list.json   the blocked hosts and the exceptions that apply to
//               sockets; written once per version of the lists
//   sites.json  the sites whose Shields are off; written at every
//               start and every change
//   apply.html  loaded for a moment, off screen, after a change while
//               the browser runs: Chromium reads sites.json only at
//               the start (CefHost.applySites)
//
// NOT covered, because Chromium does not consult an extension there:
// private tabs, and a socket opened by a service or shared worker.
// The Tor window does not load the extension. Rules for single paths
// of a host that is not listed are not applied to sockets.
// ---------------------------------------------------------------------------

internal class SocketShield(private val dir: File) {
    private var off = emptySet<String>()

    /** Protected hosts below a site that is off (see [entered]). */
    private val on = HashSet<String>()

    /** Writes what is missing or out of date. Returns the folder to
     *  load, or null when there is nothing safe to load. */
    fun prepare(sitesOff: Set<String>): File? = runCatching {
        check(',' !in dir.absolutePath) { "a comma in ${dir.absolutePath}" }
        dir.mkdirs()
        val list = File(dir, "list.json")
        val stamp = File(dir, "stamp")
        fun version() = "$FORMAT ${version(DOMAINS)} ${version(RULES)} ${checksum()}"
        if (!stamp.isFile || stamp.readText() != version()) {
            stamp.delete()
            list.writeText(listRules(HostTable.resource(DOMAINS), HostTable.resource(RULES)))
            File(dir, "manifest.json").writeText(MANIFEST)
            File(dir, APPLY_PAGE).writeText("<!doctype html><script src=apply.js></script>")
            File(dir, "apply.js").writeText(APPLY)
            stamp.writeText(version())
        }
        setSites(sitesOff)
        dir
    }.onFailure { System.err.println("ogre-engine: WebSockets are not judged: $it") }.getOrNull()

    /** A damaged or missing file must be noticed here, not by
     *  Chromium. */
    private fun checksum(): Long {
        val crc = CRC32()
        for (name in listOf("list.json", "manifest.json", APPLY_PAGE, "apply.js")) {
            File(dir, name).takeIf { it.isFile }?.let { crc.update(it.readBytes()) }
            crc.update('|'.code)
        }
        return crc.value
    }

    @Synchronized
    fun setSites(sitesOff: Set<String>) {
        off = sitesOff
        File(dir, "sites.json").writeText(siteRules(off, on))
    }

    /** A normal tab opens a page on [host]. True when the rules must
     *  be applied first: Shields belong to one exact host, Chromium's
     *  rules take its subdomains along, and this is a protected
     *  subdomain of a site whose Shields are off. */
    @Synchronized
    fun entered(host: String): Boolean {
        if (host in off || off.none { host.endsWith(".$it") } || !on.add(host)) return false
        setSites(off)
        return true
    }

    companion object {
        private const val FORMAT = 1
        private const val DOMAINS = "/blocklist/domains.txt"
        private const val RULES = "/blocklist/rules.tsv"
        private const val APPLY_PAGE = "apply.html"

        /** Follows from the "key" in [MANIFEST]: its SHA-256, in
         *  the letters a to p. */
        const val ORIGIN = "chrome-extension://dfblbgeddehggflpaonbepljielhmodk"
        const val APPLY_URL = "$ORIGIN/$APPLY_PAGE"

        /** Page titles, the way [APPLY] reports back. */
        const val APPLIED = "ogre-shields applied"
        const val REFUSED = "ogre-shields refused"

        private val MANIFEST = """
            {"manifest_version": 3, "name": "Ogre Shields", "version": "1.0", "key": "T2dyZSBCcm93c2VyIFNoaWVsZHMgMQ==",
             "permissions": ["declarativeNetRequest"],
             "declarative_net_request": {"rule_resources": [
              {"id": "list", "enabled": true, "path": "list.json"},
              {"id": "sites", "enabled": true, "path": "sites.json"}]}}
        """.trimIndent()

        private val APPLY = """
            (async () => {
              const net = chrome.declarativeNetRequest;
              try {
                const now = await (await fetch('sites.json', {cache: 'no-store'})).json();
                const before = (await net.getSessionRules()).map(r => r.id);
                await net.updateSessionRules({removeRuleIds: before, addRules: now});
                await net.updateEnabledRulesets({disableRulesetIds: ['sites']});
                document.title = '$APPLIED';
              } catch (e) { document.title = '$REFUSED ' + e; }
            })();
        """.trimIndent()

        private val SOCKETS = JSONArray(listOf("websocket", "webtransport"))
        private val NAME = Regex("[a-z0-9._-]+")

        // The order FilterRules decides in, and the user's choice
        // for a site above it.
        private const val BLOCK = 1
        private const val EXCEPTION = 2
        private const val IMPORTANT = 3
        private const val IMPORTANT_EXCEPTION = 4
        private const val SITE_OFF = 5

        private fun version(resource: String): String {
            val c = SocketShield::class.java.getResource(resource)?.openConnection() ?: return "none"
            return "${c.contentLengthLong}/${(c as? JarURLConnection)?.jarEntry?.crc}"
        }

        private fun rule(id: Int, priority: Int, block: Boolean, condition: JSONObject) = JSONObject()
            .put("id", id).put("priority", priority)
            .put("action", JSONObject().put("type", if (block) "block" else "allow"))
            .put("condition", condition.put("resourceTypes", SOCKETS))

        /** One rule per site, so that a site below another one can
         *  be off while its neighbours are not. */
        fun siteRules(off: Set<String>, on: Set<String>): String =
            JSONArray(off.filter(NAME::matches).mapIndexed { i, site ->
                val protected = (on.filter { it.endsWith(".$site") } + "www.$site").filter { it !in off && NAME.matches(it) }
                val c = JSONObject().put("topDomains", JSONArray(listOf(site)))
                if (protected.isNotEmpty()) c.put("excludedTopDomains", JSONArray(protected.distinct()))
                rule(i + 1, SITE_OFF, false, c)
            }).toString()

        /** The lists (domains.txt, rules.tsv) as Chromium's rules,
         *  reduced to what can decide about a socket to a listed
         *  host. */
        fun listRules(domains: ByteArray, rules: ByteArray): String {
            val listed = LinkedHashSet<String>()
            HostTable.forEachLine(domains) { from, to ->
                if (to > from && domains[from] != '#'.code.toByte()) listed.add(String(domains, from, to - from))
            }
            val parentsOfListed = listed.flatMapTo(HashSet()) { parents(it) }
            val out = JSONArray()
            fun add(priority: Int, block: Boolean, c: JSONObject) = out.put(rule(out.length() + 1, priority, block, c))
            add(BLOCK, true, JSONObject().put("requestDomains", JSONArray(listed)))
            // A page on the user's own machine may talk to itself,
            // although the lists name these addresses.
            listOf("0.0.0.0", "0.0.0.1", "127.0.0.1").filter { it in listed }.takeIf { it.isNotEmpty() }?.let {
                add(EXCEPTION, false, JSONObject().put("requestDomains", JSONArray(it)).put("domainType", "firstParty"))
            }

            // Rules for a whole host without conditions share one entry.
            val wholeHosts = LinkedHashMap<Pair<Int, Boolean>, MutableList<String>>()
            HostTable.forEachLine(rules) { from, to ->
                // Kind, host, pattern, types, party, domains, flags.
                // Only exceptions and "important" rules matter: every
                // host that is blocked as a whole is in the list.
                if (to - from > 2 && (rules[from] == 'E'.code.toByte() || rules[to - 1] != '-'.code.toByte())) {
                    val p = String(rules, from, to - from).split("\t")
                    val flags = p.getOrElse(6) { "-" }.split(",")
                    val exception = p[0] == "E"
                    val important = "i" in flags
                    val applies = p.size >= 7 && (exception || important) &&
                        (p[3] == "-" || "WEBSOCKET" in p[3].split(",")) &&
                        flags.none { it.startsWith("method=") && it != "method=get" } &&
                        (p[1] in parentsOfListed || parents(p[1]).any { it in listed })
                    val c = if (applies) condition(p[1], p[2], p[4], p[5], "m" in flags) else null
                    if (c != null) {
                        val priority = when {
                            exception -> if (important) IMPORTANT_EXCEPTION else EXCEPTION
                            else -> IMPORTANT
                        }
                        if (c.length() == 1 && c.has("requestDomains")) {
                            wholeHosts.getOrPut(priority to !exception) { ArrayList() }.add(p[1])
                        } else {
                            add(priority, !exception, c)
                        }
                    }
                }
            }
            for ((k, hosts) in wholeHosts) add(k.first, k.second, JSONObject().put("requestDomains", JSONArray(hosts)))
            return out.toString()
        }

        /** The host itself, then every parent domain. */
        private fun parents(host: String) = generateSequence(host) { h -> h.indexOf('.').let { if (it < 0) null else h.substring(it + 1) } }

        /** Null when the rule can never match, or cannot be said. */
        private fun condition(host: String, pattern: String, party: String, pages: String, matchCase: Boolean): JSONObject? {
            val c = JSONObject()
            val path = urlPattern(pattern) ?: return null
            if (path.isEmpty() || path == "^") {
                c.put("requestDomains", JSONArray(listOf(host)))
            } else {
                c.put("urlFilter", "||$host$path")
                if (matchCase) c.put("isUrlFilterCaseSensitive", true)
            }
            if (party == "1p") c.put("domainType", "firstParty")
            if (party == "3p") c.put("domainType", "thirdParty")
            if (pages != "-") {
                val (without, with) = pages.split("|").partition { it.startsWith("~") }
                val included = with.filter(NAME::matches)
                if (with.isNotEmpty() && included.isEmpty()) return null
                if (included.isNotEmpty()) c.put("initiatorDomains", JSONArray(included))
                val excluded = without.map { it.substring(1) }.filter(NAME::matches)
                if (excluded.isNotEmpty()) c.put("excludedInitiatorDomains", JSONArray(excluded))
            }
            return c
        }

        /** The generator's regular expression back in the notation
         *  of the lists, which is Chromium's too. Null for one that
         *  notation cannot express. */
        private fun urlPattern(regex: String): String? {
            val out = StringBuilder()
            var i = 0
            while (i < regex.length) {
                val c = regex[i]
                when {
                    regex.startsWith(FilterRules.SEPARATOR, i) -> { out.append('^'); i += FilterRules.SEPARATOR.length }
                    regex.startsWith(".*", i) -> { out.append('*'); i += 2 }
                    c == '$' && i == regex.length - 1 -> { out.append('|'); i++ }
                    c == '\\' && i + 1 < regex.length && !regex[i + 1].isLetterOrDigit() && regex[i + 1] !in "*^|" -> {
                        out.append(regex[i + 1]); i += 2
                    }
                    c in ".\\[](){}*+?^$|" || c.code !in 0x21..0x7E -> return null
                    else -> { out.append(c); i++ }
                }
            }
            return out.toString()
        }
    }
}
