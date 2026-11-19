package net.sentinelsafeguard.browserapp.tor

// ---------------------------------------------------------------------------
// Tor connections — the control-channel fetcher (1.1.1, WS3).
// MAIN PROCESS ONLY: the TorService binder (and with it the
// control connection) lives here; the :tor process cannot cast
// a cross-process binder and never touches this file.
//
// Every value comes from the LOCAL daemon's control answers
// (TorManager.controlGetInfo, the library's own getInfo path):
//   circuit-status        -> the circuits + their paths
//   stream-status         -> the active streams
//   ns/id/<fingerprint>   -> a relay's OR address (IP)
//   desc/id/<fingerprint> -> fallback for the OR address
//   ip-to-country/<ip>    -> country, ONLY if the daemon can
//                            answer (the bundled daemon ships
//                            no GeoIP database, so this normally
//                            returns nothing -> "unavailable")
// Unanswered = null = shown as unavailable. Nothing is inferred,
// nothing is persisted: the snapshot lives in the screen's
// memory and empties when Tor stops.
//
// BLOCKING (control reads are synchronous): call on an IO
// thread. Lookups are capped per poll so a busy client cannot
// hammer the control port.
// ---------------------------------------------------------------------------

object TorConnectionFetcher {

    /** Max per-relay lookups in one poll (entry/middle/exit of
     *  every realistic circuit set fits comfortably). */
    private const val MAX_RELAY_LOOKUPS = 30

    fun fetch(manager: TorManager): ConnectionsSnapshot {
        val circuits = TorConnectionsParsing.parseCircuitStatus(
            manager.controlGetInfo("circuit-status"),
        )
        val streams = TorConnectionsParsing.parseStreamStatus(
            manager.controlGetInfo("stream-status"),
        )
        if (circuits.isEmpty()) return ConnectionsSnapshot(circuits, streams)

        // Resolve each unique relay once per poll. F-10
        // (1.3.1): only well-formed tokens are interpolated
        // into GETINFO keys — fingerprints are 40-hex (the
        // parser already drops malformed hops; this is the
        // second gate) and IPs must be IP-shaped before one
        // reaches the ip-to-country key below.
        val fingerprints = circuits.flatMap { it.hops }.map { it.fingerprint }.distinct()
            .filter { TorConnectionsParsing.isFingerprint(it) }
            .take(MAX_RELAY_LOOKUPS)
        val ipByFingerprint = mutableMapOf<String, String>()
        for (fp in fingerprints) {
            val ip = TorConnectionsParsing.parseOrAddressFromNs(
                manager.controlGetInfo("ns/id/$fp"),
            ) ?: TorConnectionsParsing.parseOrAddressFromDesc(
                manager.controlGetInfo("desc/id/$fp"),
            )
            if (ip != null) ipByFingerprint[fp] = ip
        }
        val countryByIp = mutableMapOf<String, String>()
        for (ip in ipByFingerprint.values.distinct()
            .filter { TorConnectionsParsing.isIpLiteral(it) }) {
            val country = TorConnectionsParsing.parseCountry(
                manager.controlGetInfo("ip-to-country/$ip"),
            )
            if (country != null) countryByIp[ip] = country
        }
        val enriched = circuits.map { circuit ->
            circuit.copy(
                hops = circuit.hops.map { relay ->
                    val ip = ipByFingerprint[relay.fingerprint]
                    TorConnectionsParsing.enrich(relay, ip, ip?.let { countryByIp[it] })
                },
            )
        }
        return ConnectionsSnapshot(enriched, streams)
    }
}
