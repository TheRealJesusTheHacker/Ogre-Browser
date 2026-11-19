package net.sentinelsafeguard.browserapp.tor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.desktop.DataDirs
import net.sentinelsafeguard.browserapp.tabs.TabState
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------------------
// The main process's owner of the Tor child process (Desktop
// 1.0.3's second-process Tor design).
//
// The child is a fresh instance of this same application whose
// engine is pinned to the daemon's SOCKS port by a --proxy-server
// command-line switch and whose profile lives in its own session
// directory. The host's whole job is the boundary discipline:
//
//   SPAWN   only when the transport is READY and a Tor tab asks
//           for it; the session directory is wiped and recreated,
//           the port file and the tab hand-off are written BEFORE
//           the process starts (the child boots into the exact
//           tab set the parent holds).
//   SYNC    the parent writes tor-session.json (tab set +
//           selection) and tor-commands.json (sequenced browsing
//           actions); the child answers on tor-session-live.json,
//           narrates itself on tor-child-status.json, and asks
//           for main-window surfaces (Settings / About from its
//           3-dot menu, 1.2.0) on tor-surface-request.json. All
//           files are JsonFile atomic writes, read defensively.
//   EXIT    the child is always exited BEFORE the daemon stops
//           (requestExit: stop marker, bounded wait, destroy,
//           forcible destroy — in that order). The browsing
//           process dies with or before its proxy, never after
//           it: there is no moment where a live Tor browser faces
//           a dead proxy, and no code path anywhere that could
//           re-point it at a direct connection.
//   WIPE    when the child exits, the WHOLE session directory
//           contents (sync files with Tor URLs/titles, status,
//           logs, engine profile) are deleted — by the child on
//           its own exit (all but the status the parent still
//           has to read, and the parent-owned log) and by the
//           parent after it reads that status (TorSessionWipe).
//           Tor storage dies with the session even if the child
//           died too hard to clean up itself.
// ---------------------------------------------------------------------------

