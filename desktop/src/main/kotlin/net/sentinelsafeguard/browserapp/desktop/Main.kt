package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import net.sentinelsafeguard.browserapp.tor.TorChildArgs
import net.sentinelsafeguard.browserapp.ui.BrowserWindow
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme
import org.jetbrains.skia.Image as SkiaImage

// ---------------------------------------------------------------------------
// Ogre Browser for desktop — entry point. Data lives under the
// XDG data dir (~/.local/share/ogre-browser on Linux); the
// engine starts eagerly so the first navigation is not the one
// paying the ~350 MB first-run extraction. Shutdown runs the
// controller's orderly teardown (clear-on-exit, Tor daemon,
// engine) before the process exits.
// ---------------------------------------------------------------------------

// The window icon is the Ogre mark (concept A ogre head) — the
// same artwork the packages carry (owner ruling 2026-11-15). The
// onion-rings master remains the ANDROID launcher icon only.
internal fun windowIcon(): BitmapPainter? = runCatching {
    val bytes = Thread.currentThread().contextClassLoader
        .getResourceAsStream("ogre-logo-512.png")?.readBytes()
        ?: return null
    val bitmap: ImageBitmap = SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
    BitmapPainter(bitmap)
}.getOrNull()

fun main(args: Array<String>) {
    // Tor child process dispatch (Desktop 1.0.3): a launch
    // carrying the child flag IS the Tor window process — its
    // own engine, its own profile, the daemon's SOCKS pin. It
    // never runs the main window.
    if (TorChildArgs.isChild(args)) {
        TorChildMain.main(args)
        return
    }
    val dirs = DataDirs.resolve()
    val controller = BrowserController(dirs)
    controller.host.ensureStarted()
    application {
        Window(
            onCloseRequest = {
                controller.shutdown()
                exitApplication()
            },
            title = Strings.get("home_title"),
            icon = windowIcon(),
            state = rememberWindowState(width = 1280.dp, height = 860.dp),
        ) {
            SentinelTheme {
                BrowserWindow(controller)
            }
        }
    }
}
