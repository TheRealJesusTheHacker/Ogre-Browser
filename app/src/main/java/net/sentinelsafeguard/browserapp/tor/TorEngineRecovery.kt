package net.sentinelsafeguard.browserapp.tor

import java.io.File
import java.nio.file.Files

// ---------------------------------------------------------------------------
// The Tor engine recovery ladder (1.3.3) — pure, Android-free,
// unit-pinned in TorEngineRecoveryTest. TorRuntime wires the
// Android/GeckoView seams into it; everything about WHEN a dead
// engine may be recovered, and how, lives here where a JVM test
// can hold it.
//
// WHY THIS EXISTS — the 1.3.2 device retest (owner screenshot,
// 2026-11-18, round 2): "Tor engine did not finish starting
// within 45s (stuck at EXITED); prefs batch never sent [ready
// wait 0ms (state EXITED); profile separate]". The 1.3.2 ready
// wait did its job — it named the dead engine instantly — but
// 1.3.2 had no recovery: the :tor process is cached by Android,
// TorActivity.onDestroy leaves the dead runtime/engine in it,
// and every re-entry took the prefs-retry branch against the
// same corpse and failed at 0 ms forever. Only a fresh process
// (or an app force-stop, which the owner should never have to
// do) could ever clear it.
//
// The mechanism, established from the shipped GeckoView 160
// bytecode (javap on the estate's AAR; treated as proven):
//   - GeckoThread.launch() only transitions INITIAL -> LAUNCHED
//     (checkAndSetState); GeckoThread.init/initInternal is
//     one-shot (mInitialized). GeckoRuntime.init returns false
//     when init or launch returns false, and GeckoRuntime.create
//     then THROWS IllegalStateException.
//   - CONSEQUENCE: after the first launch in a process, no
//     second GeckoRuntime can ever be created in that process;
//     once GeckoThread is EXITED the engine can never restart
//     in-process. An in-process retry with a fresh profile is
//     therefore IMPOSSIBLE — fresh profile and process recycle
//     are ONE rung of the ladder, not two.
//   - GeckoThread.run() sets State.EXITED only AFTER
//     GeckoLoader.nativeRun RETURNS (no exception path sets
//     EXITED) — so an observed EXITED means the native main loop
//     exited during startup while the process survived (not a
//     hard native crash, not a Java crash).
//   - The persisted profile filesDir/gecko-profile-tor (carried
//     across every attempt since 1.2.x, including processes
//     killed mid-startup) is the prime suspect for the first
//     exit; it cannot be inspected off-device, so the ladder
//     captures profile-lock forensics BEFORE any wipe.
//
// THE LADDER, in order:
//   1. Terminal engine state (EXITED / EXITING / CORRUPT_APK),
//      seen either at createBlocking entry or as the ready
//      wait's outcome: the engine is PROVEN dead and can never
//      restart in this process. If the chain still has its
//      recycle budget, recover: capture forensics, wipe the
//      separate Tor profile (only when that branch was in use —
//      the shared-fallback profile belongs to the main runtime
//      too and is NEVER wiped), clear TorRuntime's statics, and
//      have TorActivity relaunch itself in a fresh :tor process.
//      Budget spent: fail with the full evidence trail.
//   2. Ready wait timed out in a NON-terminal state (e.g.
//      LIBS_READY): the engine is slow, not proven dead. NO
//      recycle — killing a healthy-but-slow engine's process
//      would only restart the same slow startup. Fail with
//      evidence.
//   3. Runtime exists, engine alive, prefs unapplied: the
//      1.3.2 prefs-retry-in-process path, verbatim.
//   4. No runtime, engine not terminal: proceed with create.
//
// The budget is deliberately ONE recycle per chain: a second
// terminal death in the recycled process means the profile wipe
// and the fresh process did not cure it, and looping process
// restarts would trap the owner in a relaunch cycle. One
// recycle, then an honest failure card carrying every piece of
// evidence both processes produced.
// ---------------------------------------------------------------------------

/** One recovery chain: an id shared by every TorActivity
 *  instance (and :tor process) that belongs to one logical Tor
 *  open, plus how many process recycles the chain has already
 *  spent. The chain rides the relaunch intent extras, so the
 *  budget survives the process death it exists to bound. */
