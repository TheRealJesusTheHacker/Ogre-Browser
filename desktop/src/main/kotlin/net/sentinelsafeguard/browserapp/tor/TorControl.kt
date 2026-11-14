package net.sentinelsafeguard.browserapp.tor

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

// ---------------------------------------------------------------------------
// A minimal Tor control-protocol client (the desktop daemon is a
// separate process, so the Android build's library binder path
// does not exist here — the protocol itself is the same one the
// shared TorConnections parsers were written against).
// Cookie authentication only; the cookie file never leaves the
// daemon's data directory and is never logged. Every failure is a
// TorControlException carrying the daemon's own reply line or the
// I/O error — callers stage it into the shared TorFailure model.
// ---------------------------------------------------------------------------

class TorControlException(message: String) : Exception(message)

class TorControl private constructor(
    private val socket: Socket,
    private val reader: BufferedReader,
    private val writer: OutputStreamWriter,
) : AutoCloseable {

    /** GETINFO one key; returns the value payload (multi-line
     *  values joined with \n), or null when the daemon answers
     *  with an error for that key (callers render "unavailable"). */
    @Synchronized
    fun getInfo(key: String): String? {
        send("GETINFO $key")
        val (code, lines) = readReply()
        if (code != 250) return null
        // Single-line form: "250-key=value"; data form returns the
        // payload lines. readReply normalizes both to payload lines.
        val first = lines.firstOrNull() ?: return ""
        val prefix = "$key="
        return if (first.startsWith(prefix)) {
            (listOf(first.removePrefix(prefix)) + lines.drop(1)).joinToString("\n")
        } else {
            lines.joinToString("\n")
        }
    }

    /** The daemon's bootstrap progress (0-100) from
     *  status/bootstrap-phase, or null when unparseable. 100 with
     *  TAG=done is the daemon's "a circuit is built" signal — the
     *  desktop equivalent of the Android STATUS broadcast ON. */
    fun bootstrapProgress(): Int? {
        val reply = getInfo("status/bootstrap-phase") ?: return null
        val m = Regex("PROGRESS=(\\d+)").find(reply) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    fun bootstrapDone(): Boolean {
        val reply = getInfo("status/bootstrap-phase") ?: return false
        return Regex("PROGRESS=(\\d+)").find(reply)?.groupValues?.get(1) == "100" &&
            reply.contains("TAG=done")
    }

    private fun send(line: String) {
        try {
            writer.write(line + "\r\n")
            writer.flush()
        } catch (e: Exception) {
            throw TorControlException("control write failed: ${e.message}")
        }
    }

    /** Reads one reply: returns (final code, payload lines).
     *  Handles "250-key=value", "250+key=" data blocks terminated
     *  by a lone ".", and trailing "250 OK". */
    private fun readReply(): Pair<Int, List<String>> {
        val payload = mutableListOf<String>()
        var inData = false
        while (true) {
            val line = try {
                reader.readLine()
            } catch (e: Exception) {
                throw TorControlException("control read failed: ${e.message}")
            } ?: throw TorControlException("control connection closed by the daemon")
            if (inData) {
                if (line == ".") {
                    inData = false
                } else {
                    payload += line.removePrefix("..")
                }
                continue
            }
            if (line.length < 4) throw TorControlException("malformed control reply: $line")
            val code = line.substring(0, 3).toIntOrNull()
                ?: throw TorControlException("malformed control reply: $line")
            val sep = line[3]
            val rest = line.substring(4)
            when {
                sep == '+' -> {
                    payload += rest
                    inData = true
                }
                sep == '-' -> payload += rest
                sep == ' ' -> {
                    if (rest != "OK" && rest.isNotEmpty()) payload += rest
                    if (code != 250) {
                        throw TorControlException("daemon refused: $line")
                    }
                    return code to payload
                }
                else -> throw TorControlException("malformed control reply: $line")
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        /** Connects to 127.0.0.1:[port] and authenticates with the
         *  daemon's cookie file. Throws TorControlException. */
        fun connect(port: Int, cookieFile: File, timeoutMs: Int = 5_000): TorControl {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                socket.soTimeout = 10_000
            } catch (e: Exception) {
                throw TorControlException("control connect failed: ${e.message}")
            }
            val control = TorControl(
                socket,
                BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)),
                OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8),
            )
            val cookie = try {
                cookieFile.readBytes()
            } catch (e: Exception) {
                control.close()
                throw TorControlException("control cookie unreadable: ${e.message}")
            }
            val hex = cookie.joinToString("") { "%02X".format(it) }
            try {
                control.send("AUTHENTICATE $hex")
                val (code, _) = control.readReply()
                if (code != 250) throw TorControlException("authentication refused")
            } catch (e: TorControlException) {
                control.close()
                throw e
            }
            return control
        }
    }
}

/** Assembles the connections snapshot from the daemon, exactly the
 *  Android fetcher's shape: circuit-status + stream-status, then
 *  per-relay ns/id (fallback desc/id) for the OR address and
 *  ip-to-country for the country — nulls stay null and render as
 *  unavailable. Synchronous: call from a worker thread. */
fun fetchConnections(control: TorControl): ConnectionsSnapshot {
    val circuits = TorConnectionsParsing.parseCircuitStatus(
        runCatching { control.getInfo("circuit-status") }.getOrNull(),
    )
    val streams = TorConnectionsParsing.parseStreamStatus(
        runCatching { control.getInfo("stream-status") }.getOrNull(),
    )
    val enriched = circuits.map { circuit ->
        circuit.copy(
            hops = circuit.hops.map { relay ->
                val ns = runCatching { control.getInfo("ns/id/${relay.fingerprint}") }.getOrNull()
                var ip = TorConnectionsParsing.parseOrAddressFromNs(ns)
                if (ip == null) {
                    val desc = runCatching {
                        control.getInfo("desc/id/${relay.fingerprint}")
                    }.getOrNull()
                    ip = TorConnectionsParsing.parseOrAddressFromDesc(desc)
                }
                val country = ip?.let {
                    TorConnectionsParsing.parseCountry(
                        runCatching { control.getInfo("ip-to-country/$it") }.getOrNull(),
                    )
                }
                TorConnectionsParsing.enrich(relay, ip, country)
            },
        )
    }
    return ConnectionsSnapshot(enriched, streams)
}
