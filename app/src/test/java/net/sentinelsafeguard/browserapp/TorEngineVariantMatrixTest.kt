package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.AttemptPlan
import net.sentinelsafeguard.browserapp.tor.EngineVariant
import net.sentinelsafeguard.browserapp.tor.PersistedEngineConfig
import net.sentinelsafeguard.browserapp.tor.RecoveryChain
import net.sentinelsafeguard.browserapp.tor.TorEngineVariantMatrix
import net.sentinelsafeguard.browserapp.tor.VariantVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.3.4 pins for the Tor engine startup-configuration matrix —
 *  the repair of the owner's 1.3.3 retest round 3: the ladder
 *  executed fully (forensics, wipe, one recycle, re-entry) and
 *  BOTH processes died at the identical point (LIBS_READY ->
 *  EXITED, ~50 ms) with the profile ABSENT in both runs, so the
 *  startup configuration itself is the defect and the -profile
 *  directory nothing ever created is the lead suspect. These
 *  tests pin the matrix's contract: the search order (V1
 *  mkdirs first), one variant per process advanced only by
 *  terminal death, the winner's [winner, winner] ladder shape,
 *  the corpse clearing that consumes no variant, the absolute
 *  recycle cap, the create-throw resume point, and the
 *  version-gated persisted configuration that can never wedge
 *  Tor shut on garble. */
class TorEngineVariantMatrixTest {

    private fun chain(recycles: Int) = RecoveryChain(chainId = "chain-1", recyclesUsed = recycles)

    private fun searchPlan(index: Int = 0, corpseCleared: Boolean = false) =
        AttemptPlan(TorEngineVariantMatrix.CANONICAL_ORDER, index, fromWinner = false, corpseCleared = corpseCleared)

    private fun winnerPlan(winner: EngineVariant, index: Int = 0) =
        AttemptPlan(listOf(winner, winner), index, fromWinner = true)

    // -- the search order ----------------------------------------

    @Test
    fun canonicalOrderIsTheLeadHypothesisFirst() {
        // V1 (mkdirs — the directory nothing ever created) is
        // the lead suspect and runs first; V2 (no -profile arg)
        // and V3 (minimal settings) are the controls that
        // separate the variables if V1 also dies.
        assertEquals(
            listOf(
                EngineVariant.MKDIRS_PROFILE,
                EngineVariant.NO_PROFILE_ARG,
                EngineVariant.MINIMAL_SETTINGS,
            ),
            TorEngineVariantMatrix.CANONICAL_ORDER,
        )
    }

    @Test
    fun variantRecipesAreWhatTheirIdsClaim() {
        // The matrix is only evidence if each variant is
        // exactly its recipe: V1 mkdirs + -profile + shared
        // settings; V2 no argument at all; V3 mkdirs +
        // -profile + minimal settings.
        val v1 = EngineVariant.MKDIRS_PROFILE
        assertTrue(v1.usesSeparateProfile && v1.ensuresProfileDir && !v1.minimalSettings)
        val v2 = EngineVariant.NO_PROFILE_ARG
        assertTrue(!v2.usesSeparateProfile && !v2.ensuresProfileDir && !v2.minimalSettings)
        val v3 = EngineVariant.MINIMAL_SETTINGS
        assertTrue(v3.usesSeparateProfile && v3.ensuresProfileDir && v3.minimalSettings)
    }

    // -- plan construction ----------------------------------------

    @Test
    fun planForNoConfigIsTheCanonicalSearch() {
        val plan = TorEngineVariantMatrix.planFor(PersistedEngineConfig.EMPTY)
        assertEquals(TorEngineVariantMatrix.CANONICAL_ORDER, plan.variants)
        assertEquals(0, plan.index)
        assertFalse(plan.fromWinner)
        assertEquals(EngineVariant.MKDIRS_PROFILE, plan.current)
    }

    @Test
    fun planForResumeStartsAtTheResumePoint() {
        val plan = TorEngineVariantMatrix.planFor(PersistedEngineConfig(null, resumeIndex = 2))
        assertEquals(2, plan.index)
        assertEquals(EngineVariant.MINIMAL_SETTINGS, plan.current)
        assertFalse(plan.fromWinner)
    }

    @Test
    fun planForResumeOutOfRangeIsCoerced() {
        val plan = TorEngineVariantMatrix.planFor(PersistedEngineConfig(null, resumeIndex = 99))
        assertEquals(TorEngineVariantMatrix.CANONICAL_ORDER.lastIndex, plan.index)
    }

