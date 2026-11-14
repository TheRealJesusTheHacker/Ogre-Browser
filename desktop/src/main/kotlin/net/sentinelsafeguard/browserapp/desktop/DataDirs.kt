package net.sentinelsafeguard.browserapp.desktop

import java.io.File

// ---------------------------------------------------------------------------
// Where the desktop edition keeps its data: one per-user directory
// (XDG data home on Linux). Everything the app persists lives under
// it — the JSON stores, the engine cache, the extracted engine, the
// Tor daemon and its data directory. Nothing is written anywhere
// else except the files the user downloads (the system Downloads
// folder, the same contract as the Android edition).
// ---------------------------------------------------------------------------

class DataDirs private constructor(val root: File) {
    /** The shared JSON stores (bookmarks/history/downloads/settings/sites). */
    val storesDir: File = File(root, "stores")

    /** CEF root cache dir (the normal context's on-disk storage). */
    val cefRoot: File = File(root, "cef")

    /** Where the bundled Chromium engine is extracted on first run. */
    val jcefDir: File = File(root, "jcef")

    /** The Tor payload (extracted daemon + libs + GeoIP) ... */
    val torPayloadDir: File = File(root, "tor")

    /** ... and the daemon's own data directory (keys, state, logs). */
    val torDataDir: File = File(torPayloadDir, "data")

    /** CEF's log file (warning level; the engine's own diagnostics). */
    val cefLog: File = File(root, "cef.log")

    val downloadsDir: File = resolveDownloadsDir()

    init {
        storesDir.mkdirs()
        cefRoot.mkdirs()
        torDataDir.mkdirs()
    }

    companion object {
        fun resolve(): DataDirs {
            val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            val base = if (xdg != null) File(xdg)
            else File(System.getProperty("user.home"), ".local/share")
            return DataDirs(File(base, "ogre-browser"))
        }

        private fun resolveDownloadsDir(): File {
            val home = File(System.getProperty("user.home"))
            val xdg = runCatching {
                ProcessBuilder("xdg-user-dir", "DOWNLOAD")
                    .start().inputStream.bufferedReader().readLine()?.trim()
            }.getOrNull()
            val dir = if (!xdg.isNullOrBlank()) File(xdg) else File(home, "Downloads")
            return dir.apply { mkdirs() }
        }
    }
}
