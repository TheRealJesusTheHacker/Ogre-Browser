package net.sentinelsafeguard.browserapp.tor

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import net.sentinelsafeguard.browserapp.engine.ExtensionsInstaller
import net.sentinelsafeguard.browserapp.engine.SharedRuntimeSettings
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import org.mozilla.gecko.GeckoThread
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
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
// Thread/timing discipline (1.3.2): the prefs batch's ANSWER has
// a gate of its own, and the owner's 1.3.1 retest convicted it —
// "prefs batch did not answer within 15s", Tor unusable, fail-
// closed held. Bytecode (GeckoView 160 classes.jar, javap): the
// batch is one EventDispatcher query on the process-global
// dispatcher; when its NativeQueue is not ready the message is
// parked via queueUntilReady and the result can NEVER complete —
// and that queue is ready only when GeckoThread reaches RUNNING.
// create() merely LAUNCHES GeckoThread, so a batch dispatched
// immediately after create can sit parked behind a cold second-
// Gecko startup for longer than any fixed answer window, while
// being completely healthy. The batch lifecycle therefore lives
// in PrefsBatchLifecycle: wait for RUNNING (bounded, terminal
// states fail fast with the stuck state named), then attempt
// the idempotent batch with bounded retries on timeout only —
// an answered batch (applied / refused / failed) is definitive
// and never retried — with every sub-stage timing carried into
// the failure detail. The ordering rail is untouched: nothing
// below sets prefsApplied except an Applied answer, and get()
// still returns null until then.
//
// Recovery discipline (1.3.3): the owner's 1.3.2 retest (round
// 2) showed the ready wait naming a dead engine — "ready wait
// 0ms (state EXITED); profile separate" — on every re-entry,
// forever, because this cached :tor process held the corpse.
// Bytecode (GeckoView 160): GeckoThread.init/launch are
// one-shot, create() throws once the thread has launched and
// died, and EXITED is set only after the native main loop
// returns — so a terminal engine can NEVER restart in-process
// and a fresh profile is meaningless without a fresh process.
// The recovery ladder (TorEngineRecovery, pure) therefore owns
// every terminal sighting: entry state, or the ready wait's
// outcome via PrefsBatchLifecycle's readyTerminal flag. Its
// verdict is executed here — forensics captured BEFORE any
// wipe, the separate profile wiped only when that branch was
// in use, this object's statics cleared — and the Recycle
// outcome tells TorActivity to relaunch itself so Android
// gives the space a fresh :tor process. One recycle per chain;
// a second death fails with the whole evidence trail, written
// to filesDir/tor-engine-evidence.txt as well as the card.
//
// Configuration matrix (1.3.4): the owner's 1.3.3 retest
// (round 3) executed that ladder FULLY and both processes died
// at the identical point — trajectory INITIAL>LAUNCHED>
// MOZGLUE_READY>LIBS_READY>EXITED (~128 ms, EXITED ~50 ms
// after LIBS_READY) — with the profile forensics reporting the
// profile ABSENT in both runs. No profile exists, so profile
// corruption is exonerated; the startup CONFIGURATION is the
// defect. Round-3 bytecode work (javap on the shipped
// GeckoView 160 classes.jar) proved the Java layer does
// NOTHING with the "-profile" argument: the string appears in
// no class, GeckoThread.initInternal only stores the
// InitInfo, and getMainProcessArgs() forwards the settings
// arguments verbatim into GeckoLoader.nativeRun — the first
// consumer of the pair is native profile init, exactly the
// LIBS_READY -> PROFILE_READY segment the trajectory dies in
// (PROFILE_READY is never reached). And nothing in the app
// ever created the directory the argument points at (grep:
// gecko-profile-tor is referenced, inspected and deleted —
// never mkdirs'd, in any release). The matrix
// (TorEngineVariantMatrix, pure) therefore owns the create
// itself now: each process attempts EXACTLY ONE startup
// variant (V1 mkdirs + -profile, V2 no -profile argument, V3
// mkdirs + -profile + minimal settings) — the pre-1.3.4
// silent in-process fallback is gone from this path, because
// a V1 process silently becoming V2 would corrupt the
// experiment and could persist a false winner. A variant wins
// by reaching RUNNING and is persisted (app-version-gated);
// later opens run the winner in the ladder's [winner, winner]
// shape. Terminal verdicts come from the matrix (the ladder's
// terminal branch, generalized); the ladder's non-terminal
// rules are untouched — a slow engine is never recycled, and
// the prefs rail below is exactly as 1.3.2/1.3.3 left it.
//
// GeckoPreferenceController is runtime-global INSIDE a process;
// this process hosts only Tor sessions, so pinning its proxy prefs
// cannot leak into normal/private browsing (separate process,
// separate runtime).
// ---------------------------------------------------------------------------

object TorRuntime {
    private const val TAG = "TorRuntime"

    /** Poll interval for the GeckoThread ready wait (1.3.2). */
    private const val READY_POLL_MS = 100L

    /** Poll interval for the engine trajectory recorder (1.3.3). */
    private const val TRAJECTORY_POLL_MS = 25L

