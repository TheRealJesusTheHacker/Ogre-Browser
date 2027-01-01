package net.sentinelsafeguard.browserapp.engine

import net.sentinelsafeguard.browserapp.tabs.UrlLogic

// ---------------------------------------------------------------------------
// The host of an address, for everything the desktop decides by host:
// blocking, HTTPS, tracking parameters, the .onion guard, Shields.
//
// java.net.URI refuses characters that Chromium leaves in an address
// ("|", "{", a bare "%"), and host names with an underscore. Through
// 1.6.2 such an address had no host, and what has no host was let
// through: a tracker only had to put a "|" in its query.
// ---------------------------------------------------------------------------

object RequestHost {
    /** Only addresses that go to the network. A data: or blob:
     *  address may well contain "://", and has no host. */
    private val AUTHORITY = Regex("^\\s*(?:https?|wss?)://([^/?#\\\\]*)", RegexOption.IGNORE_CASE)

    fun of(url: String): String = UrlLogic.hostOf(url).ifEmpty {
        val host = AUTHORITY.find(url)?.groupValues?.get(1)?.substringAfterLast('@') ?: return ""
        if (host.startsWith("[")) host.substringBefore(']') + "]" else host.substringBefore(':')
    }

    /** Tor hidden services, which normal tabs must never look up. */
    fun isOnion(url: String): Boolean = of(url.trim()).lowercase().trimEnd('.').let { it == "onion" || it.endsWith(".onion") }
}
