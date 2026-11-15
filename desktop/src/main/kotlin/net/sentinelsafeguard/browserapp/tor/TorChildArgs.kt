package net.sentinelsafeguard.browserapp.tor

import java.io.File

// ---------------------------------------------------------------------------
// The argument contract between the main process and the Tor
// child process (Desktop 1.0.3's second-process Tor design).
//
// Tor browsing lives in a SECOND process: a fresh instance of
// this same application whose engine is launched with
// --proxy-server=socks5://127.0.0.1:<port> on its command line and
// its own user-data directory inside the session directory. The
// main process owns the daemon; the child owns the Tor browsers.
// These arguments are the entire hand-off: which session
// directory (the sync files, the port file, the child's profile
// all live there) and which parent process to watch (a child
// whose parent died exits — an orphaned Tor window must never
// outlive the daemon's owner).
//
// The SOCKS port itself is NOT an argument: it travels in the
// session directory's tor-port.txt, the same file discipline the
// Android :tor process uses (TorSyncFile.PORT_FILE_NAME), so the
// port the child pins is the port the parent wrote after the
// daemon reported READY — one source, read once, at child boot.
// ---------------------------------------------------------------------------

object TorChildArgs {
    const val CHILD_FLAG = "--ogre-tor-child"
    private const val SESSION_DIR_KEY = "--tor-session-dir"
    private const val PARENT_PID_KEY = "--tor-parent-pid"

    data class Parsed(val sessionDir: File, val parentPid: Long)

    fun isChild(args: Array<String>): Boolean = args.contains(CHILD_FLAG)

    fun build(sessionDir: File, parentPid: Long): List<String> = listOf(
        CHILD_FLAG,
        "$SESSION_DIR_KEY=${sessionDir.absolutePath}",
        "$PARENT_PID_KEY=$parentPid",
    )

    /** Parses the child arguments; null when the flag set is
     *  incomplete or malformed — the caller (the child entry)
     *  treats null as a fatal, fail-closed boot error: a Tor
     *  process that cannot name its session must not browse. */
    fun parse(args: Array<String>): Parsed? {
        if (!isChild(args)) return null
        var sessionDir: String? = null
        var parentPid: Long? = null
        for (arg in args) {
            when {
                arg.startsWith("$SESSION_DIR_KEY=") ->
                    sessionDir = arg.removePrefix("$SESSION_DIR_KEY=")
                arg.startsWith("$PARENT_PID_KEY=") ->
                    parentPid = arg.removePrefix("$PARENT_PID_KEY=").toLongOrNull()
            }
        }
        val dir = sessionDir?.takeIf { it.isNotBlank() } ?: return null
        val pid = parentPid?.takeIf { it > 0 } ?: return null
        return Parsed(File(dir), pid)
    }
}

/** Builds the OS command that launches the Tor child process.
 *  Two routes, one contract:
 *  - Packaged app (jpackage): relaunch this app's own launcher
 *    executable — jpackage launchers forward command-line
 *    arguments to the application main, so the child boots the
 *    same image with the child arguments appended.
 *  - Dev / classpath run (the process command is a java binary):
 *    replay the JVM with the same classpath and main class.
 *  The decision is a pure function of the observed process
 *  command so it can be unit-pinned. */
object TorLaunchCommand {
    const val MAIN_CLASS = "net.sentinelsafeguard.browserapp.desktop.MainKt"

    fun isJavaBinary(commandPath: String): Boolean {
        // Separator-agnostic: the file name after the last path
        // separator of EITHER flavour, so the answer does not
        // depend on the host OS's separator.
        val name = commandPath.substringAfterLast('/').substringAfterLast('\\').lowercase()
        return name == "java" || name == "java.exe" || name == "javaw" || name == "javaw.exe"
    }

    fun build(
        processCommand: String?,
        javaHome: String,
        classPath: String,
        childArgs: List<String>,
    ): List<String> {
        if (processCommand != null && processCommand.isNotBlank() && !isJavaBinary(processCommand)) {
            return listOf(processCommand) + childArgs
        }
        val java = File(File(javaHome, "bin"), if (isWindows()) "java.exe" else "java").absolutePath
        return listOf(java, "-cp", classPath, MAIN_CLASS) + childArgs
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").lowercase().contains("win")
}