    /** The terminal-evidence file written by the recovery
     *  ladder (1.3.3), in the :tor process's filesDir. */
    const val EVIDENCE_FILE_NAME = "tor-engine-evidence.txt"

    /** The persisted startup-configuration memory (1.3.4):
     *  the winning variant (or the search resume point) from
     *  TorEngineVariantMatrix, in the :tor process's filesDir.
     *  Only this process reads or writes it. */
    const val CONFIG_FILE_NAME = "tor-engine-config.txt"

    /** 1.3.4: what the current attempt's profile-directory
     *  preparation did ("profile dir created by mkdirs" /
     *  "already existed" / "mkdirs FAILED" / "not used"),
     *  recorded by createForVariant and ridden into the
     *  attempt's evidence — the mkdirs question is the lead
     *  hypothesis, so its answer is never left implicit. */
    @Volatile
    private var lastMkdirsOutcome: String = "not run"

    /** 1.3.4: the current attempt's configuration line
     *  (variant id, attempt position, search vs winner),
     *  composed at create and ridden into every trail this
     *  attempt produces. */
    @Volatile
    private var attemptNote: String = "no attempt yet"

    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    var proxy: TorProxy? = null
        private set

    /** Whether the live runtime was created WITH the separate
     *  -profile argument. F-07 (1.3.1): until this release the
     *  fallback branch below set this to false and NOTHING read
     *  it — the fallback was silent, so a device retest could
     *  not distinguish which branch ran. It is now logged at
     *  WARN the moment the fallback is taken (see createBlocking)
     *  and read by the Tor-space shields dialog, the one
     *  diagnostics surface in this process that already reports
     *  live runtime facts (the extension state rides it too).
     *  Honest bound: the flag proves only that create did not
     *  throw with the argument — not that GeckoView honored the
     *  separate directory — and the dialog copy says no more
     *  than that. */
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

    /** 1.3.3: the createBlocking outcome. Ready carries the
     *  live runtime (prefs applied — the only state in which a
     *  session may be made); Failed carries the stage-true
     *  detail for the failure card; Recycle tells TorActivity
     *  this process's engine is proven dead and the ladder has
     *  already executed its side (forensics captured, profile
     *  wiped if [Recycle.wipeProfile], statics cleared) — the
     *  activity must relaunch itself in a fresh process and
     *  must NOT render a failure card for it. 1.3.4: Recycle
     *  also carries [Recycle.nextPlan] — the AttemptPlan the
     *  relaunched process must run (the matrix's verdict:
     *  the next variant, the winner's post-wipe retry, or the
     *  same plan after a corpse clearing). */
    sealed interface CreateOutcome {
        data class Ready(val runtime: GeckoRuntime) : CreateOutcome
        data class Failed(val detail: TorFailureDetail) : CreateOutcome
        data class Recycle(
            val detail: TorFailureDetail,
            val wipeProfile: Boolean,
            val nextPlan: AttemptPlan,
        ) : CreateOutcome
    }

    /** The trajectory snapshot of the most recent terminal
     *  failure's create path (1.3.3), kept for the evidence
     *  file: which states the engine passed through, and the
     *  one it died from. Null when no create path has run a
     *  trajectory yet. */
    @Volatile
    private var lastTrajectory: EngineTrajectory? = null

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
     *  silently. 1.3.4: the caller supplies the fully-built
     *  settings — the variant matrix owns WHAT is created with,
     *  this hop owns only WHERE (the main thread). */
    private fun createRuntimeOnMainThread(
        appContext: Context,
        settings: GeckoRuntimeSettings,
    ): GeckoRuntime =
        mainDispatcher.runOnMain {
            check(Looper.myLooper() == Looper.getMainLooper()) {
                "GeckoRuntime.create must run on the process main thread"
            }
            GeckoRuntime.create(appContext, settings)
        }

    /** 1.3.4: executes ONE matrix variant's create recipe,
     *  exactly as configured — one create, no fallback, no
     *  blending (a blended attempt would corrupt the matrix's
     *  evidence and could persist a false winner):
     *   - ensuresProfileDir variants mkdirs the Tor profile
     *     directory FIRST (on this executor thread — file IO
     *     never hops to main) and record the outcome in
     *     [lastMkdirsOutcome]: created / already existed /
     *     FAILED. A failed mkdirs does NOT abort the attempt —
     *     the engine gets its say, and the failure evidence
     *     carries both facts.
     *   - minimalSettings variants build a bare
     *     GeckoRuntimeSettings (defaults + the -profile
     *     argument); separate-profile variants build the
     *     shared posture with the -profile argument; the
     *     no-profile variant builds the shared posture with
     *     NO arguments at all — SharedRuntimeSettings.build()
     *     with its default null, the main process's exact
     *     create shape (BrowserRuntime's call, verbatim). */
    private fun createForVariant(
        appContext: Context,
        variant: EngineVariant,
        profileDir: File,
    ): GeckoRuntime {
        lastMkdirsOutcome = if (variant.ensuresProfileDir) {
            val existed = profileDir.isDirectory
            val ready = runCatching {
                profileDir.mkdirs() || profileDir.isDirectory
            }.getOrDefault(false)
            when {
                !ready -> "mkdirs FAILED (profile directory still absent)"
                existed -> "profile directory already existed"
                else -> "profile directory created by mkdirs"
            }
        } else {
            "not used by this variant"
        }
        val settings = when {
            variant.minimalSettings -> GeckoRuntimeSettings.Builder()
                .arguments(arrayOf("-profile", profileDir.absolutePath))
                .build()
            variant.usesSeparateProfile ->
                SharedRuntimeSettings.build(arrayOf("-profile", profileDir.absolutePath))
            else -> SharedRuntimeSettings.build()
        }
        return createRuntimeOnMainThread(appContext, settings)
    }

