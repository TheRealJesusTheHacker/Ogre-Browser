package net.sentinelsafeguard.browserapp.tor

import java.net.InetSocketAddress
import java.net.Socket

// ---------------------------------------------------------------------------
// The live SOCKS5 handshake probe — the second half of the Tor
// readiness rule (TorLogic.kt). A real handshake, not a bare TCP
// connect: greet with [VER=5, NMETHODS=1, METHOD=0 (no auth)] and
// require the exact 2-byte reply [VER=5, METHOD=0], read in full.
// Anything else — a plain TCP listener that accepts and says
// nothing, a non-SOCKS service, a truncated reply, EOF, a timeout
// — is a probe failure, so READY (which also requires the
// daemon's circuit-built signal) cannot be held by a socket that
// merely accepts connections.
//
// ONE shared probe for both processes (1.3.1, audit F-01): the
// main process (TorManager's readiness probe) and the :tor
// process (TorActivity's candidate validation and its periodic
// re-probe while READY). Before 1.3.1 each process ran its own
// bare-TCP connect — the exact defect the desktop build fixed
// in its F3 — so a listener that accepted TCP but could not
// speak SOCKS5 passed as "Tor". The handshake logic here is
// ported from the desktop's SocksProbe.kt (ogre-103), unchanged
// in shape.
// ---------------------------------------------------------------------------

object SocksProbe {

    /** The SOCKS5 greeting: version 5, one method offered,
     *  method 0 = no authentication. */
    val GREETING: ByteArray = byteArrayOf(0x05, 0x01, 0x00)

    /** The reply half of the rule, pure: exactly [0x05, 0x00] —
     *  SOCKS version 5, "no authentication" accepted. Any other
     *  method byte (0xFF = no acceptable methods, a username/
     *  password demand, a different protocol's banner) fails. */
    fun isValidGreetingReply(first: Byte, second: Byte): Boolean =
        first == 0x05.toByte() && second == 0x00.toByte()

    /** Probes 127.0.0.1:[port] with the full handshake. The
     *  connect and the reply read share the [timeoutMs] budget
     *  shape the desktop probe uses (connect timeout, then the
     *  same value as the socket read timeout). Never throws. */
    fun probe(port: Int, timeoutMs: Int = 1_500): Boolean {
        if (port !in 1..65535) return false
        return runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                s.soTimeout = timeoutMs
                s.getOutputStream().apply {
                    write(GREETING)
                    flush()
                }
                val reply = ByteArray(2)
                var read = 0
                val input = s.getInputStream()
                while (read < reply.size) {
                    val n = input.read(reply, read, reply.size - read)
                    if (n < 0) return@runCatching false
                    read += n
                }
                isValidGreetingReply(reply[0], reply[1])
            }
        }.getOrDefault(false)
    }
}
