package net.sentinelsafeguard.browserapp.tor

import android.content.Context
import android.os.Handler
import android.os.Looper
import net.sentinelsafeguard.browserapp.engine.ExtensionsInstaller
import net.sentinelsafeguard.browserapp.engine.SharedRuntimeSettings
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// ---------------------------------------------------------------------------
// The :tor process's Gecko runtime. THIS PROCESS ONLY — the main
// process never touches it, and this file never touches
// BrowserRuntime (which would create an unproxied runtime here).
//
// Creation order is load-bearing:
//   1. validate the SOCKS port (> 0, loopback proxy object),
//   2. create the runtime with the shared privacy posture and a
//      SEPARATE Gecko profile directory argument,
//   3. BEFORE any session loads a URI, batch-apply the proxy prefs
//      via GeckoPreferenceController (USER branch — javap-verified
//      PREF_BRANCH_USER = 0) and await every result.
// Any pref failure fails the whole runtime: no session is created.
//
// Thread discipline (1.2.1): step 2 runs on the process MAIN
// thread, always. GeckoRuntime.create throws
// IllegalThreadStateException from any other thread ("Expected
// thread 2 (\"main\"), but running on thread N") — and the setup
// sequence itself runs on TorActivity's background executor (it
// blocks on SOCKS probes and the step-3 prefs latch, neither of
// which may block the UI), so the create call hops through
// MainThreadDispatcher and its result returns here before step
// 3 begins. The 1.2.0 device failure is the proof this is not
// theoretical: both create attempts (with and without -profile)
// died on the executor thread and Tor never started —
// fail-closed, but never connected.
//
// Thread discipline (1.2.2): step 3 has a SIBLING requirement.
// GeckoPreferenceController.setGeckoPrefs asserts a Handler
// thread (ThreadUtils.assertOnHandlerThread — bytecode-verified
// in the shipped GeckoView 160 classes.jar, as is the same
// assert inside WebExtensionController.ensureBuiltIn): started
// from the executor thread it throws IllegalThreadStateException
// ("Must be ran on a thread with a Handler!"). The owner's
// 1.2.1 retest is the device proof: create (step 2) PASSED —
// the failure card moved exactly one stage later, to PREFS,
// "prefs batch could not start". So EVERY Handler-bound
// GeckoView start in this process — the prefs batch AND the
// extension install (ensureBuiltIn, which 1.2.1 never reached:
// it sat bare and uncaught behind the prefs failure, one fix
// away from hanging the space in STARTING with no card at all)
// — starts through startOnMainThread below, the same
// MainThreadDispatcher discipline as create. The rest of the
// chain was audited call by call against the same bytecode
// (PROGRAM-RECORD 1.2.2): the storage wipe returns void and
// asserts nothing; GeckoSession's constructor/open assert
// nothing and are only ever called from the UI thread here;
// the SOCKS probe is a raw socket. No third ambush remains.
//
// GeckoPreferenceController is runtime-global INSIDE a process;
// this process hosts only Tor sessions, so pinning its proxy prefs
// cannot leak into normal/private browsing (separate process,
// separate runtime).
// ---------------------------------------------------------------------------

object TorRuntime {
    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    var proxy: TorProxy? = null
        private set

    @Volatile
    var profileArgumentUsed: Boolean = false
        private set

    @Volatile
    var prefsApplied: Boolean = false
        private set

    /** 1.1.1: WHY the last createBlocking failed — stage +
     *  captured error, read by TorActivity's failure surface.
     *  1.0.x collapsed every failure here (runtime create
     *  exception, per-pref batch result, latch timeout) into a
     *  bare null and one generic string; that conflation is a
     *  convicted diagnosability defect. Cleared on success. */
    @Volatile
    var lastFailure: TorFailureDetail? = null
        private set

    val installer = ExtensionsInstaller()

    /** 1.2.1: the ONLY route to GeckoRuntime.create in this
     *  process — posted to the main looper when the caller is a
     *  background thread, inline when it already is the main
     *  thread. The Android wiring (Looper/Handler) lives here;
     *  the discipline itself is the pure MainThreadDispatcher,
     *  unit-pinned (MainThreadDispatcherTest). */
    private val mainDispatcher = MainThreadDispatcher(
        isMainThread = { Looper.myLooper() == Looper.getMainLooper() },
        postToMain = { runnable -> Handler(Looper.getMainLooper()).post(runnable) },
    )

    /** Creates the Gecko runtime ON THE MAIN THREAD and nowhere
     *  else: the dispatched block hard-checks its own thread
     *  before calling create, so even a dispatcher regression
     *  fails closed — the check's exception lands in the RUNTIME
     *  failure capture — instead of recreating the 1.2.0 defect
     *  silently. */
    private fun createRuntimeOnMainThread(
        appContext: Context,
        args: Array<String>,
    ): GeckoRuntime =
        mainDispatcher.runOnMain {
            check(Looper.myLooper() == Looper.getMainLooper()) {
                "GeckoRuntime.create must run on the process main thread"
            }
            GeckoRuntime.create(appContext, SharedRuntimeSettings.build(args))
        }

