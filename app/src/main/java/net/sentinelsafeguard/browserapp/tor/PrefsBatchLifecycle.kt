package net.sentinelsafeguard.browserapp.tor

// ---------------------------------------------------------------------------
// The Tor proxy-prefs batch lifecycle (1.3.2) — pure, Android-free,
// unit-pinned in PrefsBatchLifecycleTest. TorRuntime wires the
// Android/GeckoView seams into it; everything about WHEN the batch
// may start, how long each stage may take, and what gets retried
// lives here where a JVM test can hold it.
//
// WHY THIS EXISTS — the 1.3.1 device incident (owner screenshot,
// 2026-11-18): "Failed stage: Tor routing setup — prefs batch did
// not answer within 15s". Fail-closed held; Tor was unusable.
//
// The mechanism, bytecode-verified against the shipped GeckoView
// 160 classes.jar (javap, 2026-11-18):
//   - GeckoPreferenceController's batch is ONE EventDispatcher
//     query ("GeckoView:Preferences:SetPref") on the process-
//     global dispatcher — a single dispatch for the whole batch,
//     so no individual pref can gate the answer separately.
//   - EventDispatcher.dispatch, when its NativeQueue is not
//     ready, parks the message via NativeQueue.queueUntilReady:
//     it is sent only when the queue becomes ready, and the
//     result it backs can NEVER complete before then — no
//     error, no refusal, just silence.
//   - That queue (GeckoThread's) is ready only when GeckoThread
//     reaches State.RUNNING (NativeQueue constructed with
//     ready-state RUNNING; states INITIAL -> LAUNCHED ->
//     MOZGLUE_READY -> LIBS_READY -> JNI_READY -> PROFILE_READY
//     -> RUNNING).
// The pre-1.3.2 code dispatched the batch the moment
// GeckoRuntime.create returned — create only LAUNCHES
// GeckoThread; it does not wait for RUNNING — and allowed the
// answer a single 15 s window. A cold second-Gecko startup on a
// mid-range device (post-update first Tor open, the main
// process's Gecko cold-starting at the same time) can exceed
// that window while being completely healthy: the batch was
// still parked in the queue when the latch gave up. The stage
// had no ready-wait and no retry, so a slow-but-healthy startup
// was reported as a hard failure. This stage had in fact never
// been observed to pass on any hardware: 1.2.0/1.2.1 died before
// dispatch (thread defects), 1.2.2 fixed the dispatch thread but
// its device retest was never recorded, and the one emulator run
// that might have observed the answer path (2026-11-15 R-2) was
// cut off before its drive asserts were observed. 1.3.1's
// retest was the answer path's first device execution.
//
// THE LIFECYCLE, in order:
//   1. READY WAIT — the batch is not started until the engine
//      reports RUNNING, bounded by READY_TIMEOUT_MS. A terminal
//      engine state (the seam reports not-ready with the state
//      named) fails here WITHOUT any attempt: the failure names
//      the state the engine is stuck in, so the next screenshot
//      is a diagnosis, not a shrug.
//   2. ATTEMPTS — the batch itself is idempotent (the same pref
//      values every time), so a TIMED-OUT attempt is retried,
//      up to MAX_ATTEMPTS, with backoff. An attempt the engine
//      actually ANSWERED — applied, refused, or failed — is a
//      definitive answer and is never retried: retrying a
//      refusal would only repeat it.
//   3. TIMING — every stage's real duration rides the result
//      summary, and TorRuntime puts that summary on the failure
//      detail, so a recurrence is diagnosable from the failure
//      card alone (ready wait, per-attempt waits, create time,
//      profile branch).
//
// ORDERING RAIL (unchanged, absolute): nothing here weakens the
// gate — TorRuntime still sets prefsApplied only on an Applied
// answer, and TorRuntime.get() still returns null until then.
// A late answer to a timed-out attempt lands in that attempt's
// own handle and is discarded; it can never complete a later
// attempt or flip the gate.
// ---------------------------------------------------------------------------

/** One engine answer to a started prefs batch. [elapsedMs] is
 *  how long the answer took (or how long the attempt waited
 *  before timing out), measured by the seam that produced it. */
sealed interface BatchAnswer {
    val elapsedMs: Long

    /** Every pref in the batch applied. */
    data class Applied(override val elapsedMs: Long) : BatchAnswer

    /** The engine answered and refused at least one pref. A
     *  definitive answer — never retried. */
    data class Refused(override val elapsedMs: Long, val error: String) : BatchAnswer

    /** The engine answered with a failure, or the batch could
     *  not be started at all. A definitive answer — never
     *  retried. */
    data class Failed(override val elapsedMs: Long, val error: String) : BatchAnswer

    /** No answer inside the attempt window. The ONLY retryable
     *  outcome: the batch may still be parked behind engine
     *  startup, and re-sending the same values is harmless. */
    data class TimedOut(override val elapsedMs: Long) : BatchAnswer
}

