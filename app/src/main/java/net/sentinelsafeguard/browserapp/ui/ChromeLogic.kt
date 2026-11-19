package net.sentinelsafeguard.browserapp.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.sentinelsafeguard.browserapp.tabs.SchemeClass
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.UrlLogic
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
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

/** The app surfaces the top toolbar exposes (1.3.5, owner
 *  order 2026-11-18): the 3-dot overflow carries all three,
 *  and FAVORITES also gets the dedicated star button beside
 *  the shield. The same three destinations, in the same
 *  order, ride both spaces' toolbars — one product, one
 *  chrome language. */
enum class ToolbarDestination { FAVORITES, SETTINGS, ABOUT }

/** What tapping a toolbar destination does in Tor space.
 *  FAVORITES opens IN the space: the list is read-only there
 *  and a tap loads the favorite in the selected Tor tab, so
 *  it travels through Tor like everything else in the space
 *  (favorites are still only CREATED from normal tabs — this
 *  is navigation only). SETTINGS and ABOUT live in the main
 *  process, so the space hands back and the main window opens
 *  the very same sub-screens — the 1.1.1 Tor-connections
 *  hand-off pattern, extended. */
enum class TorToolbarAction {
    OPEN_FAVORITES_IN_SPACE,
    OPEN_SETTINGS_IN_MAIN,
    OPEN_ABOUT_IN_MAIN,
}

/** The toolbar shield's face (1.3.6, owner design correction
 *  2026-11-18): OUTLINE at rest, SOLID when the shield is
 *  active — "active" is the shield's own existing protection
 *  indication, the blocked-count badge condition (see
 *  [ChromeLogic.shieldFaceFor]); no new state is invented. */
enum class ShieldFace { OUTLINE, SOLID }

/** The Favorites screen's tabs (1.3.6, owner order
 *  2026-11-18): YOURS is the user's own favorites, managed
 *  exactly as before; RECOMMENDED is the bundled Sentinel
 *  link set (data/Recommendations.kt) — shipped with the
 *  app, never user-created, never editable or removable.
 *  The same two tabs, in this order, ride the Favorites
 *  screen in the main window and in Tor space. */
enum class FavoritesTab { YOURS, RECOMMENDED }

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

    /** The 3-dot overflow's surface entries, in order —
     *  identical in the main toolbar and the Tor space toolbar
     *  (1.3.5). The main menu interleaves them with its tab and
     *  page actions; the Tor menu carries exactly these three. */
    val OverflowDestinations: List<ToolbarDestination> = listOf(
        ToolbarDestination.FAVORITES,
        ToolbarDestination.SETTINGS,
        ToolbarDestination.ABOUT,
    )

    /** The dedicated button beside the shield: a second, direct
     *  route to FAVORITES, in addition to the overflow entry. */
    val StarDestination: ToolbarDestination = ToolbarDestination.FAVORITES

    /** The toolbar accent for the shield and the 3-dot overflow
     *  button (1.3.6, owner design correction 2026-11-18): the
     *  Emerald Depth signal green (#00E676) — the same emerald
     *  the count badge and the omnibox's secure indicator
     *  already carry. Named here so a test can pin it: in the
     *  owner's 1.3.5 screenshot both icons rendered with the
     *  default content color (dark), which is exactly the
     *  implicit-default failure this file exists to prevent. */
    val ToolbarIconTint: Color = SentinelGreen

    /** The shield's face for a tab: SOLID once the shield has
     *  blocked anything on it, OUTLINE while it has blocked
     *  nothing. The condition is the badge's own — the count
     *  badge renders exactly when [shieldsTotal] > 0 — so the
     *  filled shield and the badge always agree, and the face
     *  invents no state the shield did not already carry. */
    fun shieldFaceFor(shieldsTotal: Int): ShieldFace =
        if (shieldsTotal > 0) ShieldFace.SOLID else ShieldFace.OUTLINE

    /** The Favorites screen's tabs, in order — identical in
     *  the main window and in Tor space (1.3.6). */
    val FavoritesTabs: List<FavoritesTab> = listOf(
        FavoritesTab.YOURS,
        FavoritesTab.RECOMMENDED,
    )

    /** A toolbar destination's main-window sub-screen. */
    fun subScreenFor(destination: ToolbarDestination): SubScreen = when (destination) {
        ToolbarDestination.FAVORITES -> SubScreen.FAVORITES
        ToolbarDestination.SETTINGS -> SubScreen.SETTINGS
        ToolbarDestination.ABOUT -> SubScreen.ABOUT
    }

    /** A toolbar destination's behavior in Tor space (see
     *  [TorToolbarAction]): Favorites stays in the space so a
     *  tap loads through Tor; Settings and About hand back to
     *  the main window, which owns those screens. */
    fun torActionFor(destination: ToolbarDestination): TorToolbarAction =
        when (destination) {
            ToolbarDestination.FAVORITES -> TorToolbarAction.OPEN_FAVORITES_IN_SPACE
            ToolbarDestination.SETTINGS -> TorToolbarAction.OPEN_SETTINGS_IN_MAIN
            ToolbarDestination.ABOUT -> TorToolbarAction.OPEN_ABOUT_IN_MAIN
        }

    /** Which main-window sub-screen a returning Tor space asked
     *  for, if any (the TorActivity result extras). By
     *  construction at most one request flag is set per exit —
     *  each hand-off finishes the space immediately — and the
     *  priority here (connections, then settings, then about)
     *  only orders the impossible. */
    fun subScreenForTorReturn(
        openConnections: Boolean,
        openSettings: Boolean,
        openAbout: Boolean,
    ): SubScreen? = when {
        openConnections -> SubScreen.TOR_CONNECTIONS
        openSettings -> SubScreen.SETTINGS
        openAbout -> SubScreen.ABOUT
        else -> null
    }
}