    /** 1.2.2: the ONLY route by which a Handler-bound GeckoView
     *  call is STARTED in this process (the prefs batch in
     *  applyProxyPrefs; the extension install in
     *  installExtensions). GeckoView's Handler-asserting entry
     *  points (setGeckoPrefs, ensureBuiltIn — bytecode-verified)
     *  throw IllegalThreadStateException from a thread with no
     *  Handler, and the setup sequence runs on TorActivity's
     *  Handler-less executor — so the start hops to the main
     *  thread (which has a Handler) through the same dispatcher
     *  as runtime creation, and any exception the start throws
     *  there reaches the caller verbatim: the PREFS "could not
     *  start" capture depends on seeing the real class + message.
     *  Only the START hops — applyProxyPrefs still awaits its
     *  latch on the executor, so the fail-closed ordering
     *  (no session before prefsApplied) is untouched. Pinned in
     *  TorHandlerBoundStartTest. */
    private fun <T> startOnMainThread(block: () -> T): T = mainDispatcher.runOnMain(block)

    /** Starts the bundled-extension install on the main thread.
     *  WebExtensionController.ensureBuiltIn asserts a Handler
     *  thread exactly like setGeckoPrefs (bytecode-verified);
     *  called bare from this executor thread it would throw out
     *  of createBlocking UNCAUGHT — no failure card, the space
     *  stuck in STARTING. In 1.2.1 the prefs failure stood in
     *  front of this call and it was never reached on device;
     *  1.2.2 removes the ambush by routing the start through
     *  startOnMainThread, same as the prefs batch. The install
     *  itself only starts the async ensureBuiltIn and registers
     *  its consumers — it never blocks the main thread. */
    private fun installExtensions(rt: GeckoRuntime) {
        startOnMainThread { installer.install(rt) }
    }

