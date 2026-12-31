package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.withTimeoutOrNull

/** Runs [action] once, on the event thread, after this window has
 *  drawn its first frame (the second frame callback means the
 *  first frame is out). A window that never draws — started
 *  minimized, say — runs it after five seconds instead. */
@Composable
internal fun AfterFirstFrame(action: () -> Unit) {
    LaunchedEffect(Unit) {
        withTimeoutOrNull(5_000) {
            withFrameNanos { }
            withFrameNanos { }
        }
        action()
    }
}
