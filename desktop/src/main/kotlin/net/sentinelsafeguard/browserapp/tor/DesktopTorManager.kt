package net.sentinelsafeguard.browserapp.tor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.sentinelsafeguard.browserapp.desktop.DataDirs
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import org.cef.browser.CefRequestContext
import java.net.InetSocketAddress
import java.net.Socket
import javax.swing.SwingUtilities

// ---------------------------------------------------------------------------
// Desktop Tor transport manager: owns the bundled daemon process,
// its control connection, and the engine's Tor request context.
//
// THE READINESS RULE IS THE ANDROID RULE, decided by the shared
// reducer (tor/TorLogic.kt): READY requires BOTH the daemon's own
// "circuit built" signal (bootstrap-phase PROGRESS=100 TAG=done —
// the control-protocol equivalent of the Android STATUS ON
// broadcast) AND a successful live SOCKS5 handshake probe of the SOCKS port.
// The Tor engine context is created only at READY, with the proxy
// preference applied before any browser can use it; a refused
// preference fails the start at the PREFS stage and no context
// exists. Any exit from READY disposes the context and tells the
// controller to close every Tor tab session — there is no state
// in which a Tor tab can load directly. Fail-closed, like the
// phone.
// ---------------------------------------------------------------------------

/** What the manager needs from the engine host (CefHost). Context
 *  operations run on the AWT event thread (CEF's UI thread). */
interface TorContextFactory {
    /** Creates the Tor request context with its proxy preferences
     *  already applied. Returns (context, null) on success or
     *  (null, captured error) when the engine refuses. */
    fun createTorContext(proxy: TorProxy): Pair<CefRequestContext?, String?>

    fun disposeTorContext(context: CefRequestContext)
}

