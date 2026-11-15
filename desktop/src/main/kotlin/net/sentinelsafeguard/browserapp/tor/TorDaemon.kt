package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.desktop.DataDirs
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.jar.JarFile

// ---------------------------------------------------------------------------
// The bundled Tor daemon: payload extraction + process lifecycle.
//
// The payload (tor binary, its bundled libraries on Linux, GeoIP
// data) ships inside the app from the Tor Project's expert bundle
// FOR THIS PLATFORM — fetched and sha256-verified at BUILD time
// against the Tor Project's published sum (see
// desktop/build.gradle.kts); this code only unpacks it into the
// per-user data dir on first use and runs it. The daemon's ports
// are loopback-only, chosen fresh each start; its data directory
// (keys, state, control cookie, logs) lives under the app's own
// data dir and nowhere else. Pluggable transports are NOT
// bundled: this daemon makes vanilla Tor connections, and the
// app copy says so.
// ---------------------------------------------------------------------------

object TorPayload {
    /** True on Windows. The payload is platform-shaped — bundle,
     *  binary name and library set all differ — and the build
     *  provisions the host platform's expert bundle. Through
     *  1.0.1 the payload was the Linux bundle on every platform:
     *  on Windows the app extracted a Linux ELF named "tor" and
     *  CreateProcess refused it (error=193, "not a valid Win32
     *  application"), so Tor could never start there. */
    val isWindows: Boolean =
        System.getProperty("os.name").lowercase().contains("win")

    /** Expert-bundle identity for THIS platform; bump with the
     *  build's pinned bundle. */
    fun bundleMarker(windows: Boolean): String =
        "tor-expert-bundle-" +
            (if (windows) "windows-x86_64" else "linux-x86_64") + "-16.0.1"

    val BUNDLE_MARKER: String = bundleMarker(isWindows)

    /** The daemon executable inside the payload, per platform. */
    fun binaryRel(windows: Boolean): String =
        if (windows) "tor/tor.exe" else "tor/tor"

    val binaryRel: String = binaryRel(isWindows)

    /** The payload completeness contract, per platform. The
     *  Windows tor.exe is statically linked — its import table
     *  names only Windows system DLLs and the UCRT, and the
     *  expert bundle ships no DLLs for it — while the Linux
     *  daemon links its three bundled libraries from its own
     *  directory. */
    fun payloadFiles(windows: Boolean): List<String> =
        if (windows) {
            listOf("tor/tor.exe", "data/geoip", "data/geoip6")
        } else {
            listOf(
                "tor/tor",
                "tor/libcrypto.so.3",
                "tor/libssl.so.3",
                "tor/libevent-2.1.so.7",
                "data/geoip",
                "data/geoip6",
            )
        }

    private val FILES = payloadFiles(isWindows)

    /** Extracts the payload into [payloadDir] if not already there
     *  for this bundle; returns the payload root. Throws on any
     *  missing file — a half-extracted daemon must never start. */
    @Synchronized
    fun ensureExtracted(payloadDir: File): File {
        val marker = File(payloadDir, ".bundle")
        val binary = File(payloadDir, binaryRel)
        if (marker.exists() && marker.readText().trim() == BUNDLE_MARKER && binary.exists()) {
            return payloadDir
        }
        payloadDir.mkdirs()
        val location = TorPayload::class.java.protectionDomain?.codeSource?.location
        val jarFile = location?.let { runCatching { File(it.toURI()) }.getOrNull() }
        if (jarFile != null && jarFile.isFile) {
            JarFile(jarFile).use { jar ->
                val entries = jar.entries().toList()
                    .filter { it.name.startsWith("tor-dist/") && !it.isDirectory }
                check(entries.isNotEmpty()) { "tor payload missing from the app jar" }
                for (entry in entries) {
                    val rel = entry.name.removePrefix("tor-dist/")
                    val out = File(payloadDir, rel)
                    out.parentFile?.mkdirs()
                    jar.getInputStream(entry).use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
        } else {
            // Dev-run fallback: loose classpath resources.
            for (rel in FILES) {
                val stream = TorPayload::class.java.getResourceAsStream("/tor-dist/$rel")
                    ?: throw IllegalStateException("tor payload resource missing: $rel")
                val out = File(payloadDir, rel)
                out.parentFile?.mkdirs()
                stream.use { input -> out.outputStream().use { input.copyTo(it) } }
            }
        }
        for (rel in FILES) {
            check(File(payloadDir, rel).exists()) { "tor payload incomplete: $rel" }
        }
        binary.setExecutable(true)
        marker.writeText(BUNDLE_MARKER)
        return payloadDir
    }
}

/** A running daemon process and the ports it was given. */
class TorDaemon private constructor(
    val process: Process,
    val socksPort: Int,
    val controlPort: Int,
    val dataDir: File,
) {
    val cookieFile: File get() = File(dataDir, "control_auth_cookie")
    val isAlive: Boolean get() = process.isAlive

    fun exitCodeOrNull(): Int? = if (process.isAlive) null else process.exitValue()

    /** SIGTERM: tor shuts down cleanly on it. Escalates to a hard
     *  kill only if the daemon does not exit promptly. */
    fun stop() {
        if (!process.isAlive) return
        process.destroy()
        val done = runCatching {
            process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        }.getOrDefault(false)
        if (!done && process.isAlive) process.destroyForcibly()
    }

    companion object {
        /** Starts the daemon from the extracted payload. All
         *  listeners are loopback; ports are freshly chosen. */
        fun start(dirs: DataDirs, payloadDir: File): TorDaemon {
            val socksPort = freeLoopbackPort()
            val controlPort = freeLoopbackPort()
            val dataDir = dirs.torDataDir.apply { mkdirs() }
            val binary = File(payloadDir, TorPayload.binaryRel)
            val torDir = File(payloadDir, "tor")
            val pb = ProcessBuilder(
                binary.absolutePath,
                "--DataDirectory", dataDir.absolutePath,
                "--SocksPort", "127.0.0.1:$socksPort",
                "--ControlPort", "127.0.0.1:$controlPort",
                "--CookieAuthentication", "1",
                "--GeoIPFile", File(payloadDir, "data/geoip").absolutePath,
                "--GeoIPv6File", File(payloadDir, "data/geoip6").absolutePath,
                "--Log", "notice file ${File(dataDir, "tor.log").absolutePath}",
            )
            // On Linux the daemon links its OWN bundled libraries
            // (the expert bundle ships them beside the binary).
            // On Windows there is nothing to point at: tor.exe is
            // statically linked and resolves the system DLLs it
            // does use from its own directory + the system paths.
            if (!TorPayload.isWindows) {
                pb.environment()["LD_LIBRARY_PATH"] = torDir.absolutePath
            }
            pb.redirectErrorStream(true)
            pb.redirectOutput(File(dataDir, "tor-stdout.log"))
            val process = pb.start()
            return TorDaemon(process, socksPort, controlPort, dataDir)
        }

        private fun freeLoopbackPort(): Int =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }
}
