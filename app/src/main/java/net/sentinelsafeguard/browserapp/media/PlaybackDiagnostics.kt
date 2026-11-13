package net.sentinelsafeguard.browserapp.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// ---------------------------------------------------------------------------
// Playback diagnostics (1.1.1, WS4) — the media mirror of the Tor
// stage line. 1.1.0's background playback passed code review and
// failed on the owner's phone at screen-lock, and NOTHING in the
// app could say what the media service had actually done: the
// controller swallowed start refusals silently, and a throwing
// startForeground would have vanished into an engine callback.
// This store captures, AT RUNTIME, the service's state and the
// last state-machine transition WITH ITS REASON (start requested,
// promoted, start refused + exception, wake lock acquired /
// released, focus change, stopped + why), and Settings renders
// it — so the owner's next screenshot is evidence.
//
// In-memory only, process lifetime: it records the SERVICE's
// state transitions, never anything about the content played
// (no titles, no URLs). When the process dies the record resets
// with it, and the Settings copy says exactly that.
// Pure shaping (PlaybackDiag) is unit-pinned.
// ---------------------------------------------------------------------------

enum class PlaybackServiceState { STOPPED, STARTING, RUNNING }

data class PlaybackDiagSnapshot(
    val serviceState: PlaybackServiceState = PlaybackServiceState.STOPPED,
    /** The last transition, verbatim with its reason, e.g.
     *  "start refused: ForegroundServiceStartNotAllowedException: ...".
     *  Data, not copy — never translated. */
    val lastTransition: String = "",
    val atMs: Long = 0L,
) {
    /** One stable line: "state=<key> last=<transition>". */
    fun describe(): String =
        "state=${PlaybackDiag.stateKey(serviceState)} last=$lastTransition"
}

object PlaybackDiag {
    fun stateKey(state: PlaybackServiceState): String = when (state) {
        PlaybackServiceState.STOPPED -> "stopped"
        PlaybackServiceState.STARTING -> "starting"
        PlaybackServiceState.RUNNING -> "running"
    }

    /** Apply a transition: state + reason stamp, atomically. */
    fun transition(
        current: PlaybackDiagSnapshot,
        state: PlaybackServiceState,
        reason: String,
        nowMs: Long,
    ): PlaybackDiagSnapshot = PlaybackDiagSnapshot(state, reason, nowMs)
}

/** The process-wide live store the controller and service write
 *  and Settings reads. */
object PlaybackDiagnostics {
    private val _snapshot = MutableStateFlow(PlaybackDiagSnapshot())
    val snapshot: StateFlow<PlaybackDiagSnapshot> = _snapshot

    fun record(state: PlaybackServiceState, reason: String) {
        _snapshot.value = PlaybackDiag.transition(
            _snapshot.value, state, reason, System.currentTimeMillis(),
        )
    }
}
