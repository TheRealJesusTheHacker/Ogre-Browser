package net.sentinelsafeguard.browserapp.data

import org.json.JSONObject

// ---------------------------------------------------------------------------
// Per-site settings: the owner's own saved choices for individual
// sites (desktop site on/off, tracking protection on/off), kept
// in one small JSON file beside the other stores. A field left
// null means "no saved choice — the default rules decide".
//
// PRIVACY SHAPE: these records are written ONLY for NORMAL tabs.
// A private tab's choices stay in that tab and die with it —
// persisting them would leak the visit into a file, which is the
// one thing a private tab must never do. Tor space does not use
// this store at all.
//
// RESOLUTION ORDER (SitePolicy): the owner's saved choice for
// the host wins; then a built-in compatibility rule (SiteCompat,
// disclosed in Settings); then the standing default.
// ---------------------------------------------------------------------------

data class SiteOverride(
    val desktopMode: Boolean? = null,
    val trackingProtection: Boolean? = null,
)

class SiteSettingsStore(private val store: JsonFile) {
    private val sites = mutableMapOf<String, SiteOverride>()

    init {
        val root = store.read().optJSONObject("sites")
        if (root != null) {
            val keys = root.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                val o = root.optJSONObject(host) ?: continue
                sites[host] = SiteOverride(
                    desktopMode = if (o.has("desktop")) o.optBoolean("desktop") else null,
                    trackingProtection = if (o.has("etp")) o.optBoolean("etp") else null,
                )
            }
        }
    }

    fun overrideFor(host: String): SiteOverride? =
        if (host.isBlank()) null else sites[host.lowercase()]

    fun allOverrides(): Map<String, SiteOverride> = sites.toMap()

    /** Sets (or, with null, clears) the desktop-site choice for
     *  one host. A record with no choices left is removed. */
    fun setDesktopMode(host: String, value: Boolean?) {
        mutate(host) { it.copy(desktopMode = value) }
    }

    fun setTrackingProtection(host: String, value: Boolean?) {
        mutate(host) { it.copy(trackingProtection = value) }
    }

    private fun mutate(host: String, change: (SiteOverride) -> SiteOverride) {
        val key = host.lowercase()
        if (key.isBlank()) return
        val updated = change(sites[key] ?: SiteOverride())
        if (updated.desktopMode == null && updated.trackingProtection == null) {
            sites.remove(key)
        } else {
            sites[key] = updated
        }
        persist()
    }

    private fun persist() {
        val root = JSONObject()
        sites.forEach { (host, o) ->
            val entry = JSONObject()
            o.desktopMode?.let { entry.put("desktop", it) }
            o.trackingProtection?.let { entry.put("etp", it) }
            root.put(host, entry)
        }
        store.write(JSONObject().put("sites", root))
    }
}

/** A built-in site-compatibility rule: a named site whose served
 *  behavior is broken under the browser's default posture, with
 *  the minimal default that fixes the SERVED page. Rules are
 *  defaults, never locks — the owner's saved choice for the host
 *  always overrides a rule, and every rule is disclosed in
 *  Settings ("Site compatibility") with its reason. */
data class CompatRule(
    val host: String,
    val desktopMode: Boolean,
)

object SiteCompat {
    // music.youtube.com (2026-11-13 evidence, PROGRAM-RECORD.md
    // 1.1.0 section): YouTube Music serves NO mobile web app —
    // a mobile user agent is answered with a redirect to the
    // Play Store app listing (measured for both the GeckoView
    // mobile UA and a Chrome mobile UA), while a desktop-class
    // user agent is answered by the site itself. Regular
    // youtube.com has a mobile web app and is unaffected, which
    // is exactly the asymmetry the owner reported. The rule asks
    // for the desktop site on this host by default; nothing else
    // about the host's handling changes (ETP stays strict).
    val RULES: List<CompatRule> = listOf(
        CompatRule(host = "music.youtube.com", desktopMode = true),
    )

    /** A rule applies to its host and its subdomains — and never
     *  to a lookalike (music.youtube.com.evil.example does NOT
     *  match; neither does evil-music.youtube.com). */
    fun ruleFor(host: String): CompatRule? {
        val h = host.lowercase()
        return RULES.firstOrNull { h == it.host || h.endsWith("." + it.host) }
    }
}

/** The effective per-site values, resolved in the open. Pure —
 *  the panel shows not just the value but WHERE it came from. */
object SitePolicy {
    enum class Source { USER, COMPAT, DEFAULT }

    fun effectiveDesktopMode(host: String, override: SiteOverride?, tabValue: Boolean): Boolean =
        override?.desktopMode ?: SiteCompat.ruleFor(host)?.desktopMode ?: tabValue

    fun desktopSource(host: String, override: SiteOverride?): Source = when {
        override?.desktopMode != null -> Source.USER
        SiteCompat.ruleFor(host) != null -> Source.COMPAT
        else -> Source.DEFAULT
    }

    /** Tracking protection defaults ON for every site (the
     *  browser's strict posture); only an explicit saved choice
     *  turns it off for a host. There is deliberately no compat
     *  rule path here — compatibility never weakens protection. */
    fun effectiveTrackingProtection(override: SiteOverride?): Boolean =
        override?.trackingProtection ?: true
}
