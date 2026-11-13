package net.sentinelsafeguard.browserapp.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.torproject.jni.TorService
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

// ---------------------------------------------------------------------------
// Tor lifecycle, MAIN PROCESS. Owns starting/stopping the Tor
// library's service (kept alive by TorKeeperService, our
// foreground service), listens for its STATUS / ERROR broadcasts,
// binds for getSocksPort()/getInfo() corroboration, and runs the
// TCP probe half of the readiness rule (TorReadiness — pure).
//
// Broadcast facts (javap-verified on tor-android 0.4.7.14):
// TorService broadcasts ACTION_STATUS
// ("org.torproject.android.intent.action.STATUS") with
// EXTRA_STATUS ("org.torproject.android.intent.extra.STATUS")
// in {OFF, ON, STARTING, STOPPING}, both via LocalBroadcastManager
// AND via Context.sendBroadcast — the context broadcast is the one
// a RECEIVER_NOT_EXPORTED receiver in this app receives. STATUS_ON
// is flipped by the library only when a circuit is built.
// TorService also hard-references jtorctl and
// androidx.localbroadcastmanager, neither declared in its POM —
// both are explicit app dependencies for exactly that reason.
// ---------------------------------------------------------------------------

class TorManager(private val appContext: Context) {

    private val _state = MutableStateFlow(TorTransportState())
    val state: StateFlow<TorTransportState> = _state

    /** Fired on the fail-closed transition out of READY. The
     *  owner (ViewModel) closes every Tor session/tab there. */
    @Volatile
    var onProxyLost: (() -> Unit)? = null

    @Volatile
    private var service: TorService? = null

    @Volatile
    private var receiverRegistered = false

