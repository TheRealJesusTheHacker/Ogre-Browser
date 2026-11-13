package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.media.MediaAction
import net.sentinelsafeguard.browserapp.media.MediaFeatures
import net.sentinelsafeguard.browserapp.media.MediaLogic
import net.sentinelsafeguard.browserapp.media.ServiceDecision
import net.sentinelsafeguard.browserapp.media.SessionMediaState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The background-playback state machine, pinned. The service's
 * lifecycle rule is the feature's honesty boundary (it runs
 * only while media is active — never as an always-on service),
 * and the control surfaces may only ever offer the actions the
 * page itself advertised.
 */
class MediaLogicTest {

    private fun state(
        tabId: String,
        active: Boolean = true,
        playing: Boolean = false,
        features: Long = MediaFeatures.NONE,
        seq: Long = 0L,
    ) = SessionMediaState(
        tabId = tabId, active = active, playing = playing,
        features = features, seq = seq,
    )

    @Test
    fun serviceRunsOnlyWhileMediaIsActiveAndSettingIsOn() {
        val playing = listOf(state("a", playing = true))
        val paused = listOf(state("a", playing = false))
        val inactive = listOf(state("a", active = false, playing = true))
        assertEquals(
            ServiceDecision.START_OR_KEEP,
            MediaLogic.serviceDecision(true, playing),
        )
        // Paused media keeps the service: the lock-screen
        // controls must survive to offer resume.
        assertEquals(
            ServiceDecision.START_OR_KEEP,
            MediaLogic.serviceDecision(true, paused),
        )
        assertEquals(
            ServiceDecision.STOP,
            MediaLogic.serviceDecision(true, inactive),
        )
        assertEquals(
            ServiceDecision.STOP,
            MediaLogic.serviceDecision(true, emptyList()),
        )
        // The setting off is absolute: no service, even mid-play.
        assertEquals(
            ServiceDecision.STOP,
            MediaLogic.serviceDecision(false, playing),
        )
    }

    @Test
    fun primaryPrefersPlayingThenMostRecent() {
        val states = listOf(
            state("old-playing", playing = true, seq = 1L),
            state("newer-paused", playing = false, seq = 9L),
            state("newer-playing", playing = true, seq = 5L),
        )
        assertEquals("newer-playing", MediaLogic.primaryTabId(states))
        val allPaused = listOf(
            state("a", playing = false, seq = 2L),
            state("b", playing = false, seq = 7L),
        )
        assertEquals("b", MediaLogic.primaryTabId(allPaused))
        assertNull(MediaLogic.primaryTabId(emptyList()))
        assertNull(MediaLogic.primaryTabId(listOf(state("x", active = false))))
    }

    @Test
    fun actionsComeOnlyFromThePagesAdvertisedFeatures() {
        assertEquals(emptySet<MediaAction>(), MediaLogic.actionsFor(MediaFeatures.NONE))
        val full = MediaLogic.actionsFor(
            MediaFeatures.PLAY or MediaFeatures.PAUSE or MediaFeatures.STOP or
                MediaFeatures.SEEK_TO or MediaFeatures.SEEK_FORWARD or
                MediaFeatures.SEEK_BACKWARD or MediaFeatures.SKIP_AD or
                MediaFeatures.NEXT_TRACK or MediaFeatures.PREVIOUS_TRACK,
        )
        assertEquals(MediaAction.entries.toSet(), full)
        // A bare <video> advertises play/pause/seek only: no
        // track buttons may be invented for it.
        val bare = MediaLogic.actionsFor(
            MediaFeatures.PLAY or MediaFeatures.PAUSE or MediaFeatures.SEEK_TO,
        )
        assertEquals(
            setOf(MediaAction.PLAY, MediaAction.PAUSE, MediaAction.SEEK_TO),
            bare,
        )
    }

    @Test
    fun playbackActionsMirrorTheAdvertisedSet() {
        val noTracks = MediaLogic.playbackActions(
            MediaFeatures.PLAY or MediaFeatures.PAUSE or MediaFeatures.SEEK_TO,
            playing = true,
        )
        assertTrue(noTracks and MediaLogic.PS_ACTION_PAUSE != 0L)
        assertTrue(noTracks and MediaLogic.PS_ACTION_SEEK_TO != 0L)
        assertEquals(0L, noTracks and MediaLogic.PS_ACTION_SKIP_TO_NEXT)
        assertEquals(0L, noTracks and MediaLogic.PS_ACTION_SKIP_TO_PREVIOUS)
        val withTracks = MediaLogic.playbackActions(
            MediaFeatures.PLAY or MediaFeatures.NEXT_TRACK or
                MediaFeatures.PREVIOUS_TRACK,
            playing = false,
        )
        assertTrue(withTracks and MediaLogic.PS_ACTION_PLAY != 0L)
        assertTrue(withTracks and MediaLogic.PS_ACTION_SKIP_TO_NEXT != 0L)
        assertTrue(withTracks and MediaLogic.PS_ACTION_SKIP_TO_PREVIOUS != 0L)
    }

