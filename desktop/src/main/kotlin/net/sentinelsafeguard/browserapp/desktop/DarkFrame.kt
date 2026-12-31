package net.sentinelsafeguard.browserapp.desktop

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import net.sentinelsafeguard.browserapp.ui.theme.SentinelBlack
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainerHigh
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

// ---------------------------------------------------------------------------
// The Windows title bar in the browser's own colors. Java never tells
// Windows that a window is dark, so through 1.6.2 a white bar sat on
// top of the near-black chrome, also with Windows set to dark.
//
// Cosmetic by contract: Windows 10 knows only the dark switch and
// refuses the colors, older builds refuse both, and other systems are
// left alone. None of that may ever stop a window from opening.
// ---------------------------------------------------------------------------

internal interface DwmApi : Library {
    fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
}

internal object DarkFrame {
    private const val USE_IMMERSIVE_DARK_MODE = 20
    private const val BORDER_COLOR = 34
    private const val CAPTION_COLOR = 35
    private const val TEXT_COLOR = 36

    /** Windows wants 0x00BBGGRR. */
    fun colorRef(color: Color): Int {
        val argb = color.toArgb()
        return ((argb and 0xFF) shl 16) or (argb and 0xFF00) or ((argb shr 16) and 0xFF)
    }

    /** Before the window is first shown, so the bar is never seen white. */
    fun install(window: ComposeWindow) {
        window.background = java.awt.Color(SentinelBlack.toArgb())
        if (DefaultBrowserLogic.osKind(System.getProperty("os.name") ?: "") != OsKind.WINDOWS) return
        if (window.isDisplayable) {
            apply(window)
            return
        }
        window.addHierarchyListener(object : HierarchyListener {
            override fun hierarchyChanged(e: HierarchyEvent) {
                if (e.changeFlags and HierarchyEvent.DISPLAYABILITY_CHANGED.toLong() == 0L) return
                if (!window.isDisplayable) return
                window.removeHierarchyListener(this)
                apply(window)
            }
        })
    }

    private fun apply(window: ComposeWindow) {
        runCatching {
            val dwm = Native.load("dwmapi", DwmApi::class.java)
            val hwnd = Pointer(window.windowHandle)
            fun set(attribute: Int, value: Int) = dwm.DwmSetWindowAttribute(hwnd, attribute, IntByReference(value), 4)
            set(USE_IMMERSIVE_DARK_MODE, 1)
            set(CAPTION_COLOR, colorRef(SentinelBlack))
            set(TEXT_COLOR, colorRef(SentinelText))
            set(BORDER_COLOR, colorRef(SentinelContainerHigh))
        }.onFailure { System.err.println("ogre-window: title bar keeps the system color: $it") }
    }
}