    /** 1.3.4: this build's version name, for the persisted
     *  configuration's version gate. Read from the package
     *  manager (no build-config dependency); any failure
     *  reads as the empty string, which simply never matches
     *  a stored gate — the search re-runs, Tor never wedges. */
    private fun appVersionName(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        }.getOrDefault("")

    /** 1.3.4: reads the persisted startup configuration
     *  (winner / search resume point). Called by TorActivity
     *  to build the open's AttemptPlan. Never throws; any
     *  defect reads as EMPTY (a fresh search). */
    fun readEngineConfig(context: Context): PersistedEngineConfig {
        val appContext = context.applicationContext
        val text = runCatching {
            File(appContext.filesDir, CONFIG_FILE_NAME).readText()
        }.getOrNull()
        return PersistedEngineConfig.parse(text, appVersionName(appContext))
    }

    /** 1.3.4: persists the winning variant (and clears any
     *  resume point — a proven configuration supersedes the
     *  search). Best-effort by design: a failed write costs a
     *  re-run of the search on a later open, never a failure
     *  of this one. */
    private fun persistWinner(appContext: Context, variant: EngineVariant) {
        runCatching {
            File(appContext.filesDir, CONFIG_FILE_NAME).writeText(
                PersistedEngineConfig.encodeWinner(variant, appVersionName(appContext)),
            )
        }
        Log.i(TAG, "Tor engine startup configuration proven: ${variant.id}")
    }

    /** 1.3.4: persists the search resume point after a
     *  variant's create threw (engine non-terminal): the next
     *  open starts at the NEXT variant instead of re-running
     *  the refused one forever. Best-effort, like the winner. */
    private fun persistResume(appContext: Context, resumeIndex: Int) {
        runCatching {
            File(appContext.filesDir, CONFIG_FILE_NAME).writeText(
                PersistedEngineConfig.encodeResume(resumeIndex, appVersionName(appContext)),
            )
        }
    }

