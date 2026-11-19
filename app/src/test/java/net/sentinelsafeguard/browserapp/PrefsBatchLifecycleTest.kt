package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.BatchAnswer
import net.sentinelsafeguard.browserapp.tor.BatchAttempt
import net.sentinelsafeguard.browserapp.tor.PrefsBatchLifecycle
import net.sentinelsafeguard.browserapp.tor.ReadyOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** 1.3.2 pins for the Tor prefs batch lifecycle — the repair of
 *  the owner's 1.3.1 device failure ("prefs batch did not answer
 *  within 15s", Tor space dead on arrival, fail-closed held).
 *
 *  The convicted mechanism (bytecode-verified against the
 *  shipped GeckoView 160 classes.jar): the batch is one
 *  EventDispatcher query parked by NativeQueue.queueUntilReady
 *  until GeckoThread reaches RUNNING; the old code dispatched
 *  it the moment runtime create returned (create only LAUNCHES
 *  GeckoThread) and allowed one 15 s window with no ready-wait
 *  and no retry, so a slow-but-healthy cold startup of the
 *  second Gecko instance read as a hard failure.
 *
 *  These tests pin the lifecycle's contract with fake seams:
 *  ready-wait before any attempt, retries on TIMED OUT only,
 *  definitive answers (applied / refused / failed) never
 *  retried, backoff between attempts, attempt isolation, and
 *  the timing summary that now rides the failure detail so a
 *  recurrence is diagnosable from the failure card alone. */
class PrefsBatchLifecycleTest {

    /** A lifecycle wired to scripted seams. [ready] is the
     *  ready seam's verdict; [answers] are handed out one per
     *  started attempt (the last repeats if exhausted). Records
     *  attempt starts and sleeps for assertions. */
    private class Harness(
        private val ready: ReadyOutcome,
        private val answers: List<BatchAnswer>,
    ) {
        val attemptsStarted = AtomicInteger(0)
        val sleeps = mutableListOf<Long>()

        fun lifecycle(
            readyTimeoutMs: Long = 45_000L,
            attemptTimeoutMs: Long = 15_000L,
            maxAttempts: Int = 3,
            backoffMs: List<Long> = listOf(2_000L, 4_000L),
        ) = PrefsBatchLifecycle(
            awaitReady = { requested ->
                assertEquals(readyTimeoutMs, requested)
                ready
            },
            startAttempt = {
                val index = attemptsStarted.getAndIncrement()
                val answer = answers[minOf(index, answers.size - 1)]
                BatchAttempt { requested ->
                    assertEquals(attemptTimeoutMs, requested)
                    answer
                }
            },
            sleepMs = { ms -> sleeps += ms },
            readyTimeoutMs = readyTimeoutMs,
            attemptTimeoutMs = attemptTimeoutMs,
            maxAttempts = maxAttempts,
            backoffMs = backoffMs,
        )
    }

    private val readyFast = ReadyOutcome(ready = true, waitedMs = 120L, stateName = "RUNNING")

    @Test
    fun readyImmediately_firstAttemptApplies_succeedsWithTimingSummary() {
        val harness = Harness(readyFast, listOf(BatchAnswer.Applied(elapsedMs = 240L)))
        val result = harness.lifecycle().run()
        assertTrue(result.ok)
        assertEquals("", result.error)
        assertEquals(1, harness.attemptsStarted.get())
        assertTrue(result.summary.contains("engine ready wait 120ms"))
        assertTrue(result.summary.contains("attempt 1 applied in 240ms"))
        assertTrue(harness.sleeps.isEmpty())
    }

    @Test
    fun readyDelayed_batchStillStartsOnceReady() {
        // The incident shape, healthy version: the engine took
        // 20 s to reach RUNNING (parked batch under the old
        // code), then answered at once. The lifecycle must wait
        // the startup out and succeed on the first attempt.
        val harness = Harness(
            ReadyOutcome(ready = true, waitedMs = 20_000L, stateName = "RUNNING"),
            listOf(BatchAnswer.Applied(elapsedMs = 300L)),
        )
        val result = harness.lifecycle().run()
        assertTrue(result.ok)
        assertEquals(1, harness.attemptsStarted.get())
        assertTrue(result.summary.contains("engine ready wait 20000ms"))
    }

