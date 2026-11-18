package net.sentinelsafeguard.browserapp.tor

// ---------------------------------------------------------------------------
// The Tor daemon manager's start generation (Desktop 1.1.1,
// audit D-05). Pure and unit-pinned; DesktopTorManager owns the
// threads and this class owns the race rule:
//
// Through 1.1.0 a single shared `running` flag decided whether
// a start worker was live. stop() followed quickly by start()
// set the flag true again, and the OLD worker — still holding
// its dead daemon/control — could wake, observe `running`, and
// run its failure path against the NEW session: dispatching
// Error and tearing down the new session's shared fields.
//
// The rule from 1.1.1: every start() takes a fresh generation
// and stop()/shutdown() invalidate the current one. A worker
// captures its generation at birth and may publish to the
// shared fields, dispatch state events, or tear anything down
// ONLY while its generation is still current. A stale worker
// that wakes late cleans up only what it created locally and
// returns — it cannot touch the new session.
// ---------------------------------------------------------------------------

class TorStartGeneration {

    private var current: Long = 0

    /** Begins a new generation (a start()) and returns it. Any
     *  previously captured generation is now stale. */
    @Synchronized
    fun begin(): Long {
        current += 1
        return current
    }

    /** Invalidates the current generation (stop()/shutdown())
     *  without beginning a new one. */
    @Synchronized
    fun invalidate() {
        current += 1
    }

    /** True only while [generation] is the live one. */
    @Synchronized
    fun isCurrent(generation: Long): Boolean = generation == current && generation != 0L
}
