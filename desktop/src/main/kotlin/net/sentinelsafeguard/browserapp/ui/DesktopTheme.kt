package net.sentinelsafeguard.browserapp.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import net.sentinelsafeguard.browserapp.ui.theme.SentinelTheme
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText

/** The shared theme plus the default text and icon color. Material3
 *  takes that color from the nearest Surface and falls back to
 *  BLACK where there is none. The phone's screens sit in Surfaces;
 *  the desktop windows and panels are plain columns, so through
 *  1.6.1 panel titles, setting names and close buttons were black
 *  on the near-black ground. */
@Composable
fun DesktopTheme(content: @Composable () -> Unit) {
    SentinelTheme {
        CompositionLocalProvider(LocalContentColor provides SentinelText, content = content)
    }
}