    @Test
    fun notificationButtonsFollowStateAndFeatures() {
        assertEquals(
            listOf(MediaAction.PAUSE),
            MediaLogic.notificationActions(MediaFeatures.PAUSE, playing = true),
        )
        assertEquals(
            listOf(MediaAction.PREVIOUS_TRACK, MediaAction.PLAY, MediaAction.NEXT_TRACK),
            MediaLogic.notificationActions(
                MediaFeatures.PLAY or MediaFeatures.NEXT_TRACK or
                    MediaFeatures.PREVIOUS_TRACK,
                playing = false,
            ),
        )
    }

    @Test
    fun focusChangesForwardWithTheDocumentedMapping() {
        assertEquals(
            MediaLogic.GV_FOCUS_GAIN,
            MediaLogic.geckoFocusFor(MediaLogic.AF_GAIN),
        )
        assertEquals(
            MediaLogic.GV_FOCUS_PERMANENT_LOSS,
            MediaLogic.geckoFocusFor(MediaLogic.AF_LOSS),
        )
        assertEquals(
            MediaLogic.GV_FOCUS_TRANSIENT_LOSS,
            MediaLogic.geckoFocusFor(MediaLogic.AF_LOSS_TRANSIENT),
        )
        // Ducking is a transient loss — Gecko decides duck vs
        // pause; the app does not improvise.
        assertEquals(
            MediaLogic.GV_FOCUS_TRANSIENT_LOSS,
            MediaLogic.geckoFocusFor(MediaLogic.AF_LOSS_TRANSIENT_CAN_DUCK),
        )
        // An unrecognized change forwards nothing.
        assertNull(MediaLogic.geckoFocusFor(999))
    }

    @Test
    fun playbackStateCodesFollowThePrimarySession() {
        assertEquals(MediaLogic.PS_NONE, MediaLogic.playbackStateCode(null))
        assertEquals(
            MediaLogic.PS_NONE,
            MediaLogic.playbackStateCode(state("a", active = false)),
        )
        assertEquals(
            MediaLogic.PS_PLAYING,
            MediaLogic.playbackStateCode(state("a", playing = true)),
        )
        assertEquals(
            MediaLogic.PS_PAUSED,
            MediaLogic.playbackStateCode(state("a", playing = false)),
        )
    }

    // -- playback diagnostics (1.1.1, WS4) --------------------------

    @Test
    fun playbackDiagTransitionStampsStateAndReason() {
        val before = net.sentinelsafeguard.browserapp.media.PlaybackDiagSnapshot()
        val after = net.sentinelsafeguard.browserapp.media.PlaybackDiag.transition(
            before,
            net.sentinelsafeguard.browserapp.media.PlaybackServiceState.RUNNING,
            "service foreground (playing)",
            1234L,
        )
        assertEquals(
            net.sentinelsafeguard.browserapp.media.PlaybackServiceState.RUNNING,
            after.serviceState,
        )
        assertEquals("service foreground (playing)", after.lastTransition)
        assertEquals(1234L, after.atMs)
        assertEquals(
            "state=running last=service foreground (playing)",
            after.describe(),
        )
    }

    @Test
    fun playbackDiagStateKeysAreStable() {
        assertEquals(
            "stopped",
            net.sentinelsafeguard.browserapp.media.PlaybackDiag.stateKey(
                net.sentinelsafeguard.browserapp.media.PlaybackServiceState.STOPPED,
            ),
        )
        assertEquals(
            "starting",
            net.sentinelsafeguard.browserapp.media.PlaybackDiag.stateKey(
                net.sentinelsafeguard.browserapp.media.PlaybackServiceState.STARTING,
            ),
        )
        assertEquals(
            "running",
            net.sentinelsafeguard.browserapp.media.PlaybackDiag.stateKey(
                net.sentinelsafeguard.browserapp.media.PlaybackServiceState.RUNNING,
            ),
        )
    }
}
