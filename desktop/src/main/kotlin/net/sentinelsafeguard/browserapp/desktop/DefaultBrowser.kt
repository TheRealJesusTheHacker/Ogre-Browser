package net.sentinelsafeguard.browserapp.desktop

// ---------------------------------------------------------------------------
// Default-browser helper (Desktop 1.1.0) — OS choice logic is PURE
// and unit-tested; only the thin process calls are side-effecting.
//
// Linux: the freedesktop way — `xdg-settings get/set
// default-web-browser` with this app's .desktop file
// (ogre-browser.desktop, written per user by OsRegistrar since
// 1.6.1 — the .deb's generated entry has no scheme handlers). A set is always verified by reading the
// value back; the reported status is what the read-back says.
//
// Windows: there is NO supported silent way to set the default
// browser — Windows deliberately requires the user to confirm in
// Settings. This helper therefore never pretends otherwise: the
// action opens ms-settings:defaultapps and the copy says Windows
// requires the user to confirm Ogre there. Status, when it can be
// read at all, comes from the http scheme's UserChoice ProgId in
// the registry; an unreadable or unrecognised ProgId is reported
// as UNKNOWN, never guessed.
// ---------------------------------------------------------------------------

enum class OsKind { LINUX, WINDOWS, MAC, OTHER }

enum class DefaultState { IS_DEFAULT, NOT_DEFAULT, UNKNOWN }

data class DefaultBrowserStatus(
    val state: DefaultState,
    /** What the OS currently reports (a .desktop file name on
     *  Linux, a ProgId on Windows), or null when unreadable. */
    val reported: String?,
    val detail: String,
)

sealed interface SetDefaultResult {
    /** Linux: set ran and the read-back confirms Ogre. */
    data object Verified : SetDefaultResult

    /** Linux: set ran but the read-back does not confirm Ogre. */
    data class NotVerified(val status: DefaultBrowserStatus) : SetDefaultResult

    /** Windows: Settings was opened; the user must confirm there. */
    data object NeedsUserConfirmationInSettings : SetDefaultResult

    data class Failed(val detail: String) : SetDefaultResult
}

object DefaultBrowserLogic {
    /** The handler entry OsRegistrar writes to
     *  ~/.local/share/applications (Desktop 1.6.1). */
    const val DESKTOP_FILE = "ogre-browser.desktop"

    const val WINDOWS_SETTINGS_URI = "ms-settings:defaultapps"

    /** ProgIds that mean Ogre on Windows. Since Desktop 1.6.1 the
     *  app registers OgreBrowserHTML itself (OsRegistration.kt),
     *  so picking Ogre in Default Apps reads back as IS_DEFAULT. */
    val WINDOWS_OGRE_PROG_IDS = setOf("OgreBrowserHTML", "Ogre Browser", "ogre-browser")

    fun osKind(osName: String): OsKind {
        val name = osName.lowercase()
        return when {
            name.contains("win") -> OsKind.WINDOWS
            name.contains("linux") -> OsKind.LINUX
            name.contains("mac") || name.contains("darwin") -> OsKind.MAC
            else -> OsKind.OTHER
        }
    }

    // -- command shapes (pure, pinned by tests) ----------------------

    fun linuxGetCommand(): List<String> =
        listOf("xdg-settings", "get", "default-web-browser")

    fun linuxSetCommand(desktopFile: String = DESKTOP_FILE): List<String> =
        listOf("xdg-settings", "set", "default-web-browser", desktopFile)

    /** Opens Default Apps on Ogre's own page (1.6.1). */
    fun windowsSettingsCommand(): List<String> =
        listOf("cmd", "/c", "start", "", OsRegistrationLogic.WINDOWS_APP_SETTINGS_URI)

    fun windowsUserChoiceCommand(): List<String> = listOf(
        "reg", "query",
        "HKCU\\Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\http\\UserChoice",
        "/v", "ProgId",
    )

    // -- status classification (pure, pinned by tests) ---------------

