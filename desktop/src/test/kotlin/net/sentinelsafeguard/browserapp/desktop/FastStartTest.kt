package net.sentinelsafeguard.browserapp.desktop

import me.friwi.jcefmaven.CefBuildInfo
import me.friwi.jcefmaven.EnumPlatform
import me.friwi.jcefmaven.impl.step.fetch.PackageClasspathStreamer
import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import net.sentinelsafeguard.browserapp.tabs.TabKind
import org.cef.browser.CefBrowser
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// The window comes first, the engine after it, and nothing asked
// for in between is lost: not a click, not a link, not a typed
// address.
class FastStartTest {

    private val root = Files.createTempDirectory("ogre-start").toFile()

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    // -- hand-offs before there is a window ----------------------------

    @Test
    fun handOffBeforeTheWindowIsAcceptedAndDeliveredInOrder() {
        val primary = SingleInstance(root)
        assertTrue(primary.tryBecomePrimary())
        val queue = LaunchQueue()
        val offered = LinkedBlockingQueue<Unit>()
        primary.listen { queue.offer(it); offered.put(Unit) }

        // No window yet: both launches are told they were heard.
        assertTrue(SingleInstance(root).forward(listOf("https://example.com/a"), attempts = 1))
        assertTrue(SingleInstance(root).forward(emptyList(), attempts = 1))
        repeat(2) { assertNotNull(offered.poll(5, TimeUnit.SECONDS)) }

        val window = CopyOnWriteArrayList<List<String>>()
        queue.attach { window += it }
        assertEquals(listOf(listOf("https://example.com/a"), emptyList()), window.toList())

        // From now on hand-offs go straight to the window, once.
        assertTrue(SingleInstance(root).forward(listOf("https://example.com/b"), attempts = 1))
        assertNotNull(offered.poll(5, TimeUnit.SECONDS))
        assertEquals(3, window.size)
        assertEquals(listOf("https://example.com/b"), window.last())
    }

