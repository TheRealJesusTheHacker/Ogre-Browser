package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.data.PersistedSession
import net.sentinelsafeguard.browserapp.data.SessionFile
import net.sentinelsafeguard.browserapp.data.SessionPersistence
import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tabs.TabStore
import net.sentinelsafeguard.browserapp.tor.TorSyncFile
import net.sentinelsafeguard.browserapp.tor.TorTabSync
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Persistent tabs (1.3.1): the session serializer/parser, the
 *  TabStore restore gate, the session file's launch merge /
 *  1.3.0 migration, and the clear-data / clear-on-exit rules.
 *  The privacy pins are the point: a PRIVATE tab must be
 *  impossible to persist or restore at EVERY layer, and a
 *  restored TOR tab must stay a record — never a load — until
 *  the transport is READY. */
class SessionPersistenceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun normal(id: String, url: String = "", title: String = "") =
        TabState(id = id, kind = TabKind.NORMAL, url = url, title = title)

    private fun tor(id: String, url: String = "", title: String = "") =
        TabState(id = id, kind = TabKind.TOR, url = url, title = title)

    private fun priv(id: String, url: String = "", title: String = "") =
        TabState(id = id, kind = TabKind.PRIVATE, url = url, title = title)

    // -- serializer / parser ----------------------------------------

    @Test
    fun roundTripPreservesNormalAndTorTabsAndSelection() {
        val tabs = listOf(
            normal("n1", "https://a.example", "A"),
            tor("t1", "http://x.onion/", "X"),
            normal("n2", "https://b.example", "B"),
        )
        val parsed = SessionPersistence.parse(SessionPersistence.serialize(tabs, "t1"))
        assertEquals(tabs, parsed.tabs)
        assertEquals("t1", parsed.selectedId)
    }

    @Test
    fun serializedFormCarriesOnlyIdKindUrlTitlePerTab() {
        // The format's whole promise: no scroll position, no
        // form state, no page state of any kind rides along.
        val json = SessionPersistence.serialize(
            listOf(normal("n1", "https://a.example", "A").copy(loading = true, progress = 42)),
            "n1",
        )
        val root = JSONObject(json)
        assertEquals(SessionPersistence.VERSION, root.getInt("version"))
        val entry = root.getJSONArray("tabs").getJSONObject(0)
        val keys = mutableSetOf<String>()
        entry.keys().forEach { keys += it }
        assertEquals(setOf("id", "kind", "url", "title"), keys)
    }

    @Test
    fun serializeNeverWritesPrivateTabs() {
        val secret = priv("p1", "https://secret.example", "Secret")
        val json = SessionPersistence.serialize(
            listOf(normal("n1", "https://a.example"), secret),
            "p1",
        )
        // Not in the parsed result — and not anywhere in the
        // raw bytes either: a private tab's address reaching
        // the file at all is the privacy defect, selected or not.
        assertFalse(json.contains("p1"))
        assertFalse(json.contains("secret.example"))
        assertFalse(json.contains("PRIVATE"))
        val parsed = SessionPersistence.parse(json)
        assertEquals(listOf("n1"), parsed.tabs.map { it.id })
        // A selection naming the dropped private tab dangles
        // nowhere: the serializer writes it as null.
        assertNull(parsed.selectedId)
    }

    @Test
    fun parseDropsHandCraftedPrivateEntries() {
        // A hand-crafted (or stale, or hostile) file that claims
        // a PRIVATE tab restores everything EXCEPT that tab.
        val crafted = """
            {"version":1,"tabs":[
              {"id":"n1","kind":"NORMAL","url":"https://a.example","title":"A"},
              {"id":"p1","kind":"PRIVATE","url":"https://secret.example","title":"S"},
              {"id":"t1","kind":"TOR","url":"http://x.onion/","title":"X"}
            ],"selectedId":"p1"}
        """.trimIndent()
        val parsed = SessionPersistence.parse(crafted)
        assertEquals(listOf("n1", "t1"), parsed.tabs.map { it.id })
        assertTrue(parsed.tabs.none { it.kind == TabKind.PRIVATE })
        assertFalse(parsed.tabs.any { it.url.contains("secret") })
        assertNull(parsed.selectedId)
    }

    @Test
    fun parseHandlesEmptySessionShapes() {
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parse("{}"))
        assertEquals(
            PersistedSession.EMPTY,
            SessionPersistence.parse("""{"version":1,"tabs":[],"selectedId":null}"""),
        )
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parseOrEmpty(null))
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parseOrEmpty(""))
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parseOrEmpty("   "))
    }

    @Test
    fun parseOrEmptyTreatsCorruptJsonAsCleanStart() {
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parseOrEmpty("not json {{{"))
        assertEquals(
            PersistedSession.EMPTY,
            SessionPersistence.parseOrEmpty("""{"tabs":[{"id":"n1","kind":"NOR"""),
        )
        assertEquals(PersistedSession.EMPTY, SessionPersistence.parseOrEmpty("[1,2,3]"))
    }

    @Test
    fun torTabWithBlankUrlSurvivesRoundTrip() {
        // A blank Tor tab is a real tray record (the Tor home
        // tab) — TorTabSync keeps it, so the session file does
        // too. It restores as a record with no address, and
        // therefore nothing to load.
        val parsed = SessionPersistence.parse(
            SessionPersistence.serialize(listOf(tor("t1", "")), "t1"),
        )
        assertEquals(1, parsed.tabs.size)
        assertEquals(TabKind.TOR, parsed.tabs.single().kind)
        assertEquals("", parsed.tabs.single().url)
        assertEquals("t1", parsed.selectedId)
    }

    @Test
    fun selectedIdMissingFromTabListIsDroppedOnParse() {
        val json = SessionPersistence.serialize(listOf(normal("n1", "https://a.example")), "ghost")
        assertNull(SessionPersistence.parse(json).selectedId)
        val crafted = """{"tabs":[{"id":"n1","kind":"NORMAL","url":"","title":""}],"selectedId":"nope"}"""
        assertNull(SessionPersistence.parse(crafted).selectedId)
    }

    @Test
    fun unknownFieldsAndFutureKindsAreIgnored() {
        val crafted = """
            {"version":99,"futureRootField":{"x":1},"tabs":[
              {"id":"n1","kind":"NORMAL","url":"https://a.example","title":"A","futureField":true},
              {"id":"f1","kind":"HOLOGRAM","url":"https://future.example","title":"F"},
              {"id":"","kind":"NORMAL","url":"https://blankid.example","title":""},
              {"kind":"NORMAL","url":"https://noid.example","title":""}
            ],"selectedId":"n1","anotherFutureField":[1,2]}
        """.trimIndent()
        val parsed = SessionPersistence.parse(crafted)
        assertEquals(listOf(normal("n1", "https://a.example", "A")), parsed.tabs)
        assertEquals("n1", parsed.selectedId)
    }

    @Test
    fun duplicateIdsAreDedupedKeepingTheFirst() {
        val crafted = """
            {"tabs":[
              {"id":"n1","kind":"NORMAL","url":"https://first.example","title":"First"},
              {"id":"n1","kind":"NORMAL","url":"https://second.example","title":"Second"},
              {"id":"t1","kind":"TOR","url":"http://a.onion/","title":""},
              {"id":"t1","kind":"TOR","url":"http://b.onion/","title":""}
            ],"selectedId":"n1"}
        """.trimIndent()
        val parsed = SessionPersistence.parse(crafted)
        assertEquals(listOf("n1", "t1"), parsed.tabs.map { it.id })
        assertEquals("https://first.example", parsed.tabs.first { it.id == "n1" }.url)
        assertEquals("http://a.onion/", parsed.tabs.first { it.id == "t1" }.url)
        // The serializer dedupes the same way.
        val out = SessionPersistence.parse(
            SessionPersistence.serialize(
                listOf(normal("n1", "https://x.example"), normal("n1", "https://y.example")),
                "n1",
            ),
        )
        assertEquals(1, out.tabs.size)
        assertEquals("https://x.example", out.tabs.single().url)
    }

    @Test
    fun torSliceIsExactlyWhatTorTabSyncSerializes() {
        // Unification pin: the session file's TOR entries, read
        // back as a Tor sync document, are the SAME tabs
        // TorTabSync produces from the same store state — the
        // two files cannot disagree about Tor tabs.
        val mixed = listOf(
            normal("n1", "https://a.example", "A"),
            tor("t1", "http://x.onion/", "X"),
            tor("t2", "", ""),
            priv("p1", "https://secret.example"),
        )
        val root = JSONObject(SessionPersistence.serialize(mixed, "t1"))
        val arr = root.getJSONArray("tabs")
        val torArr = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("kind") == "TOR") torArr.put(o)
        }
        val torDoc = JSONObject().put("tabs", torArr).put("selectedId", JSONObject.NULL).toString()
        val (fromSession, _) = TorTabSync.parse(torDoc)
        val (direct, _) = TorTabSync.parse(TorTabSync.serialize(mixed, "t1"))
        assertEquals(direct, fromSession)
        assertEquals(listOf("t1", "t2"), fromSession.map { it.id })
    }

    // -- Tor handoff merge / migration (pure) ------------------------

    @Test
    fun torHandoffMigratesIntoAnEmptySession() {
        // The 1.3.0 shape: no session file, only the Tor tabs
        // tor-session.json kept. They become the session.
        val migrated = SessionPersistence.withTorHandoff(
            PersistedSession.EMPTY,
            listOf(tor("t1", "http://x.onion/", "X"), tor("t2", "")),
            "t2",
        )
        assertEquals(listOf("t1", "t2"), migrated.tabs.map { it.id })
        assertTrue(migrated.tabs.all { it.kind == TabKind.TOR })
        assertEquals("t2", migrated.selectedId)
    }

    @Test
    fun torHandoffReplacesStaleTorSliceAndKeepsNormalTabs() {
        val session = PersistedSession(
            tabs = listOf(normal("n1", "https://a.example"), tor("old", "http://old.onion/")),
            selectedId = "n1",
        )
        val merged = SessionPersistence.withTorHandoff(
            session,
            listOf(tor("new", "http://new.onion/")),
            "new",
        )
        assertEquals(listOf("n1", "new"), merged.tabs.map { it.id })
        // The session's own selection survives when it still
        // names a merged tab.
        assertEquals("n1", merged.selectedId)
        // When it does not, the handoff's selection wins.
        val reselected = SessionPersistence.withTorHandoff(
            PersistedSession(listOf(tor("old", "http://old.onion/")), "old"),
            listOf(tor("new", "http://new.onion/")),
            "new",
        )
        assertEquals("new", reselected.selectedId)
    }

    // -- clear-data / clear-on-exit rules ----------------------------

    @Test
    fun clearOnExitGatesBothPersistAndRestore() {
        assertFalse(SessionPersistence.shouldPersist(clearOnExit = true))
        assertFalse(SessionPersistence.shouldRestore(clearOnExit = true))
        assertTrue(SessionPersistence.shouldPersist(clearOnExit = false))
        assertTrue(SessionPersistence.shouldRestore(clearOnExit = false))
    }

    @Test
    fun clearDataScrubLeavesNormalTabsAndRemovesTorRecords() {
        // The ViewModel's Clear Browsing Data path, at the logic
        // level: closeAllEphemeral + removeAllTorTabs is what the
        // store holds afterwards, and the session write that
        // follows (publish -> persist) must therefore carry no
        // Tor record and no private record — while the NORMAL
        // tabs the copy does NOT close stay restorable.
        var n = 0
        val store = TabStore(
            torTransportReady = true,
            idFactory = { "tab-${n++}" },
            clock = { 1L },
        )
        val keep = store.open(TabKind.NORMAL, "https://keep.example")!!
        store.open(TabKind.PRIVATE, "https://secret.example")
        store.open(TabKind.TOR, "http://x.onion/")
        store.closeAllEphemeral()
        store.removeAllTorTabs()
        val json = SessionPersistence.serialize(store.tabs, store.selectedId)
        assertFalse(json.contains("x.onion"))
        assertFalse(json.contains("secret.example"))
        assertFalse(json.contains("TOR"))
        val parsed = SessionPersistence.parse(json)
        assertEquals(listOf(keep.id), parsed.tabs.map { it.id })
        assertEquals("https://keep.example", parsed.tabs.single().url)
    }

    // -- TabStore restore ---------------------------------------------

    @Test
    fun restoreRecordsTorTabsWithoutFakingReadiness() {
        // THE fail-closed pin: restoring a Tor tab records it in
        // the tray and changes nothing about transport
        // readiness — the store still refuses to OPEN a Tor tab,
        // and the restored record carries no loading state that
        // could be mistaken for a live page.
        val store = TabStore()
        assertFalse(store.torTransportReady)
        store.restoreSession(
            listOf(tor("t1", "http://x.onion/", "X").copy(loading = true, progress = 55)),
            "t1",
        )
        assertEquals(listOf("t1"), store.tabs.map { it.id })
        assertEquals(TabKind.TOR, store.tabs.single().kind)
        assertFalse(store.tabs.single().loading)
        assertEquals(0, store.tabs.single().progress)
        assertFalse(store.torTransportReady)
        assertNull(store.open(TabKind.TOR, "http://y.onion/"))
        assertEquals("t1", store.selectedId)
    }

    @Test
    fun restoredTorTabStaysFailClosedThroughCloseAndReopen() {
        val store = TabStore()
        store.restoreSession(listOf(tor("t1", "http://x.onion/")), "t1")
        store.close("t1")
        assertTrue(store.canReopenClosed)
        // Reopen is refused while the transport is not READY —
        // a restored Tor tab can never be coaxed into a load
        // over clearnet by the reopen path either.
        assertNull(store.reopenClosed())
        assertTrue(store.tabs.none { it.kind == TabKind.TOR })
    }

    @Test
    fun restoreDropsPrivateTabsAtTheStoreGate() {
        val store = TabStore()
        store.restoreSession(
            listOf(priv("p1", "https://secret.example"), normal("n1", "https://a.example")),
            "p1",
        )
        assertEquals(listOf("n1"), store.tabs.map { it.id })
        // The dropped private selection falls back sanely.
        assertEquals("n1", store.selectedId)
    }

    @Test
    fun restoreSelectionFallsBackToLastTabWhenMissingOrAbsent() {
        val store = TabStore()
        val tabs = listOf(normal("n1", "https://a.example"), normal("n2", "https://b.example"))
        store.restoreSession(tabs, "ghost")
        assertEquals("n2", store.selectedId)
        store.restoreSession(tabs, null)
        assertEquals("n2", store.selectedId)
        store.restoreSession(tabs, "n1")
        assertEquals("n1", store.selectedId)
        store.restoreSession(emptyList(), null)
        assertTrue(store.tabs.isEmpty())
        assertNull(store.selectedId)
    }

    @Test
    fun restoreReplacesContentsAndClearsTheClosedStack() {
        var n = 0
        val store = TabStore(idFactory = { "tab-${n++}" }, clock = { 1L })
        val a = store.open(TabKind.NORMAL, "https://a.example")!!
        store.open(TabKind.NORMAL, "https://b.example")
        store.close(a.id)
        assertTrue(store.canReopenClosed)
        store.restoreSession(listOf(normal("r1", "https://r.example")), "r1")
        assertEquals(listOf("r1"), store.tabs.map { it.id })
        assertFalse(store.canReopenClosed)
        assertNull(store.reopenClosed())
    }

    // -- session file (IO over the pure format) -----------------------

    @Test
    fun sessionFileRoundTripsThroughDisk() {
        val file = File(tmp.root, SessionFile.FILE_NAME)
        assertEquals(PersistedSession.EMPTY, SessionFile.read(file))
        val tabs = listOf(normal("n1", "https://a.example", "A"), tor("t1", "http://x.onion/", "X"))
        SessionFile.write(file, tabs, "n1")
        assertTrue(file.exists())
        assertEquals(PersistedSession(tabs, "n1"), SessionFile.read(file))
    }

    @Test
    fun sessionFileDeleteWipesRestoreData() {
        // The clear-on-exit wipe mechanism, at the file level:
        // after delete, a launch read finds nothing to restore.
        val file = File(tmp.root, SessionFile.FILE_NAME)
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        SessionFile.write(file, listOf(normal("n1", "https://a.example")), "n1")
        SessionFile.delete(file)
        assertFalse(file.exists())
        assertEquals(PersistedSession.EMPTY, SessionFile.readForLaunch(file, torFile))
    }

    @Test
    fun firstLaunchMigratesKeptTorTabsFromTorSessionFile() {
        // 1.3.0 -> 1.3.1: only tor-session.json exists, in the
        // exact format TorTabSync wrote it. Those Tor tabs —
        // and only those — restore.
        val sessionFile = File(tmp.root, SessionFile.FILE_NAME)
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        torFile.writeText(
            TorTabSync.serialize(
                listOf(tor("t1", "http://x.onion/", "X"), tor("t2", "")),
                "t1",
            ),
        )
        val launched = SessionFile.readForLaunch(sessionFile, torFile)
        assertEquals(listOf("t1", "t2"), launched.tabs.map { it.id })
        assertTrue(launched.tabs.all { it.kind == TabKind.TOR })
        assertEquals("t1", launched.selectedId)
    }

    @Test
    fun corruptSessionFileStartsCleanAndTorHandoffDoesNotResurrect() {
        val sessionFile = File(tmp.root, SessionFile.FILE_NAME)
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        sessionFile.writeText("{{{ corrupt")
        torFile.writeText(TorTabSync.serialize(listOf(tor("t1", "http://x.onion/")), "t1"))
        assertEquals(PersistedSession.EMPTY, SessionFile.readForLaunch(sessionFile, torFile))
        // A corrupt Tor handoff beside a missing session file
        // is likewise an empty migration, never foreign tabs.
        val noSession = File(tmp.root, "absent.json")
        val badTor = File(tmp.root, "bad-tor.json")
        badTor.writeText("""{"tabs":[{"id":"x","kind":"NORMAL","url":"https://e.example"}]}""")
        assertEquals(PersistedSession.EMPTY, SessionFile.readForLaunch(noSession, badTor))
    }

    @Test
    fun launchMergeLetsTheTorHandoffWinOverAStaleSessionTorSlice() {
        // The main process died while Tor space was open: the
        // handoff (written by TorActivity on pause/destroy) is
        // fresher than the session file's Tor slice.
        val sessionFile = File(tmp.root, SessionFile.FILE_NAME)
        val torFile = File(tmp.root, TorSyncFile.FILE_NAME)
        SessionFile.write(
            sessionFile,
            listOf(normal("n1", "https://a.example"), tor("old", "http://old.onion/")),
            "n1",
        )
        torFile.writeText(TorTabSync.serialize(listOf(tor("new", "http://new.onion/")), "new"))
        val launched = SessionFile.readForLaunch(sessionFile, torFile)
        assertEquals(listOf("n1", "new"), launched.tabs.map { it.id })
        assertEquals("n1", launched.selectedId)
    }

    // -- copy --------------------------------------------------------

    @Test
    fun torSettingsCopyDescribesRestoreTruthfully() {
        // The Settings Tor copy is part of the feature: it must
        // say tabs restore on relaunch, that a restored Tor tab
        // loads nothing until Tor reconnects, and that private
        // tabs are never kept — in both locales — and it must
        // not promise scroll or form state anywhere.
        val resDir = listOf(File("src/main/res"), File("app/src/main/res"))
            .firstOrNull { it.isDirectory } ?: error("res dir not found")
        fun strings(path: String): Map<String, String> {
            val text = File(resDir, path).readText()
            val out = linkedMapOf<String, String>()
            val re = Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            for (m in re.findAll(text)) out[m.groupValues[1]] = m.groupValues[2]
            return out
        }
        val en = strings("values/strings.xml").getValue("tor_settings_body")
        val es = strings("values-es/strings.xml").getValue("tor_settings_body")
        assertTrue(en.contains("restored when the app relaunches"))
        assertTrue(en.contains("loads no page until Tor has reconnected"))
        assertTrue(en.contains("Private tabs are never kept or restored"))
        assertTrue(es.contains("se restauran"))
        assertTrue(es.contains("Las pestañas privadas nunca se conservan ni se restauran"))
        assertFalse(en.contains("scroll"))
        assertFalse(es.contains("scroll"))
    }
}
