package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.data.SessionFile
import net.sentinelsafeguard.browserapp.data.SessionPersistence
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tor.TorSyncFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

// ---------------------------------------------------------------------------
// Desktop 1.3.0 (Parity Release B) — the Session & Home pins.
//
// Item 5's behavior runs against the REAL desktop IO (the
// File-based SessionFile twin + the shared pure format), not
// source text: a private tab must never reach the file's bytes,
// a written session must round-trip NORMAL + TOR through a
// TabStore restore, and the launch merge must let the Tor
// child's write-back win its slice. The controller/UI wiring
// is pinned in the ChromeParity120Test source style — the
// defect class guarded is a surface silently missing what the
// logic describes.
// ---------------------------------------------------------------------------

class SessionPersistence130Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun source(vararg candidates: String): String {
        val path = candidates.map { File(it) }.firstOrNull { it.isFile }
        assertTrue(
            "none of ${candidates.toList()} found from ${File("").absolutePath}",
            path != null,
        )
        // A Windows checkout may carry CRLF; the pins are written with LF.
        return path!!.readText().replace("\r\n", "\n")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
        "desktop/src/main/kotlin/net/sentinelsafeguard/browserapp/$rel",
    )

    private fun tab(id: String, kind: TabKind, url: String, title: String = "") =
        TabState(id = id, kind = kind, url = url, title = title)

    // -- item 5: the file itself --------------------------------

    @Test
    fun privateTabNeverLandsInTheSessionFile() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        SessionFile.write(
            file,
            listOf(
                tab("n1", TabKind.NORMAL, "https://example.com/", "Example"),
                tab("p1", TabKind.PRIVATE, "https://secret.example/", "Secret"),
                tab("t1", TabKind.TOR, "https://tor.example/", "Tor page"),
            ),
            selectedId = "n1",
        )
        val raw = file.readText()
        assertFalse("PRIVATE kind in session file", raw.contains("PRIVATE"))
        assertFalse("private URL in session file", raw.contains("secret.example"))
        assertFalse("private title in session file", raw.contains("Secret"))
        val parsed = SessionFile.read(file)
        assertEquals(listOf("n1", "t1"), parsed.tabs.map { it.id })
        assertEquals("n1", parsed.selectedId)
    }

    @Test
    fun sessionRoundTripsNormalAndTorThroughTheStore() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        SessionFile.write(
            file,
            listOf(
                tab("n1", TabKind.NORMAL, "https://a.example/", "A"),
                tab("n2", TabKind.NORMAL, "https://b.example/", "B"),
                tab("t1", TabKind.TOR, "https://c.example/", "C"),
            ),
            selectedId = "t1",
        )
        val parsed = SessionFile.read(file)
        val store = TabStore()
        store.restoreSession(parsed.tabs, parsed.selectedId)
        assertEquals(listOf("n1", "n2", "t1"), store.tabs.map { it.id })
        assertEquals("https://b.example/", store.tabs[1].url)
        assertEquals("B", store.tabs[1].title)
        assertEquals(TabKind.TOR, store.tabs[2].kind)
        assertEquals("t1", store.selectedId)
        // A restored TOR tab is a record, not a transport: the
        // store's readiness gate is untouched by the restore.
        assertFalse(store.torTransportReady)
    }

    @Test
    fun corruptSessionFileStartsCleanAndHandoffDoesNotResurrect() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        file.writeText("{not json")
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        TorSyncFile.write(torFile, listOf(tab("t9", TabKind.TOR, "https://x.example/")), "t9")
        // A corrupt session file is a clean start — the handoff
        // merge is skipped, so nothing foreign is imported.
        assertTrue(SessionFile.readForLaunch(file, torFile).tabs.isEmpty())
    }

    @Test
    fun torHandoffMergesOverTheSessionTorSlice() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        SessionFile.write(
            file,
            listOf(
                tab("n1", TabKind.NORMAL, "https://a.example/", "A"),
                tab("t1", TabKind.TOR, "https://old.example/", "Old"),
            ),
            selectedId = "n1",
        )
        // The child's live write-back owns the Tor slice while
        // it runs: its set replaces the session file's.
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        TorSyncFile.write(
            torFile,
            listOf(tab("t2", TabKind.TOR, "https://new.example/", "New")),
            "t2",
        )
        val merged = SessionFile.readForLaunch(file, torFile)
        assertEquals(listOf("n1", "t2"), merged.tabs.map { it.id })
        assertEquals("https://new.example/", merged.tabs[1].url)
    }

    @Test
    fun noSessionFileRestoresFromTheHandoffAlone() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        TorSyncFile.write(
            torFile,
            listOf(tab("t1", TabKind.TOR, "https://c.example/", "C")),
            "t1",
        )
        val parsed = SessionFile.readForLaunch(file, torFile)
        assertEquals(listOf("t1"), parsed.tabs.map { it.id })
        assertEquals("t1", parsed.selectedId)
    }

    @Test
    fun clearOnExitGovernsBothHalves() {
        assertTrue(SessionPersistence.shouldPersist(clearOnExit = false))
        assertTrue(SessionPersistence.shouldRestore(clearOnExit = false))
        assertFalse(SessionPersistence.shouldPersist(clearOnExit = true))
        assertFalse(SessionPersistence.shouldRestore(clearOnExit = true))
    }

    // -- item 5: the controller wiring ----------------------------

    @Test
    fun controllerWiresPersistenceThroughItsPublishChokePoint() {
        val controller = mainSource("desktop/BrowserController.kt")
        // Every tab mutation republishes through bump(); the
        // persist rides it, coalesced by the serialized form.
        assertTrue(
            controller.contains(
                "private fun bump() {\n        tabsTick++\n        persistSession()",
            ),
        )
        assertTrue(controller.contains("SessionPersistence.shouldPersist"))
        assertTrue(controller.contains("SessionFile.writeSerialized(sessionFile, json)"))
        // Launch restore: the shared gates + the launch merge +
        // the store recording, in the controller's init path.
        assertTrue(controller.contains("SessionPersistence.shouldRestore"))
        assertTrue(controller.contains("SessionFile.readForLaunch("))
        assertTrue(controller.contains("TorProcessHost.LIVE_FILE"))
        assertTrue(controller.contains("tabStore.restoreSession(persisted.tabs, persisted.selectedId)"))
        // Clear-on-exit governance: the toggle deletes the file
        // at once, and shutdown deletes it under the setting.
        assertTrue(controller.contains("fun setClearOnExit(value: Boolean)"))
        assertTrue(controller.contains("SessionFile.delete(sessionFile)"))
    }

    @Test
    fun settingsSwitchRoutesThroughTheController() {
        val panels = mainSource("ui/Panels.kt")
        assertTrue(panels.contains("controller.setClearOnExit(it)"))
        assertFalse(panels.contains("controller.settings.clearOnExit = it"))
    }

    // -- items 4 + 8 + 10: the Home surfaces -----------------------

    @Test
    fun mainHomeCarriesTilesFavoritesSectionAndBanner() {
        val window = mainSource("ui/BrowserWindow.kt")
        // Item 8: the 2x2 tile grid replaces the text-button row.
        assertTrue(window.split("HomeQuickActionTile(").size - 1 >= 4)
        assertTrue(window.contains("Icons.Filled.VpnKey"))
        assertTrue(window.contains("Icons.Filled.History"))
        assertFalse(window.contains("OutlinedButton(onClick = { controller.newTab(TabKind.PRIVATE) })"))
        // Item 4: first five favorites, ephemeral-suppressed.
        assertTrue(window.contains("PrivacyRules.isEphemeral(tab.kind)"))
        assertTrue(window.contains("homeFavorites.take(5)"))
        assertTrue(window.contains("controller.load(tab, favorite.url)"))
        // Item 10: the banner under the shared decision, its
        // dismissal persisted in DesktopSettings.
        assertTrue(window.contains("DefaultBrowser.shouldShowHomeBanner("))
        assertTrue(window.contains("home_default_browser_banner"))
        assertTrue(window.contains("controller.desktopSettings.defaultBrowserBannerDismissed = true"))
        assertTrue(window.contains("controller.defaultBrowser.setAsDefault()"))
    }

    @Test
    fun torHomeCarriesItsOwnTiles() {
        val window = mainSource("ui/TorBrowserWindow.kt")
        val home = window.substring(window.indexOf("private fun TorHomeSurface"))
        assertTrue(home.split("HomeQuickActionTile(").size - 1 >= 4)
        assertTrue(home.contains("controller.newTab()"))
        assertTrue(home.contains("controller.showFavorites()"))
        assertTrue(home.contains("controller.requestSurface(ToolbarDestination.SETTINGS)"))
        assertTrue(home.contains("controller.requestSurface(ToolbarDestination.ABOUT)"))
        // No History tile in Tor space: Tor tabs write no
        // history, so there is nothing honest to offer.
        assertFalse(home.contains("Icons.Filled.History"))
    }

    @Test
    fun tileShapeIsThePhonesTile() {
        val tiles = mainSource("ui/HomeTiles.kt")
        assertTrue(tiles.contains("PRESS_SINK"))
        assertTrue(tiles.contains("PRESS_MS"))
        assertTrue(tiles.contains(".height(56.dp)"))
        assertTrue(tiles.contains("RoundedCornerShape(16.dp)"))
    }

    @Test
    fun bannerDismissalPersistsInDesktopSettings() {
        val settings = mainSource("desktop/DesktopSettings.kt")
        assertTrue(settings.contains("defaultBrowserBannerDismissed"))
        val build = source("desktop/build.gradle.kts", "build.gradle.kts")
        assertTrue(build.contains("\"data/DefaultBrowser.kt\""))
        assertTrue(build.contains("\"DefaultBrowserTest.kt\""))
    }

    // -- item 6 delta: the Tor bootstrap deadline -------------------

    @Test
    fun torBootstrapDeadlineMatchesThePhone() {
        val manager = mainSource("tor/DesktopTorManager.kt")
        assertTrue(manager.contains("System.currentTimeMillis() + 90_000"))
        assertTrue(manager.contains("No circuit after 90 s"))
        assertFalse(manager.contains("120_000"))
        assertFalse(manager.contains("120 s"))
    }
}
