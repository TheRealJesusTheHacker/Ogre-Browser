package net.sentinelsafeguard.browserapp.media

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.Image

// ---------------------------------------------------------------------------
// The Android-aware half of background playback (main process).
// Owns: the per-tab media states fed by the engine's
// MediaSession delegate, the service start/stop decisions
// (MediaLogic), the NowPlaying publication to the hub, and the
// audio-focus contract:
//
// - Focus is requested when playback starts, abandoned when
//   nothing is playing anymore.
// - Every system focus change is forwarded into the engine's
//   MediaSession (Gecko owns the page's media; it pauses/ducks
//   per its own rules). The app never reaches past the engine
//   to pause a page directly on a focus event, and never
//   force-plays on regain — resume is the engine's decision
//   via the GAIN forward.
//
// The one direct pause the app DOES make: when the owner has
// turned Background playback OFF and the app leaves the
// foreground, pauseAllPlaying() runs (from the activity's
// onStop) — that is the setting's stated meaning.
// ---------------------------------------------------------------------------

class MediaPlaybackController(
    private val context: Context,
    private val host: HostControls,
    private val enabled: () -> Boolean,
    private val pageTitle: (String) -> String,
) {
    /** The engine-host operations the controller needs. The
     *  ViewModel implements this over its SessionHost. */
    interface HostControls {
        fun play(tabId: String)
        fun pause(tabId: String)
        fun stop(tabId: String)
        fun next(tabId: String)
        fun previous(tabId: String)
        fun seekTo(tabId: String, positionSec: Double)
        fun seekForward(tabId: String)
        fun seekBackward(tabId: String)
        fun focusChange(tabId: String, geckoChange: Int)
        fun artwork(tabId: String): Image?
    }

    private val audioManager: AudioManager? =
        context.getSystemService(AudioManager::class.java)

    private val states = mutableMapOf<String, SessionMediaState>()
    private var seq = 0L

    private var serviceRunning = false
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false

    /** Bumped the first time any media session activates in this
     *  process — the UI layer watches it to ask for notification
     *  permission IN CONTEXT (media actually started), never at
     *  first launch. */
    private val _activationCount = MutableStateFlow(0)
    val activationCount: StateFlow<Int> = _activationCount
    private var activationSeen = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val gecko = MediaLogic.geckoFocusFor(change) ?: return@OnAudioFocusChangeListener
        // Focus belongs to the audible session: forward to the
        // primary. On permanent loss our request is gone too.
        MediaLogic.primaryTabId(states.values)?.let { host.focusChange(it, gecko) }
        // 1.1.1 diagnostics: every system focus change is a
        // state-machine transition with a reason — recorded so a
        // lock-time loss (if that is what happens on device) is
        // visible in Settings instead of guessed at.
        PlaybackDiagnostics.record(
            if (serviceRunning) PlaybackServiceState.RUNNING else PlaybackServiceState.STOPPED,
            "audio focus change: $change (forwarded to engine as $gecko)",
        )
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            focusHeld = false
            focusRequest = null
        }
    }

    init {
        MediaPlaybackHub.controls = object : MediaPlaybackHub.Controls {
            override fun play(tabId: String) = host.play(tabId)
            override fun pause(tabId: String) = host.pause(tabId)
            override fun stop(tabId: String) = host.stop(tabId)
            override fun next(tabId: String) = host.next(tabId)
            override fun previous(tabId: String) = host.previous(tabId)
            override fun seekTo(tabId: String, positionSec: Double) =
                host.seekTo(tabId, positionSec)
            override fun seekForward(tabId: String) = host.seekForward(tabId)
            override fun seekBackward(tabId: String) = host.seekBackward(tabId)
        }
        MediaPlaybackHub.artworkProvider = { tabId -> host.artwork(tabId) }
    }

    // -- engine event intake ----------------------------------------

    fun onActivated(tabId: String) {
        if (!activationSeen) {
            activationSeen = true
            _activationCount.value = _activationCount.value + 1
        }
        update(tabId) { it.copy(active = true) }
    }

    fun onDeactivated(tabId: String) {
        if (states.remove(tabId) != null) afterChange()
    }

    fun onPlayState(tabId: String, playing: Boolean) {
        update(tabId) { it.copy(playing = playing) }
    }

    fun onMetadata(tabId: String, title: String, artist: String, album: String) {
        update(tabId) { it.copy(title = title, artist = artist, album = album) }
    }

    fun onFeatures(tabId: String, features: Long) {
        update(tabId) { it.copy(features = features) }
    }

    fun onPosition(tabId: String, positionSec: Double, durationSec: Double, rate: Double) {
        update(tabId) {
            it.copy(
                positionSec = positionSec.sanitized(),
                durationSec = durationSec.sanitized(),
                playbackRate = if (rate.isFinite() && rate > 0.0) rate else 1.0,
            )
        }
    }

    fun onTabClosed(tabId: String) {
        if (states.remove(tabId) != null) afterChange()
    }

    /** The Background playback setting flipped: re-run the
     *  decision with the states we already hold. */
    fun onEnabledChanged() = afterChange()

    /** Background playback OFF + the app left the foreground:
     *  pause whatever is playing. This is the setting's whole
     *  meaning, stated in its Settings copy. */
    fun pauseAllPlaying() {
        if (enabled()) return
        states.values.filter { it.active && it.playing }
            .forEach { host.pause(it.tabId) }
    }

    fun release() {
        MediaPlaybackHub.controls = null
        MediaPlaybackHub.artworkProvider = null
        MediaPlaybackHub.publish(null)
        states.clear()
        stopService()
        abandonFocus()
    }

    // -- internals ----------------------------------------------------

    private fun Double.sanitized(): Double =
        if (isFinite() && this >= 0.0) this else 0.0

    private fun update(tabId: String, change: (SessionMediaState) -> SessionMediaState) {
        val current = states[tabId] ?: SessionMediaState(tabId = tabId)
        states[tabId] = change(current).copy(seq = ++seq)
        afterChange()
    }

    private fun afterChange() {
        val decision = MediaLogic.serviceDecision(enabled(), states.values)
        if (decision == ServiceDecision.STOP) {
            MediaPlaybackHub.publish(null)
            stopService()
            abandonFocus()
            return
        }
        startService()
        if (MediaLogic.anyPlaying(states.values)) {
            requestFocus()
        } else {
            abandonFocus()
        }
        val primaryId = MediaLogic.primaryTabId(states.values)
        val primary = states[primaryId]
        if (primary == null) {
            MediaPlaybackHub.publish(null)
            return
        }
        MediaPlaybackHub.publish(
            NowPlaying(
                tabId = primary.tabId,
                title = primary.title.ifBlank { pageTitle(primary.tabId) },
                artist = primary.artist,
                album = primary.album,
                playing = primary.playing,
                features = primary.features,
                positionSec = primary.positionSec,
                durationSec = primary.durationSec,
                playbackRate = primary.playbackRate,
                metadataKey = listOf(primary.title, primary.artist, primary.album)
                    .joinToString("|"),
            ),
        )
    }

    private fun startService() {
        if (serviceRunning) return
        // Starting a foreground service from the background can
        // be refused by the platform (API 31+ restrictions); if
        // so, the next state change while foregrounded retries —
        // and media activation in practice happens while the
        // owner is looking at the page that started playing.
        // 1.1.1: a refusal is no longer silent — it is recorded
        // in PlaybackDiagnostics with the exception, because a
        // refused start leaves the process unprotected and the
        // lock-screen freezer then stops playback: precisely the
        // owner's 1.1.0 symptom, previously undiagnosable.
        PlaybackDiagnostics.record(
            PlaybackServiceState.STARTING, "start requested (media active)",
        )
        val result = runCatching {
            ContextCompat.startForegroundService(
                context,
                Intent(context, MediaPlaybackService::class.java),
            )
        }
        if (result.isSuccess) {
            serviceRunning = true
        } else {
            val e = result.exceptionOrNull()
            PlaybackDiagnostics.record(
                PlaybackServiceState.STOPPED,
                "start refused: ${e?.javaClass?.simpleName}: ${e?.message}",
            )
        }
    }

    private fun stopService() {
        if (!serviceRunning) return
        runCatching {
            context.stopService(Intent(context, MediaPlaybackService::class.java))
        }
        serviceRunning = false
        PlaybackDiagnostics.record(
            PlaybackServiceState.STOPPED, "stopped: no active media or setting off",
        )
    }

    private fun requestFocus() {
        val manager = audioManager ?: return
        if (focusHeld) return
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = request
            manager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
        focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
            result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        if (!focusHeld) {
            // Focus refused outright: say so to the engine as a
            // permanent loss rather than play over the top of
            // whatever the system is protecting.
            MediaLogic.primaryTabId(states.values)?.let {
                host.focusChange(it, MediaLogic.GV_FOCUS_PERMANENT_LOSS)
            }
        }
    }

    private fun abandonFocus() {
        val manager = audioManager ?: return
        if (!focusHeld && focusRequest == null) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { manager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(focusListener)
            }
        }
        focusRequest = null
        focusHeld = false
    }
}
