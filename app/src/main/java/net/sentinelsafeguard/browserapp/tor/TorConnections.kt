package net.sentinelsafeguard.browserapp.tor

// ---------------------------------------------------------------------------
// Tor connections — the PURE parsing layer (1.1.1, owner request:
// "a place where we can see all of the IP addresses that we are
// connected to — the Tor bridge... the connections that are
// being made").
//
// The view is fed ONLY by the local Tor control connection
// (GETINFO circuit-status / stream-status, ns/id and desc/id
// lookups for relay addresses, ip-to-country where the daemon
// can answer). Everything the daemon does not answer stays
// null here and renders as "unavailable" in the UI — a field is
// never filled in by inference. (The bundled daemon ships no
// GeoIP database, so country normally resolves to null; that is
// the daemon's honest answer, shown as such.)
//
// This file is parsing only — no Android, no I/O — and is
// fixture-pinned in TorConnectionsTest with sanitized payloads
// in the exact shapes the control protocol returns.
//
// PRIVACY (product rule, enforced by the caller + stated in the
// UI): the snapshot built from these parsers is live state only.
// Nothing here is persisted, logged, or written to disk; the
// view empties when Tor stops.
// ---------------------------------------------------------------------------

/** One relay on a circuit path, enriched with whatever the
 *  daemon answered about it. Any field may be null = the daemon
 *  did not answer; render as unavailable, never guess. */
data class RelayView(
    val fingerprint: String,
    val nickname: String?,
    val ip: String?,
    val country: String?,
)

data class CircuitView(
    val id: String,
    /** BUILT / LAUNCHED / EXTENDED / FAILED / CLOSED, verbatim. */
    val status: String,
    /** The daemon's PURPOSE= value, verbatim (e.g. GENERAL,
     *  HS_CLIENT_REND, HS_SERVICE) — labeled as the daemon
     *  states it, never reinterpreted. */
    val purpose: String?,
    val hops: List<RelayView>,
)

data class StreamView(
    val id: String,
    /** SUCCEEDED / NEW / DETACHED / FAILED / CLOSED..., verbatim. */
    val status: String,
    /** The circuit this stream rides ("0" when unattached). */
    val circuitId: String,
    /** Destination as the daemon states it: host:port or
     *  onion:port. */
    val target: String,
)

data class ConnectionsSnapshot(
    val circuits: List<CircuitView>,
    val streams: List<StreamView>,
) {
    companion object {
        val EMPTY = ConnectionsSnapshot(emptyList(), emptyList())
    }
}

object TorConnectionsParsing {