data class RecoveryChain(
    val chainId: String,
    val recyclesUsed: Int,
) {
    /** This chain after one more recycle has been spent. */
    fun withRecycleSpent(): RecoveryChain = copy(recyclesUsed = recyclesUsed + 1)
}

/** What a prefs/create stage reported back to the ladder about
 *  how the engine ended up, in the ladder's own terms. */
sealed interface CreateOutcomeSignal {
    /** No create/ready stage has run yet (entry decision). */
    data object None : CreateOutcomeSignal

    /** A stage ended with the engine in a terminal state —
     *  proven dead, never restartable in this process. */
    data class Terminal(val stateName: String) : CreateOutcomeSignal

    /** The ready wait timed out with the engine in a
     *  NON-terminal state — slow, not proven dead. */
    data class NonTerminalTimeout(val stateName: String) : CreateOutcomeSignal
}

/** The ladder's verdict. TorRuntime executes it; it never
 *  second-guesses it. */
sealed interface RecoveryDecision {
    /** No recovery needed: proceed with runtime creation. */
    data object ProceedCreate : RecoveryDecision

    /** Runtime exists and its engine is alive: retry the prefs
     *  batch in this process (the 1.3.2 path). */
    data object RetryPrefsInProcess : RecoveryDecision

    /** The engine is proven dead: recover by process recycle.
     *  [wipeProfile] is true only when the separate Tor profile
     *  was the branch in use; it is NEVER true on the
     *  shared-fallback branch. */
    data class RecoverWithRecycle(val wipeProfile: Boolean) : RecoveryDecision

    /** No recovery is permitted or would help: fail, carrying
     *  the evidence trail. */
    data object FailWithEvidence : RecoveryDecision
}

object TorEngineRecovery {
    /** Recycles one chain may spend. Pinned at 1: one fresh
     *  process + fresh profile gets its chance; a second death
     *  is a failure to report, not a loop to ride. */
    const val MAX_RECYCLES = 1

    /** GeckoThread states from which the engine can never
     *  reach RUNNING in this process. Names as strings: this
     *  layer is Android/GeckoView-free, and the names are the
     *  enum names TorRuntime reads off GeckoThread. */
    val TERMINAL_STATES: Set<String> = setOf("EXITED", "EXITING", "CORRUPT_APK")

    fun isTerminal(stateName: String?): Boolean = stateName != null && stateName in TERMINAL_STATES

    fun canRecycle(chain: RecoveryChain): Boolean = chain.recyclesUsed < MAX_RECYCLES

    private fun recycleOrFail(separateProfileInUse: Boolean, chain: RecoveryChain): RecoveryDecision =
        if (canRecycle(chain)) {
            RecoveryDecision.RecoverWithRecycle(wipeProfile = separateProfileInUse)
        } else {
            RecoveryDecision.FailWithEvidence
        }

    /** The decision function. Inputs:
     *   [entryStateName] the engine state observed at entry
     *     (null/unknown reads as non-terminal);
     *   [hasRuntime] a runtime object already exists in this
     *     process;
     *   [prefsApplied] that runtime's prefs batch has applied
     *     (a live, applied runtime is the caller's fast path —
     *     it reaches this function only when the engine turned
     *     terminal, which is checked first);
     *   [separateProfileInUse] the separate Tor profile was the
     *     branch in use (false = shared fallback: never wipe);
     *   [chain] the chain's remaining recycle budget;
     *   [createOutcome] what a create/ready stage just reported
     *     ([CreateOutcomeSignal.None] for a pure entry decision).
     *
     *  Rule order is load-bearing: a terminal signal — from the
     *  create outcome or from the entry state — outranks every
     *  other consideration, because no other path can succeed
     *  against a dead thread; a non-terminal ready timeout
     *  outranks the in-process retry, because the stage that
     *  produced it has already had its full wait. */
    fun decide(
        entryStateName: String?,
        hasRuntime: Boolean,
        prefsApplied: Boolean,
        separateProfileInUse: Boolean,
        chain: RecoveryChain,
        createOutcome: CreateOutcomeSignal = CreateOutcomeSignal.None,
    ): RecoveryDecision {
        when (createOutcome) {
            is CreateOutcomeSignal.Terminal ->
                return recycleOrFail(separateProfileInUse, chain)
            is CreateOutcomeSignal.NonTerminalTimeout ->
                return RecoveryDecision.FailWithEvidence
            CreateOutcomeSignal.None -> Unit
        }
        if (isTerminal(entryStateName)) {
            return recycleOrFail(separateProfileInUse, chain)
        }
        if (hasRuntime && !prefsApplied) {
            return RecoveryDecision.RetryPrefsInProcess
        }
        return RecoveryDecision.ProceedCreate
    }
}