class TorProcessHost(
    private val dirs: DataDirs,
    private val events: Events,
) {
    interface Events {
        /** The child reported itself browsing (or running). */
        fun onTorWindowRunning()

        /** The child process exited (not running anymore). */
        fun onTorWindowExited(exitCode: Int?)

        /** The child failed: spawn error, or its own status file
         *  carries a captured failure detail. Tor tabs show the
         *  failure surface; nothing was loaded. */
        fun onTorWindowFailed(detail: String)

        /** A fresh live report from the child (its Tor tabs as
         *  navigated / opened / closed in the Tor window). */
        fun onTorLiveTabs(tabs: List<TabState>, selectedId: String?)

        /** The child asked for a main-window surface (Desktop
         *  1.2.0): a ChromeLogic.ToolbarDestination name from
         *  its 3-dot menu whose behavior is a hand-back
         *  (SETTINGS / ABOUT). The parent opens the panel and
         *  raises its window. */
        fun onTorSurfaceRequest(destination: String)
    }

    enum class WindowState { NOT_RUNNING, STARTING, RUNNING, FAILED }

    var windowState by mutableStateOf(WindowState.NOT_RUNNING)
        private set
    var failureDetail by mutableStateOf<String?>(null)
        private set

    @Volatile private var process: Process? = null
    @Volatile private var sessionLive = false
    private var watcher: Thread? = null
    private var poller: Thread? = null

    private val commandLock = Any()
    private var commandSeq = 0L
    private val commands = mutableListOf<TorCommand>()

    val isRunning: Boolean get() = process?.isAlive == true

    private fun sessionFile(name: String): File = File(dirs.torSessionDir, name)

    // -- session files -----------------------------------------------------

    /** Writes the tab hand-off (parent -> child): the shared
     *  TorTabSync format, the same JSON the Android :tor process
     *  exchanges. */
    fun writeSession(tabs: List<TabState>, selectedId: String?) {
        val json = runCatching { JSONObject(TorTabSync.serialize(tabs, selectedId)) }
            .getOrElse { JSONObject() }
        runCatching { JsonFile(sessionFile(SESSION_FILE)).write(json) }
    }

    /** Wipes the WHOLE session directory contents (Tor stop
     *  discipline: a stopped transport leaves no session
     *  description behind). Through 1.1.0 this deleted only the
     *  hand-off files and left the child's status, its logs and
     *  cef.log on disk (D-04); from 1.1.1 the sync files, the
     *  status, the logs and the engine profile all go. Every
     *  caller invokes this only after the child is dead (after
     *  requestExit, or when no child is running), so nothing
     *  the child still needs can be removed — see
     *  TorSessionWipe for the full sequencing. */
    fun clearSessionFiles() {
        TorSessionWipe.wipeAll(dirs.torSessionDir)
    }

    // -- lifecycle -----------------------------------------------------------

    /** Spawns the Tor child for [socksPort] carrying the current
     *  Tor tab set. No-op when a child is already running (the
     *  caller syncs tabs/commands into it instead). */
    fun spawn(tabs: List<TabState>, selectedId: String?, socksPort: Int) {
        if (isRunning) {
            writeSession(tabs, selectedId)
            return
        }
        if (socksPort !in 1..65535) {
            fail("Tor window cannot start: no live Tor proxy port")
            return
        }
        // Fresh session directory: a previous session's profile,
        // sync files and logs never leak into this one.
        runCatching { dirs.torSessionDir.deleteRecursively() }
        dirs.torSessionDir.mkdirs()
        synchronized(commandLock) {
            commands.clear()
            commandSeq = 0
        }
        runCatching { sessionFile(PORT_FILE).writeText(socksPort.toString()) }
        writeSession(tabs, selectedId)
        windowState = WindowState.STARTING
        failureDetail = null
        sessionLive = true
        val childArgs = TorChildArgs.build(dirs.torSessionDir, ProcessHandle.current().pid())
        val command = TorLaunchCommand.build(
            processCommand = ProcessHandle.current().info().command().orElse(null),
            javaHome = System.getProperty("java.home"),
            classPath = System.getProperty("java.class.path") ?: "",
            childArgs = childArgs,
        )
        val proc = try {
            ProcessBuilder(command)
                .directory(dirs.root)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(sessionFile(CHILD_LOG)))
                .start()
        } catch (e: Exception) {
            fail("Tor window process could not start: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        process = proc
        watcher = Thread({ watchExit(proc) }, "ogre-tor-window-watch").apply {
            isDaemon = true
            start()
        }
        poller = Thread({ pollLive(proc) }, "ogre-tor-window-sync").apply {
            isDaemon = true
            start()
        }
    }

    /** Raises the Tor window (the child brings itself forward). */
    fun raise() {
        sendCommand(TorCommand.Type.RAISE, tabId = "")
    }

    /** Sends one browsing action to the child. Commands are
     *  sequenced and cumulative in the file; the child applies
     *  each exactly once. */
    fun sendCommand(type: TorCommand.Type, tabId: String, url: String = "") {
        if (!isRunning) return
        synchronized(commandLock) {
            commandSeq += 1
            commands += TorCommand(commandSeq, type, tabId, url)
            val json = runCatching { JSONObject(TorCommands.encode(commands)) }
                .getOrElse { JSONObject() }
            runCatching { JsonFile(sessionFile(COMMANDS_FILE)).write(json) }
        }
    }

    /** The ordered exit: stop marker first (the child closes its
     *  browsers, wipes its profile and exits on its own), then a
     *  bounded wait, then destroy, then forcible destroy. Returns
     *  only when the child is dead or the full ladder ran out —
     *  callers stop the daemon strictly AFTER this. */
    fun requestExit(timeoutMs: Long = 6_000) {
        val proc = process ?: return
        sessionLive = false
        runCatching { sessionFile(STOP_FILE).writeText("stop") }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (proc.isAlive && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
        }
        if (proc.isAlive) {
            proc.destroy()
            val killDeadline = System.currentTimeMillis() + 2_000
            while (proc.isAlive && System.currentTimeMillis() < killDeadline) {
                Thread.sleep(50)
            }
        }
        if (proc.isAlive) {
            proc.destroyForcibly()
            runCatching { proc.waitFor() }
        }
    }

    // -- watchers --------------------------------------------------------------

    private fun watchExit(proc: Process) {
        val code = runCatching { proc.waitFor() }.getOrNull()
        if (process === proc) process = null
        sessionLive = false
        // The child's own narration, read before anything is
        // wiped: a captured failure detail outranks the exit code.
        val status = readStatus()
        // Privacy wipe (1.1.1, D-04): the WHOLE session directory
        // contents die with the session — sync files carrying
        // Tor URLs/titles in plaintext, the status file just
        // read, the child's logs and its engine profile — even
        // when the child died too hard to wipe its own side.
        // This runs strictly AFTER readStatus() above: the
        // status file is the one thing the parent still needed.
        TorSessionWipe.wipeAll(dirs.torSessionDir)
        if (status?.state == TorChildStatus.FAILED) {
            val detail = status.detail ?: "Tor window failed"
            if (windowState != WindowState.FAILED) {
                windowState = WindowState.FAILED
                failureDetail = detail
            }
            events.onTorWindowFailed(detail)
        } else if (windowState != WindowState.FAILED) {
            windowState = WindowState.NOT_RUNNING
            events.onTorWindowExited(code)
        } else {
            events.onTorWindowExited(code)
        }
    }

    private fun pollLive(proc: Process) {
        var lastLiveStamp = -1L
        var lastStatusStamp = -1L
        var lastRequestStamp = -1L
        var lastRequestSeq = 0L
        while (proc.isAlive && sessionLive) {
            val liveFile = sessionFile(LIVE_FILE)
            val stamp = if (liveFile.exists()) liveFile.lastModified() else -1L
            if (stamp != -1L && stamp != lastLiveStamp) {
                lastLiveStamp = stamp
                val text = runCatching { liveFile.readText() }.getOrNull()
                if (text != null) {
                    val (tabs, selected) = runCatching { TorTabSync.parse(text) }
                        .getOrElse { emptyList<TabState>() to null }
                    if (windowState == WindowState.STARTING) {
                        windowState = WindowState.RUNNING
                    }
                    events.onTorLiveTabs(tabs, selected)
                }
            }
            val statusFile = sessionFile(STATUS_FILE)
            val sStamp = if (statusFile.exists()) statusFile.lastModified() else -1L
            if (sStamp != -1L && sStamp != lastStatusStamp) {
                lastStatusStamp = sStamp
                val status = readStatus()
                when (status?.state) {
                    TorChildStatus.BROWSING -> {
                        if (windowState == WindowState.STARTING) {
                            windowState = WindowState.RUNNING
                            events.onTorWindowRunning()
                        }
                    }
                    TorChildStatus.FAILED -> {
                        val detail = status.detail ?: "Tor window failed"
                        if (windowState != WindowState.FAILED) {
                            windowState = WindowState.FAILED
                            failureDetail = detail
                            events.onTorWindowFailed(detail)
                        }
                    }
                }
            }
            val requestFile = sessionFile(REQUEST_FILE)
            val rStamp = if (requestFile.exists()) requestFile.lastModified() else -1L
            if (rStamp != -1L && rStamp != lastRequestStamp) {
                lastRequestStamp = rStamp
                val text = runCatching { requestFile.readText() }.getOrNull()
                val request = text?.let { TorSurfaceRequest.parse(it) }
                // Consumed by sequence, exactly once: a re-read
                // of the same request (the file outlives its
                // consumption until the session wipe) is a no-op.
                if (request != null && request.seq > lastRequestSeq) {
                    lastRequestSeq = request.seq
                    events.onTorSurfaceRequest(request.destination)
                }
            }
            Thread.sleep(400)
        }
    }

    private fun readStatus(): TorChildStatus? {
        val f = sessionFile(STATUS_FILE)
        if (!f.exists()) return null
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        return TorChildStatus.parse(text)
    }

    private fun fail(detail: String) {
        windowState = WindowState.FAILED
        failureDetail = detail
        events.onTorWindowFailed(detail)
    }

    companion object {
        const val SESSION_FILE = "tor-session.json"
        const val PORT_FILE = "tor-port.txt"
        const val LIVE_FILE = "tor-session-live.json"
        const val COMMANDS_FILE = "tor-commands.json"
        const val STATUS_FILE = "tor-child-status.json"
        const val REQUEST_FILE = "tor-surface-request.json"
        const val STOP_FILE = "tor-stop"
        const val CHILD_LOG = "tor-child.log"
    }
}
