package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.tabs.SchemeClass
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.UrlLogic

// ---------------------------------------------------------------------------
// Tor transport state — pure logic, no Android, no engine. The
// readiness rule is the security core of the Tor feature and it is
// decided HERE so it can be unit-pinned:
//
// READY requires BOTH
//   (a) the Tor library's own STATUS broadcast == ON (its signal
//       that a circuit is built), AND
//   (b) a successful SOCKS5 handshake probe to
//       127.0.0.1:<socksPort> (SocksProbe: greet 05 01 00,
//       require the exact reply 05 00, read in full).
// Either one alone is not enough: a broadcast without a live
// SOCKS5 listener is a claim, and a socket that merely accepts
// TCP connections without speaking SOCKS5 is a port, not Tor.
// (1.3.1, audit F-01: the probe was a bare TCP connect in both
// processes until this release — the defect class the desktop
// build fixed in its F3.)
//
// STOP IS A LATCH (1.3.1, audit F-03): while the state is OFF,
// Broadcast events move nothing — a STATUS broadcast already in
// flight when the owner tapped Stop must not resurrect Tor.
// Only StartRequested leaves OFF.
//
// FAIL-CLOSED: any transition OUT of READY closes every Tor tab
// session. There is no state in which a Tor tab loads unproxied.
// ---------------------------------------------------------------------------

enum class TorStatus { OFF, STARTING, READY, FAILED, STOPPING }

data class TorTransportState(
    val status: TorStatus = TorStatus.OFF,
    val broadcastStatus: String? = null,
    val probeOk: Boolean = false,
    val socksPort: Int = -1,
    val error: String? = null,
    /** 1.1.1: the failed stage + the underlying error captured
     *  at that moment (TorFailure.kt). Set exactly when FAILED;
     *  the failure surfaces render it under the generic headline
     *  so a screenshot is a diagnosis. */
    val failure: TorFailureDetail? = null,
) {
    val isReady: Boolean get() = status == TorStatus.READY
}

sealed interface TorEvent {
    data object StartRequested : TorEvent
    data class Broadcast(val status: String) : TorEvent
    data class ProbeResult(val ok: Boolean, val port: Int) : TorEvent
    data class Error(
        val reason: String,
        val detail: TorFailureDetail? = null,
    ) : TorEvent
    data object StopRequested : TorEvent
    data object Stopped : TorEvent
}

object TorReadiness {
    const val STATUS_ON = "ON"
    const val STATUS_OFF = "OFF"
    const val STATUS_STARTING = "STARTING"
    const val STATUS_STOPPING = "STOPPING"

    fun reduce(state: TorTransportState, event: TorEvent): TorTransportState =
        when (event) {
            TorEvent.StartRequested ->
                if (state.status == TorStatus.READY || state.status == TorStatus.STARTING) state
                else TorTransportState(status = TorStatus.STARTING, failure = null)

            is TorEvent.Broadcast -> {
                // Stop latch (F-03): OFF ignores broadcasts
                // entirely — including a late ON/STARTING from a
                // daemon still shutting down. Only StartRequested
                // (handled above) leaves OFF.
                if (state.status == TorStatus.OFF) {
                    state
                } else {
                    val withBroadcast = state.copy(broadcastStatus = event.status)
                    when (event.status) {
                        STATUS_ON -> withBroadcast.copy(
                            status = if (withBroadcast.probeOk) TorStatus.READY else TorStatus.STARTING,
                            error = null,
                            failure = null,
                        )
                        STATUS_STARTING -> withBroadcast.copy(
                            status = if (state.status == TorStatus.READY) {
                                TorStatus.STARTING
                            } else {
                                state.status
                            },
                            probeOk = if (state.status == TorStatus.READY) false else state.probeOk,
                        )
                        STATUS_STOPPING -> withBroadcast.copy(status = TorStatus.STOPPING, probeOk = false)
                        STATUS_OFF -> TorTransportState(status = TorStatus.OFF)
                        else -> withBroadcast
                    }
                }
            }

            is TorEvent.ProbeResult -> {
                if (event.port <= 0) {
                    state.copy(probeOk = false)
                } else {
                    val s = state.copy(probeOk = event.ok, socksPort = event.port)
                    s.copy(
                        status = if (event.ok && s.broadcastStatus == STATUS_ON) {
                            TorStatus.READY
                        } else if (!event.ok && state.status == TorStatus.READY) {
                            // Probe failure after ready = proxy loss.
                            TorStatus.FAILED
                        } else {
                            s.status
                        },
                        error = if (!event.ok && state.status == TorStatus.READY) {
                            "Tor proxy probe failed"
                        } else {
                            s.error
                        },
                        failure = if (!event.ok && state.status == TorStatus.READY) {
                            TorFailureDetail(
                                TorFailureStage.SOCKS_PROBE,
                                "SOCKS5 handshake probe to 127.0.0.1:${event.port} failed after READY",
                            )
                        } else {
                            s.failure
                        },
                    )
                }
            }

            is TorEvent.Error -> state.copy(
                status = TorStatus.FAILED,
                error = event.reason,
                probeOk = false,
                failure = event.detail
                    ?: TorFailureDetail(TorFailureStage.SERVICE_START, event.reason),
            )

            TorEvent.StopRequested ->
                if (state.status == TorStatus.OFF) state
                else state.copy(status = TorStatus.STOPPING, probeOk = false)

            TorEvent.Stopped -> TorTransportState(status = TorStatus.OFF)
        }

