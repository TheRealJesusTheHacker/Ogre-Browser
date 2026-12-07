package net.sentinelsafeguard.browserapp.desktop

import java.io.File

// ---------------------------------------------------------------------------
// OS browser registration (Desktop 1.6.1). Through 1.6.0 neither
// package told the OS that Ogre is a web browser: the Windows
// installer wrote no ProgId / Capabilities, and the .deb's
// generated menu entry carried no x-scheme-handler MimeType (the
// packaging/ogre-browser.desktop file was never installed). So
// "Set as default browser" could not work — Windows Default Apps
// never listed Ogre, and xdg-settings had no handler to point at.
//
// Now the INSTALLED app registers itself, per user and without
// admin rights, at every launch (idempotent and cheap):
//
//  - Windows: the standard "registered browser" keys under HKCU —
//    ProgId OgreBrowserHTML (open command = the launcher + "%1"),
//    StartMenuInternet\Ogre Browser\Capabilities with http/https
//    URLAssociations, and RegisteredApplications\OgreBrowser. One
//    `reg import` of a generated .reg file (no per-value argument
//    quoting to get wrong). Windows still requires the USER to
//    pick Ogre in Default Apps; now Ogre is there to pick, and the
//    Settings link opens straight on Ogre's own page.
//  - Linux: ~/.local/share/applications/ogre-browser.desktop with
//    Exec "<launcher>" %u and the http/https scheme MimeTypes, so
//    `xdg-settings set default-web-browser ogre-browser.desktop`
//    has a real handler. jpackage's own menu entry (installed from
//    <install>/lib/*.desktop) is masked with a per-user Hidden=true
//    override of the same id, so the menu shows one Ogre, not two.
//
// Only a packaged launch registers (the jpackage launcher sets
// jpackage.app-path); a dev run from Gradle never touches the OS.
// The generated text is PURE and pinned by tests.
// ---------------------------------------------------------------------------

object OsRegistrationLogic {
    const val PROG_ID = "OgreBrowserHTML"
    const val CLIENT_NAME = "Ogre Browser"
    const val REGISTERED_APP = "OgreBrowser"
    const val CAPABILITIES_PATH = "Software\\Clients\\StartMenuInternet\\$CLIENT_NAME\\Capabilities"

    /** Opens Default Apps directly on Ogre's page (Windows 11);
     *  older builds ignore the query and open Default Apps. */
    const val WINDOWS_APP_SETTINGS_URI = "ms-settings:defaultapps?registeredAppUser=$REGISTERED_APP"

    const val LINUX_MIME_TYPES = "x-scheme-handler/http;x-scheme-handler/https;"

    /** .reg string escaping: backslash and double quote. */
    fun regEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    fun windowsRegFile(exe: String): String {
        val icon = regEscape("$exe,0")
        val open = regEscape("\"$exe\" \"%1\"")
        val cls = "HKEY_CURRENT_USER\\Software\\Classes\\$PROG_ID"
        val client = "HKEY_CURRENT_USER\\Software\\Clients\\StartMenuInternet\\$CLIENT_NAME"
        return buildString {
            appendLine("Windows Registry Editor Version 5.00")
            appendLine()
            appendLine("[$cls]")
            appendLine("@=\"Ogre Browser Web Page\"")
            appendLine("\"URL Protocol\"=\"\"")
            appendLine()
            appendLine("[$cls\\Application]")
            appendLine("\"ApplicationName\"=\"$CLIENT_NAME\"")
            appendLine("\"ApplicationIcon\"=\"$icon\"")
            appendLine("\"ApplicationCompany\"=\"Sentinel Safeguard LLC\"")
            appendLine()
            appendLine("[$cls\\DefaultIcon]")
            appendLine("@=\"$icon\"")
            appendLine()
            appendLine("[$cls\\shell\\open\\command]")
            appendLine("@=\"$open\"")
            appendLine()
            appendLine("[$client]")
            appendLine("@=\"$CLIENT_NAME\"")
            appendLine()
            appendLine("[$client\\Capabilities]")
            appendLine("\"ApplicationName\"=\"$CLIENT_NAME\"")
            appendLine("\"ApplicationDescription\"=\"Privacy-first browser with built-in ad blocking and Tor tabs.\"")
            appendLine("\"ApplicationIcon\"=\"$icon\"")
            appendLine()
            appendLine("[$client\\Capabilities\\StartMenu]")
            appendLine("\"StartMenuInternet\"=\"$CLIENT_NAME\"")
            appendLine()
            appendLine("[$client\\Capabilities\\URLAssociations]")
            appendLine("\"http\"=\"$PROG_ID\"")
            appendLine("\"https\"=\"$PROG_ID\"")
            appendLine()
            appendLine("[$client\\DefaultIcon]")
            appendLine("@=\"$icon\"")
            appendLine()
            appendLine("[$client\\shell\\open\\command]")
            appendLine("@=\"${regEscape("\"$exe\"")}\"")
            appendLine()
            appendLine("[HKEY_CURRENT_USER\\Software\\RegisteredApplications]")
            appendLine("\"$REGISTERED_APP\"=\"${regEscape(CAPABILITIES_PATH)}\"")
        }
    }

    /** Desktop Entry Exec quoting: the path in double quotes with
     *  \ " ` $ escaped (freedesktop spec), then %u for the link. */
    fun desktopExec(launcher: String): String {
        val q = launcher.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("`", "\\`").replace("$", "\\$")
        return "\"$q\" %u"
    }

    fun linuxDesktopEntry(launcher: String, icon: String?): String = buildString {
        appendLine("[Desktop Entry]")
        appendLine("Type=Application")
        appendLine("Version=1.0")
        appendLine("Name=Ogre Browser")
        appendLine("GenericName=Web Browser")
        appendLine("Comment=Privacy-first browser from Sentinel Safeguard LLC")
        appendLine("Exec=${desktopExec(launcher)}")
        if (!icon.isNullOrBlank()) appendLine("Icon=$icon")
        appendLine("Terminal=false")
        appendLine("Categories=Network;WebBrowser;")
        appendLine("MimeType=$LINUX_MIME_TYPES")
        appendLine("StartupNotify=true")
        appendLine("StartupWMClass=net-sentinelsafeguard-browserapp-desktop-MainKt")
    }

    /** Per-user mask for jpackage's own menu entry (same id). */
    fun linuxHiddenEntry(): String =
        "[Desktop Entry]\nType=Application\nName=Ogre Browser\nHidden=true\n"
}

