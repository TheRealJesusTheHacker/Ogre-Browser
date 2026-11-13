package net.sentinelsafeguard.browserapp.media

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.Image
import java.util.concurrent.CopyOnWriteArrayList

// ---------------------------------------------------------------------------
// The bridge between the browser (ViewModel + engine host, which
// own the tabs) and the media foreground service (which owns the
// framework media session and the notification). The hub holds
// no policy: MediaLogic decides, the controller publishes, the
// service renders. Controls flow the other way — the service's
// media-session callbacks call [Controls], which the controller
// registered and which land on the engine's MediaSession for
// that tab. Nothing here invents state: NowPlaying is a copy of
// what the engine last reported.
// ---------------------------------------------------------------------------

object MediaPlaybackHub {

    interface Controls {
        fun play(tabId: String)
        fun pause(tabId: String)
        fun stop(tabId: String)
        fun next(tabId: String)
        fun previous(tabId: String)
        fun seekTo(tabId: String, positionSec: Double)
        fun seekForward(tabId: String)
        fun seekBackward(tabId: String)
    }

    @Volatile
    var controls: Controls? = null

    /** The page-provided artwork for a tab (the engine's Image
     *  handle from the media metadata), or null when the page
     *  offered none. Supplied by the controller. */
    @Volatile
    var artworkProvider: ((String) -> Image?)? = null

    private val _nowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = _nowPlaying

    private val listeners = CopyOnWriteArrayList<(NowPlaying?) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun publish(value: NowPlaying?) {
        _nowPlaying.value = value
        // Listeners (the service) live on the main thread; engine
        // delegate callbacks already arrive there, but posting
        // keeps the contract true for every caller.
        mainHandler.post {
            val snapshot = _nowPlaying.value
            listeners.forEach { it(snapshot) }
        }
    }

    fun addListener(listener: (NowPlaying?) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (NowPlaying?) -> Unit) {
        listeners -= listener
    }
}
