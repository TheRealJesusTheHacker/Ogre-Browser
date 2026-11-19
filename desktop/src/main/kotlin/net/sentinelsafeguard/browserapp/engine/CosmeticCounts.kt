package net.sentinelsafeguard.browserapp.engine

// ---------------------------------------------------------------------------
// Per-tab counts of page elements the cosmetic engine has hidden
// or removed on the tab's CURRENT page (1.5.0).
//
// Deliberately NOT ShieldCounts: that class counts blocked
// network requests and drives the shield badge. Cosmetic hides
// are presentation, not blocked requests — mixing the two would
// make the badge lie. This figure is shown in the Shields panel
// as its own, separately labeled row (Panels' cosmetic row), fed
// by the page-reported totals from CefHostEvents.onCosmeticHidden.
//
// Values are REPLACED, not incremented: the engine script counts
// the elements it has hidden so far on the page and reports the
// running total; the host sums the frames. A navigation resets
// the figure (the controllers reset alongside ShieldCounts).
// ---------------------------------------------------------------------------

class CosmeticCounts {
    private val byTab = mutableMapOf<String, Int>()

    fun set(tabId: String, count: Int) {
        if (count <= 0) byTab.remove(tabId) else byTab[tabId] = count
    }

    fun forTab(tabId: String): Int = byTab[tabId] ?: 0

    fun reset(tabId: String) {
        byTab.remove(tabId)
    }

    fun forgetTab(tabId: String) {
        byTab.remove(tabId)
    }
}
