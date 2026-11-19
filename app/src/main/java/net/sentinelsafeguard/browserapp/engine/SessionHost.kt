package net.sentinelsafeguard.browserapp.engine

import android.content.Context
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.Image
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse

// ---------------------------------------------------------------------------
// Owns the live GeckoSession for each tab in ONE process and
// translates engine callbacks into TabHostEvents. Process-agnostic
// by construction (1.0.0 refactor): the runtime and the context
// clearer are constructor-supplied, so the main process hosts
// normal/private tabs on BrowserRuntime and the :tor process hosts
// Tor tabs on TorRuntime — with the same delegate wiring in both.
//
// Refusals kept:
// - Page permission requests: DENIED (the app holds none to grant).
// - A TOR session without a proxy: the main-process host has no
//   Tor proxy provider, so its check() still refuses TOR outright;
//   the :tor host is constructed WITH the live proxy (its runtime
//   is proxy-pinned before any session exists).
// - Prompts other than basic auth: engine default dismiss.
// ---------------------------------------------------------------------------

/** A basic-auth challenge, surfaced to the UI layer. Credentials
 *  entered by the user travel ONLY back into the PromptResponse —
 *  they are never stored, logged, or put in tab state. */
data class AuthChallenge(
    val tabId: String,
    val title: String,
    val message: String,
    val uri: String,
    val suggestedUsername: String,
)

sealed interface TabHostEvent {
    data class LocationChanged(val tabId: String, val url: String) : TabHostEvent
    data class TitleChanged(val tabId: String, val title: String) : TabHostEvent
    data class ProgressChanged(val tabId: String, val progress: Int) : TabHostEvent
    data class LoadStarted(val tabId: String, val url: String) : TabHostEvent
    data class LoadStopped(val tabId: String, val success: Boolean) : TabHostEvent
    data class BackForwardChanged(val tabId: String, val canGoBack: Boolean, val canGoForward: Boolean) : TabHostEvent
    data class ContentBlocked(val tabId: String, val antiTrackingCategory: Int) : TabHostEvent
    data class LoadError(val tabId: String, val uri: String?, val category: String) : TabHostEvent
    data class NewTabRequested(val fromTabId: String, val url: String) : TabHostEvent
    data class CloseRequested(val tabId: String) : TabHostEvent
    data class FullScreenChanged(val tabId: String, val fullScreen: Boolean) : TabHostEvent
    data class AuthRequested(val challenge: AuthChallenge) : TabHostEvent

    // Media session events (1.1.0): the engine's MediaSession
    // delegate, translated. These carry only what the page's
    // media actually reported — state the media layer may act
    // on, never a guess.
    data class MediaActivated(val tabId: String) : TabHostEvent
    data class MediaDeactivated(val tabId: String) : TabHostEvent
    data class MediaPlayback(val tabId: String, val playing: Boolean) : TabHostEvent
    data class MediaMetadataChanged(
        val tabId: String,
        val title: String,
        val artist: String,
        val album: String,
    ) : TabHostEvent

    data class MediaFeaturesChanged(val tabId: String, val features: Long) : TabHostEvent
    data class MediaPositionChanged(
        val tabId: String,
        val positionSec: Double,
        val durationSec: Double,
        val playbackRate: Double,
    ) : TabHostEvent
}

