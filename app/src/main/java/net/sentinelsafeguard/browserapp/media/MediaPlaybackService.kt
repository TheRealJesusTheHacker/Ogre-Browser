package net.sentinelsafeguard.browserapp.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import net.sentinelsafeguard.browserapp.MainActivity
import net.sentinelsafeguard.browserapp.R

// ---------------------------------------------------------------------------
// The media foreground service (main process). It exists for
// exactly one reason: while a page has active media, Android
// must not kill the browser's process when the screen turns off
// or the owner switches apps — that is what "keep listening"
// costs on this platform, and this service is the honest price.
// It runs ONLY while MediaLogic says a media session is active
// (paused included, so the controls survive to offer resume);
// when playback ends everywhere, the controller stops it and it
// also stops itself the moment it observes an empty hub. It is
// never an always-on service.
//
// The service renders what the hub publishes: a framework
// MediaSession (lock-screen / system media controls) and the
// media notification, both driven by the PAGE's real media
// state and metadata — title/artist come from the page, the
// buttons shown are the ones the page advertises handlers for.
// POST_NOTIFICATIONS: if the owner has denied it, the service
// still runs (playback survives) but the notification is not
// user-visible on API 33+, so the system media controls may not
// surface — the same posture the Tor keeper records, stated in
// PROGRAM-RECORD.md rather than worked around.
// ---------------------------------------------------------------------------

class MediaPlaybackService : Service() {

    private var mediaSession: MediaSession? = null
    private var current: NowPlaying? = null
    private var artwork: Bitmap? = null
    private var artworkKey: String? = null
    private var foreground = false

