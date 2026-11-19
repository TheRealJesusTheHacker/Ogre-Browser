package net.sentinelsafeguard.browserapp.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText

// ---------------------------------------------------------------------------
// The Home quick-action tile (1.3.0, parity items 8 + 4-Home) —
// the phone's HomeQuickAction carried to the desktop windows:
// one tile shape for both Home surfaces (main + Tor), so the
// two editions' Homes are the same surface in look and in
// function. The press language is the family's M-01 (shared
// MotionLogic constants): the tile sinks to PRESS_SINK under
// the pointer on the radio-tick ease; reduced motion keeps the
// state change and drops the travel.
// ---------------------------------------------------------------------------

/** The family ease (Motion.kt's SentinelEase values: the
 *  radio-tick curve 0.2, 0, 0, 1). Motion.kt itself is
 *  Android-bound and not shared; the curve and the constants
 *  it runs on (PRESS_SINK / PRESS_MS in shared MotionLogic)
 *  are the family law this twin follows. */
private val DesktopSentinelEase = CubicBezierEasing(0.2f, 0f, 0f, 1f)

@Stable
class DesktopPressable internal constructor(
    val interaction: MutableInteractionSource,
    val scale: Float,
)

/** Scale + interaction pair for a pressable surface — the
 *  desktop twin of the phone's rememberPressable (M-01). */
@Composable
fun rememberDesktopPressable(reduced: Boolean): DesktopPressable {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val target = if (pressed && !reduced) PRESS_SINK else 1f
    val scale by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(PRESS_MS, easing = DesktopSentinelEase),
        label = "pressSink",
    )
    return DesktopPressable(interaction, if (reduced) 1f else scale)
}

/** One Home quick-action tile: icon + label on the estate
 *  surface, 56 dp tall, 16 dp corners — the phone's tile,
 *  verbatim in shape. [reduced] is the app's own reduced-motion
 *  switch (DesktopSettings), as everywhere on desktop. */
@Composable
fun HomeQuickActionTile(
    icon: ImageVector,
    label: String,
    reduced: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val press = rememberDesktopPressable(reduced)
    Row(
        modifier.height(56.dp)
            .scale(press.scale)
            .clip(RoundedCornerShape(16.dp))
            .background(SentinelSurfaceVariant)
            .border(1.dp, SentinelContainer, RoundedCornerShape(16.dp))
            .clickable(interactionSource = press.interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = SentinelGreen, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