    /** 1.3.4: clears the persisted configuration entirely —
     *  a plan died terminally on its last variant, so what it
     *  remembered would only send the next open down the same
     *  dead path. The next open restarts the search from V1
     *  (or proves a winner fresh). Best-effort. */
    private fun clearPersistedConfig(appContext: Context) {
        runCatching { File(appContext.filesDir, CONFIG_FILE_NAME).delete() }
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
     *  prefs are confirmed applied. 1.3.3: returns the sealed
     *  [CreateOutcome] — Ready (NO session may be made in any
     *  other state), Failed with the stage-true detail, or
     *  Recycle when the recovery ladder has proven this process's
     *  engine dead and already executed its side of the recovery.
     *  TorActivity is the only caller. 1.3.4: [plan] is the
     *  open's AttemptPlan — which startup variant this process
     *  attempts, and what a terminal verdict advances to. */
    fun createBlocking(
        context: Context,
        socksPort: Int,
        chain: RecoveryChain,
        plan: AttemptPlan,
    ): CreateOutcome {
        val appContext = context.applicationContext
        val profileDir = File(appContext.filesDir, "gecko-profile-tor")
        // Entry check, BEFORE every fast path (1.3.3; matrix
        // verdicts 1.3.4): a terminal engine state means this
        // process can never host a runtime again (one-shot
        // GeckoThread), so not even a runtime whose prefs once
        // applied may be handed out — its sessions would be
        // dead. The matrix decides: clear the corpse / advance
        // the plan by recycle, or fail with evidence.
        entryOutcome(appContext, profileDir, chain, plan)?.let { return it }
        runtime?.let {
            if (prefsApplied) {
                honorPendingWipe(context, it)
                return CreateOutcome.Ready(it)
            }
        }
        synchronized(this) {
            // Re-check under the lock: the engine may have died
            // while this call waited for it.
            entryOutcome(appContext, profileDir, chain, plan)?.let { return it }
            val existing = runtime
            if (existing != null) {
                if (prefsApplied) {
                    honorPendingWipe(context, existing)
                    return CreateOutcome.Ready(existing)
                }
                // A previous attempt created the runtime but the
                // prefs batch failed: NO session was ever made
                // (get() stayed null), and the batch may simply
                // be retried on the same runtime. Still fail-closed:
                // until a batch fully succeeds, this returns Failed.
                val retryProxy = proxy
                    ?: runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull()
                    ?: run {
                        val detail = TorFailureDetail(
                            TorFailureStage.SOCKS_PROBE,
                            "no valid SOCKS port for prefs retry (port=$socksPort)",
                        )
                        lastFailure = detail
                        return CreateOutcome.Failed(detail)
                    }
                proxy = retryProxy
                val retryOutcome = applyProxyPrefs(
                    retryProxy,
                    "prefs retry on the existing runtime; profile " +
                        if (profileArgumentUsed) "separate" else "shared fallback",
                )
                if (!retryOutcome.ok) {
                    return prefsFailureOutcome(
                        appContext, profileDir, chain, plan, retryOutcome, null,
                    )
                }
                prefsApplied = true
                lastFailure = null
                honorPendingWipe(context, existing)
                installExtensions(existing)
                return CreateOutcome.Ready(existing)
            }
            if (socksPort <= 0) {
                val detail = TorFailureDetail(
                    TorFailureStage.SOCKS_PROBE,
                    "invalid SOCKS port $socksPort handed to runtime creation",
                )
                lastFailure = detail
                return CreateOutcome.Failed(detail)
            }
            val torProxy = runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull() ?: run {
                val detail = TorFailureDetail(
                    TorFailureStage.SOCKS_PROBE,
                    "SOCKS proxy object refused port $socksPort",
                )
                lastFailure = detail
                return CreateOutcome.Failed(detail)
            }
            proxy = torProxy
            // 1.3.4: this process attempts the plan's current
            // variant — exactly one create, exactly its recipe
            // (createForVariant). The attempt's configuration
            // line is composed BEFORE the create so every trail
            // this attempt produces (success log, failure card,
            // evidence file) names what was tried.
            val variant = plan.current
            attemptNote = "variant ${variant.id} (attempt ${plan.index + 1} of " +
                "${plan.variants.size}" +
                if (plan.fromWinner) "; persisted winner)" else "; configuration search)"
            // 1.3.2 diagnostics: how long create itself took
            // rides the prefs failure detail (PrefsBatchLifecycle
            // summary), so a failure screenshot shows the whole
            // setup timeline.
            val createStartNs = System.nanoTime()
            // 1.3.3: the engine trajectory poller starts just
            // before the create attempt — if this engine dies
            // during startup, the failure detail and the evidence
            // file carry the states it passed through and the
            // state it died FROM, not just where it was found.
            val poller = startTrajectoryPoller()
            val created = try {
                // 1.2.1 discipline, unchanged: the create itself
                // runs via the main-thread hop inside
                // createForVariant — in 1.2.0 the direct call ran
                // on TorActivity's "sentinel-tor-activity"
                // executor thread and GeckoView refused it.
                createForVariant(appContext, variant, profileDir)
            } catch (t: Throwable) {
                // 1.3.4: a create throw is THIS VARIANT'S outcome
                // — there is deliberately NO in-process fallback
                // anymore (the pre-1.3.4 -profile fallback would
                // silently turn this process into a different
                // variant and corrupt the matrix; see the
                // TorEngineVariantMatrix header). Two shapes:
                //  - the throw left the engine TERMINAL (create
                //    throws exactly when the one-shot init/launch
                //    is spent): the matrix's attempt verdict
                //    decides — advance by recycle, or fail.
                //  - the engine is non-terminal: the open fails
                //    with the throw in evidence, and in search
                //    mode the resume point is persisted so the
                //    NEXT open tries the next variant instead of
                //    re-running the refused one forever.
                poller.stop()
                lastTrajectory = poller.trajectory
                val stateNow = geckoStateName()
                val throwText = "variant ${variant.id} create threw " +
                    "(${t.javaClass.simpleName}: ${t.message}); engine state $stateNow"
                if (TorEngineRecovery.isTerminal(stateNow)) {
                    return deadEngineOutcome(
                        appContext, profileDir, chain, plan,
                        TorFailureStage.RUNTIME, throwText, poller.trajectory,
                        attempted = true,
                    )
                }
                val resume = TorEngineVariantMatrix.resumeIndexAfterCreateThrow(plan)
                if (resume != null) persistResume(appContext, resume)
                val forensics = ProfileForensics.inspect(profileDir)
                val trail = ladderTrail(
                    chain, plan, poller.trajectory, forensics,
                    "create refused (engine not terminal); failing this open" +
                        (resume?.let { "; next open resumes the search at variant ${it + 1}" }
                            ?: ""),
                )
                val detail = TorFailureDetail(
                    TorFailureStage.RUNTIME, "$throwText [$trail]",
                )
                writeEvidence(appContext, chain, plan, detail, poller.trajectory, forensics)
                lastFailure = detail
                return CreateOutcome.Failed(detail)
            }
            // F-07's surfacing, generalized: the shields dialog
            // reads this flag as "the separate -profile argument
            // was not in use" — under the matrix that is exactly
            // the V2 configuration, still worth surfacing, and
            // still only a claim about the argument (the dialog
            // copy's honest bound is unchanged).
            profileArgumentUsed = variant.usesSeparateProfile
            runtime = created
            val createMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - createStartNs)
            val prefsOutcome = applyProxyPrefs(
                torProxy,
                "runtime create ${createMs}ms; $attemptNote; mkdirs: $lastMkdirsOutcome; " +
                    "profile " +
                    if (variant.usesSeparateProfile) "separate" else "default (no -profile argument)",
                poller,
            )
            // applyProxyPrefs stops the poller the moment its
            // ready wait resolves; make the stop unconditional
            // (a start failure inside the lifecycle must not
            // strand the poller thread) and keep the snapshot.
            poller.stop()
            lastTrajectory = poller.trajectory
            // 1.3.4: reaching RUNNING is the matrix's win
            // condition — startup is the question it asks. The
            // winner is persisted the moment the ready wait's
            // verdict says RUNNING, whatever the batch then
            // answers: a prefs refusal on a running engine is a
            // different defect, and it must not send every later
            // open back through the search.
            if (prefsOutcome.readyStateName == "RUNNING") {
                persistWinner(appContext, variant)
            }
            if (!prefsOutcome.ok) {
                return prefsFailureOutcome(
                    appContext, profileDir, chain, plan, prefsOutcome, poller.trajectory,
                )
            }
            prefsApplied = true
            lastFailure = null
            honorPendingWipe(context, created)
            installExtensions(created)
            return CreateOutcome.Ready(created)
        }
    }