    @Test
    fun readyNeverArrives_noAttemptStarted_failureNamesTheStuckState() {
        val harness = Harness(
            ReadyOutcome(ready = false, waitedMs = 45_000L, stateName = "LIBS_READY"),
            listOf(BatchAnswer.Applied(elapsedMs = 1L)),
        )
        val result = harness.lifecycle().run()
        assertFalse(result.ok)
        assertEquals(0, harness.attemptsStarted.get())
        assertTrue(result.error.contains("LIBS_READY"))
        assertTrue(result.error.contains("never sent"))
        assertTrue(result.summary.contains("engine ready wait 45000ms"))
        // 1.3.3: a non-terminal timeout is NOT terminal for the
        // recovery ladder — slow is not dead, no recycle may
        // follow from this result.
        assertFalse(result.readyTerminal)
        assertEquals("LIBS_READY", result.readyStateName)
    }

    @Test
    fun terminalEngineState_failsAtReadyWaitWithoutAttempts() {
        val harness = Harness(
            ReadyOutcome(ready = false, waitedMs = 900L, stateName = "EXITED"),
            listOf(BatchAnswer.Applied(elapsedMs = 1L)),
        )
        val result = harness.lifecycle().run()
        assertFalse(result.ok)
        assertEquals(0, harness.attemptsStarted.get())
        assertTrue(result.error.contains("EXITED"))
        // 1.3.3: the ready wait ending in a terminal state must
        // reach TorRuntime AS a terminal outcome, so the
        // recovery ladder — not a plain PREFS failure — decides.
        assertTrue(result.readyTerminal)
        assertEquals("EXITED", result.readyStateName)
    }

    @Test
    fun readyTerminalFlagCoversEveryTerminalStateAndOnlyThose() {
        // 1.3.3: EXITING and CORRUPT_APK are terminal exactly
        // like EXITED; a state the wait merely passed through or
        // timed out in is not.
        for (terminal in listOf("EXITED", "EXITING", "CORRUPT_APK")) {
            val harness = Harness(
                ReadyOutcome(ready = false, waitedMs = 5L, stateName = terminal),
                listOf(BatchAnswer.Applied(elapsedMs = 1L)),
            )
            val result = harness.lifecycle().run()
            assertTrue("expected readyTerminal for $terminal", result.readyTerminal)
            assertEquals(terminal, result.readyStateName)
        }
        // Success carries the running state and no terminal flag.
        val okHarness = Harness(readyFast, listOf(BatchAnswer.Applied(elapsedMs = 1L)))
        val ok = okHarness.lifecycle().run()
        assertTrue(ok.ok)
        assertFalse(ok.readyTerminal)
        assertEquals("RUNNING", ok.readyStateName)
    }

    @Test
    fun firstAttemptTimesOut_secondAttemptApplies_succeedsAfterOneBackoff() {
        val harness = Harness(
            readyFast,
            listOf(
                BatchAnswer.TimedOut(elapsedMs = 15_000L),
                BatchAnswer.Applied(elapsedMs = 410L),
            ),
        )
        val result = harness.lifecycle().run()
        assertTrue(result.ok)
        assertEquals(2, harness.attemptsStarted.get())
        assertEquals(listOf(2_000L), harness.sleeps)
        assertTrue(result.summary.contains("attempt 1 no answer in 15000ms"))
        assertTrue(result.summary.contains("attempt 2 applied in 410ms"))
    }

