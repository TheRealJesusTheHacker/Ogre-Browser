package net.sentinelsafeguard.browserapp.engine

import net.sentinelsafeguard.browserapp.tabs.UrlLogic

// ---------------------------------------------------------------------------
// The desktop HTTPS posture, pure and unit-pinned: a main-frame
// navigation to http:// is upgraded to https:// before the engine
// loads anything. If the secure version then fails, the load
// fails — there is no silent fallback to plain HTTP (the tab shows
// its error surface instead). The exceptions are the ones where
// plain HTTP is the point: loopback/localhost (a developer's own
// machine) and .onion services (Tor hidden services are HTTP by
// design and are already encrypted and authenticated by Tor).
// ---------------------------------------------------------------------------

object HttpsPolicy {
    /** The https:// form of [url], or null when it must not be
     *  upgraded (not http, loopback, or an onion service). */
    fun upgradedUrl(url: String): String? {
        if (!url.startsWith("http://")) return null
        val host = UrlLogic.hostOf(url)
        if (host.isEmpty()) return null
        if (isLocalHost(host)) return null
        if (UrlLogic.isOnion(url)) return null
        return "https://" + url.removePrefix("http://")
    }

    fun shouldUpgrade(url: String): Boolean = upgradedUrl(url) != null

    private fun isLocalHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (h == "::1" || h == "[::1]") return true
        // 127.0.0.0/8 is loopback.
        if (h.startsWith("127.")) {
            val parts = h.split(".")
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) return true
        }
        return false
    }
}
