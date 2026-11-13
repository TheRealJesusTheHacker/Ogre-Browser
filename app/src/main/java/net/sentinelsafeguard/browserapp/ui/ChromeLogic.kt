package net.sentinelsafeguard.browserapp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.tabs.SchemeClass
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.theme.SentinelText

// ---------------------------------------------------------------------------
// Chrome logic — the pure half of the 1.0.1 premium chrome rebuild.
//
// WHY THIS FILE EXISTS (owner visual report, 2026-11-13, against
// shipped 1.0.0): on the owner's phone the address bar rendered as
// a NARROW, TALL, centered box — about a third of the screen wide,
// its hint wrapping onto three lines. Root cause, in the 1.0.0
// ChromeBar row: SIX fixed 48dp IconButtons (back, forward, a
// standalone security button, shields, tabs, overflow = 288dp)
// were laid out around an OutlinedTextField carrying
// Modifier.weight(1f). The field WAS weight-filled — and starved:
// on a ~400dp-wide phone the fixed clusters left it ~100dp, and
// the field's default 56dp height plus the row's vertical padding
// made that narrow remainder TALL. The placeholder Text carried
// no maxLines/ellipsis, so the hint wrapped. The "floating
// magnifier" to the field's left was the standalone security
// button rendering its NONE-scheme Search icon OUTSIDE the field.
// And the home title rendered nearly invisible: it was a Text
// with NO color argument, so it took the default content color
// (black) on the #060806 ground — the tagline beside it only
// rendered because it names SentinelMuted explicitly.
//
// The rebuild's rules, pinned by ChromeLogicTest:
//  - the omnibox is ONE pill that weight-fills the row between a
//    minimal nav cluster and the action cluster (SentinelOmnibox);
//  - the security indicator lives INSIDE the pill's leading edge
//    and is THIS mapping — UrlLogic.classify's truth table plus
//    the tab kind (Tor and Private are states the scheme alone
//    cannot say);
//  - hint and URL text are single-line, ellipsized — never wrap;
//  - the home title's color is the theme's on-background text
//    token, named here so a test can pin it — never an implicit
//    default again.
// ---------------------------------------------------------------------------

/** What the omnibox's leading edge shows. */
enum class OmniboxIndicator { TOR, SECURE, INSECURE, LOCAL, INTERNAL, PRIVATE, SEARCH }

/** What the omnibox's trailing edge offers. */
enum class OmniboxTrailing { NONE, RELOAD, STOP }

object ChromeLogic {

    /** The omnibox pill height: inside the family's 48–52dp
     *  chrome band, tall enough to host 48dp targets inside. */
    val OmniboxHeight: Dp = 52.dp

    /** The home title's color: the Emerald Depth on-background
     *  text token (#E6EDE6). Pinned — 1.0.0's invisible title was
     *  an UNSET color resolving to black on the near-black page. */
    val HomeTitleColor: Color = SentinelText

    /** The leading-indicator truth table. A Tor tab always reads
     *  TOR (its transport is the fact that matters, whatever the
     *  scheme); a blank Private tab reads PRIVATE; a blank normal
     *  tab reads SEARCH; everything else is UrlLogic.classify. */
    fun indicatorFor(kind: TabKind, url: String): OmniboxIndicator {
        if (kind == TabKind.TOR) return OmniboxIndicator.TOR
        return when (UrlLogic.classify(url)) {
            SchemeClass.SECURE -> OmniboxIndicator.SECURE
            SchemeClass.INSECURE -> OmniboxIndicator.INSECURE
            SchemeClass.LOCAL -> OmniboxIndicator.LOCAL
            SchemeClass.INTERNAL -> OmniboxIndicator.INTERNAL
            SchemeClass.NONE ->
                if (kind == TabKind.PRIVATE) OmniboxIndicator.PRIVATE
                else OmniboxIndicator.SEARCH
        }
    }

    /** The trailing affordance: STOP while a load is in flight;
     *  RELOAD when there is a page to reload (or the surface
     *  always offers it, as Tor space does); otherwise nothing —
     *  an empty trailing slot beats a dead button. */
    fun trailingFor(loading: Boolean, hasPage: Boolean, alwaysShow: Boolean): OmniboxTrailing =
        when {
            loading -> OmniboxTrailing.STOP
            hasPage || alwaysShow -> OmniboxTrailing.RELOAD
            else -> OmniboxTrailing.NONE
        }
}