// ---------------------------------------------------------------------------
// The Tor engine STARTUP-CONFIGURATION MATRIX (1.3.4) — pure,
// Android-free, unit-pinned in TorEngineVariantMatrixTest.
// TorRuntime executes it; TorActivity carries its state across
// the process recycles it spends.
//
// WHY THIS EXISTS — the 1.3.3 device retest (round 3, owner
// screenshot 2026-11-18 08:43 CT): the 1.3.3 ladder executed
// FULLY — forensics, profile wipe, one recycle, re-entry — and
// BOTH processes died at the IDENTICAL point: trajectory
// INITIAL>LAUNCHED>MOZGLUE_READY>LIBS_READY>EXITED, ~128 ms
// total, EXITED ~50 ms after LIBS_READY, runtime create 28 ms,
// and the profile forensics reported the profile ABSENT (no
// directory) in BOTH runs. That evidence exonerates profile
// CORRUPTION — there is no profile — and convicts the startup
// configuration itself: the death is deterministic, in the
// native startup path immediately after library load, before
// any profile content exists.
//
// The lead suspect, verified as far as off-device evidence
// reaches: NOTHING in the stack ever creates the profile
// directory. The app only references filesDir/gecko-profile-tor
// (grep: no mkdirs on any create path, in any release), and the
// shipped GeckoView 160 bytecode (javap on the estate's AAR,
// round 3) proves the Java layer does nothing with the
// "-profile" argument either: the string appears in NO class
// in classes.jar; GeckoThread.initInternal merely stores the
// InitInfo; getMainProcessArgs() forwards the settings
// arguments verbatim into GeckoLoader.nativeRun. The first
// consumer of the -profile pair is native (XRE_main profile
// selection/lock) — exactly the LIBS_READY -> PROFILE_READY
// segment where the device trajectory dies (PROFILE_READY is
// never reached). If native profile init requires the
// directory to exist (or cannot create it on Android), the
// -profile argument has pointed at a directory that has never
// existed on the device, in every release — which also fits
// the multi-release history of Tor never once being confirmed
// working anywhere.
//
// THE MATRIX: because one process gets exactly ONE create
// (one-shot GeckoThread), the variants cannot be tried inside
// one process — they are tried across the ladder's process
// recycles inside a single Tor open, one variant per process,
// each with the full trajectory treatment, every outcome in
// the evidence. First open with no proven configuration runs
// the search order V1, V2, V3. A variant WINS by reaching
// RUNNING (the ready wait's verdict — startup is the question
// the matrix asks; the prefs batch then runs exactly as
// 1.3.2/1.3.3 built it). The winner is persisted (app-version-
// gated) and every later open runs the winner under the
// original 1.3.3 ladder shape: plan [winner, winner] — first
// attempt as-is, one post-wipe recycle retry — which is the
// ladder generalized, not replaced: the 1.3.3 MAX_RECYCLES = 1
// was the single-configuration case of this plan.
//
// BUDGETS (no loops, ever): a chain spends at most
// MAX_CHAIN_RECYCLES = 3 recycles: up to 2 variant advances in
// search mode, plus at most 1 corpse-clearing recycle (a chain
// that enters a cached :tor process whose engine is already
// terminal — the 1.3.2 trap — clears it WITHOUT consuming a
// variant: no variant was attempted in that process). A second
// corpse sighting in the same chain fails: the recycle kills
// the process, so a relaunched instance is a fresh process by
// construction, and a fresh process cannot be a corpse unless
// something outside this model is wrong — that is evidence to
// report, not a loop to ride.
//
// CREATE THROWS: a variant attempt is EXACTLY one create with
// exactly its configuration — the pre-1.3.4 silent in-process
// fallback (-profile throws -> retry without) is REMOVED on
// this path, because it would corrupt the experiment (a V1
// process silently becoming V2 could even "win" and persist a
// false winner). A create that throws with the engine in a
// NON-terminal state is that variant's outcome for this open:
// the open fails with the throw in evidence, and in search
// mode the resume point is persisted so the NEXT open starts
// at the next variant instead of re-running the refused one
// forever. (In winner mode a throw simply fails the open; the
// winner stands until a terminal death clears it.)
//
// TERMINAL EXHAUSTION CLEARS: when a plan dies terminally on
// its last variant, the persisted configuration is cleared —
// a search restarts from V1 on the next open (the environment
// may have changed; the full evidence trail exists either way)
// and a cleared winner re-enters search. An ENTRY (corpse)
// failure clears nothing: the configuration never got to run.
// ---------------------------------------------------------------------------