    /** GETINFO circuit-status is a multi-line reply; each line:
     *  `<id> <status> [flags/pairs...] <path>` where path is a
     *  comma list of LongNames `$FINGERPRINT[~nickname|=nickname]`.
     *  PURPOSE= may appear as a key=value token. Lines that do
     *  not parse are skipped, never half-shown. */
    fun parseCircuitStatus(reply: String?): List<CircuitView> {
        if (reply.isNullOrBlank()) return emptyList()
        val out = mutableListOf<CircuitView>()
        for (rawLine in reply.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size < 2) continue
            val id = tokens[0]
            val status = tokens[1]
            var purpose: String? = null
            var hops: List<RelayView> = emptyList()
            for (token in tokens.drop(2)) {
                when {
                    token.startsWith("PURPOSE=") ->
                        purpose = token.removePrefix("PURPOSE=").ifBlank { null }
                    token.contains('$') || (token.contains(',') && token.contains('~')) ->
                        hops = parsePath(token)
                }
            }
            out += CircuitView(id, status, purpose, hops)
        }
        return out
    }

    /** One circuit path token: `$FP~nick,$FP~nick,...` (older
     *  form `$FP=nick`). Order is the circuit's real order:
     *  entry first, exit last. */
    fun parsePath(token: String): List<RelayView> {
        if (token.isBlank()) return emptyList()
        return token.split(',').mapNotNull { hop ->
            val h = hop.trim()
            if (h.isEmpty()) return@mapNotNull null
            val noDollar = h.removePrefix("$")
            val sep = noDollar.indexOfAny(charArrayOf('~', '='))
            val fingerprint: String
            val nickname: String?
            if (sep >= 0) {
                fingerprint = noDollar.substring(0, sep)
                nickname = noDollar.substring(sep + 1).ifBlank { null }
            } else {
                fingerprint = noDollar
                nickname = null
            }
            // F-10 (1.3.1, opportunistic): a fingerprint is a
            // 40-hex-char SHA-1 identity — anything else in the
            // fingerprint slot is a malformed daemon reply, and
            // the hop is dropped rather than displayed or fed
            // into a GETINFO key by the fetcher.
            if (!isFingerprint(fingerprint)) null
            else RelayView(fingerprint.uppercase(), nickname, null, null)
        }
    }

    /** A Tor relay fingerprint: exactly 40 hex characters. */
    fun isFingerprint(token: String): Boolean =
        token.length == 40 && token.all {
            it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f'
        }

    /** Whether a token is shaped like an IP literal (IPv4 or
     *  IPv6) — the fetcher interpolates daemon-returned IPs
     *  into the ip-to-country GETINFO key (F-10), so only
     *  IP-shaped tokens may reach that key. */
    fun isIpLiteral(token: String): Boolean {
        val t = token.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() || it == '/' }) return false
        return if (t.contains(':')) {
            // IPv6: hex digits, colons, and embedded-IPv4 dots.
            t.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' || it == ':' || it == '.' }
        } else {
            // IPv4: four decimal octets, each 0..255.
            val parts = t.split('.')
            parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } &&
                    (p.toIntOrNull() ?: -1) in 0..255
            }
        }
    }

    /** GETINFO stream-status lines:
     *  `<streamId> <status> <circuitId> <target> [key=value...]`.
     *  The target is the 4th token; later tokens (SOURCE_ADDR,
     *  PURPOSE, exit-address rewrites) are not the destination
     *  and are ignored. */
    fun parseStreamStatus(reply: String?): List<StreamView> {
        if (reply.isNullOrBlank()) return emptyList()
        val out = mutableListOf<StreamView>()
        for (rawLine in reply.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size < 4) continue
            out += StreamView(
                id = tokens[0],
                status = tokens[1],
                circuitId = tokens[2],
                target = tokens[3],
            )
        }
        return out
    }

    /** The relay's advertised OR address (IP:port) from a
     *  network-status entry (GETINFO ns/id/<fp>): the router
     *  line is `r <nickname> <identity> <digest> <date> <time>
     *  <or-address> <dir-address>`. Returns the IP only.
     *  Anything unexpected -> null (unavailable), never a guess. */
    fun parseOrAddressFromNs(reply: String?): String? {
        if (reply.isNullOrBlank()) return null
        for (rawLine in reply.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("r ")) continue
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size < 8) return null
            return ipPart(tokens[6])
        }
        return null
    }

    /** The relay's OR address from its descriptor (GETINFO
     *  desc/id/<fp>): an `or-address <ip>:<port>` line. The
     *  first one wins (a relay may advertise several families). */
    fun parseOrAddressFromDesc(reply: String?): String? {
        if (reply.isNullOrBlank()) return null
        for (rawLine in reply.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("or-address ")) {
                return ipPart(line.removePrefix("or-address ").trim())
            }
        }
        return null
    }

    /** GETINFO ip-to-country/<ip> answers a two-letter code, or
     *  "??" when the daemon has no GeoIP data (the bundled
     *  daemon ships none). "??"/blank/garbage -> null. */
    fun parseCountry(reply: String?): String? {
        val code = reply?.trim()?.uppercase() ?: return null
        return if (code.length == 2 && code.all { it in 'A'..'Z' }) code else null
    }

    /** Fill a relay's answered fields; unanswered stay null. */
    fun enrich(relay: RelayView, ip: String?, country: String?): RelayView =
        relay.copy(ip = ip ?: relay.ip, country = country ?: relay.country)

    private fun ipPart(addressToken: String): String? {
        val token = addressToken.trim()
        if (token.isEmpty()) return null
        val host = when {
            // "[2001:db8::1]:9001" — bracketed IPv6 with port.
            token.startsWith("[") ->
                token.substringAfter('[').substringBefore(']')
            // "203.0.113.7:9001" / "2001:db8::1" disambiguated
            // by colon count: exactly one colon = host:port.
            token.count { it == ':' } == 1 -> token.substringBefore(':')
            else -> token // bare IPv4, or bare IPv6 without port
        }
        return host.ifBlank { null }
    }
}
