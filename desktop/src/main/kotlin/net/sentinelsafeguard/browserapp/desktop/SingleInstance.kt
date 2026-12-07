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
            val ch = RandomAccessFile(lockFile, "rw").channel
            // Held by this same JVM counts as taken, like another process.
            val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null }
            if (l == null) {
                ch.close()
                Role.SECONDARY
            } else {
                channel = ch
                lock = l
                Role.PRIMARY
            }
        } catch (t: Throwable) {
            log("lock check failed: ${t.javaClass.simpleName}: ${t.message}")
            Role.UNKNOWN
        }
        log("role=$role")
        return role
    }

    /** True when this process should run the browser. */
    fun tryBecomePrimary(): Boolean = claim() == Role.PRIMARY

    /** Primary side: accept hand-offs on a daemon thread. */
    fun listen(onLinks: (List<String>) -> Unit) {
        val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val server = runCatching { ServerSocket(0, 16, InetAddress.getLoopbackAddress()) }.getOrNull() ?: return
        runCatching { portFile.writeText("${server.localPort}\n$token\n") }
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

    /** Secondary side: hand [links] to the running Ogre. Retries
     *  briefly while the primary is still starting up. */
    fun forward(links: List<String>, attempts: Int = 25): Boolean {
        repeat(attempts) {
            val sent = runCatching {
                val (port, token) = portFile.readLines().let { it[0].trim().toInt() to it[1].trim() }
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
            Thread.sleep(200)
        }
        return false
    }
}
