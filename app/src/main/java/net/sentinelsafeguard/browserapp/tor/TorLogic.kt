package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState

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
// (Wording corrected in Desktop 1.1.1 / audit D-06: this file
// called the probe a "TCP connect probe" long after the shipped
// probe became a real SOCKS5 handshake — the desktop F3 fix,
// the same fix Android took in 1.3.1/F-01. Comment and failure
// text only; the reducer's behavior is unchanged.)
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
                val withBroadcast = state.copy(broadcastStatus = event.status)
                when (event.status) {
                    STATUS_ON -> withBroadcast.copy(
                        status = if (withBroadcast.probeOk) TorStatus.READY else TorStatus.STARTING,
                        error = null,
                        failure = null,
                    )
                    STATUS_STARTING -> withBroadcast.copy(
                        status = if (state.status == TorStatus.READY) TorStatus.STARTING else state.status.let {
                            if (it == TorStatus.OFF) TorStatus.STARTING else it
                        },
                        probeOk = if (state.status == TorStatus.READY) false else state.probeOk,
                    )
                    STATUS_STOPPING -> withBroadcast.copy(status = TorStatus.STOPPING, probeOk = false)
                    STATUS_OFF -> TorTransportState(status = TorStatus.OFF)
                    else -> withBroadcast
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
