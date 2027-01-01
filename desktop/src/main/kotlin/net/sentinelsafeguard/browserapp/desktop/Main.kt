package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tor.TorChildArgs
import net.sentinelsafeguard.browserapp.ui.BrowserWindow
import net.sentinelsafeguard.browserapp.ui.DesktopTheme
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Frame
import kotlin.system.exitProcess
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager

// ---------------------------------------------------------------------------
// Ogre Browser for desktop — entry point. Data lives under the
// XDG data dir (~/.local/share/ogre-browser on Linux).
//
// Order of a start (the window comes first):
//   1. claim the profile, and accept hand-offs from later
//      launches right away (LaunchQueue holds them),
//   2. show the window with the Home page,
//   3. only then start the engine and register with the OS.
// An address asked for before the engine is up waits in the
// controller and loads once it is ready. Shutdown runs the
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

/** Another Ogre holds the profile and does not answer. Plain Swing:
 *  this process shows one message and ends, so it starts neither
 *  Compose nor the engine for it. */
private fun showNotResponding() {
    runCatching {
        SwingUtilities.invokeAndWait {
            runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            val pane = JOptionPane(Strings.get("dt_not_responding"), JOptionPane.INFORMATION_MESSAGE)
            pane.createDialog(Strings.get("home_title")).apply {
                isAlwaysOnTop = true
                isVisible = true // modal: returns when it is closed
                dispose()
            }
        }
    }
}

fun main(args: Array<String>) {
    StartupPreload.start()
    // Menus and dialogs as windows of their own. Drawn inside the
    // main one they end up BEHIND the page, which is a native
    // surface: through 1.6.2 an open page hid most of the menu.
    if (System.getProperty("compose.layers.type") == null) System.setProperty("compose.layers.type", "WINDOW")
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
    val startup = StartupLog(write = instance::log)
    startup.mark(StartupPhase.MAIN)
    if (!instance.enter(launchLinks, onNoAnswer = ::showNotResponding)) exitProcess(0)
    // This process owns the profile: take hand-offs from now on,
    // window or not, so a click during startup is never lost.
    val handOffs = LaunchQueue()
    instance.listen(handOffs::offer)
    startup.mark(StartupPhase.ACCEPTING_LINKS)
    val controller = BrowserController(dirs, startup)
    startup.mark(StartupPhase.CONTROLLER)
    application {
        Window(
            onCloseRequest = {
                instance.stopListening()
                controller.shutdown()
                exitApplication()
            },
            title = Strings.get("home_title"),
            icon = windowIcon(),
            state = rememberFittedWindowState(1280f, 860f),
        ) {
            remember { DarkFrame.install(window) }
            controller.frameProvider = { window }
            AfterFirstFrame {
                startup.mark(StartupPhase.FIRST_FRAME)
                controller.onWindowShown()
                // Register Ogre as a browser with the OS (per user,
                // packaged launches only), off the startup path.
                Thread({ instance.log("registered=${OsRegistrar().ensureRegistered()} app-path=${System.getProperty("jpackage.app-path")}") }, "ogre-os-registration")
                    .apply { isDaemon = true }.start()
            }
            // Links handed over at launch (the OS's "open with", a
            // .desktop %u, the Windows ProgId "%1") open in new tabs;
            // links forwarded by a later launch do the same and bring
            // this window to the front. Only http(s) is accepted.
            LaunchedEffect(Unit) {
                launchLinks.forEach { controller.newTab(TabKind.NORMAL, it) }
                handOffs.attach { links ->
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
            DesktopTheme {
                BrowserWindow(controller)
            }
        }
    }
}
