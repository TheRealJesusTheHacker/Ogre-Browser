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

    /** Chromium's own rules for WebSockets (engine/SocketShield). */
    val shieldsDir: File = File(root, "shields")

    /** Where the bundled Chromium engine is extracted on first run. */
    val jcefDir: File = File(root, "jcef")

    /** The Tor payload (extracted daemon + libs + GeoIP) ... */
    val torPayloadDir: File = File(root, "tor")

    /** ... and the daemon's own data directory (keys, state, logs). */
    val torDataDir: File = File(torPayloadDir, "data")

    /** The Tor SESSION directory (Desktop 1.0.3's second-process
     *  design): everything the main process and the Tor child
     *  process exchange lives here — the tab hand-off files
     *  (tor-session.json out, tor-session-live.json back), the
     *  port file, the command list, the stop marker, the child's
     *  status file and log — plus the child's OWN engine profile
     *  and engine install below. The directory is wiped and
     *  recreated for every Tor session, and the child's profile
     *  inside it is wiped again when the child exits: Tor storage
     *  never outlives its session and never touches the normal
     *  profile in either direction. */
    val torSessionDir: File = File(root, "tor-session")

    /** The Tor child's CEF root (its user-data/cache directory —
     *  separate from [cefRoot] by construction). */
    val torChildCefRoot: File = File(torSessionDir, "cef")

    /** The Tor child's own JCEF natives install (separate so two
     *  processes never extract into the same tree). */
    val torChildJcefDir: File = File(torSessionDir, "jcef")

    /** The Tor child's CEF log, inside the session directory. */
    val torChildCefLog: File = File(torSessionDir, "cef.log")

    /** CEF's log file (warning level; the engine's own diagnostics). */
    val cefLog: File = File(root, "cef.log")

    /** Asked for on first use: finding it runs xdg-user-dir, and
     *  the search for that program (absent on Windows) read the
     *  whole PATH from disk at every start. */
    val downloadsDir: File by lazy { resolveDownloadsDir() }

    init {
        storesDir.mkdirs()
        cefRoot.mkdirs()
        torDataDir.mkdirs()
    }

    companion object {
        /** Builds the dirs for an explicit root — the Tor child
         *  process derives its root from its session directory
         *  (the session dir's parent), so both processes agree
         *  on every path by construction. */
        fun forRoot(root: File): DataDirs = DataDirs(root)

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
