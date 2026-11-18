package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.tor.SocksProbe
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

// ---------------------------------------------------------------------------
// D-06 (Desktop 1.1.1): the F3 SOCKS5-handshake probe finally has
// its unit pin (the audit found no test in the tree called
// SocksProbe.probe, so a regression to a bare TCP connect would
// have been silent). Mirrors Android 1.3.1's SocksProbeTest: a
// genuine SOCKS5 no-auth greeter passes and sees the exact
// greeting; a bare TCP listener that accepts and says nothing —
// the shape a TCP-only probe would pass — fails; wrong and
// truncated replies fail; a dead port fails.
// ---------------------------------------------------------------------------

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
        // The regression this pin exists to catch: a listener
        // that accepts TCP and stays silent would pass a bare
        // connect probe. The handshake probe must fail it (read
        // timeout).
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
    fun deadAndInvalidPortsFail() {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val deadPort = socket.localPort
        socket.close()
        assertFalse(SocksProbe.probe(deadPort, 500))
        assertFalse(SocksProbe.probe(0, 200))
        assertFalse(SocksProbe.probe(-1, 200))
        assertFalse(SocksProbe.probe(65_536, 200))
    }
}
