package net.sentinelsafeguard.browserapp.tor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.sentinelsafeguard.browserapp.desktop.DataDirs

// ---------------------------------------------------------------------------
// Desktop Tor transport manager: owns the bundled daemon process
// and its control connection. THE TRANSPORT ONLY (Desktop 1.0.3):
// Tor browsing itself lives in a second process (TorProcessHost +
// the Tor child), because the pinned engine binding cannot build
// an in-process Tor context (see the 1.0.3 record). The manager's
// contract is unchanged where it matters:
//
// THE READINESS RULE IS THE ANDROID RULE, decided by the shared
// reducer (tor/TorLogic.kt): READY requires BOTH the daemon's own
// "circuit built" signal (bootstrap-phase PROGRESS=100 TAG=done —
// the control-protocol equivalent of the Android STATUS ON
// broadcast) AND a successful live SOCKS5 handshake probe of the
// SOCKS port. Any exit from READY tells the controller, which
// tears the Tor session down (child process first, daemon
// second) — there is no state in which a Tor tab can load
// directly. Fail-closed, like the phone.
// ---------------------------------------------------------------------------

class DesktopTorManager(
    private val dirs: DataDirs,
    /** Called (on the manager thread) whenever the transport
     *  leaves READY. The controller tears the Tor session down in
     *  response (the child process exits before the daemon is
     *  stopped — see BrowserController.stopTor). */
    private val onTransportLost: () -> Unit,
) {
    var state by mutableStateOf(TorTransportState())
        private set

    /** Bootstrap percentage for the connecting surface (-1 = the
     *  daemon has not reported one yet). */
    var bootstrap by mutableIntStateOf(-1)

    /** True only in the full READY state: the single gate the
     *  tab store and the Tor process host consult. */
    val ready: Boolean get() = state.isReady

    /** The live daemon's SOCKS port, or -1 when no daemon is up.
     *  Read by the Tor process host at child-spawn time (the port
     *  is pinned into the session's port file, never re-read
     *  under a running child — a daemon restart always cycles
     *  the child first). */
    val socksPort: Int get() = daemon?.socksPort ?: -1

    private val lock = Any()
    @Volatile private var running = false

    /** Start generation (1.1.1, D-05): every start() begins a
     *  new one and stop()/shutdown() invalidate it. A worker may
     *  publish to the shared fields, dispatch, or tear down ONLY
     *  while its captured generation is current — a stale worker
     *  from a stop→start race cleans up only its own daemon and
     *  leaves the new session untouched (TorStartGeneration). */
    private val generation = TorStartGeneration()
    private var daemon: TorDaemon? = null
    private var control: TorControl? = null
    private var worker: Thread? = null

    fun controlOrNull(): TorControl? = if (ready) control else null

    private fun active(gen: Long): Boolean = running && generation.isCurrent(gen)

    fun start() {
        val gen: Long
        synchronized(lock) {
            if (running) return
            running = true
            gen = generation.begin()
        }
        dispatch(TorEvent.StartRequested)
        worker = Thread({ runStart(gen) }, "ogre-tor").apply { isDaemon = true; start() }
    }

    fun stop() {
        synchronized(lock) {
            generation.invalidate()
            running = false
        }
        dispatch(TorEvent.StopRequested)
        teardown()
        dispatch(TorEvent.Stopped)
        bootstrap = -1
    }

    /** App-exit path: kill the daemon without state ceremony.
     *  The controller exits the Tor child BEFORE calling this —
     *  the browsing process never outlives its proxy. */
    fun shutdown() {
        synchronized(lock) {
            generation.invalidate()
            running = false
        }
        runCatching { control?.close() }
        control = null
        runCatching { daemon?.stop() }
        daemon = null
    }

    private fun runStart(gen: Long) {
        var stage = TorFailureStage.SERVICE_START
        var localDaemon: TorDaemon? = null
        var localControl: TorControl? = null
        try {
            val payload = TorPayload.ensureExtracted(dirs.torPayloadDir)
            val d = TorDaemon.start(dirs, payload)
            localDaemon = d
            // A stop→start race may have superseded this worker
            // while the daemon was starting: the daemon it made
            // is its own to stop, and nothing is published.
            if (!active(gen)) {
                closeQuietly(localDaemon, localControl)
                return
            }
            daemon = d
            // Wait for the control listener + cookie, then auth.
            val ctl = connectControl(d)
            localControl = ctl
            if (!active(gen)) {
                closeQuietly(localDaemon, localControl)
                return
            }
            control = ctl
            stage = TorFailureStage.BROADCAST_WAIT
            // Bootstrap deadline: 90 s — the phone's own
            // BOOTSTRAP_DEADLINE_MS (TorManager), aligned in
            // 1.3.0 per the parity audit's item 6 named delta.
            // Neither number is more fail-closed in effect (both
            // end FAILED with detail); the two editions now give
            // a slow network the same time before saying so.
            val deadline = System.currentTimeMillis() + 90_000
            var lastProbeAt = 0L
            while (active(gen)) {
                val progress = ctl.bootstrapProgress()
                if (progress != null) bootstrap = progress
                if (ctl.bootstrapDone()) {
                    dispatchIfCurrent(gen, TorEvent.Broadcast(TorReadiness.STATUS_ON))
                }
                val now = System.currentTimeMillis()
                if (now - lastProbeAt >= 1_000) {
                    lastProbeAt = now
                    dispatchIfCurrent(
                        gen,
                        TorEvent.ProbeResult(SocksProbe.probe(d.socksPort), d.socksPort),
                    )
                }
                if (state.isReady) break
                if (!d.isAlive) {
                    throw TorControlException(
                        "Tor daemon exited during startup (code ${d.exitCodeOrNull()})",
                    )
                }
                if (now > deadline) {
                    throw TorControlException(
                        "No circuit after 90 s (last bootstrap progress: " +
                            (if (bootstrap >= 0) "$bootstrap%" else "none reported") + ")",
                    )
                }
                Thread.sleep(400)
            }
            if (!active(gen)) {
                closeQuietly(localDaemon, localControl)
                return
            }
            // READY per the reducer. Nothing else is owed: the
            // Tor child process is spawned by the controller when
            // a Tor tab actually asks for it, pinned to this
            // daemon's port.
            watchLoop(d, gen)
        } catch (e: Exception) {
            if (active(gen)) {
                dispatch(
                    TorEvent.Error(
                        e.message ?: "Tor failed to start",
                        TorFailureDetail(stage, e.message ?: e.javaClass.simpleName),
                    ),
                )
                teardown()
                synchronized(lock) { running = false }
            } else {
                // Stale worker: its failure is not the new
                // session's. Clean up only what it created.
                closeQuietly(localDaemon, localControl)
            }
        }
    }

    /** While READY: re-probe the proxy every 5 s (a lost probe is
     *  a lost transport — the reducer fails the state closed) and
     *  watch the daemon process itself. */
    private fun watchLoop(d: TorDaemon, gen: Long) {
        while (active(gen) && state.isReady) {
            Thread.sleep(5_000)
            if (!active(gen) || !state.isReady) break
            if (!d.isAlive) {
                dispatchIfCurrent(
                    gen,
                    TorEvent.Error(
                        "Tor daemon exited",
                        TorFailureDetail(
                            TorFailureStage.SERVICE_START,
                            "Tor daemon exited (code ${d.exitCodeOrNull()})",
                        ),
                    ),
                )
                break
            }
            dispatchIfCurrent(gen, TorEvent.ProbeResult(SocksProbe.probe(d.socksPort), d.socksPort))
        }
        // If the watch ended because the transport failed, a
        // fresh start() must be possible — but only the CURRENT
        // generation's worker may clear the flag; a stale worker
        // must not make a healthy new session look stopped.
        if (!state.isReady && generation.isCurrent(gen)) {
            synchronized(lock) {
                if (generation.isCurrent(gen)) running = false
            }
        }
    }

    /** Closes [d]/[ctl] and clears the shared fields ONLY where
     *  they still point at these instances — a stale worker's
     *  cleanup can never close a newer session's daemon. */
    private fun closeQuietly(d: TorDaemon?, ctl: TorControl?) {
        runCatching { ctl?.close() }
        runCatching { d?.stop() }
        synchronized(lock) {
            if (control === ctl) control = null
            if (daemon === d) daemon = null
        }
    }

    /** Dispatches [event] only while [gen] is the current
     *  generation (checked under the same lock the reducer
     *  mutates state under, so a stop() cannot interleave). */
    private fun dispatchIfCurrent(gen: Long, event: TorEvent) {
        synchronized(lock) {
            if (!generation.isCurrent(gen)) return
            dispatch(event)
        }
    }

    private fun connectControl(d: TorDaemon): TorControl {
        val deadline = System.currentTimeMillis() + 20_000
        var last: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            if (!d.isAlive) {
                throw TorControlException(
                    "Tor daemon exited before its control port opened (code ${d.exitCodeOrNull()})",
                )
            }
            if (d.cookieFile.exists()) {
                try {
                    return TorControl.connect(d.controlPort, d.cookieFile)
                } catch (e: Exception) {
                    last = e
                }
            }
            Thread.sleep(300)
        }
        throw TorControlException(
            "Control connection never came up: ${last?.message ?: "cookie file never appeared"}",
        )
    }

    private fun teardown() {
        runCatching { control?.close() }
        control = null
        runCatching { daemon?.stop() }
        daemon = null
    }

    private fun dispatch(event: TorEvent) {
        val was: TorTransportState
        val now: TorTransportState
        synchronized(lock) {
            was = state
            now = TorReadiness.reduce(was, event)
            state = now
        }
        if (TorReadiness.leftReady(was, now)) {
            // Fail-closed: the controller tears the Tor session
            // down (child process first, then this daemon).
            onTransportLost()
        }
    }
}
