package net.sentinelsafeguard.browserapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.sentinelsafeguard.browserapp.desktop.Strings
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.theme.SentinelBlack
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainer
import net.sentinelsafeguard.browserapp.ui.theme.SentinelContainerHigh
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelMuted
import net.sentinelsafeguard.browserapp.ui.theme.SentinelOnGreen
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSectionLabel
import net.sentinelsafeguard.browserapp.ui.theme.SentinelSurfaceVariant
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText

// ---------------------------------------------------------------------------
// The parts both windows are built from (Desktop 1.7.0). One rule of
// depth runs through them: the frame and the tab strip are the darkest
// ground, the toolbar lies one step above it, and the open tab is made
// of the toolbar, so what belongs together looks like one piece.
// Emerald marks what can be acted on or is switched on, nothing else.
// ---------------------------------------------------------------------------

internal object Look {
    /** Title bar, tab strip, and the ground of every page. */
    val Strip: Color = SentinelBlack

    /** Toolbar, open tab, cards. */
    val Bar: Color = SentinelSurfaceVariant

    /** The one hairline: card edges, dividers, field edges. */
    val Line: Color = Color(0xFF1E2B1E)

    /** Reading width of the panels; wider lines are hard to follow. */
    val PanelWidth = 760.dp
    val HomeWidth = 600.dp
    val CardShape = RoundedCornerShape(16.dp)
}

// -- tab strip ---------------------------------------------------------

/** One tab. The open one is part of the toolbar below it. */
@Composable
internal fun TabPill(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    mark: (@Composable () -> Unit)? = null,
) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        Modifier
            .height(34.dp)
            .widthIn(min = 120.dp, max = 220.dp)
            .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
            .background(
                when {
                    selected -> Look.Bar
                    hovered -> SentinelContainer
                    else -> Color.Transparent
                },
            )
            .hoverable(hover)
            .clickable(onClick = onSelect)
            .padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mark != null) {
            mark()
            Spacer(Modifier.width(8.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) SentinelText else SentinelMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        SmallIconButton(Icons.Filled.Close, Strings.get("close"), size = 20, icon = 12, onClick = onClose)
    }
}

/** A quiet round button that shows itself under the pointer. */
@Composable
internal fun SmallIconButton(
    image: ImageVector,
    description: String?,
    size: Int = 28,
    icon: Int = 16,
    tint: Color = SentinelMuted,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Box(
        Modifier
            .size(size.dp)
            .clip(RoundedCornerShape(50))
            .background(if (hovered && enabled) SentinelContainerHigh else Color.Transparent)
            .hoverable(hover)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            image,
            contentDescription = description,
            tint = if (enabled) tint else tint.copy(alpha = 0.35f),
            modifier = Modifier.size(icon.dp),
        )
    }
}

// -- address field --------------------------------------------------------

/** What the field shows while nobody types in it: https is the normal
 *  case and stays unsaid (the lock says it), everything else is spelled
 *  out. */
internal fun restingAddress(url: String): String =
    if (url.startsWith("https://")) url.removePrefix("https://").removeSuffix("/") else url

/** Where the host sits inside [shown], so it can stand out. */
internal fun hostRange(shown: String): IntRange? {
    val from = shown.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val host = UrlLogic.hostOf(if (from == 0) "https://$shown" else shown)
    if (host.isEmpty()) return null
    val at = shown.indexOf(host, from, ignoreCase = true)
    return if (at < 0) null else at until at + host.length
}

private object RestingAddressLook : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val host = hostRange(text.text) ?: return TransformedText(text, OffsetMapping.Identity)
        val styled = AnnotatedString.Builder(text.text).apply {
            addStyle(SpanStyle(color = SentinelMuted), 0, text.length)
            addStyle(SpanStyle(color = SentinelText), host.first, host.last + 1)
        }.toAnnotatedString()
        return TransformedText(styled, OffsetMapping.Identity)
    }
}

