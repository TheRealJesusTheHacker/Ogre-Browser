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
}
