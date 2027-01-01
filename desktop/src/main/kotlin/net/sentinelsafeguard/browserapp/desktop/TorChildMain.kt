package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.runtime.remember
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.tor.SocksProbe
import net.sentinelsafeguard.browserapp.tor.TorChildArgs
import net.sentinelsafeguard.browserapp.tor.TorChildStatus
import net.sentinelsafeguard.browserapp.tor.TorProcessHost
import net.sentinelsafeguard.browserapp.tor.TorWindowController
import net.sentinelsafeguard.browserapp.ui.TorBrowserWindow
import org.json.JSONObject
import java.io.File
import kotlin.system.exitProcess

// ---------------------------------------------------------------------------
// The Tor child process entry (Desktop 1.0.3's second-process
// Tor design). Main.main dispatches here when the launch args
// carry the child flag; this process exists only to browse Tor
// tabs in its own engine, pinned to the daemon's SOCKS port,
// with its own profile inside the Tor session directory.
//
// Boot discipline (fail-closed): the SOCKS port is NOT an arg —
// it is read from the session directory's port file, written by
// the parent before spawn (the same discipline as the Android
// :tor process). A missing or invalid port file means no engine
// is created at all: the failure is written to the child's
// status file for the parent's failure surface, and the process
// exits. There is no default port and no direct-connection mode
// to fall back to.
// ---------------------------------------------------------------------------

object TorChildMain {

    fun main(args: Array<String>) {
        val parsed = TorChildArgs.parse(args)
        if (parsed == null) {
            System.err.println("ogre-tor-child: incomplete child arguments; exiting")
            exitProcess(3)
        }
        val sessionDir = parsed.sessionDir
        val root = sessionDir.parentFile
        if (root == null) {
            System.err.println("ogre-tor-child: session dir has no parent; exiting")
            exitProcess(3)
        }
        val dirs = DataDirs.forRoot(root)
        if (dirs.torSessionDir.absolutePath != sessionDir.absolutePath) {
            failBoot(sessionDir, "Session directory mismatch; refusing to start")
        }
        val port = runCatching {
            File(sessionDir, TorProcessHost.PORT_FILE).readText().trim().toInt()
        }.getOrNull()
        if (port == null || port !in 1..65535) {
            failBoot(
                sessionDir,
                "Tor proxy port file missing or invalid; the Tor window " +
                    "was not started and nothing was loaded.",
            )
        }
        // D-03 (1.1.1): the child verifies the transport ITSELF
        // before any engine exists — a real SOCKS5 handshake
        // against the port it was handed, the same probe the
        // parent's READY rule and this child's self-guard use.
        // Through 1.1.0 the port file's shape was the only check
        // and readiness meant engine-ready alone; a daemon that
        // died between the parent's probe and this boot would
        // have been discovered only seconds into the session.
        // A failed handshake takes the invalid-port path exactly:
        // FAILED status for the parent, exit 3, no engine.
        if (!SocksProbe.probe(port!!, 2_000)) {
            failBoot(
                sessionDir,
                "Tor proxy port did not answer a SOCKS5 handshake; the Tor " +
                    "window was not started and nothing was loaded.",
            )
        }
        val controller = TorWindowController(
            dirs = dirs,
            sessionDir = sessionDir,
            parentPid = parsed.parentPid,
            socksPort = port!!,
        )
        controller.start()
        controller.startup.mark(StartupPhase.CONTROLLER)
        application {
            val windowState = rememberFittedWindowState(1180f, 820f)
            Window(
                onCloseRequest = { controller.exit(failed = null, code = 0) },
                state = windowState,
                title = "Ogre Browser — Tor",
                icon = windowIcon(),
            ) {
                remember { DarkFrame.install(window) }
                controller.frameProvider = { window }
                // Window first, engine second, as in the main
                // window. The proxy was verified above and the
                // engine is still created pinned to it.
                AfterFirstFrame {
                    controller.startup.mark(StartupPhase.FIRST_FRAME)
                    controller.host.ensureStarted()
                }
                net.sentinelsafeguard.browserapp.ui.DesktopTheme {
                    TorBrowserWindow(controller)
                }
            }
        }
        // The window closed without the controller exiting first
        // (should not happen — onCloseRequest exits) — end the
        // session cleanly rather than lingering engineless.
        controller.exit(failed = null, code = 0)
    }

    private fun failBoot(sessionDir: File, detail: String): Nothing {
        runCatching {
            JsonFile(File(sessionDir, TorProcessHost.STATUS_FILE)).write(
                JSONObject(
                    TorChildStatus.encode(TorChildStatus(TorChildStatus.FAILED, detail)),
                ),
            )
        }
        System.err.println("ogre-tor-child: $detail")
        exitProcess(3)
    }
}