    /** 1.1.1 (WS4): the partial wake lock the service holds
     *  while it is foreground with active media. Rung evidence:
     *  the WAKE_LOCK permission rides into the merged manifest
     *  from the GeckoView AAR, but NOTHING in 1.0.x's own media
     *  path ever held a lock — the foreground service alone does
     *  not stop an aggressive OEM power manager from suspending
     *  the CPU (and with it, audio processing) at screen-off.
     *  Non-reference-counted, timeout-bounded, released the
     *  moment playback ends everywhere or the service dies. */
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    private val hubListener: (NowPlaying?) -> Unit = { np -> onNowPlaying(np) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val session = MediaSession(this, SESSION_TAG)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = act { it.play(tabId()) }
            override fun onPause() = act { it.pause(tabId()) }
            override fun onStop() = act { it.stop(tabId()) }
            override fun onSkipToNext() = act { it.next(tabId()) }
            override fun onSkipToPrevious() = act { it.previous(tabId()) }
            override fun onSeekTo(pos: Long) = act { it.seekTo(tabId(), pos / 1000.0) }
            override fun onFastForward() = act { it.seekForward(tabId()) }
            override fun onRewind() = act { it.seekBackward(tabId()) }
        })
        mediaSession = session
        MediaPlaybackHub.addListener(hubListener)
        onNowPlaying(MediaPlaybackHub.nowPlaying.value)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> act { it.play(tabId()) }
            ACTION_PAUSE -> act { it.pause(tabId()) }
            ACTION_NEXT -> act { it.next(tabId()) }
            ACTION_PREVIOUS -> act { it.previous(tabId()) }
            ACTION_STOP_PLAYBACK -> {
                act { it.stop(tabId()) }
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val np = current
        if (np == null) {
            // Started with nothing to play: do not linger as a
            // foreground service with nothing behind it.
            stopSelf()
            return START_NOT_STICKY
        }
        promote(np)
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock("service destroyed")
        MediaPlaybackHub.removeListener(hubListener)
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        PlaybackDiagnostics.record(
            PlaybackServiceState.STOPPED, "service destroyed",
        )
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(android.os.PowerManager::class.java) ?: return
        val lock = pm.newWakeLock(
            android.os.PowerManager.PARTIAL_WAKE_LOCK,
            "sentinelbrowser:media-playback",
        )
        lock.setReferenceCounted(false)
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        if (lock.isHeld) {
            wakeLock = lock
            PlaybackDiagnostics.record(
                PlaybackServiceState.RUNNING, "wake lock acquired (playback foreground)",
            )
        }
    }

    private fun releaseWakeLock(reason: String) {
        val lock = wakeLock ?: return
        wakeLock = null
        if (lock.isHeld) runCatching { lock.release() }
        PlaybackDiagnostics.record(
            PlaybackServiceState.STOPPED, "wake lock released: $reason",
        )
    }

    // -- hub intake ---------------------------------------------------

    private fun tabId(): String = current?.tabId ?: ""

    private fun act(block: (MediaPlaybackHub.Controls) -> Unit) {
        val controls = MediaPlaybackHub.controls ?: return
        if (tabId().isBlank()) return
        block(controls)
    }

    private fun onNowPlaying(np: NowPlaying?) {
        if (np == null) {
            current = null
            artwork = null
            artworkKey = null
            mediaSession?.isActive = false
            releaseWakeLock("no active media")
            if (foreground) {
                @Suppress("DEPRECATION")
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
            }
            stopSelf()
            return
        }
        val previous = current
        current = np
        updateFrameworkSession(np)
        val structuralChange = previous == null ||
            previous.tabId != np.tabId ||
            previous.playing != np.playing ||
            previous.features != np.features ||
            previous.metadataKey != np.metadataKey
        if (np.metadataKey != artworkKey) {
            artworkKey = np.metadataKey
            artwork = null
            fetchArtwork(np)
        }
        // Position-only updates ride the PlaybackState above —
        // rebuilding the notification every second would churn
        // the shade for nothing the owner can see.
        if (structuralChange) promote(np)
    }

    private fun updateFrameworkSession(np: NowPlaying) {
        val session = mediaSession ?: return
        val state = PlaybackState.Builder()
            .setActions(MediaLogic.playbackActions(np.features, np.playing))
            .setState(
                MediaLogic.playbackStateCode(
                    SessionMediaState(
                        tabId = np.tabId, active = true, playing = np.playing,
                    ),
                ),
                (np.positionSec * 1000).toLong(),
                np.playbackRate.toFloat(),
            )
            .build()
        session.setPlaybackState(state)
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, np.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, np.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, np.album)
        if (np.durationSec > 0.0) {
            metadata.putLong(
                MediaMetadata.METADATA_KEY_DURATION,
                (np.durationSec * 1000).toLong(),
            )
        }
        artwork?.let { metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
        session.setMetadata(metadata.build())
        session.isActive = true
    }

    private fun fetchArtwork(np: NowPlaying) {
        val provider = MediaPlaybackHub.artworkProvider ?: return
        val image = runCatching { provider(np.tabId) }.getOrNull() ?: return
        val keyAtFetch = np.metadataKey
        runCatching {
            image.getBitmap(ARTWORK_SIZE_PX).accept { bitmap ->
                if (bitmap != null && current?.metadataKey == keyAtFetch) {
                    artwork = bitmap
                    current?.let {
                        updateFrameworkSession(it)
                        promote(it)
                    }
                }
            }
        }
    }

    // -- notification ---------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.media_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }

    private fun promote(np: NowPlaying) {
        val notification = buildNotification(np)
        // 1.1.1: startForeground is no longer uncaught. On
        // Android 14/15 a type/start refusal throws — in 1.0.x
        // that exception propagated out of a hub callback into
        // the engine's delegate call, and nothing recorded it.
        // Now: captured into PlaybackDiagnostics with the
        // exception, and the service stops itself rather than
        // lingering as a started-but-not-foreground service the
        // platform will kill on its own schedule.
        val result = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
        if (result.isFailure) {
            val e = result.exceptionOrNull()
            PlaybackDiagnostics.record(
                PlaybackServiceState.STOPPED,
                "startForeground refused: ${e?.javaClass?.simpleName}: ${e?.message}",
            )
            stopSelf()
            return
        }
        foreground = true
        acquireWakeLock()
        PlaybackDiagnostics.record(
            PlaybackServiceState.RUNNING,
            if (np.playing) "service foreground (playing)" else "service foreground (paused, controls live)",
        )
    }

    private fun buildNotification(np: NowPlaying): Notification {
        val session = mediaSession
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_media)
            .setContentTitle(np.title.ifBlank { getString(R.string.app_name) })
            .setContentText(
                np.artist.ifBlank { np.album.ifBlank { getString(R.string.app_name) } },
            )
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setDeleteIntent(
                serviceIntent(ACTION_STOP_PLAYBACK, 4),
            )
            .setOngoing(np.playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        artwork?.let { builder.setLargeIcon(it) }
        val actions = MediaLogic.notificationActions(np.features, np.playing)
        actions.forEachIndexed { index, action ->
            builder.addAction(actionButton(action, index))
        }
        if (session != null) {
            val style = Notification.MediaStyle()
                .setMediaSession(session.sessionToken)
            if (actions.isNotEmpty()) {
                style.setShowActionsInCompactView(
                    *IntArray(actions.size) { it },
                )
            }
            builder.setStyle(style)
        }
        return builder.build()
    }

    private fun actionButton(action: MediaAction, index: Int): Notification.Action {
        val (icon, titleRes, intentAction) = when (action) {
            MediaAction.PLAY ->
                Triple(android.R.drawable.ic_media_play, R.string.media_action_play, ACTION_PLAY)
            MediaAction.PAUSE ->
                Triple(android.R.drawable.ic_media_pause, R.string.media_action_pause, ACTION_PAUSE)
            MediaAction.NEXT_TRACK ->
                Triple(android.R.drawable.ic_media_next, R.string.media_action_next, ACTION_NEXT)
            MediaAction.PREVIOUS_TRACK ->
                Triple(
                    android.R.drawable.ic_media_previous,
                    R.string.media_action_previous,
                    ACTION_PREVIOUS,
                )
            else ->
                Triple(android.R.drawable.ic_media_play, R.string.media_action_play, ACTION_PLAY)
        }
        return Notification.Action.Builder(
            icon,
            getString(titleRes),
            serviceIntent(intentAction, index),
        ).build()
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MediaPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    companion object {
        private const val SESSION_TAG = "SentinelBrowserMedia"
        private const val CHANNEL_ID = "sentinel_media"
        private const val NOTIFICATION_ID = 4202
        private const val ARTWORK_SIZE_PX = 512

        /** Hard cap on one wake-lock hold (4h — a long album /
         *  podcast session); promote() re-acquires on structural
         *  change, and release is immediate when media ends. The
         *  cap exists so a wedged service can never hold the CPU
         *  awake indefinitely. */
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L

        const val ACTION_PLAY = "net.sentinelsafeguard.browserapp.media.PLAY"
        const val ACTION_PAUSE = "net.sentinelsafeguard.browserapp.media.PAUSE"
        const val ACTION_NEXT = "net.sentinelsafeguard.browserapp.media.NEXT"
        const val ACTION_PREVIOUS = "net.sentinelsafeguard.browserapp.media.PREVIOUS"
        const val ACTION_STOP_PLAYBACK = "net.sentinelsafeguard.browserapp.media.STOP_PLAYBACK"
    }
}