/** One startup configuration the matrix can try. A variant is
 *  a complete, self-describing create recipe; TorRuntime
 *  executes exactly the recipe, never a blend. */
enum class EngineVariant(
    val id: String,
    /** Create with the separate -profile argument (the Tor
     *  profile directory). False = no arguments at all, the
     *  main process's exact create shape. */
    val usesSeparateProfile: Boolean,
    /** The app creates the profile directory (mkdirs)
     *  immediately before create. Only meaningful with
     *  [usesSeparateProfile]. */
    val ensuresProfileDir: Boolean,
    /** Create with a bare GeckoRuntimeSettings.Builder
     *  (defaults + the -profile argument) instead of the
     *  shared posture builder. */
    val minimalSettings: Boolean,
) {
    /** V1 — the lead hypothesis: 1.3.3's configuration PLUS
     *  the profile directory actually created first. */
    MKDIRS_PROFILE("V1-mkdirs-profile", true, true, false),

    /** V2 — no -profile argument in the :tor process (default
     *  profile resolution, the main process's create shape):
     *  separates "the profile argument" from "the second
     *  process" as the fatal variable. */
    NO_PROFILE_ARG("V2-no-profile-arg", false, false, false),

    /** V3 — V1 plus minimal runtime settings: separates the
     *  shared settings CONTENT from the profile argument. */
    MINIMAL_SETTINGS("V3-minimal-settings", true, true, true),
    ;

    companion object {
        fun fromId(id: String?): EngineVariant? =
            values().firstOrNull { it.id == id }
    }
}

/** The ordered attempts one Tor open will make, and where in
 *  that order this process stands. Rides the recycle relaunch
 *  extras (ids are the stable encoding), so the plan survives
 *  the process deaths it exists to spend. [fromWinner] marks
 *  the [winner, winner] ladder plan (attempt, one post-wipe
 *  retry) as distinct from a search plan. [corpseCleared]
 *  records that this chain has already spent its one
 *  corpse-clearing recycle. */
data class AttemptPlan(
    val variants: List<EngineVariant>,
    val index: Int,
    val fromWinner: Boolean,
    val corpseCleared: Boolean = false,
) {
    val current: EngineVariant get() = variants[index]
    val isLast: Boolean get() = index >= variants.lastIndex

    fun advanced(): AttemptPlan = copy(index = index + 1)
    fun withCorpseCleared(): AttemptPlan = copy(corpseCleared = true)

    /** Stable intent-extra encoding of the variant order. */
    fun encodeIds(): String = variants.joinToString(",") { it.id }

    companion object {
        /** Rebuilds a plan from relaunch extras. ANY defect —
         *  missing/unknown ids, empty order, index out of
         *  range — returns null, and the caller falls back to
         *  a fresh plan from the persisted configuration: a
         *  garbled plan must never wedge Tor shut. */
        fun restore(
            idsCsv: String?,
            index: Int,
            fromWinner: Boolean,
            corpseCleared: Boolean,
        ): AttemptPlan? {
            val ids = idsCsv?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: return null
            if (ids.isEmpty()) return null
            val variants = ids.map { EngineVariant.fromId(it) ?: return null }
            if (index !in variants.indices) return null
            return AttemptPlan(variants, index, fromWinner, corpseCleared)
        }
    }
}

