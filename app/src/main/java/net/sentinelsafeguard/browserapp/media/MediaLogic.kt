package net.sentinelsafeguard.browserapp.media

// ---------------------------------------------------------------------------
// Background media playback — the PURE decisions. The engine
// (GeckoView's MediaSession delegate) reports what pages are
// doing; the Android side (foreground service, framework media
// session, audio focus) must react consistently. Every reaction
// is decided here, without Android or engine types, so the whole
// state machine is unit-pinned:
//
// - The playback service runs while ANY tab has an ACTIVE media
//   session and the owner's Background playback setting is on.
//   Active includes paused: the lock-screen controls must still
//   be there to resume, and a paused page must not lose its
//   process the moment the screen turns off. The service is NOT
//   an always-on service — with no active media anywhere, it
//   stops. That distinction is the feature's honesty boundary.
// - One primary session drives the notification / lock screen:
//   the most recently started PLAYING session, else the most
//   recently activated one.
// - Audio focus is forwarded to the engine, never hoarded: the
//   app requests focus when playback starts, forwards every
//   system change into GeckoView (which owns the page's media),
//   and abandons focus when nothing is active. Resume after a
//   transient loss is the ENGINE's decision via the GAIN
//   forward — the app never force-plays a page.
// ---------------------------------------------------------------------------

/** GeckoView MediaSession.Feature bits (javap-verified against
 *  the GeckoView 160 AAR: PLAY=1, PAUSE=2, STOP=4, SEEK_TO=8,
 *  SEEK_FORWARD=16, SEEK_BACKWARD=32, SKIP_AD=64, NEXT_TRACK=128,
 *  PREVIOUS_TRACK=256). A page advertises only the actions it
 *  actually implements; controls for unadvertised actions are
 *  never rendered. */
object MediaFeatures {
    const val NONE: Long = 0L
    const val PLAY: Long = 1L
    const val PAUSE: Long = 2L
    const val STOP: Long = 4L
    const val SEEK_TO: Long = 8L
    const val SEEK_FORWARD: Long = 16L
    const val SEEK_BACKWARD: Long = 32L
    const val SKIP_AD: Long = 64L
    const val NEXT_TRACK: Long = 128L
    const val PREVIOUS_TRACK: Long = 256L
}

enum class MediaAction {
    PLAY, PAUSE, STOP, SEEK_TO, SEEK_FORWARD, SEEK_BACKWARD,
    NEXT_TRACK, PREVIOUS_TRACK, SKIP_AD,
}

/** One tab's media truth, as last reported by the engine. [seq]
 *  is a monotonically increasing stamp applied on every update,
 *  so "most recent" is a fact, not a guess. */
data class SessionMediaState(
    val tabId: String,
    val active: Boolean = false,
    val playing: Boolean = false,
    val features: Long = MediaFeatures.NONE,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val playbackRate: Double = 1.0,
    val seq: Long = 0L,
)

/** What the lock screen / notification shows for the primary
 *  session. Title/artist/album come ONLY from the page's own
 *  media metadata (with the tab's page title as the title
 *  fallback, applied by the caller) — never invented. */
data class NowPlaying(
    val tabId: String,
    val title: String,
    val artist: String,
    val album: String,
    val playing: Boolean,
    val features: Long,
    val positionSec: Double,
    val durationSec: Double,
    val playbackRate: Double,
    /** Changes exactly when title/artist/album change — the
     *  service refetches artwork on this key, never on position
     *  ticks. */
    val metadataKey: String,
)

enum class ServiceDecision { START_OR_KEEP, STOP }

object MediaLogic {

    fun actionsFor(features: Long): Set<MediaAction> {
        val out = mutableSetOf<MediaAction>()
        if (features and MediaFeatures.PLAY != 0L) out += MediaAction.PLAY
        if (features and MediaFeatures.PAUSE != 0L) out += MediaAction.PAUSE
        if (features and MediaFeatures.STOP != 0L) out += MediaAction.STOP
        if (features and MediaFeatures.SEEK_TO != 0L) out += MediaAction.SEEK_TO
        if (features and MediaFeatures.SEEK_FORWARD != 0L) out += MediaAction.SEEK_FORWARD
        if (features and MediaFeatures.SEEK_BACKWARD != 0L) out += MediaAction.SEEK_BACKWARD
        if (features and MediaFeatures.SKIP_AD != 0L) out += MediaAction.SKIP_AD
        if (features and MediaFeatures.NEXT_TRACK != 0L) out += MediaAction.NEXT_TRACK
        if (features and MediaFeatures.PREVIOUS_TRACK != 0L) out += MediaAction.PREVIOUS_TRACK
        return out
    }

