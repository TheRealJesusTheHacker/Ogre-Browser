package net.sentinelsafeguard.browserapp.data

// ---------------------------------------------------------------------------
// Recommended links — the Sentinel link set bundled with the
// app (1.3.6, owner order 2026-11-18: "Add all important
// Sentinel URLs saved in favorites under a Recommendation tab
// within favorites").
//
// These entries are SHIPPED, not saved: they are compiled
// into the app, shown under the Favorites screen's
// Recommendation tab in both the main window and Tor space,
// and they are not user data. They never enter BookmarksStore
// (bookmarks.json stays exactly the user's own), no UI path
// offers to edit or remove them, and removing a USER favorite
// can never touch them. The list is a read-only List by
// construction; its exact contents are pinned by
// RecommendationsTest, so changing a link is a deliberate,
// recorded act — never a silent edit.
//
// The URL list is the owner's, verbatim (estate-verified live
// surfaces). Deliberately EXCLUDED as unverified: any
// Facebook Page URL. (Sentinel Mail was added by owner
// ruling #2, 2026-11-18: mail.sentinelsafeguard.net is the
// estate's own Roundcube sign-in surface, verified live.)
//
// [key] names the entry's localized title: the string
// resource "rec_<key>" in both locales, resolved by the UI
// layer (ui/ListScreens.kt's recommendedTitleRes).
// ---------------------------------------------------------------------------

/** One bundled Sentinel link: a stable [key] for its
 *  localized title and the exact [url] it opens. */
data class RecommendedLink(val key: String, val url: String)

object RecommendedLinks {

    /** The bundled set, in the owner's order. */
    val All: List<RecommendedLink> = listOf(
        RecommendedLink("main_site", "https://sentinelsafeguard.net"),
        RecommendedLink("products", "https://sentinelsafeguard.net/products"),
        RecommendedLink("trust", "https://sentinelsafeguard.net/trust"),
        RecommendedLink("command", "https://command.sentinelsafeguard.net"),
        RecommendedLink("academy", "https://academy.sentinelsafeguard.net"),
        RecommendedLink("demo", "https://demo.sentinelsafeguard.net"),
        RecommendedLink("yelp", "https://www.yelp.com/biz/sentinel-safeguard-liberty"),
        RecommendedLink("mail", "https://mail.sentinelsafeguard.net"),
    )
}