/** The matrix's verdict on a terminal engine sighting.
 *  [Recycle.nextPlan] is the plan the relaunched process must
 *  run; TorActivity carries it verbatim. */
sealed interface VariantVerdict {
    data class Recycle(
        val nextPlan: AttemptPlan,
        /** Wipe the separate Tor profile in the dying process
         *  (forensics first, as the ladder always did). True
         *  only when the DYING variant used the separate
         *  profile; never on a corpse clearing (nothing was
         *  attempted in that process) and never for V2. */
        val wipeProfile: Boolean,
        /** This recycle clears a corpse process; no variant
         *  was attempted in it and none is consumed. */
        val corpseClearing: Boolean,
    ) : VariantVerdict

    /** No further attempt is permitted in this open: fail
     *  with the full evidence trail. */
    data object Fail : VariantVerdict
}

/** What the app remembers between opens about the startup
 *  configuration, persisted in filesDir/tor-engine-config.txt
 *  and gated on the app version that wrote it: a winner proven
 *  under one build is not assumed under another (the next
 *  build's first open re-proves it, which for a working V1 is
 *  just the normal path). [resumeIndex] is the search-mode
 *  resume point left by a create-throw failure. */
data class PersistedEngineConfig(
    val winner: EngineVariant?,
    val resumeIndex: Int,
) {
    companion object {
        val EMPTY = PersistedEngineConfig(winner = null, resumeIndex = 0)

        /** Parses the persisted text. Version mismatch,
         *  unknown variant id, or any garble reads as EMPTY —
         *  a corrupt memory must restart the search, never
         *  wedge Tor shut. Never throws. */
        fun parse(text: String?, currentAppVersion: String): PersistedEngineConfig {
            if (text.isNullOrBlank()) return EMPTY
            return runCatching {
                val fields = text.lineSequence()
                    .mapNotNull { line ->
                        val eq = line.indexOf('=')
                        if (eq <= 0) null
                        else line.substring(0, eq).trim() to line.substring(eq + 1).trim()
                    }
                    .toMap()
                if (fields["app"] != currentAppVersion) return EMPTY
                val winner = EngineVariant.fromId(fields["winner"])
                val resume = fields["resume"]?.toIntOrNull()
                    ?.coerceIn(0, TorEngineVariantMatrix.CANONICAL_ORDER.lastIndex)
                    ?: 0
                PersistedEngineConfig(winner, if (winner != null) 0 else resume)
            }.getOrDefault(EMPTY)
        }

        fun encodeWinner(winner: EngineVariant, appVersion: String): String =
            "app=$appVersion\nwinner=${winner.id}\n"

        fun encodeResume(resumeIndex: Int, appVersion: String): String =
            "app=$appVersion\nresume=$resumeIndex\n"
    }
}

object TorEngineVariantMatrix {
    /** Absolute recycle cap for one chain (one Tor open):
     *  up to 2 variant advances + at most 1 corpse clearing.
     *  Pinned: raising this is a deliberate act, because every
     *  recycle is a process the owner watches close and
     *  reopen. */
    const val MAX_CHAIN_RECYCLES = 3

    /** The search order. V1 first (the lead hypothesis), then
     *  the two variable-separating controls. */
    val CANONICAL_ORDER: List<EngineVariant> = listOf(
        EngineVariant.MKDIRS_PROFILE,
        EngineVariant.NO_PROFILE_ARG,
        EngineVariant.MINIMAL_SETTINGS,
    )

    /** The plan for a fresh Tor open, from the persisted
     *  configuration: a proven winner runs the ladder shape
     *  [winner, winner]; otherwise the search runs the
     *  canonical order starting at the resume point. */
    fun planFor(config: PersistedEngineConfig): AttemptPlan {
        val winner = config.winner
        return if (winner != null) {
            AttemptPlan(listOf(winner, winner), index = 0, fromWinner = true)
        } else {
            AttemptPlan(
                CANONICAL_ORDER,
                index = config.resumeIndex.coerceIn(0, CANONICAL_ORDER.lastIndex),
                fromWinner = false,
            )
        }
    }