    @Test
    fun queuedHandOffsStillNeedTheTokenAndOnlyCarryWebPages() {
        val primary = SingleInstance(root)
        assertTrue(primary.tryBecomePrimary())
        val got = LinkedBlockingQueue<List<String>>()
        primary.listen { got.put(it) }
        val (port, token) = File(root, "instance.port").readLines()
        fun send(first: String) = java.net.Socket(InetAddress.getLoopbackAddress(), port.toInt()).use { s ->
            s.getOutputStream().write("$first\nfile:///etc/passwd\nhttps://example.com\n".toByteArray())
            s.shutdownOutput()
            s.getInputStream().readBytes()
        }
        send("wrong")
        send(token)
        assertEquals(listOf("https://example.com"), got.poll(5, TimeUnit.SECONDS))
        assertNull(got.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun portFileOfADeadOgreIsNotEvenTried() {
        val gone = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-version")
            .redirectErrorStream(true).start().also { it.inputStream.readBytes(); it.waitFor() }.pid()
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { other ->
            other.soTimeout = 300
            File(root, "instance.port").writeText("${other.localPort}\nold-token\n$gone\n")
            assertFalse(SingleInstance(root).forward(listOf("https://example.com"), attempts = 1))
            val connected = runCatching { other.accept().close() }.isSuccess
            assertFalse("a stale port must not be connected to", connected)
        }
    }

    @Test
    fun launchWhileTheOldWindowClosesOpensItsOwn() {
        val closing = SingleInstance(root)
        assertTrue(closing.enter(emptyList()))
        val shown = LinkedBlockingQueue<List<String>>()
        closing.listen { shown.put(it) }
        assertFalse(SingleInstance(root).enter(listOf("https://example.com/a"), waitMs = 0))
        assertEquals(listOf("https://example.com/a"), shown.poll(5, TimeUnit.SECONDS))

        // The window is gone, the process still holds the profile.
        closing.stopListening()
        val next = SingleInstance(root)
        assertFalse("never two on one profile", next.enter(listOf("https://example.com/b"), waitMs = 300))
        assertNull(shown.poll(100, TimeUnit.MILLISECONDS))

        val waiting = java.util.concurrent.CompletableFuture.supplyAsync { next.enter(emptyList(), waitMs = 20_000) }
        Thread.sleep(400)
        assertFalse(waiting.isDone)
        closing.release()
        assertTrue(waiting.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun aStuckOgreIsReportedAndNeverDoubled() {
        val stuck = SingleInstance(root)
        assertTrue(stuck.enter(emptyList())) // holds the profile, never listens
        var told = 0
        assertFalse(SingleInstance(root).enter(emptyList(), waitMs = 300) { told++ })
        assertEquals(1, told)
        // An Ogre that answers needs no message.
        stuck.listen { }
        assertFalse(SingleInstance(root).enter(emptyList(), waitMs = 300) { told++ })
        assertEquals(1, told)
        val texts = listOf(DesktopCopy.EN, DesktopCopy.ES).map { it["dt_not_responding"].orEmpty() }
        assertTrue(texts.all { it.startsWith("Ogre Browser") })
        assertEquals(2, texts.toSet().size)
    }

    // -- the engine waits for the window, pages wait for the engine -----

    private class FakeEngine(events: CefHostEvents, dirs: DataDirs) :
        CefHost(EngineConfig.main(dirs), events) {
        var starts = 0
        var ready = false
        val created = mutableListOf<Triple<String, TabKind, String>>()
        override val isReady get() = ready
        override fun ensureStarted() { starts++ }
        override fun hasBrowser(tabId: String) = created.any { it.first == tabId }
        override fun createBrowser(tabId: String, kind: TabKind, url: String): CefBrowser? {
            check(ready) { "browser asked for before the engine is ready" }
            created += Triple(tabId, kind, url)
            return null
        }
    }

    private fun controller(): Pair<BrowserController, FakeEngine> {
        lateinit var engine: FakeEngine
        val dirs = DataDirs.forRoot(root)
        val controller = BrowserController(dirs, engine = { FakeEngine(it, dirs).also { e -> engine = e } })
        return controller to engine
    }

    @Test
    fun engineDoesNotStartBeforeTheWindowHasDrawn() {
        val (c, engine) = controller()
        c.newTab(TabKind.NORMAL, "https://example.com/link")
        assertEquals(0, engine.starts)
        c.onWindowShown()
        assertTrue(engine.starts > 0)
    }

    @Test
    fun addressesAskedForBeforeTheEngineLoadOnceItIsReady() {
        val (c, engine) = controller()
        // A link from the launch, a hand-off, and a typed address
        // that replaces an earlier one in the same tab.
        val link = c.newTab(TabKind.NORMAL, "https://example.com/link")!!
        c.onWindowShown()
        val private = c.newTab(TabKind.PRIVATE, "https://example.com/private")!!
        val typed = c.newTab(TabKind.NORMAL)!!
        c.submitAddress(typed, "https://example.com/first")
        c.submitAddress(typed, "https://example.com/second")
        val closed = c.newTab(TabKind.NORMAL, "https://example.com/closed")!!
        c.closeTab(closed.id)
        assertTrue(engine.created.isEmpty())

        engine.ready = true
        c.onEngineReady()
        assertEquals(
            setOf(
                Triple(link.id, TabKind.NORMAL, "https://example.com/link"),
                Triple(private.id, TabKind.PRIVATE, "https://example.com/private"),
                Triple(typed.id, TabKind.NORMAL, "https://example.com/second"),
            ),
            engine.created.toSet(),
        )
        assertEquals(3, engine.created.size)
    }

    @Test
    fun onionAndTorNeverWaitForTheMainEngine() {
        val (c, engine) = controller()
        val tab = c.tabStore.tabs.first()
        c.tabStore.torTransportReady = false
        // The Tor gate itself, not the network: nothing is started
        // here because the record is made on a Tor tab directly.
        c.tabStore.importTorTabs(
            listOf(tab.copy(id = "tor-1", kind = TabKind.TOR, url = "http://abc.onion/")), null,
        )
        c.onWindowShown()
        engine.ready = true
        c.onEngineReady()
        c.tabStore.tabs.filter { it.kind == TabKind.TOR }.forEach { c.ensureBrowser(it) }
        assertTrue(engine.created.none { it.second == TabKind.TOR || it.third.contains(".onion") })
    }

    @Test
    fun startsAgainAfterClearBrowsingData() {
        // The clear-data flag is consumed by the next start, which
        // rewrites desktop.json before there is a window.
        val stores = File(root, "stores").apply { mkdirs() }
        File(stores, "desktop.json").writeText("{\"cacheWipePending\":true}")
        val cache = File(root, "cef/cache").apply { mkdirs() }
        val (c, _) = controller()
        assertFalse(c.desktopSettings.cacheWipePending)
        assertFalse(cache.exists())
    }

    // -- timing lines -----------------------------------------------------

    @Test
    fun startupLinesCarryPhaseAndMillisecondsOnly() {
        val lines = mutableListOf<String>()
        val log = StartupLog(sinceStartMs = { 42 }, write = { lines += it })
        StartupPhase.entries.forEach { log.mark(it) }
        log.mark(StartupPhase.FIRST_FRAME) // once per start
        assertEquals(StartupPhase.entries.size, lines.size)
        assertTrue(lines.all { it.matches(Regex("startup phase=[a-z-]+ ms=42")) })
    }

    // -- the engine that ships ---------------------------------------------

    @Test
    fun thisPlatformsEngineIsBundledAndNoOther() {
        val info = CefBuildInfo.fromClasspath()
        val here = EnumPlatform.getCurrentPlatform()
        PackageClasspathStreamer.streamNatives(info, here).use {
            assertNotNull("no bundled engine for ${here.identifier}", it)
        }
        val others = EnumPlatform.values().filter { it != here }
            .filter { p -> PackageClasspathStreamer.streamNatives(info, p)?.also { it.close() } != null }
        assertEquals(emptyList<EnumPlatform>(), others)
    }
}