/** The address pill of both windows. [focusTick] rises when the user
 *  asks for the field (Ctrl+L). */
@Composable
internal fun AddressPill(
    tabId: String,
    url: String,
    focusTick: Int,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    trailing: @Composable RowScope.() -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    var focused by remember(tabId) { mutableStateOf(false) }
    var value by remember(tabId) { mutableStateOf(TextFieldValue(restingAddress(url))) }
    LaunchedEffect(url, focused) {
        if (!focused) {
            value = TextFieldValue(restingAddress(url))
        } else if (value.text == restingAddress(url)) {
            // The whole address, selected: typing replaces it, and
            // copying takes all of it. After the click that opened
            // the field has set its cursor.
            value = TextFieldValue(url, TextRange(url.length))
            delay(120)
            if (value.text == url) value = value.copy(selection = TextRange(0, url.length))
        }
    }
    LaunchedEffect(focusTick) { if (focusTick > 0) requester.requestFocus() }
    val shape = RoundedCornerShape(50)
    Row(
        modifier
            .height(36.dp)
            .clip(shape)
            .background(SentinelContainer)
            .border(1.dp, if (focused) SentinelGreen.copy(alpha = 0.7f) else Look.Line, shape)
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.text.isEmpty()) {
                Text(
                    Strings.get("address_hint"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SentinelMuted,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                textStyle = TextStyle(color = SentinelText, fontSize = MaterialTheme.typography.bodyMedium.fontSize),
                cursorBrush = SolidColor(SentinelGreen),
                visualTransformation = if (focused) VisualTransformation.None else RestingAddressLook,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    onSubmit(value.text)
                    focusManager.clearFocus()
                }),
                modifier = Modifier.fillMaxWidth().focusRequester(requester).onFocusChanged { focused = it.isFocused },
            )
        }
        trailing()
    }
}

// -- menu ------------------------------------------------------------------

/** One menu line: icon, name, keyboard shortcut. 32 dp, so the whole
 *  menu fits a small screen (at 300 % scaling 48 dp rows pushed
 *  Settings and About off the bottom). */
@Composable
internal fun MenuRow(
    label: String,
    icon: ImageVector? = null,
    shortcut: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tone = if (enabled) 1f else 0.38f
    Row(
        Modifier.fillMaxWidth().height(32.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, tint = SentinelMuted.copy(alpha = tone), modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = SentinelText.copy(alpha = tone),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (shortcut != null) {
            Spacer(Modifier.width(12.dp))
            Text(shortcut, style = MaterialTheme.typography.bodySmall, color = SentinelMuted.copy(alpha = 0.7f * tone))
        }
    }
}

@Composable
internal fun MenuDivider() = HorizontalDivider(Modifier.padding(vertical = 5.dp), color = Look.Line)

// -- panels -------------------------------------------------------------------

/** One subject on its own card, under its quiet heading. */
@Composable
internal fun PanelCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            Text(
                title.uppercase(),
                style = SentinelSectionLabel,
                color = SentinelMuted,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(Look.CardShape)
                .background(Look.Bar)
                .border(1.dp, Look.Line, Look.CardShape)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

/** The switch. Material's "off" state is drawn in the outline color,
 *  which is emerald here: a switched-off setting looked switched on. */
@Composable
internal fun OgreSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = SentinelOnGreen,
            checkedTrackColor = SentinelGreen,
            checkedBorderColor = SentinelGreen,
            uncheckedThumbColor = SentinelMuted,
            uncheckedTrackColor = SentinelContainer,
            uncheckedBorderColor = SentinelContainerHigh,
        ),
    )
}

/** The bottom line of a page: where a link leads, and what was blocked.
 *  It keeps its height while empty, so the page never jumps. */
@Composable
internal fun StatusLine(text: String, blocked: String?) {
    Row(
        Modifier.fillMaxWidth().background(Look.Strip).height(22.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = SentinelMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (blocked != null) {
            Text(blocked, style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp), color = SentinelGreen)
        }
    }
}