    /** 1.3.3's entry ladder, matrix-driven in 1.3.4. Returns
     *  null when the engine is not terminal (normal flow
     *  proceeds); otherwise the matrix's executed verdict —
     *  Recycle, or Failed with the evidence trail. Two shapes,
     *  two verdicts (see TorEngineVariantMatrix): a runtime
     *  exists but its engine died — the live configuration's
     *  death, an ATTEMPT verdict for the plan's current
     *  variant; no runtime — a corpse this chain attempted
     *  nothing in, an ENTRY verdict (clear it without
     *  consuming a variant). */
    private fun entryOutcome(
        appContext: Context,
        profileDir: File,
        chain: RecoveryChain,
        plan: AttemptPlan,
    ): CreateOutcome? {
        val entryState = geckoStateName()
        if (!TorEngineRecovery.isTerminal(entryState)) return null
        val hasRuntime = runtime != null
        val stage = if (hasRuntime) TorFailureStage.PREFS else TorFailureStage.RUNTIME
        val baseError = if (hasRuntime) {
            "Tor engine is $entryState at entry with a created runtime; " +
                "a launched GeckoThread can never restart in this process"
        } else {
            "Tor engine is $entryState at entry before any create in this chain " +
                "(corpse process); a launched GeckoThread can never restart in-process"
        }
        return deadEngineOutcome(
            appContext, profileDir, chain, plan, stage, baseError,
            trajectory = null,
            attempted = hasRuntime,
        )
    }

    /** 1.3.3: a prefs-stage failure, routed through the matrix
     *  when the lifecycle's ready wait ended in a TERMINAL state
     *  (readyTerminal): the engine died during startup, so this
     *  is a dead-engine verdict, not a plain PREFS failure.
     *  Every other prefs failure keeps the pre-1.3.3 behavior
     *  verbatim — stage PREFS, the lifecycle's error text, no
     *  recycle (a ready wait that timed out in a non-terminal
     *  state proves slowness, not death). */
    private fun prefsFailureOutcome(
        appContext: Context,
        profileDir: File,
        chain: RecoveryChain,
        plan: AttemptPlan,
        outcome: PrefsOutcome,
        trajectory: EngineTrajectory?,
    ): CreateOutcome {
        if (outcome.readyTerminal) {
            return deadEngineOutcome(
                appContext, profileDir, chain, plan,
                TorFailureStage.PREFS, outcome.error, trajectory,
                attempted = true,
            )
        }
        val detail = TorFailureDetail(TorFailureStage.PREFS, outcome.error)
        lastFailure = detail
        return CreateOutcome.Failed(detail)
    }

    /** Consults the matrix for a proven-dead engine and
     *  executes its verdict. [attempted] selects the verdict
     *  kind: true — the death is attributable to the plan's
     *  current variant (its create ran here, or the runtime it
     *  created died); false — an entry corpse, cleared without
     *  consuming a variant. Recycle -> [executeRecycle]; Fail ->
     *  the full evidence trail: forensics captured (no wipe on
     *  this path — the evidence IS the profile), the evidence
     *  file appended, and the detail carrying configuration +
     *  trajectory + forensics + chain. An ATTEMPT-verdict Fail
     *  also clears the persisted configuration: the plan died
     *  on its last variant, and what it remembered would only
     *  send the next open down the same dead path. An ENTRY
     *  Fail clears nothing — the configuration never ran. */
    private fun deadEngineOutcome(
        appContext: Context,
        profileDir: File,
        chain: RecoveryChain,
        plan: AttemptPlan,
        stage: TorFailureStage,
        baseError: String,
        trajectory: EngineTrajectory?,
        attempted: Boolean,
    ): CreateOutcome {
        val verdict = if (attempted) {
            TorEngineVariantMatrix.attemptTerminalVerdict(plan, chain)
        } else {
            TorEngineVariantMatrix.entryTerminalVerdict(plan, chain)
        }
        return when (verdict) {
            is VariantVerdict.Recycle -> executeRecycle(
                appContext, profileDir, chain, plan, stage, baseError, trajectory, verdict,
            )
            VariantVerdict.Fail -> {
                if (attempted) clearPersistedConfig(appContext)
                val forensics = ProfileForensics.inspect(profileDir)
                val trail = ladderTrail(
                    chain, plan, trajectory, forensics,
                    "no further attempt permitted in this open " +
                        "(recycles used ${chain.recyclesUsed} of " +
                        "${TorEngineVariantMatrix.MAX_CHAIN_RECYCLES}); failing with evidence",
                )
                val detail = TorFailureDetail(stage, "$baseError [$trail]")
                writeEvidence(appContext, chain, plan, detail, trajectory, forensics)
                lastFailure = detail
                CreateOutcome.Failed(detail)
            }
        }
    }

