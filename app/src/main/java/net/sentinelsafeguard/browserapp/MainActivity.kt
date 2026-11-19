package net.sentinelsafeguard.browserapp

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import net.sentinelsafeguard.browserapp.ui.BrowserScreen
import net.sentinelsafeguard.browserapp.ui.BrowserViewModel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme

class MainActivity : ComponentActivity() {
    private val vm: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 1.1.1 insets (WS2): edge-to-edge with Emerald Depth
        // bars; roots consume the insets (ui/Insets.kt).
        net.sentinelsafeguard.browserapp.ui.applySentinelSystemBars(this)
        if (savedInstanceState == null) {
            vm.handleViewIntent(intent)
        }
        setContent {
            SentinelTheme {
                BrowserScreen(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        vm.handleViewIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        // Background playback audit (1.1.0): NOTHING in this app
        // pauses or suspends engine sessions when the activity
        // leaves the foreground — no onPause/onStop override
        // touches a session, and the GeckoView's view binding
        // releases only the rendering surface, never the session.
        // The single deliberate exception lives in the
        // ViewModel: with the owner's Background playback setting
        // OFF, playing media pauses here, because that is the
        // setting's stated meaning. With it ON (the default),
        // this call is a no-op and the media foreground service
        // carries playback through screen-off and app switches.
        vm.onAppBackgrounded()
        // Persistent tabs (1.3.1): backstop flush — the
        // ViewModel already persists on every tab change, so
        // this is normally a no-op; it exists so leaving or
        // closing the app can never lose the last tab state
        // even if a change somehow bypassed the publish path.
        vm.flushPersistedSession()
    }
}