class SessionHost(
    private val appContext: Context,
    private val events: (TabHostEvent) -> Unit,
    private val historyRecorder: (kind: TabKind, url: String, title: String) -> Unit,
    private val runtimeProvider: () -> GeckoRuntime = { BrowserRuntime.get(appContext) },
    private val contextClearer: (String) -> Unit = { contextId ->
        BrowserRuntime.clearContext(appContext, contextId)
    },
    private val torProxyProvider: () -> TorProxy? = { null },
    /** Called when the UI has answered an auth challenge:
     *  (username, password) or (null, null) for cancel. The host
     *  registers the pending responder here via [authResponder]. */
    private val downloadsEnabled: Boolean = true,
) {
    private val sessions = mutableMapOf<String, GeckoSession>()
    private val kinds = mutableMapOf<String, TabKind>()
    private val titles = mutableMapOf<String, String>()
    private val forwardKnown = mutableMapOf<String, Boolean>()

    /** Live engine media sessions, keyed by tab — populated by
     *  the MediaSession delegate's onActivated, removed on
     *  deactivation and on tab close. The media layer's control
     *  calls land here; a tab with no entry has no controllable
     *  media, and the call is a no-op by construction. */
    private val mediaSessions = mutableMapOf<String, MediaSession>()
    private val mediaArtwork = mutableMapOf<String, Image>()

    /** The UI layer sets this to complete a pending auth prompt.
     *  Keyed by tabId; completing removes it. */
    @Volatile
    var authResponder: ((tabId: String, username: String?, password: String?) -> Unit)? = null

    private val pendingAuth =
        mutableMapOf<String, Pair<GeckoSession.PromptDelegate.AuthPrompt, GeckoResult<GeckoSession.PromptDelegate.PromptResponse>>>()

    fun respondToAuth(tabId: String, username: String?, password: String?) {
        val (prompt, result) = synchronized(pendingAuth) { pendingAuth.remove(tabId) } ?: return
        if (username == null) {
            result.complete(prompt.dismiss())
        } else {
            result.complete(prompt.confirm(username, password ?: ""))
        }
    }

    fun sessionFor(tab: TabState): GeckoSession {
        sessions[tab.id]?.let { return it }
        val spec = SessionContexts.specFor(
            tab.kind, tab.id,
            torProxy = if (tab.kind == TabKind.TOR) torProxyProvider() else null,
        )
        check(tab.kind != TabKind.TOR || spec.torProxy != null) {
            "Tor tab requested without a Tor proxy — refusing to create a session that would not ride Tor"
        }
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(spec.usePrivateMode)
            .contextId(spec.contextId)
            .useTrackingProtection(tab.trackingProtection)
            .userAgentMode(if (tab.desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .build()
        val session = GeckoSession(settings)
        wire(tab.id, tab.kind, session)
        session.open(runtimeProvider())
        sessions[tab.id] = session
        kinds[tab.id] = tab.kind
        return session
    }

    fun peekSession(tabId: String): GeckoSession? = sessions[tabId]

    // -- media controls (1.1.0) --------------------------------------
    // Each call reaches the engine's MediaSession for the tab —
    // the page's own media machinery answers (or not, per its
    // advertised features). Nothing here fabricates a state: the
    // delegate events above are the only truth about what the
    // media did in response.

    fun mediaPlay(tabId: String) {
        mediaSessions[tabId]?.play()
    }

    fun mediaPause(tabId: String) {
        mediaSessions[tabId]?.pause()
    }

    fun mediaStop(tabId: String) {
        mediaSessions[tabId]?.stop()
    }

    fun mediaNextTrack(tabId: String) {
        mediaSessions[tabId]?.nextTrack()
    }

    fun mediaPreviousTrack(tabId: String) {
        mediaSessions[tabId]?.previousTrack()
    }

    fun mediaSeekTo(tabId: String, positionSec: Double) {
        mediaSessions[tabId]?.seekTo(positionSec, false)
    }

    fun mediaSeekForward(tabId: String) {
        mediaSessions[tabId]?.seekForward()
    }

    fun mediaSeekBackward(tabId: String) {
        mediaSessions[tabId]?.seekBackward()
    }

    /** Forwards a system audio-focus change into the engine
     *  (MediaSession.SYSTEM_AUDIO_FOCUS_* values). Gecko owns
     *  the page's reaction — pause, duck, or resume. */
    fun mediaFocusChange(tabId: String, geckoFocusChange: Int) {
        mediaSessions[tabId]?.notifySystemAudioFocusChange(geckoFocusChange)
    }

    /** The page-provided artwork handle for the tab's media, if
     *  the metadata carried one. */
    fun mediaArtwork(tabId: String): Image? = mediaArtwork[tabId]

    fun setTrackingProtection(tab: TabState, enabled: Boolean) {
        sessions[tab.id]?.settings?.useTrackingProtection = enabled
    }

    fun setDesktopMode(tab: TabState, desktop: Boolean) {
        sessions[tab.id]?.settings?.userAgentMode =
            if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        sessions[tab.id]?.reload()
    }

    fun closeTab(tabId: String) {
        val session = sessions.remove(tabId)
        val kind = kinds.remove(tabId)
        titles.remove(tabId)
        forwardKnown.remove(tabId)
        mediaSessions.remove(tabId)
        mediaArtwork.remove(tabId)
        synchronized(pendingAuth) { pendingAuth.remove(tabId) }?.let { (prompt, result) ->
            result.complete(prompt.dismiss())
        }
        session?.close()
        // Wipe-on-close applies to PER-TAB contexts only
        // (1.3.1, audit F-05): a private tab's own context dies
        // with it. The shared Tor context must NOT be wiped here
        // — every Tor tab carries the same TOR_CONTEXT, so this
        // host wiping on any Tor close destroyed the surviving
        // Tor tabs' site data. TorActivity's explicit last-Tor-
        // tab wipe owns the Tor context (see
        // SessionContexts.wipeContextOnClose).
        if (kind != null && SessionContexts.wipeContextOnClose(kind)) {
            val contextId = SessionContexts.specFor(kind, tabId).contextId
            contextClearer(contextId)
        }
    }

    fun closeAllTabs() {
        sessions.keys.toList().forEach { closeTab(it) }
    }

    private fun wire(tabId: String, kind: TabKind, session: GeckoSession) {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                permissions: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                val u = url ?: return
                events(TabHostEvent.LocationChanged(tabId, u))
                historyRecorder(kind, u, titles[tabId] ?: "")
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                events(
                    TabHostEvent.BackForwardChanged(
                        tabId, canGoBack, forwardKnown[tabId] ?: false,
                    ),
                )
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    events(TabHostEvent.NewTabRequested(tabId, request.uri))
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: org.mozilla.geckoview.WebRequestError,
            ): GeckoResult<String>? {
                events(TabHostEvent.LoadError(tabId, uri, errorLabel(error)))
                return null
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                events(TabHostEvent.LoadStarted(tabId, url))
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                events(TabHostEvent.LoadStopped(tabId, success))
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                events(TabHostEvent.ProgressChanged(tabId, progress))
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                val t = title ?: ""
                titles[tabId] = t
                events(TabHostEvent.TitleChanged(tabId, t))
            }

            override fun onCloseRequest(session: GeckoSession) {
                events(TabHostEvent.CloseRequested(tabId))
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                events(TabHostEvent.FullScreenChanged(tabId, fullScreen))
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                if (downloadsEnabled) Downloads.enqueue(appContext, response)
            }
        }
        session.contentBlockingDelegate = object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                if (event.isBlocking) {
                    events(TabHostEvent.ContentBlocked(tabId, event.antiTrackingCategory))
                }
            }
        }
        session.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onHistoryStateChange(
                session: GeckoSession,
                historyList: GeckoSession.HistoryDelegate.HistoryList,
            ) {
                forwardKnown[tabId] = historyList.currentIndex < historyList.size - 1
                val current = historyList.getOrNull(historyList.currentIndex)
                events(
                    TabHostEvent.BackForwardChanged(
                        tabId,
                        canGoBack = historyList.currentIndex > 0,
                        canGoForward = historyList.currentIndex < historyList.size - 1,
                    ),
                )
                if (current != null) {
                    events(TabHostEvent.LocationChanged(tabId, current.uri))
                }
            }
        }
        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> =
                GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)

            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback,
            ) {
                callback.reject()
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                callback.reject()
            }
        }
        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAuthPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AuthPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                // javap-verified (GeckoView 160): AuthPrompt carries
                // title (BasePrompt), message, and authOptions with
                // uri/username/password/flags/level — there is no
                // separate realm field; the realm travels inside
                // the engine's message text, which the dialog shows
                // verbatim. Credentials go ONLY into confirm().
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                synchronized(pendingAuth) {
                    pendingAuth.remove(tabId)?.let { (oldPrompt, oldResult) ->
                        oldResult.complete(oldPrompt.dismiss())
                    }
                    pendingAuth[tabId] = prompt to result
                }
                events(
                    TabHostEvent.AuthRequested(
                        AuthChallenge(
                            tabId = tabId,
                            title = prompt.title ?: "",
                            message = prompt.message ?: "",
                            uri = prompt.authOptions?.uri ?: "",
                            suggestedUsername = prompt.authOptions?.username ?: "",
                        ),
                    ),
                )
                return result
            }
            // Every other prompt type keeps the interface default
            // (dismiss) — recorded in PROGRAM-RECORD.md.
        }
        session.mediaSessionDelegate = object : MediaSession.Delegate {
            // Background playback (1.1.0). The delegate reports
            // the page's media session as the ENGINE sees it;
            // the host translates and keeps the live MediaSession
            // handle for the media layer's control calls. No
            // state is invented here — an event the engine never
            // sends simply never happens.
            override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                mediaSessions[tabId] = mediaSession
                events(TabHostEvent.MediaActivated(tabId))
            }

            override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                mediaSessions.remove(tabId)
                mediaArtwork.remove(tabId)
                events(TabHostEvent.MediaDeactivated(tabId))
            }

            override fun onMetadata(
                session: GeckoSession,
                mediaSession: MediaSession,
                metadata: MediaSession.Metadata,
            ) {
                // Artwork is page-provided or absent — the stash
                // is replaced wholesale so a stale image can
                // never outlive the track it belonged to.
                val artwork = metadata.artwork
                if (artwork != null) {
                    mediaArtwork[tabId] = artwork
                } else {
                    mediaArtwork.remove(tabId)
                }
                events(
                    TabHostEvent.MediaMetadataChanged(
                        tabId,
                        metadata.title ?: "",
                        metadata.artist ?: "",
                        metadata.album ?: "",
                    ),
                )
            }

            override fun onFeatures(session: GeckoSession, mediaSession: MediaSession, features: Long) {
                events(TabHostEvent.MediaFeaturesChanged(tabId, features))
            }

            override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                events(TabHostEvent.MediaPlayback(tabId, playing = true))
            }

            override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                events(TabHostEvent.MediaPlayback(tabId, playing = false))
            }

            override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                events(TabHostEvent.MediaPlayback(tabId, playing = false))
            }

            override fun onPositionState(
                session: GeckoSession,
                mediaSession: MediaSession,
                positionState: MediaSession.PositionState,
            ) {
                events(
                    TabHostEvent.MediaPositionChanged(
                        tabId,
                        positionState.position,
                        positionState.duration,
                        positionState.playbackRate,
                    ),
                )
            }
        }
    }

    companion object {
        fun errorLabel(error: org.mozilla.geckoview.WebRequestError): String {
            val category = when (error.category) {
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SECURITY -> "security"
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_NETWORK -> "network"
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_CONTENT -> "content"
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_URI -> "address"
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_PROXY -> "proxy"
                org.mozilla.geckoview.WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "safe browsing"
                else -> "category ${error.category}"
            }
            return "$category error ${error.code}"
        }
    }
}
