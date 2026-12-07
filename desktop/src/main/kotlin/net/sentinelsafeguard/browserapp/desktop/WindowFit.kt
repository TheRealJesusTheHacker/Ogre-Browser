package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import java.awt.GraphicsEnvironment

// ---------------------------------------------------------------------------
// First-window sizing (Desktop 1.6.0 polish). Through 1.5.0 the
// windows opened at a fixed 1280x860 (Tor: 1180x820) wherever the
// OS put them — on a 1366x768 or 1024x768 display (and on any
// laptop at 150 % scaling) the window ran past the screen edge and
// the right end of the toolbar (shield, favorites, tabs, menu) was
// simply off-screen. Now the preferred size is capped to the
// usable screen area (taskbar excluded), the window is centered,
// and on a screen too small for the preferred size it opens
// MAXIMIZED instead of clipped. Compose dp and AWT user-space
// units are the same unit on desktop, so the comparison is direct.
// ---------------------------------------------------------------------------

/** Pure decision, separated for tests: given the preferred and the
 *  usable screen size (both in dp), returns the size to open at and
 *  whether to open maximized. */
internal object WindowFit {
    /** Fraction of the usable area a non-maximized window may take. */
    const val MAX_FRACTION = 0.92f

    data class Decision(val width: Float, val height: Float, val maximized: Boolean)

    fun decide(prefW: Float, prefH: Float, screenW: Float, screenH: Float): Decision {
        if (screenW <= 0f || screenH <= 0f) return Decision(prefW, prefH, maximized = false)
        val maxW = screenW * MAX_FRACTION
        val maxH = screenH * MAX_FRACTION
        // Too small to show the preferred layout comfortably: use
        // the whole screen rather than a cramped floating window.
        val maximized = prefW > maxW || prefH > maxH
        return Decision(
            width = minOf(prefW, maxW),
            height = minOf(prefH, maxH),
            maximized = maximized,
        )
    }
}

@Composable
internal fun rememberFittedWindowState(preferredWidth: Float, preferredHeight: Float): WindowState {
    val usable = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    }.getOrNull()
    val d = WindowFit.decide(
        preferredWidth,
        preferredHeight,
        usable?.width?.toFloat() ?: 0f,
        usable?.height?.toFloat() ?: 0f,
    )
    return rememberWindowState(
        placement = if (d.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = WindowPosition(Alignment.Center),
        size = DpSize(d.width.dp, d.height.dp),
    )
}
