package net.sentinelsafeguard.browserapp.ui

import android.app.Activity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat

// ---------------------------------------------------------------------------
// System-bar insets — the owner's standing rule (1.1.1): always
// mindful of the notification bar at the top and the navigation
// bar at the bottom. NOTHING interactive may sit under either.
//
// Why this file exists: the app targets SDK 35, and Android 15
// enforces edge-to-edge by default — window content draws UNDER
// the status and navigation bars unless the app consumes the
// insets itself. 1.0.x consumed none: on the owner's phone the
// status-bar icons rendered on top of the Tor header and the
// nav bar on top of app content (his screenshot is the proof).
//
// The fix is one discipline, applied at every root:
//   - applySentinelSystemBars(activity) turns decor-fitting OFF
//     (edge-to-edge, deliberately) and styles both bars to
//     Emerald Depth: transparent scrims over the near-black
//     ground, LIGHT icons (dark bars), so the system chrome
//     reads as part of the app.
//   - Modifier.sentinelInsets() pads a root layout by
//     systemBars ∪ displayCutout, so content (and every control
//     inside it) starts below the status bar / camera cutout and
//     ends above the navigation bar — gesture or 3-button.
//
// Sheets/dialogs: Material3 bottom sheets already inset their
// own bottom edge; their CONTENT still goes through
// sentinelBottomInsets() so the last row clears the nav bar in
// every OEM configuration. Dialogs are centered windows whose
// decor the framework keeps inside the safe area — audited, no
// change needed (PROGRAM-RECORD 1.1.1 insets audit).
// ---------------------------------------------------------------------------

/** Which inset sources a surface consumes. Pure mapping —
 *  unit-pinned (InsetsLogicTest) so a future surface cannot
 *  silently drop a bar. */
enum class InsetsSurface { ROOT, SHEET_CONTENT, FULL_BLEED }

object InsetsLogic {
    /** (top, bottom, sides) consumption per surface kind:
     *  ROOT consumes everything; SHEET_CONTENT consumes the
     *  bottom (nav bar) and sides (cutout in landscape) — the
     *  sheet's own drag handle owns its top; FULL_BLEED consumes
     *  nothing (fullscreen video only, bars hidden by the
     *  window controller while it lasts). */
    fun consumption(surface: InsetsSurface): Triple<Boolean, Boolean, Boolean> =
        when (surface) {
            InsetsSurface.ROOT -> Triple(true, true, true)
            InsetsSurface.SHEET_CONTENT -> Triple(false, true, true)
            InsetsSurface.FULL_BLEED -> Triple(false, false, false)
        }
}

/** Edge-to-edge ON, bars styled to Emerald Depth (dark bars,
 *  light icons). Call in onCreate BEFORE setContent, in BOTH
 *  activities (main process and :tor process). */
fun applySentinelSystemBars(activity: Activity) {
    WindowCompat.setDecorFitsSystemWindows(activity.window, false)
    activity.window.statusBarColor = android.graphics.Color.TRANSPARENT
    activity.window.navigationBarColor = android.graphics.Color.TRANSPARENT
    val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
    controller.isAppearanceLightStatusBars = false
    controller.isAppearanceLightNavigationBars = false
}

/** Root padding: status bar + navigation bar + display cutout. */
@Composable
fun Modifier.sentinelInsets(): Modifier =
    this.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))

/** Sheet content padding: the navigation bar only — a bottom
 *  sheet's own frame owns its top edge, and its one collision
 *  risk is the nav bar under its last row. */
@Composable
fun Modifier.sentinelSheetInsets(): Modifier =
    this.windowInsetsPadding(WindowInsets.navigationBars)
