package net.sentinelsafeguard.browserapp.desktop

import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

// ---------------------------------------------------------------------------
// Startup timing: one line per phase, "startup phase=<name> ms=<n>",
// counted from the start of the process. The phase is an enum on
// purpose — there is no way to pass an address, a title or any
// other text into these lines. The main process writes them to
// instance.log; the Tor child prints them to its own log, which
// lives in the Tor session directory and is wiped with it, so no
// trace that Tor ran is left in the normal profile.
// ---------------------------------------------------------------------------

enum class StartupPhase(val tag: String) {
    MAIN("main"),
    ACCEPTING_LINKS("accepting-links"),
    CONTROLLER("controller"),
    FIRST_FRAME("first-frame"),
    ENGINE_START("engine-start"),
    ENGINE_UNPACKED("engine-unpacked"),
    ENGINE_LOADED("engine-loaded"),
    ENGINE_READY("engine-ready"),
    ENGINE_FAILED("engine-failed"),
}

class StartupLog(
    private val sinceStartMs: () -> Long = processClock(),
    private val write: (String) -> Unit,
) {
    private val seen = ConcurrentHashMap.newKeySet<StartupPhase>()

    /** Logs [phase] the first time it is reached. */
    fun mark(phase: StartupPhase) {
        if (seen.add(phase)) write("startup phase=${phase.tag} ms=${sinceStartMs()}")
    }

    companion object {
        private fun processClock(): () -> Long {
            val start = ProcessHandle.current().info().startInstant().orElseGet { Instant.now() }
            return { Duration.between(start, Instant.now()).toMillis() }
        }
    }
}
