package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.tor.SocksProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/** F-01 (1.3.1): the SOCKS probe is a real SOCKS5 handshake,
 *  shared by both processes — not a bare TCP connect. These
 *  tests stand up real localhost listeners in the shapes that
 *  matter: a genuine SOCKS5 no-auth greeter (passes), a bare
 *  TCP listener that accepts and says nothing (the old probe's
 *  false positive — must fail), wrong/truncated replies (fail),
 *  and EOF (fail). A source pin then holds the wiring: both
 *  TorManager and TorActivity run THIS probe, and neither keeps
 *  a bare-connect probe of its own. */
class SocksProbeTest {

    /** Accepts ONE connection on an ephemeral loopback port and
     *  runs [handler] against it on a daemon thread. Returns the
     *  port and the thread (join it to observe handler effects). */
    private fun serveOnce(handler: (Socket) -> Unit): Pair<Int, Thread> {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val t = Thread {
            try {
                server.accept().use(handler)
            } catch (_: Exception) {
                // Probe-side aborts land here; the assertions on
                // the probe result are the test.
            } finally {
                runCatching { server.close() }
            }
        }
        t.isDaemon = true
        t.start()
        return server.localPort to t
    }

    private fun readFully(socket: Socket, n: Int): ByteArray {
        val buf = ByteArray(n)
        var read = 0
        val input = socket.getInputStream()
        while (read < n) {
            val r = input.read(buf, read, n - read)
            if (r < 0) break
            read += r
        }
        return buf.copyOf(read)
    }

    @Test
    fun realSocks5NoAuthHandshakePassesAndSendsTheExactGreeting() {
        val greetingSeen = AtomicReference<ByteArray?>(null)
        val (port, server) = serveOnce { socket ->
            greetingSeen.set(readFully(socket, 3))
            socket.getOutputStream().apply {
                write(byteArrayOf(0x05, 0x00))
                flush()
            }
        }
        assertTrue(SocksProbe.probe(port, 2_000))
        server.join(5_000)
        assertTrue(
            "probe must greet with exactly 05 01 00",
            greetingSeen.get()?.contentEquals(byteArrayOf(0x05, 0x01, 0x00)) == true,
        )
    }

    @Test
    fun bareTcpListenerThatSaysNothingFails() {
        // THE F-01 defect shape: a listener that accepts TCP and
        // stays silent passed the old bare-connect probe. The
        // handshake probe must fail it (read timeout).
        val (port, server) = serveOnce { socket ->
            readFully(socket, 3)
            Thread.sleep(2_000)
        }
        assertFalse(SocksProbe.probe(port, 300))
        server.join(5_000)
    }

    @Test
    fun wrongReplyBytesFail() {
        // 0xFF = "no acceptable methods": a SOCKS5 speaker that
        // refuses no-auth is not a usable Tor proxy.
        val (port1, server1) = serveOnce { socket ->
            readFully(socket, 3)
            socket.getOutputStream().apply {
                write(byteArrayOf(0x05, 0xFF.toByte()))
                flush()
            }
        }
        assertFalse(SocksProbe.probe(port1, 2_000))
        server1.join(5_000)
        // A different protocol's banner is not a SOCKS5 reply.
        val (port2, server2) = serveOnce { socket ->
            readFully(socket, 3)
            socket.getOutputStream().apply {
                write(byteArrayOf(0x04, 0x00))
                flush()
            }
        }
        assertFalse(SocksProbe.probe(port2, 2_000))
        server2.join(5_000)
    }

    @Test
    fun truncatedReplyThenEofFails() {
        // One byte of a two-byte reply, then the peer hangs up:
        // the full-read loop must treat EOF as failure, never
        // as a partial pass.
        val (port, server) = serveOnce { socket ->
            readFully(socket, 3)
            socket.getOutputStream().apply {
                write(byteArrayOf(0x05))
                flush()
            }
        }
        assertFalse(SocksProbe.probe(port, 2_000))
        server.join(5_000)
    }

    @Test
    fun greetingReplyValidationIsExact() {
        assertTrue(SocksProbe.isValidGreetingReply(0x05, 0x00))
        assertFalse(SocksProbe.isValidGreetingReply(0x05, 0xFF.toByte()))
        assertFalse(SocksProbe.isValidGreetingReply(0x05, 0x02))
        assertFalse(SocksProbe.isValidGreetingReply(0x04, 0x00))
        assertFalse(SocksProbe.isValidGreetingReply(0x00, 0x00))
    }

    @Test
    fun invalidPortsFailWithoutTouchingTheNetwork() {
        assertFalse(SocksProbe.probe(0))
        assertFalse(SocksProbe.probe(-1))
        assertFalse(SocksProbe.probe(65_536))
        assertFalse(SocksProbe.probe(70_000))
    }

    @Test
    fun bothProcessesUseTheSharedHandshakeProbe() {
        // Source pin: the shipped wiring, not just the
        // mechanism. TorManager (main process) and TorActivity
        // (:tor) both call SocksProbe.probe, and neither file
        // still carries a bare-connect probe (Socket + connect +
        // isConnected) of its own.
        fun source(name: String): String {
            val path = listOf(
                File("src/main/java/net/sentinelsafeguard/browserapp/tor/$name"),
                File("app/src/main/java/net/sentinelsafeguard/browserapp/tor/$name"),
            ).firstOrNull { it.isFile }
            assertTrue("$name not found from ${File("").absolutePath}", path != null)
            return path!!.readText()
        }
        for (name in listOf("TorManager.kt", "TorActivity.kt")) {
            val src = source(name)
            assertTrue("$name must use the shared SocksProbe", src.contains("SocksProbe.probe"))
            assertFalse("$name must not keep a bare-connect probe", src.contains("isConnected"))
        }
        // The readiness rule's own wording names the handshake
        // (TorLogic codified "TCP connect probe" before F-01).
        assertTrue(source("TorLogic.kt").contains("SOCKS5 handshake probe"))
        assertEquals(3, SocksProbe.GREETING.size)
    }
}
