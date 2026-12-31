package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.tabs.TabKind
import net.sentinelsafeguard.browserapp.tabs.TabState
import net.sentinelsafeguard.browserapp.tor.TorChildArgs
import net.sentinelsafeguard.browserapp.tor.TorChildStatus
import net.sentinelsafeguard.browserapp.tor.TorCommand
import net.sentinelsafeguard.browserapp.tor.TorCommands
import net.sentinelsafeguard.browserapp.tor.TorLaunchCommand
import net.sentinelsafeguard.browserapp.tor.TorSessionSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// ---------------------------------------------------------------------------
// Desktop 1.0.3 second-process Tor pins: the child argument
// contract, the launch-command construction, the sequenced
// command channel, the live-merge rules (adoption, tombstones,
// selection), the child-side close rules, and the child status
// round-trip. These are the rules that keep the two processes'
// tab models from drifting — and the tombstone rule is the one
// that keeps a closed Tor tab from resurrecting out of sync lag.
// ---------------------------------------------------------------------------

class TorSecondProcessTest {

    private fun torTab(id: String, url: String = "", title: String = "") =
        TabState(id = id, kind = TabKind.TOR, url = url, title = title)

    // -- child arguments ------------------------------------------------

    @Test
    fun childArgsRoundTrip() {
        val dir = File("/tmp/ogre-test/tor-session")
        val built = TorChildArgs.build(dir, 4242L)
        assertTrue(TorChildArgs.isChild(built.toTypedArray()))
        val parsed = TorChildArgs.parse(built.toTypedArray())
        assertEquals(dir.absolutePath, parsed?.sessionDir?.absolutePath)
        assertEquals(4242L, parsed?.parentPid)
    }

    @Test
    fun childArgsRefuseIncompleteOrMalformed() {
        // Not a child launch at all.
        assertFalse(TorChildArgs.isChild(arrayOf("--something-else")))
        assertNull(TorChildArgs.parse(arrayOf("--something-else")))
        // Flag without the session dir / pid.
        assertNull(TorChildArgs.parse(arrayOf(TorChildArgs.CHILD_FLAG)))
        // Non-numeric pid.
        assertNull(
            TorChildArgs.parse(
                arrayOf(
                    TorChildArgs.CHILD_FLAG,
                    "--tor-session-dir=/tmp/x",
                    "--tor-parent-pid=abc",
                ),
            ),
        )
        // A pid of zero is not a parent.
        assertNull(
            TorChildArgs.parse(
                arrayOf(
                    TorChildArgs.CHILD_FLAG,
                    "--tor-session-dir=/tmp/x",
                    "--tor-parent-pid=0",
                ),
            ),
        )
    }

    // -- launch command ---------------------------------------------------

    @Test
    fun launchCommandRelaunchesThePackagedApp() {
        val cmd = TorLaunchCommand.build(
            processCommand = "/opt/ogre-browser/bin/Ogre Browser",
            javaHome = "/opt/ogre-browser/lib/runtime",
            classPath = "ignored",
            childArgs = listOf(TorChildArgs.CHILD_FLAG, "--tor-parent-pid=7"),
        )
        assertEquals("/opt/ogre-browser/bin/Ogre Browser", cmd.first())
        assertEquals(TorChildArgs.CHILD_FLAG, cmd[1])
        assertEquals(3, cmd.size)
    }

    @Test
    fun launchCommandReplaysTheJvmForDevRuns() {
        val cmd = TorLaunchCommand.build(
            processCommand = "/usr/lib/jvm/bin/java",
            javaHome = "/usr/lib/jvm",
            classPath = "/app/classes:/app/libs.jar",
            childArgs = listOf(TorChildArgs.CHILD_FLAG),
        )
        // The child is started by the OS that runs this: java.exe on
        // Windows, java elsewhere, inside the given Java home.
        val windows = System.getProperty("os.name").lowercase().contains("win")
        assertEquals(if (windows) "java.exe" else "java", java.io.File(cmd[0]).name)
        assertEquals(java.io.File("/usr/lib/jvm/bin").absolutePath, java.io.File(cmd[0]).parent)
        assertEquals("-cp", cmd[1])
        assertEquals("/app/classes:/app/libs.jar", cmd[2])
        assertEquals(TorLaunchCommand.MAIN_CLASS, cmd[3])
        assertEquals(TorChildArgs.CHILD_FLAG, cmd[4])
        // A missing process command takes the same JVM route.
        val fallback = TorLaunchCommand.build(null, "/usr/lib/jvm", "cp", emptyList())
        assertEquals(TorLaunchCommand.MAIN_CLASS, fallback[3])
    }

    @Test
    fun launchCommandKnowsJavaBinaries() {
        assertTrue(TorLaunchCommand.isJavaBinary("/usr/bin/java"))
        assertTrue(TorLaunchCommand.isJavaBinary("C:\\jdk\\bin\\java.exe"))
        assertTrue(TorLaunchCommand.isJavaBinary("/usr/bin/javaw"))
        assertFalse(TorLaunchCommand.isJavaBinary("/opt/ogre-browser/bin/Ogre Browser"))
        assertFalse(TorLaunchCommand.isJavaBinary("/usr/bin/javascript"))
    }

    // -- commands ------------------------------------------------------------