    /** Terminal engine state at createBlocking ENTRY, with NO
     *  runtime in this process: a corpse — this chain has
     *  attempted nothing here (a previous chain's death, or a
     *  previous attempt's unrecycled corpse). Clearing it does
     *  not consume the plan's current variant. One clearing
     *  per chain; a second corpse fails (a relaunched process
     *  is fresh by construction — a corpse there is outside
     *  this model and is evidence, not a loop). */
    fun entryTerminalVerdict(plan: AttemptPlan, chain: RecoveryChain): VariantVerdict {
        if (plan.corpseCleared) return VariantVerdict.Fail
        if (chain.recyclesUsed >= MAX_CHAIN_RECYCLES) return VariantVerdict.Fail
        return VariantVerdict.Recycle(
            nextPlan = plan.withCorpseCleared(),
            wipeProfile = false,
            corpseClearing = true,
        )
    }

    /** Terminal engine death attributable to the plan's
     *  CURRENT variant (its create ran in this process, or the
     *  runtime it created died): advance to the next variant,
     *  or fail when the plan is exhausted. The wipe follows
     *  the ladder's rule — the dying variant's separate
     *  profile is wiped (forensics first); V2's attempts never
     *  wipe, and on the winner plan the advance IS the 1.3.3
     *  post-wipe retry. */
    fun attemptTerminalVerdict(plan: AttemptPlan, chain: RecoveryChain): VariantVerdict {
        if (plan.isLast) return VariantVerdict.Fail
        if (chain.recyclesUsed >= MAX_CHAIN_RECYCLES) return VariantVerdict.Fail
        return VariantVerdict.Recycle(
            nextPlan = plan.advanced(),
            wipeProfile = plan.current.usesSeparateProfile,
            corpseClearing = false,
        )
    }

    /** Where the NEXT open's search resumes after the current
     *  variant's create THREW with the engine non-terminal:
     *  the next variant's index — or null when there is
     *  nothing to persist (winner mode: the winner stands; a
     *  throw on the last variant: the search restarts whole
     *  next open). */
    fun resumeIndexAfterCreateThrow(plan: AttemptPlan): Int? {
        if (plan.fromWinner) return null
        if (plan.isLast) return null
        return plan.index + 1
    }
}

/** Pure recorder of an engine's state trajectory: polls an
 *  injected state-name source against an injected clock and
 *  records each CHANGE as (state, elapsedMs since construction).
 *  Duplicate polls of the same state record nothing. The point
 *  is the failure text: a trajectory ending
 *  "…>LIBS_READY@900ms>EXITED@1250ms" says the engine died FROM
 *  LIBS_READY — which startup stage killed it — where a bare
 *  "stuck at EXITED" says only where it was found. */
class EngineTrajectory(
    private val stateName: () -> String,
    private val nowMs: () -> Long,
) {
    data class Transition(val state: String, val elapsedMs: Long)

    private val startMs: Long = nowMs()
    private val transitions = mutableListOf<Transition>()

    /** Records the current state if it differs from the last
     *  recorded one. Returns the recorded transition, or null
     *  when the state was unchanged (or unreadable). Never
     *  throws: a state source that fails reads as no sample. */
    @Synchronized
    fun pollOnce(): Transition? {
        val state = runCatching { stateName() }.getOrNull() ?: return null
        if (transitions.lastOrNull()?.state == state) return null
        val transition = Transition(state, nowMs() - startMs)
        transitions += transition
        return transition
    }

    @Synchronized
    fun snapshot(): List<Transition> = transitions.toList()

    /** Renders e.g. "LAUNCHED@40ms>LIBS_READY@900ms>EXITED@1250ms".
     *  An empty trajectory renders as the empty string. */
    fun format(): String =
        snapshot().joinToString(">") { "${it.state}@${it.elapsedMs}ms" }

    /** The state recorded immediately before [terminalState]
     *  first appears — the state the engine died FROM — or null
     *  when the terminal state was never recorded or was the
     *  first state seen. */
    fun lastStateBefore(terminalState: String): String? {
        val states = snapshot()
        val index = states.indexOfFirst { it.state == terminalState }
        if (index <= 0) return null
        return states[index - 1].state
    }

    /** The state the engine died FROM for the first terminal
     *  state in the trajectory, per the ladder's terminal set. */
    fun diedFromState(): String? {
        val states = snapshot()
        val index = states.indexOfFirst { TorEngineRecovery.isTerminal(it.state) }
        if (index <= 0) return null
        return states[index - 1].state
    }
}