    private val probeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sentinel-tor-probe").apply { isDaemon = true }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as? TorService.LocalBinder)?.service
            maybeProbe()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            when (intent.action) {
                TorService.ACTION_STATUS -> {
                    val status = intent.getStringExtra(TorService.EXTRA_STATUS) ?: return
                    apply(TorEvent.Broadcast(status))
                    if (status == TorReadiness.STATUS_ON) maybeProbe()
                    if (status == TorReadiness.STATUS_OFF) apply(TorEvent.Stopped)
                }
                TorService.ACTION_ERROR -> {
                    // 1.1.1 CONVICTION (bytecode-verified on
                    // tor-android TorService.broadcastError in
                    // 0.4.7.14 AND 0.4.9.14): the daemon's message
                    // rides under Intent.EXTRA_TEXT
                    // ("android.intent.extra.TEXT"), NOT
                    // EXTRA_STATUS. The 1.0.x code read
                    // EXTRA_STATUS, so the real error was ALWAYS
                    // discarded and replaced by the generic line
                    // below — failures were undiagnosable.
                    val reason = intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: intent.getStringExtra(TorService.EXTRA_STATUS)
                        ?: "Tor reported an error"
                    apply(
                        TorEvent.Error(
                            reason,
                            TorFailureDetail(TorFailureStage.SERVICE_START, reason),
                        ),
                    )
                }
            }
        }
    }

    private fun apply(event: TorEvent) {
        val was = _state.value
        val now = TorReadiness.reduce(was, event)
        _state.value = now
        syncPortFile(now)
        if (TorReadiness.leftReady(was, now)) {
            onProxyLost?.invoke()
        }
    }

    /** The :tor process cannot read this process's statics or
     *  binders, so the confirmed READY port is published to a
     *  private file (app filesDir, no other app can read it) for
     *  TorActivity's connecting state. Written ONLY at READY
     *  (broadcast ON + probe), deleted on any exit from READY. */
    private fun syncPortFile(now: TorTransportState) {
        val file = java.io.File(appContext.filesDir, "tor-port.txt")
        runCatching {
            if (now.isReady && now.socksPort > 0) {
                file.writeText(now.socksPort.toString())
            } else if (!now.isReady) {
                file.delete()
            }
        }
    }

    fun start() {
        if (_state.value.status == TorStatus.STARTING || _state.value.isReady) return
        apply(TorEvent.StartRequested)
        registerReceiver()
        // The keeper FGS startService()s TorService; binding here
        // is for port/info corroboration only.
        // 1.1.1: a refused keeper start is no longer swallowed —
        // it IS the failure (stage SERVICE_START, exception
        // captured), because an unstarted keeper means the daemon
        // can never come up and STARTING would spin forever.
        val keeperStart = runCatching {
            appContext.startForegroundService(
                Intent(appContext, TorKeeperService::class.java),
            )
        }
        if (keeperStart.isFailure) {
            val e = keeperStart.exceptionOrNull()
            apply(
                TorEvent.Error(
                    "Tor keeper service could not start",
                    TorFailureDetail(
                        TorFailureStage.SERVICE_START,
                        "${e?.javaClass?.simpleName}: ${e?.message}",
                    ),
                ),
            )
            return
        }
        runCatching {
            appContext.bindService(
                Intent(appContext, TorService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }
        scheduleSilenceWatchdog()
        // If Tor was already ON (e.g. manager recreated), probe.
        maybeProbe()
    }

    /** 1.1.1: total broadcast silence is a distinct diagnosis.
     *  If TorService has not sent ANY status within the window,
     *  its status channel never started (e.g. the service class
     *  could not initialize) — stage BROADCAST_WAIT, so the
     *  failure surface says so instead of spinning on STARTING
     *  forever. If statuses ARE arriving, bootstrap is genuinely
     *  in progress and this never fires. */
    private fun scheduleSilenceWatchdog() {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            val now = _state.value
            if (now.status == TorStatus.STARTING && now.broadcastStatus == null) {
                apply(
                    TorEvent.Error(
                        "Tor service sent no status",
                        TorFailureDetail(
                            TorFailureStage.BROADCAST_WAIT,
                            "no STATUS broadcast received within ${SILENCE_WINDOW_MS / 1000}s of start",
                        ),
                    ),
                )
            }
        }, SILENCE_WINDOW_MS)
    }

    fun stop() {
        apply(TorEvent.StopRequested)
        runCatching { appContext.stopService(Intent(appContext, TorService::class.java)) }
        runCatching { appContext.stopService(Intent(appContext, TorKeeperService::class.java)) }
        runCatching { appContext.unbindService(connection) }
        service = null
        apply(TorEvent.Stopped)
    }

    fun currentSocksPort(): Int {
        val fromService = runCatching { service?.getSocksPort() ?: -1 }.getOrDefault(-1)
        if (fromService > 0) return fromService
        // 1.1.1 / tor-android 0.4.9.14: the library's static
        // socksPort field went PRIVATE (it was readable in
        // 0.4.7.14) — the binder's getSocksPort() above is the
        // supported read; the state port (set by our own probe)
        // is the fallback.
        return _state.value.socksPort
    }

    /** Corroboration from the control connection, when available:
     *  e.g. "status/bootstrap-phase". Diagnostic only — readiness
     *  never rests on this string alone. */
    fun bootstrapInfo(): String? =
        runCatching { service?.getInfo("status/bootstrap-phase") }.getOrNull()

    /** 1.1.1 (Tor connections view): a GETINFO query against the
     *  bound TorService's own control connection — the same
     *  channel the library itself uses. Null when not bound, not
     *  connected, or the daemon does not answer. BLOCKING: call
     *  from an IO thread only. Callers serialize access (the
     *  control connection is not thread-safe). */
    fun controlGetInfo(key: String): String? =
        runCatching { service?.getInfo(key) }.getOrNull()

    companion object {
        /** How long start() waits for the FIRST status broadcast
         *  before declaring broadcast silence. Generous vs the
         *  library's own 10s control-socket window: a healthy
         *  service broadcasts STARTING effectively immediately. */
        private const val SILENCE_WINDOW_MS = 25_000L
    }

    private fun maybeProbe() {
        val port = currentSocksPort()
        if (port <= 0) return
        probeExecutor.execute {
            val ok = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
                    socket.isConnected
                }
            }.getOrDefault(false)
            val was = _state.value
            val now = TorReadiness.reduce(was, TorEvent.ProbeResult(ok, port))
            _state.value = now
            syncPortFile(now)
            if (TorReadiness.leftReady(was, now)) onProxyLost?.invoke()
        }
    }

    /** Re-run the probe (e.g. when returning to the tray while
     *  READY was claimed but the socket may have died). */
    fun reprobe() = maybeProbe()

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(TorService.ACTION_STATUS)
            addAction(TorService.ACTION_ERROR)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(receiver, filter)
        }
        receiverRegistered = true
    }
}
