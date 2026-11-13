package net.sentinelsafeguard.browserapp.tor

// ---------------------------------------------------------------------------
// Tor failure detail — the stage + captured error model (1.1.1).
//
// On the owner's phone, 1.1.0's Tor failed 100% of the time and
// the ONLY thing the failure state could say was a generic
// "could not be set up safely": the daemon's real error was read
// from the wrong broadcast extra (the library sends it under
// Intent.EXTRA_TEXT; the app read EXTRA_STATUS), and TorActivity
// collapsed its probe-timeout, prefs and runtime failures into
// one opaque string. A failure nobody can read is a failure
// nobody can fix. This model is the repair: every failure path
// in the Tor state machines records WHICH stage failed and the
// UNDERLYING error text captured at that moment, and the failure
// surfaces (Tor space, tab tray, Settings > Tor) render both —
// so a single screenshot is a diagnosis.
//
// The stage set is the real pipeline, in order:
//   SERVICE_START   the TorService / daemon process itself
//                   (bind failure, or the daemon's own error
//                   broadcast — its message is carried verbatim)
//   BROADCAST_WAIT  TorService never reported any status at all
//                   (total silence: the service could not even
//                   start its status channel)
//   SOCKS_PROBE     the daemon reported status but no live
//                   SOCKS listener could be probed in :tor
//   PREFS           the proxy preference batch did not verify
//   RUNTIME         the :tor GeckoRuntime could not be created
//
// Pure and Android-free: unit-pinned in TorLogicTest.
// ---------------------------------------------------------------------------

enum class TorFailureStage { SERVICE_START, BROADCAST_WAIT, SOCKS_PROBE, PREFS, RUNTIME }

/** A captured failure: the stage that failed and the underlying
 *  error text exactly as captured (daemon message, exception
 *  message, or a precise synthetic description). Never a
 *  paraphrase invented at render time. */
data class TorFailureDetail(
    val stage: TorFailureStage,
    val error: String,
) {
    /** One stable line for logs/tests: "stage=<key> error=<text>". */
    fun describe(): String = "stage=${stageKey(stage)} error=$error"

    companion object {
        fun stageKey(stage: TorFailureStage): String = when (stage) {
            TorFailureStage.SERVICE_START -> "service-start"
            TorFailureStage.BROADCAST_WAIT -> "broadcast-wait"
            TorFailureStage.SOCKS_PROBE -> "socks-probe"
            TorFailureStage.PREFS -> "prefs"
            TorFailureStage.RUNTIME -> "runtime"
        }
    }
}
