package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.data.RecommendedLinks
import net.sentinelsafeguard.browserapp.tor.TorSurfaceRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// ---------------------------------------------------------------------------
// Desktop 1.2.0 (Parity Release A) — the chrome-parity pins.
//
// The shared logic pins live in the shared suite (ToolbarLogicTest:
// destinations, the Tor behavior split, the shield face, the
// emerald tint, the tab order). What THIS file pins is the DESKTOP
// WIRING of that logic, in the TorFixes111Test source-pin style —
// because the defect class it guards is a window silently missing
// chrome the logic describes (the Android 1.3.7 lesson: Tor space
// shipped without its toolbar while every logic test passed).
// Both windows' toolbar sources must carry the full chrome: the
// emerald shield face, the navigation star, the tinted 3-dot menu.
// ---------------------------------------------------------------------------

class ChromeParity120Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun source(vararg candidates: String): String {
        val path = candidates.map { File(it) }.firstOrNull { it.isFile }
        assertTrue(
            "none of ${candidates.toList()} found from ${File("").absolutePath}",
            path != null,
        )
        return path!!.readText()
    }

    private fun mainSource(rel: String): String = source(
        "src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
        "desktop/src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
    )

    // -- item 1 + 2: the main window's chrome -------------------------

    @Test
    fun mainWindowShieldStarAndMenuCarryTheSpec() {
        val window = mainSource("ui/BrowserWindow.kt")
        // Emerald shield face, bound to the badge condition.
        assertTrue(window.contains("ChromeLogic.shieldFaceFor(blocked)"))
        assertTrue(window.contains("Icons.Outlined.Shield"))
        assertTrue(window.contains("Icons.Filled.Shield"))
        // The star is the navigation star now — always present,
        // routed through the shared destination mapping. The old
        // favorite-toggle star (StarBorder, page-conditional) is
        // gone from the toolbar.
        assertTrue(window.contains("ChromeLogic.StarDestination"))
        assertTrue(window.contains("openToolbarDestination"))
        assertFalse(window.contains("StarBorder"))
        // Shield, star and 3-dot all carry the shared tint.
        assertTrue(
            window.split("tint = ChromeLogic.ToolbarIconTint").size - 1 >= 3,
        )
        // The menu carries the spec's Forward and the
        // page-conditional Add/Remove favorite (where the phone
        // keeps it), ahead of the surface destinations.
        val menuStart = window.indexOf("DropdownMenu(expanded = menu")
        val menu = window.substring(menuStart)
        assertTrue(menu.contains("controller.goForward(tab)"))
        assertTrue(menu.contains("menu_add_bookmark"))
        assertTrue(menu.contains("menu_remove_bookmark"))
        assertTrue(
            menu.indexOf("controller.goForward") <
                menu.indexOf("ToolbarDestination.FAVORITES"),
        )
    }

    // -- item 1 + 2 + 3: the Tor window's chrome ------------------------

    @Test
    fun torWindowCarriesTheFullChromeToo() {
        val window = mainSource("ui/TorBrowserWindow.kt")
        // Same emerald shield face + tint as the main window.
        assertTrue(window.contains("ChromeLogic.shieldFaceFor(blocked)"))
        assertTrue(window.contains("Icons.Outlined.Shield"))
        assertTrue(window.contains("tint = ChromeLogic.ToolbarIconTint"))
        // The star and the 3-dot menu exist in this window —
        // the exact elements whose absence was the Android
        // Tor-space defect.
        assertTrue(window.contains("Icons.Filled.Star"))
        assertTrue(window.contains("Icons.Filled.MoreVert"))
        // The menu carries exactly the shared destinations,
        // dispatched through the shared behavior split.
        assertTrue(window.contains("ChromeLogic.OverflowDestinations"))
        assertTrue(window.contains("ChromeLogic.torActionFor"))
        assertTrue(window.contains("controller.requestSurface"))
        assertTrue(window.contains("controller.showFavorites()"))
        // The in-space Favorites surface carries both tabs
        // through the shared strip and the shared rows.
        assertTrue(window.contains("TorFavoritesSurface"))
        assertTrue(window.contains("FavoritesTabStrip"))
        assertTrue(window.contains("RecommendedLinkRows"))
        assertTrue(window.contains("controller.openFavorite"))
    }

    @Test
    fun mainFavoritesPanelCarriesBothTabs() {
        val panels = mainSource("ui/Panels.kt")
        assertTrue(panels.contains("FavoritesTabStrip"))
        assertTrue(panels.contains("RecommendedLinks.All"))
        assertTrue(panels.contains("FavoritesTab.RECOMMENDED"))
        assertTrue(panels.contains("FavoritesTab.YOURS"))
        // The Recommendation tab offers no remove affordance:
        // the bundled set never enters the store (pinned in the
        // shared RecommendationsTest) and this panel renders it
        // read-only — the only bookmarks.remove in the file is
        // the YOURS tab's own row action.
        assertTrue(
            panels.split("bookmarks.remove").size - 1 == 1,
        )
    }

    // -- item 3: the bundled titles resolve in the desktop tables -------

    @Test
    fun recommendedTitlesResolveInBothDesktopTables() {
        // The desktop renders rec_<key> from its GENERATED
        // tables (parsed from the synced strings.xml): a key
        // the tables lack would render as its own name.
        for (link in RecommendedLinks.All) {
            val key = "rec_" + link.key
            assertTrue("EN missing $key", GeneratedStrings.EN.containsKey(key))
            assertTrue("ES missing $key", GeneratedStrings.ES.containsKey(key))
        }
        assertEquals(
            "Recommendations",
            GeneratedStrings.EN["favorites_tab_recommendations"],
        )
        assertEquals(
            "Recomendaciones",
            GeneratedStrings.ES["favorites_tab_recommendations"],
        )
        assertEquals("Sentinel Mail", GeneratedStrings.EN["rec_mail"])
        assertEquals("Sentinel Mail", GeneratedStrings.ES["rec_mail"])
    }

    // -- item 1: the surface-request channel ----------------------------

    @Test
    fun surfaceRequestRoundTripsAndRefusesCorruption() {
        val request = TorSurfaceRequest(7L, "SETTINGS")
        assertEquals(request, TorSurfaceRequest.parse(TorSurfaceRequest.encode(request)))
        assertNull(TorSurfaceRequest.parse("not json"))
        assertNull(TorSurfaceRequest.parse("{}"))
        assertNull(TorSurfaceRequest.parse("""{"seq":1,"destination":""}"""))
        assertNull(TorSurfaceRequest.parse("""{"destination":"ABOUT"}"""))
    }

    @Test
    fun surfaceRequestChannelIsWiredEndToEnd() {
        val host = mainSource("tor/TorProcessHost.kt")
        assertTrue(host.contains("REQUEST_FILE"))
        assertTrue(host.contains("TorSurfaceRequest.parse"))
        assertTrue(host.contains("events.onTorSurfaceRequest"))
        val controller = mainSource("desktop/BrowserController.kt")
        assertTrue(controller.contains("override fun onTorSurfaceRequest"))
        assertTrue(controller.contains("openToolbarDestination"))
        assertTrue(controller.contains("ChromeLogic.subScreenFor"))
        val child = mainSource("tor/TorWindowController.kt")
        assertTrue(child.contains("TorProcessHost.REQUEST_FILE"))
        assertTrue(child.contains("TorSurfaceRequest("))
        // The main window can be raised for the hand-back.
        assertTrue(mainSource("desktop/Main.kt").contains("controller.frameProvider"))
    }

    @Test
    fun torFavoritesStayReadOnlyInTheChild() {
        val child = mainSource("tor/TorWindowController.kt")
        // The child reads the favorites store for its surface;
        // no mutating call on it may exist in this process.
        assertTrue(child.contains("bookmarks.all"))
        assertFalse(child.contains("bookmarks.add"))
        assertFalse(child.contains("bookmarks.remove"))
        assertFalse(child.contains("bookmarks.importFavorites"))
        // A favorite tap loads through the child's own funnel.
        assertTrue(child.contains("load(tab, url)"))
    }

    // -- Slice 0: the folder model is the store's own --------------------

    @Test
    fun folderMigrationFoldsTheSidecarIntoTheStore() {
        val stores = tmp.newFolder("stores")
        val bookmarksFile = File(stores, FavoriteFolderMigration.BOOKMARKS_NAME)
        bookmarksFile.writeText(
            JSONObject().put(
                "bookmarks",
                org.json.JSONArray()
                    .put(
                        JSONObject()
                            .put("url", "https://a.example/")
                            .put("title", "A")
                            .put("addedAtMs", 1L),
                    )
                    .put(
                        JSONObject()
                            .put("url", "https://b.example/")
                            .put("title", "B")
                            .put("addedAtMs", 2L)
                            .put("folder", "Kept"),
                    ),
            ).toString(),
        )
        val sidecar = File(stores, FavoriteFolderMigration.SIDECAR_NAME)
        sidecar.writeText(
            JSONObject()
                .put("https://a.example/", "News/World")
                .put("https://b.example/", "Other")
                .toString(),
        )
        assertTrue(FavoriteFolderMigration.migrate(stores))
        assertFalse("sidecar is consumed", sidecar.exists())
        val arr = JSONObject(bookmarksFile.readText()).getJSONArray("bookmarks")
        assertEquals("News/World", arr.getJSONObject(0).getString("folder"))
        // An entry that already carries a folder keeps its own.
        assertEquals("Kept", arr.getJSONObject(1).getString("folder"))
        // And every later launch is a no-op.
        assertFalse(FavoriteFolderMigration.migrate(stores))
    }

    @Test
    fun folderModelHasNoSidecarLeftInTheWiring() {
        val controller = mainSource("desktop/BrowserController.kt")
        assertTrue(controller.contains("FavoriteFolderMigration.migrate"))
        assertFalse(controller.contains("favoriteFolders"))
        val panels = mainSource("ui/Panels.kt")
        assertTrue(panels.contains("groupBy { it.folder }"))
        assertFalse(panels.contains("favoriteFolders"))
    }
}