/** Pure forensics over a Gecko profile directory, captured
 *  BEFORE any wipe: the profile lock state is the prime
 *  suspect's fingerprint, and wiping first would destroy it.
 *  java.io/java.nio only; every read is guarded — inspect()
 *  NEVER throws, a half-readable profile still yields a line. */
object ProfileForensics {
    /** Cap on minidump entries listed, so a profile full of
     *  crash dumps cannot flood the failure detail. */
    const val MAX_MINIDUMP_ENTRIES = 8

    data class Report(
        val exists: Boolean,
        val topLevelEntryCount: Int,
        val parentLockExists: Boolean,
        val parentLockTarget: String?,
        val lockExists: Boolean,
        /** "name(sizeB)" entries, capped at [MAX_MINIDUMP_ENTRIES]. */
        val minidumpEntries: List<String>,
        val minidumpTotal: Int,
    ) {
        /** One compact line for the failure detail / evidence
         *  file. A missing directory renders a clean absent
         *  line, never an error. */
        fun format(): String {
            if (!exists) return "profile absent (no directory)"
            val parentLock = when {
                !parentLockExists -> ".parentlock absent"
                parentLockTarget != null -> ".parentlock -> $parentLockTarget"
                else -> ".parentlock present (no symlink target)"
            }
            val lock = if (lockExists) "lock present" else "lock absent"
            val dumps = when {
                minidumpTotal == 0 -> "minidumps none"
                minidumpEntries.size < minidumpTotal ->
                    "minidumps ${minidumpEntries.joinToString(",")} +${minidumpTotal - minidumpEntries.size} more"
                else -> "minidumps ${minidumpEntries.joinToString(",")}"
            }
            return "profile present; entries=$topLevelEntryCount; $parentLock; $lock; $dumps"
        }
    }

    fun inspect(profileDir: File?): Report {
        val absent = Report(
            exists = false,
            topLevelEntryCount = 0,
            parentLockExists = false,
            parentLockTarget = null,
            lockExists = false,
            minidumpEntries = emptyList(),
            minidumpTotal = 0,
        )
        return runCatching {
            if (profileDir == null || !profileDir.isDirectory) return absent
            val entries = profileDir.listFiles()?.toList().orEmpty()
            val parentLock = File(profileDir, ".parentlock")
            val parentLockExists = runCatching { parentLock.exists() || Files.isSymbolicLink(parentLock.toPath()) }
                .getOrDefault(false)
            val parentLockTarget = if (parentLockExists) {
                runCatching {
                    if (Files.isSymbolicLink(parentLock.toPath())) {
                        Files.readSymbolicLink(parentLock.toPath()).toString()
                    } else {
                        null
                    }
                }.getOrNull()
            } else {
                null
            }
            val lockExists = runCatching { File(profileDir, "lock").let { it.exists() || Files.isSymbolicLink(it.toPath()) } }
                .getOrDefault(false)
            val dumpFiles = runCatching {
                File(profileDir, "minidumps").listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
            }.getOrDefault(emptyList())
            Report(
                exists = true,
                topLevelEntryCount = entries.size,
                parentLockExists = parentLockExists,
                parentLockTarget = parentLockTarget,
                lockExists = lockExists,
                minidumpEntries = dumpFiles.take(MAX_MINIDUMP_ENTRIES).map { f ->
                    "${f.name}(${runCatching { f.length() }.getOrDefault(-1L)}B)"
                },
                minidumpTotal = dumpFiles.size,
            )
        }.getOrDefault(absent)
    }
}