    @Test
    fun planForWinnerIsTheLadderShape() {
        // A proven winner runs [winner, winner]: first attempt
        // as-is, one post-wipe retry — the 1.3.3 ladder,
        // generalized rather than replaced.
        val plan = TorEngineVariantMatrix.planFor(
            PersistedEngineConfig(EngineVariant.NO_PROFILE_ARG, resumeIndex = 0),
        )
        assertEquals(
            listOf(EngineVariant.NO_PROFILE_ARG, EngineVariant.NO_PROFILE_ARG),
            plan.variants,
        )
        assertTrue(plan.fromWinner)
        assertEquals(0, plan.index)
    }

    // -- attempt (terminal death) verdicts ------------------------

    @Test
    fun v1DeathAdvancesToV2AndWipesTheSeparateProfile() {
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(searchPlan(0), chain(0))
        assertTrue(verdict is VariantVerdict.Recycle)
        verdict as VariantVerdict.Recycle
        assertEquals(1, verdict.nextPlan.index)
        assertEquals(EngineVariant.NO_PROFILE_ARG, verdict.nextPlan.current)
        assertTrue(verdict.wipeProfile)
        assertFalse(verdict.corpseClearing)
    }

    @Test
    fun v2DeathAdvancesToV3AndNeverWipes() {
        // V2 used no separate profile: there is nothing of
        // V2's to wipe, and the shared default profile is never
        // this ladder's to delete.
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(searchPlan(1), chain(1))
        assertTrue(verdict is VariantVerdict.Recycle)
        verdict as VariantVerdict.Recycle
        assertEquals(2, verdict.nextPlan.index)
        assertEquals(EngineVariant.MINIMAL_SETTINGS, verdict.nextPlan.current)
        assertFalse(verdict.wipeProfile)
    }

    @Test
    fun lastVariantDeathFailsTheOpen() {
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(searchPlan(2), chain(2))
        assertEquals(VariantVerdict.Fail, verdict)
    }

    @Test
    fun winnerFirstDeathRetriesTheWinnerWithWipe() {
        // The 1.3.3 rung, preserved: the winner's first death
        // recycles into the same configuration after the wipe.
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(
            winnerPlan(EngineVariant.MKDIRS_PROFILE, 0), chain(0),
        )
        assertTrue(verdict is VariantVerdict.Recycle)
        verdict as VariantVerdict.Recycle
        assertEquals(1, verdict.nextPlan.index)
        assertEquals(EngineVariant.MKDIRS_PROFILE, verdict.nextPlan.current)
        assertTrue(verdict.wipeProfile)
    }

    @Test
    fun winnerV2RetryNeverWipes() {
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(
            winnerPlan(EngineVariant.NO_PROFILE_ARG, 0), chain(0),
        )
        assertTrue(verdict is VariantVerdict.Recycle)
        assertFalse((verdict as VariantVerdict.Recycle).wipeProfile)
    }

    @Test
    fun winnerSecondDeathFails() {
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(
            winnerPlan(EngineVariant.MKDIRS_PROFILE, 1), chain(1),
        )
        assertEquals(VariantVerdict.Fail, verdict)
    }

    // -- entry (corpse) verdicts ----------------------------------

    @Test
    fun corpseAtEntryRecyclesWithoutConsumingAVariant() {
        // The 1.3.2 trap: the chain enters a cached corpse
        // process. Clearing it must not spend the plan's
        // current variant — nothing was attempted in it.
        val verdict = TorEngineVariantMatrix.entryTerminalVerdict(searchPlan(1), chain(0))
        assertTrue(verdict is VariantVerdict.Recycle)
        verdict as VariantVerdict.Recycle
        assertEquals(1, verdict.nextPlan.index)
        assertEquals(EngineVariant.NO_PROFILE_ARG, verdict.nextPlan.current)
        assertTrue(verdict.nextPlan.corpseCleared)
        assertTrue(verdict.corpseClearing)
        assertFalse(verdict.wipeProfile)
    }

    @Test
    fun secondCorpseInOneChainFails() {
        // The recycle kills the process, so the relaunched
        // instance is fresh by construction; a corpse there is
        // outside the model — evidence, not a loop.
        val verdict = TorEngineVariantMatrix.entryTerminalVerdict(
            searchPlan(0, corpseCleared = true), chain(1),
        )
        assertEquals(VariantVerdict.Fail, verdict)
    }

    // -- the absolute cap ------------------------------------------

    @Test
    fun maxChainRecyclesIsPinnedAtThree() {
        assertEquals(3, TorEngineVariantMatrix.MAX_CHAIN_RECYCLES)
    }

    @Test
    fun capSpentBlocksAttemptAdvance() {
        val verdict = TorEngineVariantMatrix.attemptTerminalVerdict(
            searchPlan(0), chain(TorEngineVariantMatrix.MAX_CHAIN_RECYCLES),
        )
        assertEquals(VariantVerdict.Fail, verdict)
    }

