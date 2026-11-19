package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.CreateOutcomeSignal
import net.sentinelsafeguard.browserapp.tor.EngineTrajectory
import net.sentinelsafeguard.browserapp.tor.ProfileForensics
import net.sentinelsafeguard.browserapp.tor.RecoveryChain
import net.sentinelsafeguard.browserapp.tor.RecoveryDecision
import net.sentinelsafeguard.browserapp.tor.TorEngineRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 1.3.3 pins for the Tor engine recovery ladder — the repair
 *  of the owner's 1.3.2 retest round 2: the ready wait correctly
 *  named a dead engine ("ready wait 0ms (state EXITED); profile
 *  separate") on EVERY re-entry, forever, because the cached
 *  :tor process held the corpse and nothing ever recycled it.
 *
 *  The mechanism (bytecode-proven against the shipped GeckoView
 *  160 classes.jar): GeckoThread init/launch are one-shot and
 *  create() throws once they are spent, so a terminal engine
 *  can never restart in-process — fresh profile and process
 *  recycle are one rung. These tests pin the ladder's contract:
 *  terminal -> recycle (once) or fail; non-terminal timeout ->
 *  fail with NO recycle; alive engine -> the in-process prefs
 *  retry; the shared-fallback profile is never wiped. Plus the
 *  trajectory recorder and the profile forensics that make the
 *  next failure diagnosable off-device. */
class TorEngineRecoveryTest {

    private val freshChain = RecoveryChain(chainId = "chain-1", recyclesUsed = 0)
    private val spentChain = RecoveryChain(chainId = "chain-1", recyclesUsed = 1)

    private fun decide(
        entryStateName: String? = "INITIAL",
        hasRuntime: Boolean = false,
        prefsApplied: Boolean = false,
        separateProfileInUse: Boolean = true,
        chain: RecoveryChain = freshChain,
        createOutcome: CreateOutcomeSignal = CreateOutcomeSignal.None,
    ): RecoveryDecision = TorEngineRecovery.decide(
        entryStateName = entryStateName,
        hasRuntime = hasRuntime,
        prefsApplied = prefsApplied,
        separateProfileInUse = separateProfileInUse,
        chain = chain,
        createOutcome = createOutcome,
    )

    // -- the ladder -------------------------------------------------

    @Test
    fun maxRecyclesIsPinnedAtOne() {
        // One fresh process gets its chance; a second death is a
        // failure to report, not a relaunch loop to trap the
        // owner in. Changing this is a deliberate act.
        assertEquals(1, TorEngineRecovery.MAX_RECYCLES)
        assertTrue(TorEngineRecovery.canRecycle(freshChain))
        assertFalse(TorEngineRecovery.canRecycle(spentChain))
        assertEquals(1, freshChain.withRecycleSpent().recyclesUsed)
        assertEquals("chain-1", freshChain.withRecycleSpent().chainId)
    }

    @Test
    fun entryExitedWithBudget_recyclesAndWipesSeparateProfile() {
        // The 1.3.2 round-2 device shape: an existing runtime
        // whose engine is EXITED at entry, separate profile in
        // use. The ladder must NOT hand the corpse out and must
        // NOT attempt create against the dead thread — recycle,
        // wiping the suspect separate profile.
        val decision = decide(
            entryStateName = "EXITED",
            hasRuntime = true,
            prefsApplied = false,
            separateProfileInUse = true,
        )
        assertEquals(RecoveryDecision.RecoverWithRecycle(wipeProfile = true), decision)
    }

    @Test
    fun entryExitedWithPrefsApplied_stillRecycles() {
        // A runtime whose prefs once applied but whose engine
        // has since died is dead all the same: get() sessions
        // would be corpses. The terminal check outranks the
        // prefsApplied fast path.
        val decision = decide(
            entryStateName = "EXITED",
            hasRuntime = true,
            prefsApplied = true,
            separateProfileInUse = true,
        )
        assertEquals(RecoveryDecision.RecoverWithRecycle(wipeProfile = true), decision)
    }

    @Test
    fun entryExitedBudgetSpent_failsWithEvidence() {
        val decision = decide(
            entryStateName = "EXITED",
            hasRuntime = true,
            prefsApplied = false,
            chain = spentChain,
        )
        assertEquals(RecoveryDecision.FailWithEvidence, decision)
    }

    @Test
    fun everyTerminalEntryStateRecycles() {
        for (terminal in listOf("EXITED", "EXITING", "CORRUPT_APK")) {
            assertTrue(TorEngineRecovery.isTerminal(terminal))
            assertEquals(
                "expected recycle for $terminal",
                RecoveryDecision.RecoverWithRecycle(wipeProfile = true),
                decide(entryStateName = terminal, hasRuntime = true),
            )
        }
        for (alive in listOf("INITIAL", "LAUNCHED", "LIBS_READY", "PROFILE_READY", "RUNNING", "UNKNOWN")) {
            assertFalse("expected non-terminal for $alive", TorEngineRecovery.isTerminal(alive))
        }
        assertFalse(TorEngineRecovery.isTerminal(null))
    }

    @Test
    fun entryInitialNoRuntime_proceedsWithCreate() {
        assertEquals(RecoveryDecision.ProceedCreate, decide(entryStateName = "INITIAL"))
        assertEquals(RecoveryDecision.ProceedCreate, decide(entryStateName = "LAUNCHED"))
    }

    @Test
    fun createOutcomeTerminalWithBudget_recycles() {
        // The ready wait inside the fresh-create path ended in
        // EXITED: same ladder rung as an entry sighting.
        val decision = decide(
            entryStateName = "RUNNING",
            hasRuntime = true,
            prefsApplied = false,
            createOutcome = CreateOutcomeSignal.Terminal("EXITED"),
        )
        assertEquals(RecoveryDecision.RecoverWithRecycle(wipeProfile = true), decision)
    }

    @Test
    fun createOutcomeTerminalBudgetSpent_fails() {
        val decision = decide(
            entryStateName = "RUNNING",
            hasRuntime = true,
            prefsApplied = false,
            chain = spentChain,
            createOutcome = CreateOutcomeSignal.Terminal("CORRUPT_APK"),
        )
        assertEquals(RecoveryDecision.FailWithEvidence, decision)
    }

    @Test
    fun nonTerminalReadyTimeout_failsWithoutRecycle() {
        // LIBS_READY after the full ready wait: the engine is
        // slow, not proven dead. Recycling would only restart
        // the same slow startup in a new process — the ladder
        // must fail with evidence and spend NOTHING, even with
        // budget available.
        val decision = decide(
            entryStateName = "LIBS_READY",
            hasRuntime = true,
            prefsApplied = false,
            createOutcome = CreateOutcomeSignal.NonTerminalTimeout("LIBS_READY"),
        )
        assertEquals(RecoveryDecision.FailWithEvidence, decision)
    }

    @Test
    fun aliveEngineWithPrefsUnapplied_retriesPrefsInProcess() {
        // The 1.3.2 path, verbatim: runtime exists, engine
        // RUNNING, prefs never applied — retry the batch on the
        // same runtime, no recycle, no create.
        val decision = decide(
            entryStateName = "RUNNING",
            hasRuntime = true,
            prefsApplied = false,
        )
        assertEquals(RecoveryDecision.RetryPrefsInProcess, decision)
    }

    @Test
    fun sharedFallbackBranch_recyclesWithoutWipe() {
        // The shared-fallback profile belongs to the MAIN
        // runtime too: a recycle there must never wipe it, on
        // either the entry rung or the create-outcome rung.
        assertEquals(
            RecoveryDecision.RecoverWithRecycle(wipeProfile = false),
            decide(
                entryStateName = "EXITED",
                hasRuntime = true,
                separateProfileInUse = false,
            ),
        )
        assertEquals(
            RecoveryDecision.RecoverWithRecycle(wipeProfile = false),
            decide(
                entryStateName = "RUNNING",
                hasRuntime = true,
                separateProfileInUse = false,
                createOutcome = CreateOutcomeSignal.Terminal("EXITED"),
            ),
        )
    }

    // -- trajectory ---------------------------------------------------

    @Test
    fun trajectoryRecordsTransitionsInOrderWithDieFromState() {
        var now = 0L
        val states = ArrayDeque(listOf("LAUNCHED", "LAUNCHED", "LIBS_READY", "LIBS_READY", "EXITED", "EXITED"))
        val trajectory = EngineTrajectory(
            stateName = { states.removeFirst() },
            nowMs = { now },
        )
        now = 40L; trajectory.pollOnce()
        now = 55L; trajectory.pollOnce() // duplicate LAUNCHED: no new entry
        now = 900L; trajectory.pollOnce()
        now = 950L; trajectory.pollOnce() // duplicate LIBS_READY: no new entry
        now = 1_250L; trajectory.pollOnce()
        now = 1_300L; trajectory.pollOnce() // duplicate EXITED: no new entry

        val snapshot = trajectory.snapshot()
        assertEquals(listOf("LAUNCHED", "LIBS_READY", "EXITED"), snapshot.map { it.state })
        assertEquals(listOf(40L, 900L, 1_250L), snapshot.map { it.elapsedMs })
        assertEquals("LAUNCHED@40ms>LIBS_READY@900ms>EXITED@1250ms", trajectory.format())
        // The state the engine died FROM is identifiable.
        assertEquals("LIBS_READY", trajectory.lastStateBefore("EXITED"))
        assertEquals("LIBS_READY", trajectory.diedFromState())
    }

    @Test
    fun trajectoryWithoutTerminalHasNoDieFromState() {
        var now = 0L
        val states = ArrayDeque(listOf("INITIAL", "LAUNCHED", "RUNNING"))
        val trajectory = EngineTrajectory(stateName = { states.removeFirst() }, nowMs = { now })
        repeat(3) { trajectory.pollOnce(); now += 10L }
        assertEquals("INITIAL@0ms>LAUNCHED@10ms>RUNNING@20ms", trajectory.format())
        assertNull(trajectory.diedFromState())
        assertNull(trajectory.lastStateBefore("EXITED"))
    }

    @Test
    fun trajectoryFirstStateTerminalHasNoDieFromState() {
        // Found dead at the first poll (the prefs-retry re-entry
        // shape): there is no predecessor to name, and the
        // helper must say so rather than inventing one.
        val trajectory = EngineTrajectory(stateName = { "EXITED" }, nowMs = { 7L })
        trajectory.pollOnce()
        assertEquals("EXITED@0ms", trajectory.format())
        assertNull(trajectory.diedFromState())
    }

    // -- profile forensics ---------------------------------------------

    private fun tempProfileDir(): File {
        val dir = Files.createTempDirectory("ogre-profile-forensics").toFile()
        dir.deleteOnExit()
        return dir
    }

    @Test
    fun forensicsCapturesParentLockSymlinkLockAndMinidumps() {
        val dir = tempProfileDir()
        try {
            File(dir, "prefs.js").writeText("x")
            File(dir, "places.sqlite").writeText("yy")
            // .parentlock as a symlink, the way Gecko leaves it
            // on Linux/Android: target names host + pid.
            Files.createSymbolicLink(
                File(dir, ".parentlock").toPath(),
                File("/nonexistent-host:12345").toPath(),
            )
            File(dir, "lock").writeText("")
            val dumps = File(dir, "minidumps").apply { mkdirs() }
            File(dumps, "abc.dmp").writeBytes(ByteArray(10))
            File(dumps, "def.dmp").writeBytes(ByteArray(25))

            val report = ProfileForensics.inspect(dir)
            assertTrue(report.exists)
            assertTrue(report.parentLockExists)
            assertEquals("/nonexistent-host:12345", report.parentLockTarget)
            assertTrue(report.lockExists)
            assertEquals(2, report.minidumpTotal)
            assertTrue(report.minidumpEntries.contains("abc.dmp(10B)"))
            assertTrue(report.minidumpEntries.contains("def.dmp(25B)"))
            assertEquals(5, report.topLevelEntryCount)

            val line = report.format()
            assertTrue(line.contains(".parentlock -> /nonexistent-host:12345"))
            assertTrue(line.contains("lock present"))
            assertTrue(line.contains("abc.dmp(10B)"))
            assertTrue(line.contains("entries=5"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun forensicsMissingDirectoryIsACleanAbsentLine() {
        val missing = File(tempProfileDir(), "no-such-profile")
        val report = ProfileForensics.inspect(missing)
        assertFalse(report.exists)
        assertEquals("profile absent (no directory)", report.format())
        // Null and a regular file read the same clean way.
        assertFalse(ProfileForensics.inspect(null).exists)
        val file = File(tempProfileDir(), "a-file").apply { writeText("z") }
        assertFalse(ProfileForensics.inspect(file).exists)
    }

    @Test
    fun forensicsEmptyProfileHasNoLockAndNoDumps() {
        val dir = tempProfileDir()
        try {
            val report = ProfileForensics.inspect(dir)
            assertTrue(report.exists)
            assertFalse(report.parentLockExists)
            assertNull(report.parentLockTarget)
            assertFalse(report.lockExists)
            assertEquals(0, report.minidumpTotal)
            val line = report.format()
            assertTrue(line.contains(".parentlock absent"))
            assertTrue(line.contains("lock absent"))
            assertTrue(line.contains("minidumps none"))
            assertTrue(line.contains("entries=0"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun forensicsMinidumpListingIsCapped() {
        val dir = tempProfileDir()
        try {
            val dumps = File(dir, "minidumps").apply { mkdirs() }
            repeat(ProfileForensics.MAX_MINIDUMP_ENTRIES + 3) { i ->
                File(dumps, "dump-$i.dmp").writeBytes(ByteArray(1))
            }
            val report = ProfileForensics.inspect(dir)
            assertEquals(ProfileForensics.MAX_MINIDUMP_ENTRIES + 3, report.minidumpTotal)
            assertEquals(ProfileForensics.MAX_MINIDUMP_ENTRIES, report.minidumpEntries.size)
            assertTrue(report.format().contains("+3 more"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun forensicsPlainParentLockFileHasNoSymlinkTarget() {
        val dir = tempProfileDir()
        try {
            File(dir, ".parentlock").writeText("not a symlink")
            val report = ProfileForensics.inspect(dir)
            assertTrue(report.parentLockExists)
            assertNull(report.parentLockTarget)
            assertTrue(report.format().contains(".parentlock present (no symlink target)"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
