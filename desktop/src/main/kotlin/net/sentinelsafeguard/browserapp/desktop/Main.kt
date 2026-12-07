package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tor.TorChildArgs
import net.sentinelsafeguard.browserapp.ui.BrowserWindow
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Frame
import kotlin.system.exitProcess
import javax.swing.SwingUtilities

// ---------------------------------------------------------------------------
// Ogre Browser for desktop — entry point. Data lives under the
// XDG data dir (~/.local/share/ogre-browser on Linux); the
// engine starts eagerly so the first navigation is not the one
// paying the ~350 MB first-run extraction. Shutdown runs the
// controller's orderly teardown (clear-on-exit, Tor daemon,
// engine) before the process exits.
// ---------------------------------------------------------------------------

// The window icon is the PHONE launcher icon (green onion rings
// in a triangle) — the same artwork the packages carry, so the
// window/taskbar icon matches the phone (owner order 2026-11-18,
// Desktop 1.1.2). The Ogre head remains the in-app living mark on
// Home/Tor (OgreLogoDesktop.kt), not the app icon.
internal fun windowIcon(): BitmapPainter? = runCatching {
    val bytes = Thread.currentThread().contextClassLoader
        .getResourceAsStream("ogre-icon-512.png")?.readBytes()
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
    val launchLinks = LaunchLinks.from(args)
    // Desktop 1.6.1: one Ogre per user. A second launch (a link
    // clicked in another app once Ogre is the default browser)
    // hands its links to the running window and exits instead of
    // starting a second engine on the same profile.
    val instance = SingleInstance(dirs.root)
    // A running Ogre that answers the hand-off wins outright. This
    // does not rely on the lock below, which Windows did not enforce
    // between two launches in CI (both logged role=PRIMARY).
    if (instance.forward(launchLinks, attempts = 1)) {
        instance.log("forwarded=true (live instance)")
        exitProcess(0)
    }
    when (instance.claim()) {
        SingleInstance.Role.PRIMARY -> Unit
        SingleInstance.Role.SECONDARY -> {
            // Another Ogre owns the profile: hand over and leave,
            // even if it does not answer (never a second engine).
            instance.log("forwarded=${instance.forward(launchLinks)}")
            exitProcess(0)
        }
        SingleInstance.Role.UNKNOWN -> {
            // Lock unreadable: if a running Ogre answers, hand over;
            // only when nobody does, start normally.
            if (instance.forward(launchLinks, attempts = 3)) {
                instance.log("forwarded=true (unknown lock)")
                exitProcess(0)
            }
        }
    }
    // Register Ogre as a browser with the OS (per user, packaged
    // launches only) off the startup path.
    Thread({ instance.log("registered=${OsRegistrar().ensureRegistered()} app-path=${System.getProperty("jpackage.app-path")}") }, "ogre-os-registration")
        .apply { isDaemon = true }.start()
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
            state = rememberFittedWindowState(1280f, 860f),
        ) {
            controller.frameProvider = { window }
            // Links handed over at launch (the OS's "open with", a
            // .desktop %u, the Windows ProgId "%1") open in new tabs;
            // links forwarded by a later launch do the same and bring
            // this window to the front. Only http(s) is accepted.
            LaunchedEffect(Unit) {
                launchLinks.forEach { controller.newTab(TabKind.NORMAL, it) }
                instance.listen { links ->
                    SwingUtilities.invokeLater {
                        links.forEach { controller.newTab(TabKind.NORMAL, it) }
                        if (window.extendedState and Frame.ICONIFIED != 0) {
                            window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                        }
                        window.toFront()
                        window.requestFocus()
                    }
                }
            }
            SentinelTheme {
                BrowserWindow(controller)
            }
        }
    }
}
