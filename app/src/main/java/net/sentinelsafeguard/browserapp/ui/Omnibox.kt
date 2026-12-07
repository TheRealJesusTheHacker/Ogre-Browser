package net.sentinelsafeguard.browserapp.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.ui.theme.SentinelAmber
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreenDim
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText

// ---------------------------------------------------------------------------
// The Sentinel omnibox — the browser's one address/search pill,
// shared by the main chrome, the Tor space bar, and the home
// surface (1.0.1 premium chrome rebuild; the layout law and its
// root-cause record live in ChromeLogic.kt).
//
// Shape: a full pill (50% corner), 52dp tall, filled with the
// raised surface tone over the bar's surface, ringed by a 1dp
// edge that carries state — emerald while focused, a dim emerald
// at rest on secure/Tor, amber on plain HTTP, the quiet container
// tone otherwise. The leading indicator sits INSIDE the pill's
// leading edge (48dp target; it is the shields entry point where
// the caller gives it a handler, a plain indicator where it does
// not). Text is single-line and ellipsizes — it never wraps. The
// trailing slot is the reload/stop affordance, also inside.
// ---------------------------------------------------------------------------

@Composable
fun SentinelOmnibox(
    text: String,
    onTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    indicator: OmniboxIndicator,
    indicatorContentDescription: String?,
    onIndicatorClick: (() -> Unit)?,
    trailing: OmniboxTrailing,
    onTrailingClick: () -> Unit,
    hint: String,
    reduced: Boolean,
    modifier: Modifier = Modifier,
    onFocusChange: (Boolean) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(percent = 50)
    val edgeTarget = when {
        focused -> SentinelGreen
        indicator == OmniboxIndicator.INSECURE -> SentinelAmber.copy(alpha = 0.6f)
        indicator == OmniboxIndicator.SECURE || indicator == OmniboxIndicator.TOR ->
            SentinelGreenDim.copy(alpha = 0.55f)
        else -> SentinelContainer
    }
    val edge by animateColorAsState(
        targetValue = edgeTarget,
        animationSpec = tween(if (reduced) 0 else 160),
        label = "omniboxEdge",
    )
    Row(
        modifier.height(ChromeLogic.OmniboxHeight)
            .clip(shape)
            .background(SentinelSurfaceVariant)
            .border(1.dp, edge, shape)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onIndicatorClick != null) {
            IconButton(onClick = onIndicatorClick, modifier = Modifier.size(48.dp)) {
                OmniboxIndicatorIcon(indicator, indicatorContentDescription)
            }
        } else {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                OmniboxIndicatorIcon(indicator, indicatorContentDescription)
            }
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.weight(1f)
                .onFocusChanged {
                    if (focused != it.isFocused) {
                        focused = it.isFocused
                        onFocusChange(it.isFocused)
                    }
                },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = SentinelText),
            cursorBrush = SolidColor(SentinelGreen),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onSubmit() }),
            decorationBox = { innerTextField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodyLarge,
                            color = SentinelMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
            },
        )
        when (trailing) {
            OmniboxTrailing.STOP -> IconButton(
                onClick = onTrailingClick,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Filled.Stop,
                    stringResource(R.string.stop),
                    tint = SentinelText,
                    modifier = Modifier.size(20.dp),
                )
            }
            OmniboxTrailing.RELOAD -> IconButton(
                onClick = onTrailingClick,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    stringResource(R.string.reload),
                    tint = SentinelText,
                    modifier = Modifier.size(20.dp),
                )
            }
            OmniboxTrailing.NONE -> Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
private fun OmniboxIndicatorIcon(indicator: OmniboxIndicator, description: String?) {
    val size = Modifier.size(20.dp)
    when (indicator) {
        OmniboxIndicator.TOR ->
            Icon(Icons.Filled.VpnKey, description, tint = SentinelGreen, modifier = size)
        OmniboxIndicator.SECURE ->
            Icon(Icons.Filled.Lock, description, tint = SentinelGreen, modifier = size)
        OmniboxIndicator.INSECURE ->
            Icon(Icons.Filled.Warning, description, tint = SentinelAmber, modifier = size)
        OmniboxIndicator.LOCAL ->
            Icon(Icons.Filled.DesktopWindows, description, tint = SentinelMuted, modifier = size)
        OmniboxIndicator.INTERNAL ->
            Icon(Icons.Filled.Shield, description, tint = SentinelGreen, modifier = size)
        OmniboxIndicator.PRIVATE ->
            Icon(Icons.Filled.VisibilityOff, description, tint = SentinelMuted, modifier = size)
        OmniboxIndicator.SEARCH ->
            Icon(Icons.Filled.Search, description, tint = SentinelMuted, modifier = size)
    }
}

/** The tabs switcher's face: the count itself inside a quiet
 *  rounded outline — the instrument-readout convention (Chrome's
 *  tab box), replacing 1.0.0's plus-sign-with-badge. */
@Composable
fun TabsCountBox(count: Int, modifier: Modifier = Modifier) {
    Box(
        modifier.size(26.dp)
            .clip(RoundedCornerShape(7.dp))
            .border(1.5.dp, SentinelMuted, RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = SentinelText,
            maxLines = 1,
        )
    }
}
