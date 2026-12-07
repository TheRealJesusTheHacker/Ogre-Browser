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

    /** True when this process is the one Ogre (it then holds the
     *  lock for its whole life; the OS releases it on exit). */
    fun tryBecomePrimary(): Boolean {
        dir.mkdirs()
        return runCatching {
            val ch = RandomAccessFile(lockFile, "rw").channel
            // Held by this same JVM counts as taken, like another process.
            val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null }
            if (l == null) {
                ch.close()
                false
            } else {
                channel = ch
                lock = l
                true
            }
        }.getOrDefault(true) // an unlockable FS must never stop Ogre starting
    }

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
                        val lines = s.getInputStream().bufferedReader().readLines()
                        val presented = lines.firstOrNull().orEmpty()
                        if (MessageDigest.isEqual(presented.toByteArray(), token.toByteArray())) {
                            onLinks(LaunchLinks.from(lines.drop(1).take(64).toTypedArray()))
                        }
                    }
                }
            }
        }, "ogre-single-instance").apply { isDaemon = true }.start()
    }

    /** Secondary side: hand [links] to the running Ogre. Retries
     *  briefly while the primary is still starting up. */
    fun forward(links: List<String>): Boolean {
        repeat(25) {
            val sent = runCatching {
                val (port, token) = portFile.readLines().let { it[0].trim().toInt() to it[1].trim() }
                Socket().use { s ->
                    s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 1000)
                    s.getOutputStream().bufferedWriter().apply {
                        write(token); write("\n")
                        links.forEach { write(it); write("\n") }
                        flush()
                    }
                }
                true
            }.getOrDefault(false)
            if (sent) return true
            Thread.sleep(200)
        }
        return false
    }
}