/** A started batch attempt. Starting is separate from awaiting
 *  so a timed-out attempt can be abandoned without touching the
 *  next one. Implementations must tolerate being abandoned:
 *  a late answer goes nowhere. */
fun interface BatchAttempt {
    fun awaitAnswer(timeoutMs: Long): BatchAnswer
}

/** The engine-ready seam's verdict: whether the engine reached
 *  its running state, how long the wait took, and the name of
 *  the state it was in when the wait ended (the running state's
 *  name on success; the stuck/terminal state's name on
 *  failure). */
data class ReadyOutcome(
    val ready: Boolean,
    val waitedMs: Long,
    val stateName: String,
)

class PrefsBatchLifecycle(
    private val awaitReady: (timeoutMs: Long) -> ReadyOutcome,
    private val startAttempt: () -> BatchAttempt,
    private val sleepMs: (Long) -> Unit,
    private val readyTimeoutMs: Long = READY_TIMEOUT_MS,
    private val attemptTimeoutMs: Long = ATTEMPT_TIMEOUT_MS,
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val backoffMs: List<Long> = BACKOFF_MS,
) {
    /** [summary] is the full sub-stage timing line; it is part
     *  of the failure text on failure and logged on success, so
     *  either way the run leaves its timings behind.
     *  [readyStateName] / [readyTerminal] (1.3.3) carry the ready
     *  wait's verdict in the recovery ladder's terms: the state
     *  the wait ended in, and whether that state is TERMINAL
     *  (TorEngineRecovery's set — the engine is proven dead and
     *  the ladder, not a plain PREFS failure, decides what
     *  happens next). A ready wait that timed out in a
     *  non-terminal state reports readyTerminal=false: slow is
     *  not dead, and the ladder must not recycle for it. */
    data class Result(
        val ok: Boolean,
        val error: String,
        val summary: String,
        val readyStateName: String = "",
        val readyTerminal: Boolean = false,
    )

    fun run(): Result {
        val readyOutcome = awaitReady(readyTimeoutMs)
        val readyNote =
            "engine ready wait ${readyOutcome.waitedMs}ms (state ${readyOutcome.stateName})"
        if (!readyOutcome.ready) {
            return Result(
                ok = false,
                error = "Tor engine did not finish starting within " +
                    "${readyTimeoutMs / 1000}s (stuck at ${readyOutcome.stateName}); " +
                    "the prefs batch was never sent",
                summary = readyNote,
                readyStateName = readyOutcome.stateName,
                readyTerminal = TorEngineRecovery.isTerminal(readyOutcome.stateName),
            )
        }
        val notes = mutableListOf(readyNote)
        for (attempt in 1..maxAttempts) {
            val answer = startAttempt().awaitAnswer(attemptTimeoutMs)
            notes += "attempt $attempt ${labelOf(answer)} in ${answer.elapsedMs}ms"
            val summary = notes.joinToString("; ")
            when (answer) {
                is BatchAnswer.Applied ->
                    return Result(true, "", summary, readyStateName = readyOutcome.stateName)
                is BatchAnswer.Refused ->
                    return Result(false, answer.error, summary, readyStateName = readyOutcome.stateName)
                is BatchAnswer.Failed ->
                    return Result(false, answer.error, summary, readyStateName = readyOutcome.stateName)
                is BatchAnswer.TimedOut -> {
                    if (attempt < maxAttempts) {
                        sleepMs(backoffMs.getOrElse(attempt - 1) { backoffMs.lastOrNull() ?: 0L })
                    }
                }
            }
        }
        return Result(
            ok = false,
            error = "prefs batch did not answer within ${attemptTimeoutMs / 1000}s " +
                "after $maxAttempts attempts",
            summary = notes.joinToString("; "),
            readyStateName = readyOutcome.stateName,
        )
    }

    private fun labelOf(answer: BatchAnswer): String = when (answer) {
        is BatchAnswer.Applied -> "applied"
        is BatchAnswer.Refused -> "refused"
        is BatchAnswer.Failed -> "failed"
        is BatchAnswer.TimedOut -> "no answer"
    }

    companion object {
        /** How long the batch waits for the engine to reach its
         *  running state before the first attempt. Generous vs
         *  a healthy cold start (seconds), bounded so a wedged
         *  engine still fails the space instead of hanging it. */
        const val READY_TIMEOUT_MS = 45_000L

        /** One attempt's answer window — the pre-1.3.2 budget,
         *  now per-attempt instead of the whole stage's. Once
         *  the engine is running, a healthy batch answers in
         *  well under a second; 15 s is all slack. */
        const val ATTEMPT_TIMEOUT_MS = 15_000L

        const val MAX_ATTEMPTS = 3

        /** Backoff between a timed-out attempt and the next. */
        val BACKOFF_MS = listOf(2_000L, 4_000L)
    }
}