    /** The exact pref set pinning this runtime to the Tor SOCKS
     *  proxy. network.trr.mode=5 disables DNS-over-HTTPS in this
     *  runtime so DNS cannot bypass SOCKS (socks_remote_dns also
     *  routes name resolution through the proxy). */
    fun proxyPrefs(proxy: TorProxy): List<GeckoPreferenceController.SetGeckoPreference<*>> {
        val branch = GeckoPreferenceController.PREF_BRANCH_USER
        return listOf(
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.type", 1, branch),
            GeckoPreferenceController.SetGeckoPreference.setStringPref("network.proxy.socks", proxy.host, branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.socks_port", proxy.port, branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.socks_version", 5, branch),
            GeckoPreferenceController.SetGeckoPreference.setBoolPref("network.proxy.socks_remote_dns", true, branch),
            GeckoPreferenceController.SetGeckoPreference.setStringPref("network.proxy.no_proxies_on", "", branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.trr.mode", 5, branch),
        )
    }

    /** Honors a pending clear-data wipe (SB2-03): if the main
     *  process's Clear Browsing Data left the marker, the Tor
     *  session context is cleared NOW — this runs inside
     *  createBlocking, before the caller can create any session
     *  or load any page — and the marker is consumed. */
    private fun honorPendingWipe(context: Context, rt: GeckoRuntime) {
        val marker = File(context.filesDir, TorSyncFile.WIPE_FILE_NAME)
        if (marker.exists()) {
            runCatching {
                rt.storageController.clearDataForSessionContext(SessionContexts.TOR_CONTEXT)
            }
            runCatching { marker.delete() }
        }
    }

    /** Creates (once) the Tor runtime and blocks until the proxy
     *  prefs are confirmed applied. Returns null on any failure —
     *  the caller shows the error state; NO session may be made. */
    fun createBlocking(context: Context, socksPort: Int): GeckoRuntime? {
        runtime?.let {
            if (prefsApplied) {
                honorPendingWipe(context, it)
                return it
            }
        }
        synchronized(this) {
            val existing = runtime
            if (existing != null) {
                if (prefsApplied) {
                    honorPendingWipe(context, existing)
                    return existing
                }
                // A previous attempt created the runtime but the
                // prefs batch failed: NO session was ever made
                // (get() stayed null), and the batch may simply
                // be retried on the same runtime. Still fail-closed:
                // until a batch fully succeeds, this returns null.
                val retryProxy = proxy
                    ?: runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull()
                    ?: run {
                        lastFailure = TorFailureDetail(
                            TorFailureStage.SOCKS_PROBE,
                            "no valid SOCKS port for prefs retry (port=$socksPort)",
                        )
                        return null
                    }
                proxy = retryProxy
                val retryOutcome = applyProxyPrefs(retryProxy)
                if (!retryOutcome.ok) {
                    lastFailure = TorFailureDetail(TorFailureStage.PREFS, retryOutcome.error)
                    return null
                }
                prefsApplied = true
                lastFailure = null
                honorPendingWipe(context, existing)
                installExtensions(existing)
                return existing
            }
            if (socksPort <= 0) {
                lastFailure = TorFailureDetail(
                    TorFailureStage.SOCKS_PROBE,
                    "invalid SOCKS port $socksPort handed to runtime creation",
                )
                return null
            }
            val torProxy = runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull() ?: run {
                lastFailure = TorFailureDetail(
                    TorFailureStage.SOCKS_PROBE,
                    "SOCKS proxy object refused port $socksPort",
                )
                return null
            }
            proxy = torProxy
            val appContext = context.applicationContext
            val profileDir = File(appContext.filesDir, "gecko-profile-tor")
            val created = try {
                profileArgumentUsed = true
                // 1.2.1: created via the main-thread hop — in
                // 1.2.0 this direct call ran on TorActivity's
                // "sentinel-tor-activity" executor thread and
                // GeckoView refused it (IllegalThreadState-
                // Exception), as did the fallback below: same
                // thread, same refusal. That was the whole
                // device failure.
                createRuntimeOnMainThread(
                    appContext,
                    arrayOf("-profile", profileDir.absolutePath),
                )
            } catch (t: Throwable) {
                // Recorded fallback (PROGRAM-RECORD.md): if the
                // -profile argument is refused, retry WITHOUT it.
                // The two runtimes then share the default profile
                // location — a recorded risk, never hidden, and
                // never a retry loop.
                profileArgumentUsed = false
                val fallback = runCatching {
                    createRuntimeOnMainThread(appContext, emptyArray())
                }
                fallback.getOrNull() ?: run {
                    // 1.1.1: BOTH create attempts failed — the
                    // stage is RUNTIME and BOTH exceptions are the
                    // captured error, never a bare null.
                    val e2 = fallback.exceptionOrNull()
                    lastFailure = TorFailureDetail(
                        TorFailureStage.RUNTIME,
                        "GeckoRuntime.create failed with -profile " +
                            "(${t.javaClass.simpleName}: ${t.message}) and without " +
                            "(${e2?.javaClass?.simpleName}: ${e2?.message})",
                    )
                    return null
                }
            }
            runtime = created
            val prefsOutcome = applyProxyPrefs(torProxy)
            if (!prefsOutcome.ok) {
                lastFailure = TorFailureDetail(TorFailureStage.PREFS, prefsOutcome.error)
                return null
            }
            prefsApplied = true
            lastFailure = null
            honorPendingWipe(context, created)
            installExtensions(created)
            return created
        }
    }

    /** The prefs batch outcome WITH its evidence (1.1.1): which
     *  prefs the engine refused, or that the batch timed out, or
     *  the throwable it completed with — never a bare false. */
    private data class PrefsOutcome(val ok: Boolean, val error: String)

    private fun applyProxyPrefs(torProxy: TorProxy): PrefsOutcome {
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<PrefsOutcome?>(null)
        runCatching {
            // 1.2.2: the batch START (setGeckoPrefs + registering
            // the result consumers) runs on the main thread via
            // startOnMainThread — setGeckoPrefs asserts a Handler
            // thread and this method runs on TorActivity's
            // Handler-less executor; in 1.2.1 the direct start
            // threw IllegalThreadStateException ("Must be ran on
            // a thread with a Handler!") and landed in the
            // onFailure capture below as "could not start" — that
            // capture is kept verbatim: a start exception on the
            // main thread still reaches it unchanged. The
            // consumers run on the main thread (the result's
            // dispatcher binds at construction, now on main) and
            // count the latch down; the AWAIT stays here on the
            // executor, so nothing about the ordering changes:
            // createBlocking still returns only after the batch
            // has answered, and get() still gates on prefsApplied.
            startOnMainThread {
                GeckoPreferenceController.setGeckoPrefs(proxyPrefs(torProxy)).accept(
                    { map ->
                        // Map<String, Boolean>: per-pref success flags.
                        if (map != null && map.values.all { it }) {
                            outcome.set(PrefsOutcome(true, ""))
                        } else {
                            val refused = map?.filterValues { !it }?.keys
                                ?.joinToString(", ") ?: "null result map"
                            outcome.set(
                                PrefsOutcome(false, "prefs refused by engine: $refused"),
                            )
                        }
                        latch.countDown()
                    },
                    { throwable ->
                        outcome.set(
                            PrefsOutcome(
                                false,
                                "prefs batch failed: ${throwable?.javaClass?.simpleName}: ${throwable?.message}",
                            ),
                        )
                        latch.countDown()
                    },
                )
            }
        }.onFailure { throwable ->
            return PrefsOutcome(
                false,
                "prefs batch could not start: ${throwable.javaClass.simpleName}: ${throwable.message}",
            )
        }
        val finished = runCatching { latch.await(15, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!finished) {
            return PrefsOutcome(false, "prefs batch did not answer within 15s")
        }
        return outcome.get() ?: PrefsOutcome(false, "prefs batch finished without an outcome")
    }

    fun get(): GeckoRuntime? = if (prefsApplied) runtime else null

    fun clearContext(contextId: String) {
        runtime?.storageController?.clearDataForSessionContext(contextId)
    }
}