    fun linuxStatus(xdgOutput: String?, desktopFile: String = DESKTOP_FILE): DefaultBrowserStatus {
        val reported = xdgOutput?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DefaultBrowserStatus(
                DefaultState.UNKNOWN, null,
                "xdg-settings returned no default-web-browser value.",
            )
        return if (reported == desktopFile) {
            DefaultBrowserStatus(DefaultState.IS_DEFAULT, reported, "Ogre is the default browser.")
        } else {
            DefaultBrowserStatus(
                DefaultState.NOT_DEFAULT, reported,
                "The default browser is currently $reported.",
            )
        }
    }

    /** Extracts the ProgId from `reg query ... /v ProgId` output
     *  ("    ProgId    REG_SZ    ChromeHTML"), or null. */
    fun parseWindowsProgId(regOutput: String?): String? {
        if (regOutput.isNullOrBlank()) return null
        for (line in regOutput.lineSequence()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 3 && parts[0].equals("ProgId", ignoreCase = true)) {
                return parts.drop(2).joinToString(" ")
            }
        }
        return null
    }

    fun windowsStatus(regOutput: String?): DefaultBrowserStatus {
        val progId = parseWindowsProgId(regOutput)
            ?: return DefaultBrowserStatus(
                DefaultState.UNKNOWN, null,
                "Windows did not report an http UserChoice ProgId.",
            )
        return if (progId in WINDOWS_OGRE_PROG_IDS) {
            DefaultBrowserStatus(DefaultState.IS_DEFAULT, progId, "Ogre is the default browser.")
        } else {
            DefaultBrowserStatus(
                DefaultState.NOT_DEFAULT, progId,
                "The default http handler is currently $progId.",
            )
        }
    }
}

/** The side-effecting shell: runs the pure logic's commands through
 *  an injectable runner so tests can drive it without a real OS. */
class DefaultBrowserHelper(
    private val osName: String = System.getProperty("os.name") ?: "",
    private val runner: (List<String>) -> String? = ::runProcess,
    /** Registers Ogre with the OS before a set (no-op on a dev run). */
    private val registrar: OsRegistrar = OsRegistrar(osName = osName),
) {
    val osKind: OsKind get() = DefaultBrowserLogic.osKind(osName)

    fun status(): DefaultBrowserStatus = when (osKind) {
        OsKind.LINUX -> DefaultBrowserLogic.linuxStatus(
            runCatching { runner(DefaultBrowserLogic.linuxGetCommand()) }.getOrNull(),
        )
        OsKind.WINDOWS -> DefaultBrowserLogic.windowsStatus(
            runCatching { runner(DefaultBrowserLogic.windowsUserChoiceCommand()) }.getOrNull(),
        )
        else -> DefaultBrowserStatus(
            DefaultState.UNKNOWN, null,
            "Default-browser status is not available on this system.",
        )
    }

    fun setAsDefault(): SetDefaultResult = when (osKind) {
        OsKind.LINUX -> {
            registrar.ensureRegistered()
            val ran = runCatching { runner(DefaultBrowserLogic.linuxSetCommand()); true }
                .getOrDefault(false)
            if (!ran) {
                SetDefaultResult.Failed("xdg-settings could not be run.")
            } else {
                val after = status()
                if (after.state == DefaultState.IS_DEFAULT) {
                    SetDefaultResult.Verified
                } else {
                    SetDefaultResult.NotVerified(after)
                }
            }
        }
        OsKind.WINDOWS -> {
            // Never a silent set: open Default Apps and let the
            // user confirm — that is the only route Windows allows.
            // Register first so Ogre is in the list to pick.
            registrar.ensureRegistered()
            val opened = runCatching {
                runner(DefaultBrowserLogic.windowsSettingsCommand()); true
            }.getOrDefault(false)
            if (opened) {
                SetDefaultResult.NeedsUserConfirmationInSettings
            } else {
                SetDefaultResult.Failed("Could not open Windows Default Apps settings.")
            }
        }
        else -> SetDefaultResult.Failed("Setting the default browser is not supported on this system.")
    }

    companion object {
        private fun runProcess(command: List<String>): String? {
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            return if (process.waitFor() == 0) out else out.ifBlank { null }
        }
    }
}