    @Test
    fun allAttemptsTimeOut_failureCarriesEveryAttemptTiming() {
        val harness = Harness(
            readyFast,
            listOf(BatchAnswer.TimedOut(elapsedMs = 15_000L)),
        )
        val result = harness.lifecycle().run()
        assertFalse(result.ok)
        assertEquals(3, harness.attemptsStarted.get())
        assertEquals(listOf(2_000L, 4_000L), harness.sleeps)
        assertTrue(result.error.contains("did not answer within 15s"))
        assertTrue(result.error.contains("3 attempts"))
        assertTrue(result.summary.contains("attempt 3 no answer in 15000ms"))
    }

    @Test
    fun refusedAnswer_isDefinitiveAndNeverRetried() {
        val harness = Harness(
            readyFast,
            listOf(
                BatchAnswer.Refused(elapsedMs = 130L, error = "prefs refused by engine: network.trr.mode"),
                BatchAnswer.Applied(elapsedMs = 1L),
            ),
        )
        val result = harness.lifecycle().run()
        assertFalse(result.ok)
        assertEquals(1, harness.attemptsStarted.get())
        assertEquals("prefs refused by engine: network.trr.mode", result.error)
        assertTrue(harness.sleeps.isEmpty())
    }

    @Test
    fun failedAnswer_isDefinitiveAndNeverRetried() {
        // Includes the could-not-start shape: the engine (or the
        // start itself) ANSWERED with a failure — re-sending the
        // batch cannot change it, and the legacy error text must
        // survive verbatim.
        val harness = Harness(
            readyFast,
            listOf(
                BatchAnswer.Failed(
                    elapsedMs = 0L,
                    error = "prefs batch could not start: IllegalThreadStateException: Must be ran on a thread with a Handler!",
                ),
                BatchAnswer.Applied(elapsedMs = 1L),
            ),
        )
        val result = harness.lifecycle().run()
        assertFalse(result.ok)
        assertEquals(1, harness.attemptsStarted.get())
        assertTrue(result.error.startsWith("prefs batch could not start: IllegalThreadStateException"))
        assertTrue(harness.sleeps.isEmpty())
    }

    @Test
    fun timedOutAttemptIsIsolated_itsLateAnswerCannotCompleteTheRetry() {
        // Attempt 1 times out; its (simulated) late Applied
        // lands in attempt 1's own handle after the fact.
        // Attempt 2's own answer — a refusal — is the one the
        // lifecycle must act on: isolation means the late
        // answer neither flips the verdict nor skips the retry.
        var lateAnswerLanded = false
        val attempts = AtomicInteger(0)
        val lifecycle = PrefsBatchLifecycle(
            awaitReady = { readyFast },
            startAttempt = {
                when (attempts.getAndIncrement()) {
                    0 -> BatchAttempt {
                        lateAnswerLanded = true // attempt 1's late answer arrives here
                        BatchAnswer.TimedOut(elapsedMs = 15_000L)
                    }
                    else -> BatchAttempt {
                        BatchAnswer.Refused(elapsedMs = 90L, error = "prefs refused by engine: network.proxy.type")
                    }
                }
            },
            sleepMs = { },
        )
        val result = lifecycle.run()
        assertTrue(lateAnswerLanded)
        assertFalse(result.ok)
        assertEquals("prefs refused by engine: network.proxy.type", result.error)
        assertEquals(2, attempts.get())
    }

    @Test
    fun shippedConstants_matchTheRecordedBudgets() {
        // The budgets are part of the incident record: 45 s
        // ready wait, 15 s per attempt (the pre-1.3.2 window,
        // demoted from whole-stage to per-attempt), 3 attempts,
        // 2 s / 4 s backoff. Changing one is a deliberate act
        // that must update this pin and the record together.
        assertEquals(45_000L, PrefsBatchLifecycle.READY_TIMEOUT_MS)
        assertEquals(15_000L, PrefsBatchLifecycle.ATTEMPT_TIMEOUT_MS)
        assertEquals(3, PrefsBatchLifecycle.MAX_ATTEMPTS)
        assertEquals(listOf(2_000L, 4_000L), PrefsBatchLifecycle.BACKOFF_MS)
    }
}
