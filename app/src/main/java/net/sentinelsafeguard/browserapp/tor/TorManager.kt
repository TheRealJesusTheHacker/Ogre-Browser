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
                    val reason = intent.getStringExtra(TorService.EXTRA_STATUS)
                        ?: "Tor reported an error"
                    apply(TorEvent.Error(reason))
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
        runCatching {
            appContext.startForegroundService(
                Intent(appContext, TorKeeperService::class.java),
            )
        }
        runCatching {
            appContext.bindService(
                Intent(appContext, TorService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }
        // If Tor was already ON (e.g. manager recreated), probe.
        maybeProbe()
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
        val staticPort = TorService.socksPort
        return if (staticPort > 0) staticPort else _state.value.socksPort
    }

    /** Corroboration from the control connection, when available:
     *  e.g. "status/bootstrap-phase". Diagnostic only — readiness
     *  never rests on this string alone. */
    fun bootstrapInfo(): String? =
        runCatching { service?.getInfo("status/bootstrap-phase") }.getOrNull()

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