    /** Executes a matrix Recycle verdict. Order is
     *  load-bearing: profile forensics are captured BEFORE any
     *  wipe (the lock state is the evidence), the wipe (only
     *  when the verdict orders it — the dying variant used the
     *  separate profile; a corpse clearing and V2 attempts
     *  never wipe) deletes the dead engine's profile while the
     *  engine is dead and cannot hold it open, the evidence
     *  file is appended, and this object's statics are cleared
     *  so no stale runtime/prefs/proxy survives in any code
     *  path that does not die with the process. Returns the
     *  Recycle outcome carrying the verdict's next plan;
     *  TorActivity performs the actual relaunch + process
     *  kill. */
    private fun executeRecycle(
        appContext: Context,
        profileDir: File,
        chain: RecoveryChain,
        plan: AttemptPlan,
        stage: TorFailureStage,
        baseError: String,
        trajectory: EngineTrajectory?,
        verdict: VariantVerdict.Recycle,
    ): CreateOutcome.Recycle {
        val forensics = ProfileForensics.inspect(profileDir)
        if (verdict.wipeProfile) {
            runCatching { profileDir.deleteRecursively() }
        }
        val action = if (verdict.corpseClearing) {
            "clearing the corpse :tor process (no variant attempted in it); " +
                "recycling (recycle ${chain.recyclesUsed + 1} of " +
                "${TorEngineVariantMatrix.MAX_CHAIN_RECYCLES}) to run " +
                "${verdict.nextPlan.current.id}"
        } else {
            "variant ${plan.current.id} died terminally; recycling the :tor process " +
                "(recycle ${chain.recyclesUsed + 1} of " +
                "${TorEngineVariantMatrix.MAX_CHAIN_RECYCLES}; profile wiped: " +
                "${verdict.wipeProfile}) to run ${verdict.nextPlan.current.id} " +
                "(attempt ${verdict.nextPlan.index + 1} of ${verdict.nextPlan.variants.size})"
        }
        val trail = ladderTrail(chain, plan, trajectory, forensics, action)
        val detail = TorFailureDetail(stage, "$baseError [$trail]")
        writeEvidence(appContext, chain, plan, detail, trajectory, forensics)
        runtime = null
        prefsApplied = false
        proxy = null
        lastFailure = detail
        Log.w(TAG, "Tor engine recovery recycle: ${detail.describe()}")
        return CreateOutcome.Recycle(detail, verdict.wipeProfile, verdict.nextPlan)
    }

    /** The trail ridden inside every terminal failure /
     *  recycle detail: the attempt's configuration, chain,
     *  trajectory (with the died-from state when known),
     *  forensics line, and the action taken — so the failure
     *  card alone reconstructs every process's attempt in the
     *  chain. */
    private fun ladderTrail(
        chain: RecoveryChain,
        plan: AttemptPlan,
        trajectory: EngineTrajectory?,
        forensics: ProfileForensics.Report,
        action: String,
    ): String {
        val trajectoryText = trajectory?.format()?.takeIf { it.isNotEmpty() } ?: "not recorded"
        val diedFrom = trajectory?.diedFromState()?.let { "; died from $it" } ?: ""
        return "configuration: $attemptNote; mkdirs: $lastMkdirsOutcome; " +
            "recovery chain ${chain.chainId}; recycles used ${chain.recyclesUsed} of " +
            "${TorEngineVariantMatrix.MAX_CHAIN_RECYCLES}; trajectory $trajectoryText$diedFrom; " +
            "forensics: ${forensics.format()}; action: $action"
    }

