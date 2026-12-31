package net.sentinelsafeguard.browserapp.desktop

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.security.SecureRandom

// ---------------------------------------------------------------------------
// One Ogre per user (Desktop 1.6.1). Once Ogre is the default
// browser, every link clicked in another app launches the
// launcher again. Through 1.6.0 that started a SECOND full
// browser on the same profile — two Chromium engines fighting
// over one cache directory and one session file. Now the first
// launch holds an exclusive lock in the data directory and
// listens on a loopback-only socket; a later launch finds the
// lock taken, hands its links to the running window (which opens
// them as tabs and comes to the front) and exits.
//
// The hand-off is authenticated: the running instance writes a
// random token next to the port, readable only through the
// user's own data directory, and ignores any connection that
// does not present it. Only http(s) links are accepted.
// ---------------------------------------------------------------------------

object LaunchLinks {
    /** The launch arguments that are pages to open. */
    fun from(args: Array<String>): List<String> =
        args.map { it.trim() }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .filter { it.length <= 8192 && it.none { c -> c == '\n' || c == '\r' } }
}

class SingleInstance(private val dir: File) {
    private val lockFile = File(dir, "instance.lock")
    private val portFile = File(dir, "instance.port")
    private var channel: FileChannel? = null
    private var lock: FileLock? = null
    @Volatile private var socket: ServerSocket? = null

    enum class Role { PRIMARY, SECONDARY, UNKNOWN }

    private companion object { const val ACK = "ogre-ok\n" }

    private val logFile = File(dir, "instance.log")

    /** Small diagnostic trail (pid, role, hand-off result); kept short. */
    fun log(line: String) {
        runCatching {
            if (logFile.length() > 64_000) logFile.delete()
            logFile.appendText("${java.time.Instant.now()} pid=${ProcessHandle.current().pid()} $line\n")
        }
    }

    /** PRIMARY: this process is the one Ogre (it holds the lock for
     *  its whole life; the OS releases it on exit). SECONDARY:
     *  another Ogre holds it. UNKNOWN: the lock could not be
     *  checked at all — the caller tries a hand-off first and only
     *  starts if nobody answers. */
    fun claim(): Role {
        dir.mkdirs()
        val role = try {
            if (tryLock()) Role.PRIMARY else Role.SECONDARY
        } catch (t: Throwable) {
            log("lock check failed: ${t.javaClass.simpleName}: ${t.message}")
            Role.UNKNOWN
        }
        log("role=$role")
        return role
    }

    /** True when this process should run the browser. */
    fun tryBecomePrimary(): Boolean = claim() == Role.PRIMARY

    /** Decides this launch: true = run the browser, false = the
     *  [links] are with the running Ogre and this process may go.
     *  A running Ogre that answers wins outright; that does not
     *  rely on the lock, which Windows did not enforce between two
     *  launches in CI (both logged role=PRIMARY). When the lock is
     *  taken but nobody answers, the owner is either still opening
     *  its socket or on its way out, so this waits for whichever
     *  comes first: an answer, or the profile becoming free. When
     *  neither comes, the running Ogre is stuck: [onNoAnswer]
     *  tells the user, and this process still goes — it never
     *  starts a second engine on a profile in use. */
    fun enter(links: List<String>, waitMs: Long = 30_000, onNoAnswer: () -> Unit = {}): Boolean {
        if (forward(links, attempts = 1)) {
            log("forwarded=true (live instance)")
            return false
        }
        when (claim()) {
            Role.PRIMARY -> return true
            Role.UNKNOWN -> {
                // Lock unreadable: start only when nobody answers.
                val sent = forward(links, attempts = 3)
                if (sent) log("forwarded=true (unknown lock)")
                return !sent
            }
            Role.SECONDARY -> Unit
        }
        val deadline = System.nanoTime() + waitMs * 1_000_000
        while (System.nanoTime() < deadline) {
            Thread.sleep(200)
            if (forward(links, attempts = 1)) {
                log("forwarded=true")
                return false
            }
            if (runCatching { tryLock() }.getOrDefault(false)) {
                log("role=PRIMARY (after waiting)")
                return true
            }
        }
        log("forwarded=false")
        onNoAnswer()
        return false
    }

    private fun tryLock(): Boolean {
        val ch = RandomAccessFile(lockFile, "rw").channel
        // Held by this same JVM counts as taken, like another process.
        val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null }
        if (l == null) {
            ch.close()
            return false
        }
        channel = ch
        lock = l
        return true
    }

    /** Primary side: accept hand-offs on a daemon thread. Called as
     *  soon as this process owns the profile, before any window
     *  exists — [onLinks] queues until there is one (LaunchQueue). */
    fun listen(onLinks: (List<String>) -> Unit) {
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val server = runCatching { ServerSocket(0, 16, InetAddress.getLoopbackAddress()) }.getOrNull() ?: return
        socket = server
        runCatching { portFile.writeText("${server.localPort}\n$token\n${ProcessHandle.current().pid()}\n") }
        Thread({
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { s ->
                        s.soTimeout = 3000
                        // Not readLines(): it closes the stream, which closes
                        // the socket before the acknowledgement goes back.
                        val reader = s.getInputStream().bufferedReader()
                        val lines = generateSequence { reader.readLine() }.take(65).toList()
                        val presented = lines.firstOrNull().orEmpty()
                        if (MessageDigest.isEqual(presented.toByteArray(), token.toByteArray())) {
                            s.getOutputStream().apply { write(ACK.toByteArray()); flush() }
                            onLinks(LaunchLinks.from(lines.drop(1).take(64).toTypedArray()))
                        }
                    }
                }
            }
        }, "ogre-single-instance").apply { isDaemon = true }.start()
    }

    /** Gives the profile back. The OS does this when the process
     *  ends; only tests need it sooner. */
    internal fun release() {
        runCatching { lock?.release() }
        runCatching { channel?.close() }
    }

    /** The window is closing: stop taking hand-offs nobody would
     *  show. A launch from here on waits for the profile instead
     *  and opens its own window (see [enter]). */
    fun stopListening() {
        runCatching { socket?.close() }
        runCatching { portFile.delete() }
    }

    /** Secondary side: hand [links] to the running Ogre. Retries
     *  briefly while the primary is still starting up. */
    fun forward(links: List<String>, attempts: Int = 25): Boolean {
        repeat(attempts) { attempt ->
            if (attempt > 0) Thread.sleep(200)
            val sent = runCatching {
                val lines = portFile.readLines()
                val (port, token) = lines[0].trim().toInt() to lines[1].trim()
                // Left behind by an Ogre that is gone: nobody to ask.
                // Without this check every start after a normal exit
                // waited for a connection to a closed port (Windows
                // retries a refused loopback connect for ~2 s).
                val owner = lines.getOrNull(2)?.trim()?.toLongOrNull()
                if (owner != null && !isAlive(owner)) return@runCatching false
                Socket().use { s ->
                    s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000)
                    s.soTimeout = 3000
                    s.getOutputStream().bufferedWriter().apply {
                        write(token); write("\n")
                        links.forEach { write(it); write("\n") }
                        flush()
                    }
                    s.shutdownOutput()
                    // Only a running Ogre that accepted the token answers;
                    // a stale port now owned by something else does not.
                    s.getInputStream().bufferedReader().readLine() == ACK.trim()
                }
            }.getOrDefault(false)
            if (sent) return true
        }
        return false
    }

    private fun isAlive(pid: Long): Boolean =
        ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
}