    @Test
    fun commandsRoundTripAndFilterBySequence() {
        val commands = listOf(
            TorCommand(1, TorCommand.Type.LOAD_URL, "t1", "https://check.torproject.org/"),
            TorCommand(2, TorCommand.Type.RELOAD, "t1"),
            TorCommand(3, TorCommand.Type.RAISE, ""),
        )
        val decoded = TorCommands.decode(TorCommands.encode(commands))
        assertEquals(commands, decoded)
        assertEquals(
            listOf(2L, 3L),
            TorCommands.newSince(decoded, 1).map { it.seq },
        )
        assertTrue(TorCommands.newSince(decoded, 3).isEmpty())
        // A re-read of the same file applies nothing twice.
        assertTrue(TorCommands.newSince(decoded, 3).isEmpty())
    }

    @Test
    fun commandsDecodeDefensively() {
        assertTrue(TorCommands.decode("").isEmpty())
        assertTrue(TorCommands.decode("not json").isEmpty())
        assertTrue(TorCommands.decode("{}").isEmpty())
        // Unknown types and blank tab ids are dropped, known ones kept.
        val decoded = TorCommands.decode(
            """{"commands":[
                {"seq":1,"type":"FLY_TO_MOON","tabId":"t1","url":""},
                {"seq":2,"type":"RELOAD","tabId":"","url":""},
                {"seq":3,"type":"RELOAD","tabId":"t9","url":""}
            ]}""",
        )
        assertEquals(1, decoded.size)
        assertEquals(3L, decoded[0].seq)
        assertEquals("t9", decoded[0].tabId)
    }

    // -- live merge -------------------------------------------------------------

    @Test
    fun mergeLiveUpdatesParentTabsAndKeepsUnreportedOnes() {
        val parent = listOf(
            torTab("a", "https://old.example/", "Old"),
            torTab("b", "https://b.example/", "B"),
        )
        val live = listOf(torTab("a", "https://new.example/", "New"))
        val merged = TorSessionSync.mergeLive(
            parentTorTabs = parent,
            liveTabs = live,
            liveSelectedId = null,
            tombstones = emptySet(),
            syncSelection = false,
        )
        assertEquals(2, merged.tabs.size)
        assertEquals("https://new.example/", merged.tabs.first { it.id == "a" }.url)
        assertEquals("New", merged.tabs.first { it.id == "a" }.title)
        // b was not in the live report: kept as-is (the child may
        // simply not have opened it yet).
        assertEquals("https://b.example/", merged.tabs.first { it.id == "b" }.url)
        assertNull(merged.selectedTorId)
    }

    @Test
    fun mergeLiveAdoptsChildPopupsButNeverTombstones() {
        val parent = listOf(torTab("a"))
        val live = listOf(
            torTab("a"),
            torTab("popup-1", "https://popup.example/"),
            torTab("closed-1", "https://closed.example/"),
        )
        val merged = TorSessionSync.mergeLive(
            parentTorTabs = parent,
            liveTabs = live,
            liveSelectedId = null,
            tombstones = setOf("closed-1"),
            syncSelection = false,
        )
        assertEquals(setOf("a", "popup-1"), merged.tabs.map { it.id }.toSet())
    }

    @Test
    fun mergeLiveSelectionFollowsTheChildOnlyWhenAsked() {
        val parent = listOf(torTab("a"), torTab("b"))
        val live = listOf(torTab("a"), torTab("b"))
        val synced = TorSessionSync.mergeLive(parent, live, "b", emptySet(), syncSelection = true)
        assertEquals("b", synced.selectedTorId)
        // syncSelection false = the parent is reading a normal
        // tab; the child's browsing must not steal its selection.
        val unsynced = TorSessionSync.mergeLive(parent, live, "b", emptySet(), syncSelection = false)
        assertNull(unsynced.selectedTorId)
        // A live selection naming no merged tab is ignored.
        val foreign = TorSessionSync.mergeLive(parent, live, "nope", emptySet(), syncSelection = true)
        assertNull(foreign.selectedTorId)
    }

    // -- child-side close rules ---------------------------------------------------

    @Test
    fun tabsToCloseInChildHonorsParentClosesAndChildCreations() {
        val childTabs = listOf(torTab("a"), torTab("b"), torTab("popup-1"))
        val session = listOf(torTab("a"))
        // b: parent closed it (in neither the session file nor
        // childCreated) -> closes. popup-1: child-created, not
        // yet echoed -> survives.
        assertEquals(
            listOf("b"),
            TorSessionSync.tabsToCloseInChild(childTabs, session, setOf("popup-1")),
        )
        // Once the parent echoes the popup back, its existence is
        // the parent's: if the parent then drops it, it closes.
        val echoed = TorSessionSync.tabsToCloseInChild(
            childTabs,
            listOf(torTab("a"), torTab("popup-1")),
            childCreated = emptySet(),
        )
        assertEquals(listOf("b"), echoed)
        val dropped = TorSessionSync.tabsToCloseInChild(
            childTabs,
            listOf(torTab("a")),
            childCreated = emptySet(),
        )
        assertEquals(setOf("b", "popup-1"), dropped.toSet())
    }

    // -- child status ----------------------------------------------------------------

    @Test
    fun childStatusRoundTrips() {
        val failed = TorChildStatus(TorChildStatus.FAILED, "proxy refused")
        val parsed = TorChildStatus.parse(TorChildStatus.encode(failed))
        assertEquals(failed, parsed)
        val browsing = TorChildStatus(TorChildStatus.BROWSING)
        assertEquals(
            browsing,
            TorChildStatus.parse(TorChildStatus.encode(browsing)),
        )
        assertNull(TorChildStatus.parse(""))
        assertNull(TorChildStatus.parse("{}"))
        assertNull(TorChildStatus.parse("garbage"))
    }
}