/** The side-effecting shell around [OsRegistrationLogic]. */
class OsRegistrar(
    private val osName: String = System.getProperty("os.name") ?: "",
    /** The packaged launcher, or null for a dev run (no registration). */
    private val launcher: String? = System.getProperty("jpackage.app-path"),
    private val runner: (List<String>) -> String? = { cmd ->
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() == 0) out else null
    },
    private val applicationsDir: File = linuxApplicationsDir(),
    private val tempDir: File = File(System.getProperty("java.io.tmpdir")),
) {
    val osKind: OsKind get() = DefaultBrowserLogic.osKind(osName)

    /** True when this run can register (a packaged launch). */
    val canRegister: Boolean get() = !launcher.isNullOrBlank() && osKind in setOf(OsKind.WINDOWS, OsKind.LINUX)

    /** Writes the registration; returns true when it was written.
     *  Never throws — a failure leaves the OS as it was. */
    fun ensureRegistered(): Boolean {
        val exe = launcher?.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            when (osKind) {
                OsKind.WINDOWS -> registerWindows(exe)
                OsKind.LINUX -> registerLinux(exe)
                else -> false
            }
        }.getOrDefault(false)
    }

    private fun registerWindows(exe: String): Boolean {
        val reg = File.createTempFile("ogre-register-", ".reg", tempDir)
        return try {
            // .reg files are UTF-16LE with a BOM (regedit's own format).
            reg.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
                OsRegistrationLogic.windowsRegFile(exe).replace("\n", "\r\n").toByteArray(Charsets.UTF_16LE))
            runner(listOf("reg", "import", reg.absolutePath)) != null
        } finally {
            reg.delete()
        }
    }

    private fun registerLinux(exe: String): Boolean {
        val install = File(exe).parentFile?.parentFile
        val lib = install?.let { File(it, "lib") }
        val icon = lib?.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.minByOrNull { it.name }?.absolutePath
        applicationsDir.mkdirs()
        val mine = File(applicationsDir, DefaultBrowserLogic.DESKTOP_FILE)
        val entry = OsRegistrationLogic.linuxDesktopEntry(exe, icon)
        if (!mine.isFile || mine.readText() != entry) mine.writeText(entry)
        lib?.listFiles { f -> f.isFile && f.name.endsWith(".desktop") }
            ?.filter { it.name != DefaultBrowserLogic.DESKTOP_FILE }
            ?.forEach { packaged ->
                val mask = File(applicationsDir, packaged.name)
                if (!mask.exists()) mask.writeText(OsRegistrationLogic.linuxHiddenEntry())
            }
        runCatching { runner(listOf("update-desktop-database", applicationsDir.absolutePath)) }
        return true
    }

    companion object {
        fun linuxApplicationsDir(): File {
            val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            val base = if (xdg != null) File(xdg) else File(System.getProperty("user.home"), ".local/share")
            return File(base, "applications")
        }
    }
}
