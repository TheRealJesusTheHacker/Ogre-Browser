package net.sentinelsafeguard.browserapp

import net.sentinelsafeguard.browserapp.data.BookmarksStore
import net.sentinelsafeguard.browserapp.data.DownloadProgress
import net.sentinelsafeguard.browserapp.data.DownloadRecord
import net.sentinelsafeguard.browserapp.data.DownloadState
import net.sentinelsafeguard.browserapp.data.DownloadsStore
import net.sentinelsafeguard.browserapp.data.HistoryStore
import net.sentinelsafeguard.browserapp.data.JsonFile
import net.sentinelsafeguard.browserapp.tabs.TabKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The stores' own privacy gate + download truth. The store-side
 *  gate is the second lock: even a call site that forgot
 *  PrivacyRules cannot write a private/Tor page into a list. */
class StoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun json(name: String) = JsonFile(File(tmp.root, name))

    @Test
    fun historyRefusesPrivateAndTorAtTheStore() {
        val h = HistoryStore(json("h.json"))
        assertFalse(h.record(TabKind.PRIVATE, "https://x.example", "x", 1L))
        assertFalse(h.record(TabKind.TOR, "https://x.example", "x", 1L))
        assertTrue(h.all.isEmpty())
        assertTrue(h.record(TabKind.NORMAL, "https://x.example", "x", 1L))
        assertEquals(1, h.all.size)
    }

    @Test
    fun historySkipsInternalPagesAndStacksNoDuplicates() {
        val h = HistoryStore(json("h.json"))
        assertFalse(h.record(TabKind.NORMAL, "about:blank", "", 1L))
        h.record(TabKind.NORMAL, "https://x.example", "", 1L)
        h.record(TabKind.NORMAL, "https://x.example", "Title", 2L)
        assertEquals(1, h.all.size)
        assertEquals("Title", h.all.single().title)
        h.record(TabKind.NORMAL, "https://y.example", "Y", 3L)
        assertEquals("https://y.example", h.all.first().url)
    }

    @Test
    fun historyPersistsAndClears() {
        val file = File(tmp.root, "h.json")
        val h = HistoryStore(JsonFile(file))
        h.record(TabKind.NORMAL, "https://x.example", "x", 1L)
        val reread = HistoryStore(JsonFile(file))
        assertEquals(1, reread.all.size)
        reread.clear()
        assertTrue(HistoryStore(JsonFile(file)).all.isEmpty())
    }

    @Test
    fun bookmarksRefusePrivateAndTorAtTheStore() {
        val b = BookmarksStore(json("b.json"))
        assertFalse(b.add(TabKind.PRIVATE, "https://x.example", "x", 1L))
        assertFalse(b.add(TabKind.TOR, "https://x.example", "x", 1L))
        assertTrue(b.add(TabKind.NORMAL, "https://x.example", "x", 1L))
        assertFalse(b.add(TabKind.NORMAL, "https://x.example", "x", 2L))
        assertTrue(b.contains("https://x.example"))
        assertTrue(b.remove("https://x.example"))
        assertFalse(b.contains("https://x.example"))
    }

    @Test
    fun interruptedDownloadsReconcileToFailedOnRead() {
        val file = File(tmp.root, "d.json")
        val d = DownloadsStore(JsonFile(file))
        d.add(
            DownloadRecord(
                id = "d1", url = "https://x.example/f.zip", fileName = "f.zip",
                startedAtMs = 1L, state = DownloadState.ACTIVE,
            ),
        )
        val reread = DownloadsStore(JsonFile(file))
        assertEquals(DownloadState.FAILED, reread.all.single().state)
        assertEquals("interrupted", reread.all.single().error)
    }

    @Test
    fun downloadProgressTruth() {
        assertEquals(-1, DownloadProgress.percent(10, -1))
        assertEquals(-1, DownloadProgress.percent(10, 0))
        assertEquals(0, DownloadProgress.percent(0, 100))
        assertEquals(37, DownloadProgress.percent(37, 100))
        assertEquals(100, DownloadProgress.percent(150, 100))
    }

    @Test
    fun fileNamesAreSanitized() {
        assertEquals("f.zip", DownloadProgress.fileNameFor("f.zip", "https://x.example/a"))
        assertEquals(
            "evil.zip",
            DownloadProgress.fileNameFor("../../evil.zip", "https://x.example/a"),
        )
        assertEquals("a.bin", DownloadProgress.fileNameFor(null, "https://x.example/a.bin?x=1"))
        assertEquals("download", DownloadProgress.fileNameFor(null, "https://x.example/"))
        assertEquals(
            "report.pdf",
            DownloadProgress.fromContentDisposition("attachment; filename=\"report.pdf\""),
        )
        assertEquals(
            "résumé.pdf",
            DownloadProgress.fromContentDisposition("attachment; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf"),
        )
        assertNull(DownloadProgress.fromContentDisposition("attachment"))
        assertNull(DownloadProgress.fromContentDisposition(null))
    }

    @Test
    fun fileNamesSurviveAdversarialInputs() {
        // Crew-2 audit SB2-05: traversal, dot names, length.
        assertEquals("download", DownloadProgress.fileNameFor("..", "https://x.example/a"))
        assertEquals("download", DownloadProgress.fileNameFor(".", "https://x.example/a"))
        assertEquals("download", DownloadProgress.fileNameFor("...", "https://x.example/a"))
        assertEquals("download", DownloadProgress.fileNameFor("   ", "https://x.example/"))
        assertEquals("download", DownloadProgress.fileNameFor(null, "https://x.example/.."))
        assertEquals(
            "evil.exe",
            DownloadProgress.fileNameFor("..\\..\\evil.exe", "https://x.example/a"),
        )
        assertEquals("hidden", DownloadProgress.fileNameFor(".hidden", "https://x.example/a"))
        // Percent-encoded traversal in filename* decodes first,
        // then the separator strip leaves only the tail name.
        val encoded = DownloadProgress.fromContentDisposition(
            "attachment; filename*=UTF-8''%2e%2e%2fetc%2fpasswd",
        )
        assertEquals("passwd", DownloadProgress.fileNameFor(encoded, "https://x.example/a"))
        // A literal '+' in filename* stays a plus (RFC 5987).
        assertEquals(
            "a+b.txt",
            DownloadProgress.fromContentDisposition("attachment; filename*=UTF-8''a+b.txt"),
        )
        // Very long names are capped, extension preserved.
        val capped = DownloadProgress.fileNameFor("n".repeat(300) + ".pdf", "https://x.example/a")
        assertEquals(DownloadProgress.MAX_FILE_NAME_LENGTH, capped.length)
        assertTrue(capped.endsWith(".pdf"))
        // The invariant the pre-Q File(dir, name) fallback needs:
        // no output ever contains a separator or is a dot name.
        val inputs = listOf(
            "../../a", "..\\b", "/", "\\", "..", ".", "a/b/c.txt", "x".repeat(500),
            "%2e%2e%2f", "....//....//z", "normal file.zip",
        )
        for (input in inputs) {
            val out = DownloadProgress.fileNameFor(input, "https://x.example/$input")
            assertFalse("separator in '$out'", out.contains('/') || out.contains('\\'))
            assertFalse("dot name '$out'", out == "." || out == ".." || out.isBlank())
            assertTrue("cap for '$out'", out.length <= DownloadProgress.MAX_FILE_NAME_LENGTH)
        }
    }

    @Test
    fun downloadsStoreInstancesDoNotEraseEachOther() {
        // Crew-2 audit SB2-10: main and :tor processes each hold a
        // store over the same file; interleaved writes must merge,
        // not last-writer-wins.
        val file = File(tmp.root, "d.json")
        val a = DownloadsStore(JsonFile(file))
        val b = DownloadsStore(JsonFile(file))
        a.add(
            DownloadRecord(
                id = "a1", url = "https://a.example/f", fileName = "f",
                startedAtMs = 1L, state = DownloadState.DONE,
            ),
        )
        b.add(
            DownloadRecord(
                id = "b1", url = "https://b.example/g", fileName = "g",
                startedAtMs = 2L, state = DownloadState.DONE,
            ),
        )
        val fresh = DownloadsStore(JsonFile(file))
        assertEquals(setOf("a1", "b1"), fresh.all.map { it.id }.toSet())
        // An update from one instance preserves the other's record.
        a.update("a1") { it.copy(bytesWritten = 42L) }
        val after = DownloadsStore(JsonFile(file))
        assertEquals(setOf("a1", "b1"), after.all.map { it.id }.toSet())
        assertEquals(42L, after.all.first { it.id == "a1" }.bytesWritten)
    }
}