    @Test
    fun capSpentBlocksCorpseClearing() {
        val verdict = TorEngineVariantMatrix.entryTerminalVerdict(
            searchPlan(0), chain(TorEngineVariantMatrix.MAX_CHAIN_RECYCLES),
        )
        assertEquals(VariantVerdict.Fail, verdict)
    }

    @Test
    fun worstCaseChainSpendsExactlyTheCap() {
        // Corpse clearing (1) + two advances (2) = 3 recycles,
        // four processes, then the last variant's death fails:
        // the full search can never exceed the cap.
        var plan = searchPlan(0)
        var recycles = 0
        var verdict = TorEngineVariantMatrix.entryTerminalVerdict(plan, chain(recycles))
        assertTrue(verdict is VariantVerdict.Recycle)
        plan = (verdict as VariantVerdict.Recycle).nextPlan
        recycles++
        repeat(2) {
            verdict = TorEngineVariantMatrix.attemptTerminalVerdict(plan, chain(recycles))
            assertTrue(verdict is VariantVerdict.Recycle)
            plan = (verdict as VariantVerdict.Recycle).nextPlan
            recycles++
        }
        assertEquals(TorEngineVariantMatrix.MAX_CHAIN_RECYCLES, recycles)
        assertEquals(
            VariantVerdict.Fail,
            TorEngineVariantMatrix.attemptTerminalVerdict(plan, chain(recycles)),
        )
    }

    // -- create-throw resume ----------------------------------------

    @Test
    fun createThrowResumesAtTheNextVariant() {
        assertEquals(1, TorEngineVariantMatrix.resumeIndexAfterCreateThrow(searchPlan(0)))
        assertEquals(2, TorEngineVariantMatrix.resumeIndexAfterCreateThrow(searchPlan(1)))
    }

    @Test
    fun createThrowOnTheLastVariantRestartsTheSearch() {
        assertNull(TorEngineVariantMatrix.resumeIndexAfterCreateThrow(searchPlan(2)))
    }

    @Test
    fun createThrowInWinnerModePersistsNothing() {
        assertNull(
            TorEngineVariantMatrix.resumeIndexAfterCreateThrow(
                winnerPlan(EngineVariant.MKDIRS_PROFILE, 0),
            ),
        )
    }

    // -- persisted configuration ------------------------------------

    @Test
    fun winnerRoundTripsThroughEncodeAndParse() {
        val text = PersistedEngineConfig.encodeWinner(EngineVariant.NO_PROFILE_ARG, "1.3.4")
        val parsed = PersistedEngineConfig.parse(text, "1.3.4")
        assertEquals(EngineVariant.NO_PROFILE_ARG, parsed.winner)
        assertEquals(0, parsed.resumeIndex)
    }

    @Test
    fun resumeRoundTripsThroughEncodeAndParse() {
        val text = PersistedEngineConfig.encodeResume(2, "1.3.4")
        val parsed = PersistedEngineConfig.parse(text, "1.3.4")
        assertNull(parsed.winner)
        assertEquals(2, parsed.resumeIndex)
    }

    @Test
    fun configFromAnotherAppVersionReadsAsEmpty() {
        // A winner proven under one build is re-proven under
        // the next: the version gate is what makes the memory
        // safe to keep across updates.
        val text = PersistedEngineConfig.encodeWinner(EngineVariant.MKDIRS_PROFILE, "1.3.3")
        assertEquals(PersistedEngineConfig.EMPTY, PersistedEngineConfig.parse(text, "1.3.4"))
    }

    @Test
    fun garbledConfigReadsAsEmpty() {
        assertEquals(PersistedEngineConfig.EMPTY, PersistedEngineConfig.parse("winner=V9-nope\napp=1.3.4", "1.3.4"))
        assertEquals(PersistedEngineConfig.EMPTY, PersistedEngineConfig.parse("not a config", "1.3.4"))
        assertEquals(PersistedEngineConfig.EMPTY, PersistedEngineConfig.parse(null, "1.3.4"))
        assertEquals(PersistedEngineConfig.EMPTY, PersistedEngineConfig.parse("", "1.3.4"))
    }

    // -- plan restore from relaunch extras ---------------------------

    @Test
    fun planRestoreRoundTripsThroughEncodeIds() {
        val plan = searchPlan(1, corpseCleared = true)
        val restored = AttemptPlan.restore(
            plan.encodeIds(), plan.index, plan.fromWinner, plan.corpseCleared,
        )
        assertEquals(plan, restored)
    }

    @Test
    fun planRestoreRejectsGarble() {
        assertNull(AttemptPlan.restore(null, 0, false, false))
        assertNull(AttemptPlan.restore("", 0, false, false))
        assertNull(AttemptPlan.restore("V9-nope", 0, false, false))
        assertNull(AttemptPlan.restore("V1-mkdirs-profile", 5, false, false))
        assertNull(AttemptPlan.restore("V1-mkdirs-profile", -1, false, false))
    }
}