    /** Appends one attempt's terminal evidence to the evidence
     *  file (filesDir/tor-engine-evidence.txt): timestamp,
     *  configuration, chain, trajectory, forensics, detail —
     *  plain text, so a future diagnosis does not depend on
     *  reproducing the failure card. 1.3.4 appends (1.3.3
     *  overwrote): a matrix chain spans up to four processes,
     *  and every process's section must survive the recycles
     *  between them. runCatching throughout: evidence must
     *  never become a second failure. */
    private fun writeEvidence(
        appContext: Context,
        chain: RecoveryChain,
        plan: AttemptPlan,
        detail: TorFailureDetail,
        trajectory: EngineTrajectory?,
        forensics: ProfileForensics.Report,
    ) {
        runCatching {
            val text = buildString {
                appendLine("=== Ogre Browser Tor engine evidence (1.3.4) ===")
                appendLine("timestampMs=${System.currentTimeMillis()}")
                appendLine(
                    "chain=${chain.chainId} recyclesUsed=${chain.recyclesUsed} " +
                        "maxRecycles=${TorEngineVariantMatrix.MAX_CHAIN_RECYCLES}",
                )
                appendLine(
                    "variant=${plan.current.id} attempt=${plan.index + 1} of " +
                        "${plan.variants.size} fromWinner=${plan.fromWinner} " +
                        "corpseCleared=${plan.corpseCleared}",
                )
                appendLine("mkdirs=$lastMkdirsOutcome")
                appendLine("failure=${detail.describe()}")
                appendLine(
                    "trajectory=${trajectory?.format()?.takeIf { it.isNotEmpty() } ?: "not recorded"}",
                )
                trajectory?.diedFromState()?.let { appendLine("diedFrom=$it") }
                appendLine("forensics=${forensics.format()}")
            }
            File(appContext.filesDir, EVIDENCE_FILE_NAME).appendText(text)
        }
    }

    /** A running trajectory poller (1.3.3): a daemon thread
     *  sampling the engine state every [TRAJECTORY_POLL_MS] into
     *  an [EngineTrajectory]. [stop] is idempotent and takes one
     *  final sample, so the state the wait ended in is always
     *  the trajectory's last entry. */
    private class TrajectoryPoller(val trajectory: EngineTrajectory) {
        @Volatile
        private var running = true

        private val thread = Thread(
            {
                while (running) {
                    trajectory.pollOnce()
                    runCatching { Thread.sleep(TorRuntime.TRAJECTORY_POLL_MS) }
                }
            },
            "tor-engine-trajectory",
        ).apply { isDaemon = true }

        fun start(): TrajectoryPoller {
            runCatching { thread.start() }
            return this
        }

        fun stop() {
            if (!running) return
            running = false
            runCatching { trajectory.pollOnce() }
        }
    }

    private fun startTrajectoryPoller(): TrajectoryPoller =
        TrajectoryPoller(
            EngineTrajectory(
                stateName = { geckoStateName() },
                nowMs = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
            ),
        ).start()

    /** The prefs batch outcome WITH its evidence (1.1.1): which
     *  prefs the engine refused, or that the batch timed out, or
     *  the throwable it completed with — never a bare false.
     *  1.3.2: the error also carries the lifecycle's sub-stage
     *  timings and the caller's setup note, so the failure card
     *  is a timeline, not a single number. 1.3.3: the lifecycle's
     *  ready verdict rides along ([readyStateName] /
     *  [readyTerminal]) so a ready wait that ended in a terminal
     *  state reaches the recovery ladder instead of collapsing
     *  into a plain PREFS failure. */
    private data class PrefsOutcome(
        val ok: Boolean,
        val error: String,
        val readyStateName: String = "",
        val readyTerminal: Boolean = false,
    )

    /** Runs the prefs batch through PrefsBatchLifecycle
     *  (1.3.2): engine-ready wait, then the idempotent batch
     *  with bounded retries on timeout only. [setupNote] is
     *  the caller's own timing/profile evidence (create
     *  duration + profile branch, or the retry-path note); it
     *  rides the failure detail and the success log line.
     *  [poller] (1.3.3, fresh-create path only) is stopped the
     *  moment the ready wait resolves — the trajectory's job is
     *  the startup states, and its last entry is the state the
     *  wait ended in. */
    private fun applyProxyPrefs(
        torProxy: TorProxy,
        setupNote: String,
        poller: TrajectoryPoller? = null,
    ): PrefsOutcome {
        val lifecycle = PrefsBatchLifecycle(
            awaitReady = { timeoutMs ->
                val outcome = awaitGeckoReady(timeoutMs)
                poller?.stop()
                outcome
            },
            startAttempt = { startBatchAttempt(torProxy) },
            sleepMs = { ms -> Thread.sleep(ms) },
        )
        val result = lifecycle.run()
        return if (result.ok) {
            Log.i(TAG, "Tor prefs batch applied [${result.summary}; $setupNote]")
            PrefsOutcome(true, "", result.readyStateName, result.readyTerminal)
        } else {
            PrefsOutcome(
                false,
                "${result.error} [${result.summary}; $setupNote]",
                result.readyStateName,
                result.readyTerminal,
            )
        }
    }

    /** The raw engine answer to one batch, before timing is
     *  attached: the consumers below record WHAT the engine
     *  said; the attempt's awaiter measures how long it took
     *  and maps it to a BatchAnswer. */
    private sealed interface RawBatchAnswer {
        data object Applied : RawBatchAnswer
        data class Refused(val error: String) : RawBatchAnswer
        data class Failed(val error: String) : RawBatchAnswer
    }

