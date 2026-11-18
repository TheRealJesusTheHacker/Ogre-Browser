package net.sentinelsafeguard.browserapp.tor

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.UrlLogic

// ---------------------------------------------------------------------------
// The .onion gate outside Tor space (Desktop 1.1.1, audit D-01;
// the desktop twin of Android 1.3.1's F-04 gate, same shape).
//
// An .onion address loaded in a NORMAL or PRIVATE tab would be
// handed to the main process's unproxied engine: it cannot work
// (no Tor transport there), and before it fails the engine
// resolves the .onion name through ordinary clearnet DNS —
// disclosing the hidden-service address the user meant to keep
// private to the device's resolver/network. In a PRIVATE tab
// that breaks the tab's entire promise. So the load funnel
// (BrowserController.load, the single funnel every navigation
// path flows through) asks HERE first:
//
//   - TOR tab: ALLOW — onion loads are Tor space's normal case.
//   - any other kind + onion URL: ROUTE_TO_TOR — never load in
//     this process; the controller hands the URL to the Tor
//     flow instead (a Tor tab is opened for it, immediately when
//     the transport is READY, or the moment READY lands).
//   - any other kind + non-onion URL: ALLOW.
//
// CefHost.onBeforeBrowse carries the same rule as an engine-side
// backstop for the main process, so no engine path (redirect,
// sub-frame navigation, a caller that bypassed the controller)
// can hand an onion name to clearnet DNS either.
// ---------------------------------------------------------------------------

object OnionGate {
    enum class Decision { ALLOW, ROUTE_TO_TOR }

    fun decide(kind: TabKind, url: String): Decision =
        if (kind != TabKind.TOR && UrlLogic.isOnion(url)) {
            Decision.ROUTE_TO_TOR
        } else {
            Decision.ALLOW
        }
}
