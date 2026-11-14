package net.sentinelsafeguard.browserapp.desktop

import java.util.Locale

// ---------------------------------------------------------------------------
// String resolution for the desktop chrome: the SAME generated
// EN/ES tables the Android app ships (parsed from its strings.xml
// at build time), overlaid with the desktop-only copy in
// DesktopCopy. Locale comes from the system, like the phone.
// ---------------------------------------------------------------------------

object Strings {
    private val spanish: Boolean = Locale.getDefault().language == "es"
    private val shared: Map<String, String> =
        if (spanish) GeneratedStrings.ES else GeneratedStrings.EN
    private val desktop: Map<String, String> =
        if (spanish) DesktopCopy.ES else DesktopCopy.EN

    /** Raw string; %% collapses to % the way Android renders it. */
    fun get(key: String): String =
        (desktop[key] ?: shared[key] ?: key).replace("%%", "%")

    /** String.format over the raw string (%1$s / %1$d family). */
    fun fmt(key: String, vararg args: Any): String =
        String.format(Locale.getDefault(), desktop[key] ?: shared[key] ?: key, *args)
}