    /** The fail-closed decision, pure: leaving READY for anything
     *  else means every Tor tab session must close. */
    fun leftReady(was: TorTransportState, now: TorTransportState): Boolean =
        was.isReady && !now.isReady

    /** Which tab ids must close when the transport is not ready. */
    fun torTabIdsToClose(tabs: List<TabState>): List<String> =
        tabs.filter { it.kind == TabKind.TOR }.map { it.id }
}

// ---------------------------------------------------------------------------
// The .onion gate outside Tor space (1.3.1, audit F-04).
//
// An .onion address loaded in a NORMAL or PRIVATE tab would be
// handed to the unproxied main-process runtime: it cannot work
// (no Tor transport there), and before it fails the engine
// resolves the .onion name through ordinary clearnet DNS —
// disclosing the hidden-service address the user meant to keep
// private to the device's resolver/network. In a PRIVATE tab
// that breaks the tab's entire promise. So the load funnel
// (BrowserViewModel.load, the single funnel every navigation
// path flows through) asks HERE first:
//
//   - TOR tab: ALLOW — onion loads are Tor space's normal case.
//   - any other kind + onion URL: ROUTE_TO_TOR — never load;
//     the ViewModel hands the URL to the Tor flow instead (the
//     UI's requestNewTorTab mechanism: a Tor tab record is made
//     for the URL and Tor space opens for it).
//   - any other kind + non-onion URL: ALLOW.
//
// UrlLogic.isOnion existed since Phase 1 and was pinned, but had
// no production caller until this gate.
// ---------------------------------------------------------------------------

object OnionGate {
    enum class Decision { ALLOW, ROUTE_TO_TOR }

    fun decide(kind: TabKind, url: String): Decision =
        if (kind != TabKind.TOR && UrlLogic.isOnion(url)) {
            Decision.ROUTE_TO_TOR
        } else {
            Decision.ALLOW
        }
}

// ---------------------------------------------------------------------------
// The Tor-space HTTP warning decision (1.3.1, audit F-09).
//
// The address bar's "not encrypted end to end" line is TRUE for a
// clearnet http:// page reached through Tor (the exit-to-site leg
// is plaintext) and FALSE for an http://*.onion page: the onion
// protocol itself encrypts the connection end to end, and HTTPS
// is neither expected nor needed there. Warning verbatim on every
// onion site would train the owner to ignore the one warning that
// matters. Pure decision, pinned in TorLogicTest; TorAddressBar
// renders it.
// ---------------------------------------------------------------------------

object TorHttpWarning {
    enum class Warning { NONE, CLEARNET_HTTP_UNENCRYPTED, ONION_TRANSPORT_ENCRYPTED }

    fun forUrl(url: String): Warning = when {
        UrlLogic.classify(url) != SchemeClass.INSECURE -> Warning.NONE
        UrlLogic.isOnion(url) -> Warning.ONION_TRANSPORT_ENCRYPTED
        else -> Warning.CLEARNET_HTTP_UNENCRYPTED
    }
}
