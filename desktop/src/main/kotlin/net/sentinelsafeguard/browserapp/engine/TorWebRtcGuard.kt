package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// The Tor child's WebRTC leak-guard state (Desktop 1.1.1, audit
// D-02). Pure state, unit-pinned; CefHost owns the engine calls
// and this class owns the decision of what they mean:
//
// The Tor engine must run with
// webrtc.ip_handling_policy=disable_non_proxied_udp APPLIED AND
// VERIFIED (set, then read back) before any real Tor page load
// may start — WebRTC's non-proxied UDP is exactly how a page
// could learn the machine's real address around the proxy.
// States:
//
//   PENDING  no verified application yet. Tor browsers may be
//            created only parked on about:blank with their real
//            URL held — nothing can load, so nothing can leak.
//   APPLIED  the preference was set and read back with the
//            required value. Held loads are released; new Tor
//            browsers load directly.
//   FAILED   an attempt on the CEF UI thread (the thread where
//            the binding accepts preference sets — see CefHost)
//            was refused or threw, or the read-back disagreed.
//            Terminal and fail-closed: no Tor browser is created
//            and none keeps browsing; the child reports FAILED
//            through its status file and exits.
//
// An attempt made before the first browser exists (at client
// creation) that fails does NOT fail the guard by itself: the
// binding is thread-gated and that early call may be refused
// for thread reasons alone. It is recorded as a failed EARLY
// attempt; the verdict attempt is the one inside the first
// onAfterCreated, on the CEF UI thread. Once APPLIED, no later
// attempt is needed or taken.
// ---------------------------------------------------------------------------

class TorWebRtcGuard {

    enum class State { PENDING, APPLIED, FAILED }

    var state: State = State.PENDING
        private set

    /** The captured refusal/exception/read-back detail of the
     *  verdict attempt, when FAILED. */
    var failureDetail: String? = null
        private set

    /** Records an attempt made before any CEF UI-thread callback
     *  (at engine-client creation). Success applies the guard;
     *  failure is noted but NOT a verdict — the UI-thread attempt
     *  still gets its say. */
    fun recordEarlyAttempt(error: String?) {
        if (state != State.PENDING) return
        if (error == null) {
            state = State.APPLIED
        }
    }

    /** Records the verdict attempt (inside a CEF UI-thread
     *  callback). Success applies the guard; failure is terminal
     *  and fail-closed — once APPLIED or FAILED, no later attempt
     *  changes the state. */
    fun recordVerdictAttempt(error: String?) {
        if (state != State.PENDING) return
        if (error == null) {
            state = State.APPLIED
            failureDetail = null
        } else {
            state = State.FAILED
            failureDetail = error
        }
    }

    /** A real Tor URL may load only once the guard is APPLIED. */
    val mayLoadRealUrl: Boolean get() = state == State.APPLIED

    /** New Tor browsers may be created (parked or loading) only
     *  while the guard has not FAILED. */
    val mayCreateBrowser: Boolean get() = state != State.FAILED
}
