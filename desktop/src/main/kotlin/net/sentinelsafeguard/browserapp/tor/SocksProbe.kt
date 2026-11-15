package net.sentinelsafeguard.browserapp.tor

import java.net.InetSocketAddress
import java.net.Socket

// ---------------------------------------------------------------------------
// The live SOCKS5 handshake probe — the second half of the Tor
// readiness rule (TorLogic.kt). A real handshake, not a bare TCP
// connect: greet with [VER=5, NMETHODS=1, METHOD=0 (no auth)] and
// require the exact reply [VER=5, METHOD=0]. Anything else — a
// plain TCP listener, a dead circuit behind a live socket, a
// non-SOCKS service — is a probe failure, so READY (which also
// requires the daemon's circuit-built signal) cannot be held by a
// socket that merely accepts connections.
//
// Shared by the main process (DesktopTorManager's readiness loop)
// and the Tor child process (its fail-closed self-guard: a proxy
// that stops answering is a dead transport, and the child tears
// its session down rather than browse against a dead proxy).
// ---------------------------------------------------------------------------

object SocksProbe {
    fun probe(port: Int, timeoutMs: Int = 1_000): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = timeoutMs
            s.getOutputStream().apply {
                write(byteArrayOf(0x05, 0x01, 0x00))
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
            reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
        }
    }.getOrDefault(false)
}
