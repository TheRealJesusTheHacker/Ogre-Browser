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
//   (b) a successful TCP connect probe to 127.0.0.1:<socksPort>.
// Either one alone is not enough: a broadcast without a listening
// socket is a claim, and a listening socket without the circuit
// signal is a port, not Tor.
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
) {
    val isReady: Boolean get() = status == TorStatus.READY
}

sealed interface TorEvent {
    data object StartRequested : TorEvent
    data class Broadcast(val status: String) : TorEvent
    data class ProbeResult(val ok: Boolean, val port: Int) : TorEvent
    data class Error(val reason: String) : TorEvent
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
                else TorTransportState(status = TorStatus.STARTING)

            is TorEvent.Broadcast -> {
                val withBroadcast = state.copy(broadcastStatus = event.status)
                when (event.status) {
                    STATUS_ON -> withBroadcast.copy(
                        status = if (withBroadcast.probeOk) TorStatus.READY else TorStatus.STARTING,
                        error = null,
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
                    )
                }
            }

            is TorEvent.Error -> state.copy(
                status = TorStatus.FAILED,
                error = event.reason,
                probeOk = false,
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