class DesktopTorManager(
    private val dirs: DataDirs,
    private val contextFactory: TorContextFactory,
    /** Called (on the manager thread) whenever the transport
     *  leaves READY, AFTER the context has been disposed. The
     *  controller closes every Tor tab session in response. */
    private val onTransportLost: () -> Unit,
) {
    var state by mutableStateOf(TorTransportState())
        private set

    /** Bootstrap percentage for the connecting surface (-1 = the
     *  daemon has not reported one yet). */
    var bootstrap by mutableIntStateOf(-1)

    @Volatile
    var torContext: CefRequestContext? = null
        private set

    /** True only in the full READY state WITH a live Tor context:
     *  the single gate the tab store and the engine host consult. */
    val ready: Boolean get() = state.isReady && torContext != null

    private val lock = Any()
    @Volatile private var running = false
    private var daemon: TorDaemon? = null
    private var control: TorControl? = null
    private var worker: Thread? = null

    fun controlOrNull(): TorControl? = if (ready) control else null

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        dispatch(TorEvent.StartRequested)
        worker = Thread({ runStart() }, "ogre-tor").apply { isDaemon = true; start() }
    }

    fun stop() {
        synchronized(lock) { running = false }
        dispatch(TorEvent.StopRequested)
        teardown(deleteContext = true)
        dispatch(TorEvent.Stopped)
        bootstrap = -1
    }

    /** App-exit path: kill the daemon without state ceremony. */
    fun shutdown() {
        synchronized(lock) { running = false }
        runCatching { control?.close() }
        control = null
        runCatching { daemon?.stop() }
        daemon = null
        torContext = null
    }

    private fun runStart() {
        var stage = TorFailureStage.SERVICE_START
        try {
            val payload = TorPayload.ensureExtracted(dirs.torPayloadDir)
            val d = TorDaemon.start(dirs, payload)
            daemon = d
            // Wait for the control listener + cookie, then auth.
            val ctl = connectControl(d)
            control = ctl
            stage = TorFailureStage.BROADCAST_WAIT
            val deadline = System.currentTimeMillis() + 120_000
            var lastProbeAt = 0L
            while (running) {
                val progress = ctl.bootstrapProgress()
                if (progress != null) bootstrap = progress
                if (ctl.bootstrapDone()) {
                    dispatch(TorEvent.Broadcast(TorReadiness.STATUS_ON))
                }
                val now = System.currentTimeMillis()
                if (now - lastProbeAt >= 1_000) {
                    lastProbeAt = now
                    dispatch(TorEvent.ProbeResult(probe(d.socksPort), d.socksPort))
                }
                if (state.isReady) break
                if (!d.isAlive) {
                    throw TorControlException(
                        "Tor daemon exited during startup (code ${d.exitCodeOrNull()})",
                    )
                }
                if (now > deadline) {
                    throw TorControlException(
                        "No circuit after 120 s (last bootstrap progress: " +
                            (if (bootstrap >= 0) "$bootstrap%" else "none reported") + ")",
                    )
                }
                Thread.sleep(400)
            }
            if (!running) return
            // READY per the reducer: pin the engine context to the
            // proxy BEFORE any Tor browser can exist. A refusal is
            // a PREFS failure and leaves no context behind.
            stage = TorFailureStage.PREFS
            val proxy = TorProxy("127.0.0.1", d.socksPort)
            val (ctx, error) = onEdt { contextFactory.createTorContext(proxy) }
            if (ctx == null) {
                throw TorControlException("Engine refused the Tor context: $error")
            }
            torContext = ctx
            watchLoop(d)
        } catch (e: Exception) {
            if (running) {
                dispatch(
                    TorEvent.Error(
                        e.message ?: "Tor failed to start",
                        TorFailureDetail(stage, e.message ?: e.javaClass.simpleName),
                    ),
                )
                teardown(deleteContext = true)
                synchronized(lock) { running = false }
            }
        }
    }

    /** While READY: re-probe the proxy every 5 s (a lost probe is
     *  a lost transport — the reducer fails the state closed) and
     *  watch the daemon process itself. */
    private fun watchLoop(d: TorDaemon) {
        while (running && state.isReady) {
            Thread.sleep(5_000)
            if (!running || !state.isReady) break
            if (!d.isAlive) {
                dispatch(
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
            dispatch(TorEvent.ProbeResult(probe(d.socksPort), d.socksPort))
        }
        // If the watch ended because the transport failed, a
        // fresh start() must be possible.
        if (!state.isReady) synchronized(lock) { running = false }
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

    private fun teardown(deleteContext: Boolean) {
        runCatching { control?.close() }
        control = null
        runCatching { daemon?.stop() }
        daemon = null
        val ctx = torContext
        torContext = null
        if (deleteContext && ctx != null) {
            runCatching { onEdt { contextFactory.disposeTorContext(ctx) } }
        }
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
            // Fail-closed teardown: the context dies first, then
            // the controller closes every Tor tab session.
            val ctx = torContext
            torContext = null
            if (ctx != null) {
                runCatching { onEdt { contextFactory.disposeTorContext(ctx) } }
            }
            onTransportLost()
        }
    }

    /** A real SOCKS5 handshake, not a bare TCP connect: greet
     *  with [VER=5, NMETHODS=1, METHOD=0 (no auth)] and require
     *  the exact reply [VER=5, METHOD=0]. Anything else — a plain
     *  TCP listener, a dead circuit behind a live socket, a
     *  non-SOCKS service — is a probe failure, so READY (which
     *  also requires bootstrap-done) cannot be held by a socket
     *  that merely accepts connections. */
    private fun probe(port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), 1_000)
            s.soTimeout = 1_000
            s.getOutputStream().apply {
                write(byteArrayOf(0x05, 0x01, 0x00))
                flush()
            }
            val reply = ByteArray(2)
            var read = 0
            val input = s.getInputStream()
            while (read < reply.size) {
                val n = input.read(reply, read, reply.size - read)
                if (n < 0) return@runCatching false
                read += n
            }
            reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
        }
    }.getOrDefault(false)

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