    /** Starts ONE prefs batch and returns its attempt handle.
     *
     *  1.2.2 discipline, unchanged: the batch START (the
     *  controller call + registering the result consumers)
     *  runs on the main thread via startOnMainThread — the
     *  controller asserts a Handler thread and this code runs
     *  on TorActivity's Handler-less executor; in 1.2.1 the
     *  direct start threw IllegalThreadStateException ("Must
     *  be ran on a thread with a Handler!") and landed in the
     *  start capture below as "could not start" — that capture
     *  is kept verbatim: a start exception still becomes a
     *  Failed answer with the real class + message. The
     *  consumers run on the main thread (the result's
     *  dispatcher binds at construction, now on main) and
     *  count the latch down; the AWAIT happens in the returned
     *  attempt, on the executor, so nothing about the ordering
     *  changes: createBlocking still returns only after an
     *  attempt has answered Applied, and get() still gates on
     *  prefsApplied. A timed-out attempt's late answer lands
     *  in THIS attempt's latch/outcome only — abandoned, it
     *  can never complete a later attempt. */
    private fun startBatchAttempt(torProxy: TorProxy): BatchAttempt {
        val latch = CountDownLatch(1)
        val raw = AtomicReference<RawBatchAnswer?>(null)
        val startFailure = runCatching {
            startOnMainThread {
                GeckoPreferenceController.setGeckoPrefs(proxyPrefs(torProxy)).accept(
                    { map ->
                        // Map<String, Boolean>: per-pref success flags.
                        raw.set(
                            if (map != null && map.values.all { it }) {
                                RawBatchAnswer.Applied
                            } else {
                                val refused = map?.filterValues { !it }?.keys
                                    ?.joinToString(", ") ?: "null result map"
                                RawBatchAnswer.Refused("prefs refused by engine: $refused")
                            },
                        )
                        latch.countDown()
                    },
                    { throwable ->
                        raw.set(
                            RawBatchAnswer.Failed(
                                "prefs batch failed: ${throwable?.javaClass?.simpleName}: ${throwable?.message}",
                            ),
                        )
                        latch.countDown()
                    },
                )
            }
        }.exceptionOrNull()
        if (startFailure != null) {
            val error = "prefs batch could not start: " +
                "${startFailure.javaClass.simpleName}: ${startFailure.message}"
            return BatchAttempt { BatchAnswer.Failed(0L, error) }
        }
        return BatchAttempt { timeoutMs ->
            val awaitStartNs = System.nanoTime()
            val finished = runCatching {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - awaitStartNs)
            if (!finished) {
                BatchAnswer.TimedOut(elapsedMs)
            } else {
                when (val answer = raw.get()) {
                    RawBatchAnswer.Applied -> BatchAnswer.Applied(elapsedMs)
                    is RawBatchAnswer.Refused -> BatchAnswer.Refused(elapsedMs, answer.error)
                    is RawBatchAnswer.Failed -> BatchAnswer.Failed(elapsedMs, answer.error)
                    null -> BatchAnswer.Failed(elapsedMs, "prefs batch finished without an outcome")
                }
            }
        }
    }

    /** The ready seam for PrefsBatchLifecycle: waits (on this
     *  executor thread — never the main thread) until
     *  GeckoThread is RUNNING, the only state in which the
     *  global dispatcher's NativeQueue will carry the batch
     *  (bytecode: the queue's ready state is RUNNING). Exact
     *  state checks only: the terminal states (EXITING,
     *  EXITED, CORRUPT_APK) rank ABOVE RUNNING in the state
     *  order, so an at-least check could mistake a dead engine
     *  for a ready one — those fail the wait fast, with the
     *  state named. RESTARTING is transient: the wait rides
     *  it out. Poll interval 100 ms against a volatile static
     *  — cheap, and one less async result lifecycle to reason
     *  about than the engine's own state-result API. */
    private fun awaitGeckoReady(timeoutMs: Long): ReadyOutcome {
        val startNs = System.nanoTime()
        val deadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            if (GeckoThread.isState(GeckoThread.State.RUNNING)) {
                return ReadyOutcome(
                    true,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs),
                    "RUNNING",
                )
            }
            if (GeckoThread.isState(GeckoThread.State.EXITING) ||
                GeckoThread.isState(GeckoThread.State.EXITED) ||
                GeckoThread.isState(GeckoThread.State.CORRUPT_APK)
            ) {
                return ReadyOutcome(
                    false,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs),
                    geckoStateName(),
                )
            }
            if (System.nanoTime() >= deadlineNs) {
                return ReadyOutcome(
                    false,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs),
                    geckoStateName(),
                )
            }
            Thread.sleep(READY_POLL_MS)
        }
    }

    /** Names the engine's current startup state for the
     *  failure detail: exact-match over the state enum, so a
     *  screenshot that ever shows this stage again says WHERE
     *  startup stopped (LIBS_READY = still loading the engine;
     *  PROFILE_READY = profile open, startup incomplete;
     *  EXITED/CORRUPT_APK = the engine died). */
    private fun geckoStateName(): String =
        GeckoThread.State.values().firstOrNull { GeckoThread.isState(it) }?.name ?: "UNKNOWN"

    fun get(): GeckoRuntime? = if (prefsApplied) runtime else null

    fun clearContext(contextId: String) {
        runtime?.storageController?.clearDataForSessionContext(contextId)
    }
}