    /** The session the system controls speak for: a PLAYING one
     *  wins over a paused one; ties break to the most recent. */
    fun primaryTabId(states: Collection<SessionMediaState>): String? {
        val active = states.filter { it.active }
        if (active.isEmpty()) return null
        return (active.filter { it.playing }.maxByOrNull { it.seq }
            ?: active.maxByOrNull { it.seq })?.tabId
    }

    /** The service's whole lifecycle rule, in one place: it runs
     *  only while background playback is enabled AND at least one
     *  media session is active. Paused counts as active (the
     *  controls must survive to offer resume). */
    fun serviceDecision(
        backgroundPlaybackEnabled: Boolean,
        states: Collection<SessionMediaState>,
    ): ServiceDecision =
        if (backgroundPlaybackEnabled && states.any { it.active }) {
            ServiceDecision.START_OR_KEEP
        } else {
            ServiceDecision.STOP
        }

    fun anyPlaying(states: Collection<SessionMediaState>): Boolean =
        states.any { it.active && it.playing }

    // -- audio focus ------------------------------------------------
    // Android AudioManager change values (framework constants,
    // mirrored so this file stays Android-free):
    const val AF_GAIN: Int = 1
    const val AF_LOSS: Int = -1
    const val AF_LOSS_TRANSIENT: Int = -2
    const val AF_LOSS_TRANSIENT_CAN_DUCK: Int = -3

    // GeckoView MediaSession focus values (javap-verified):
    const val GV_FOCUS_GAIN: Int = 0
    const val GV_FOCUS_TRANSIENT_LOSS: Int = 1
    const val GV_FOCUS_PERMANENT_LOSS: Int = 2

    /** The focus change to forward into the engine, or null for a
     *  value we do not recognize (never guess at focus). Ducking
     *  is a transient loss: Gecko decides duck-vs-pause, the app
     *  does not improvise a volume policy of its own. */
    fun geckoFocusFor(androidFocusChange: Int): Int? = when (androidFocusChange) {
        AF_GAIN -> GV_FOCUS_GAIN
        AF_LOSS -> GV_FOCUS_PERMANENT_LOSS
        AF_LOSS_TRANSIENT, AF_LOSS_TRANSIENT_CAN_DUCK -> GV_FOCUS_TRANSIENT_LOSS
        else -> null
    }

    // -- framework playback state -----------------------------------
    // android.media.session.PlaybackState codes (framework):
    const val PS_NONE: Int = 0
    const val PS_PAUSED: Int = 2
    const val PS_PLAYING: Int = 3

    fun playbackStateCode(primary: SessionMediaState?): Int = when {
        primary == null || !primary.active -> PS_NONE
        primary.playing -> PS_PLAYING
        else -> PS_PAUSED
    }

    // android.media.session.PlaybackState action bits (framework):
    const val PS_ACTION_STOP: Long = 1L
    const val PS_ACTION_PAUSE: Long = 2L
    const val PS_ACTION_PLAY: Long = 4L
    const val PS_ACTION_SKIP_TO_PREVIOUS: Long = 16L
    const val PS_ACTION_SKIP_TO_NEXT: Long = 32L
    const val PS_ACTION_SEEK_TO: Long = 256L
    const val PS_ACTION_PLAY_PAUSE: Long = 512L

    /** The action bitmask handed to the framework media session:
     *  exactly the actions the page advertises, in framework
     *  terms — a page without a next-track handler gets no
     *  next-track button anywhere in the system UI. */
    fun playbackActions(features: Long, playing: Boolean): Long {
        var actions = 0L
        val advertised = actionsFor(features)
        if (MediaAction.PLAY in advertised || MediaAction.PAUSE in advertised) {
            actions = actions or PS_ACTION_PLAY_PAUSE
            if (playing) actions = actions or PS_ACTION_PAUSE else actions = actions or PS_ACTION_PLAY
        }
        if (MediaAction.STOP in advertised) actions = actions or PS_ACTION_STOP
        if (MediaAction.SEEK_TO in advertised) actions = actions or PS_ACTION_SEEK_TO
        if (MediaAction.NEXT_TRACK in advertised) actions = actions or PS_ACTION_SKIP_TO_NEXT
        if (MediaAction.PREVIOUS_TRACK in advertised) actions = actions or PS_ACTION_SKIP_TO_PREVIOUS
        return actions
    }

    /** The notification's button row, in display order: previous
     *  (only when the page offers it), play/pause (the state's
     *  own direction), next (only when offered). */
    fun notificationActions(features: Long, playing: Boolean): List<MediaAction> {
        val advertised = actionsFor(features)
        val out = mutableListOf<MediaAction>()
        if (MediaAction.PREVIOUS_TRACK in advertised) out += MediaAction.PREVIOUS_TRACK
        out += if (playing) MediaAction.PAUSE else MediaAction.PLAY
        if (MediaAction.NEXT_TRACK in advertised) out += MediaAction.NEXT_TRACK
        return out
    }
}
