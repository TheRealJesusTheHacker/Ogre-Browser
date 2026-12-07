package net.sentinelsafeguard.browserapp.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

// Desktop 1.6.1: Ogre registers itself as a browser with the OS,
// and a second launch hands its links to the running window.
class OsIntegration161Test {

    private val exe = "C:\\Program Files\\Ogre Browser\\Ogre Browser.exe"

    @Test
    fun windowsRegFileRegistersAProgIdAndCapabilities() {
        val reg = OsRegistrationLogic.windowsRegFile(exe)
        assertTrue(reg.startsWith("Windows Registry Editor Version 5.00"))
        assertTrue(reg.contains("[HKEY_CURRENT_USER\\Software\\Classes\\OgreBrowserHTML\\shell\\open\\command]"))
        // "C:\...\Ogre Browser.exe" "%1", escaped for .reg
        assertTrue(reg.contains("@=\"\\\"C:\\\\Program Files\\\\Ogre Browser\\\\Ogre Browser.exe\\\" \\\"%1\\\"\""))
        assertTrue(reg.contains("\"http\"=\"OgreBrowserHTML\""))
        assertTrue(reg.contains("\"https\"=\"OgreBrowserHTML\""))
        assertTrue(reg.contains("\"OgreBrowser\"=\"Software\\\\Clients\\\\StartMenuInternet\\\\Ogre Browser\\\\Capabilities\""))
        // Per user only: nothing under HKLM.
        assertFalse(reg.contains("HKEY_LOCAL_MACHINE"))
        // The ProgId the app registers is the one status recognises.
        assertTrue(OsRegistrationLogic.PROG_ID in DefaultBrowserLogic.WINDOWS_OGRE_PROG_IDS)
    }

    @Test
    fun windowsSettingsOpensOnOgresOwnPage() {
        assertEquals(
            "ms-settings:defaultapps?registeredAppUser=OgreBrowser",
            DefaultBrowserLogic.windowsSettingsCommand().last(),
        )
    }

    @Test
    fun linuxEntryIsAnHttpSchemeHandler() {
        val entry = OsRegistrationLogic.linuxDesktopEntry("/opt/ogre-browser/bin/ogre-browser", "/opt/ogre-browser/lib/ogre-browser.png")
        assertTrue(entry.contains("Exec=\"/opt/ogre-browser/bin/ogre-browser\" %u"))
        assertTrue(entry.contains("MimeType=x-scheme-handler/http;x-scheme-handler/https;"))
        assertTrue(entry.contains("Categories=Network;WebBrowser;"))
        assertEquals("\"/a b/\\\$x\" %u", OsRegistrationLogic.desktopExec("/a b/\$x"))
    }

    @Test
    fun linuxRegistrationWritesEntryAndMasksPackagedDuplicate() {
        val root = Files.createTempDirectory("ogre-reg").toFile()
        try {
            val bin = File(root, "opt/ogre-browser/bin").apply { mkdirs() }
            val lib = File(root, "opt/ogre-browser/lib").apply { mkdirs() }
            File(lib, "ogre-browser-ogre-browser.desktop").writeText("[Desktop Entry]\n")
            File(lib, "ogre-browser.png").writeText("png")
            val apps = File(root, "apps")
            val ran = mutableListOf<List<String>>()
            val registrar = OsRegistrar(
                osName = "Linux",
                launcher = File(bin, "ogre-browser").path,
                runner = { ran += it; "" },
                applicationsDir = apps,
            )
            assertTrue(registrar.ensureRegistered())
            val mine = File(apps, "ogre-browser.desktop").readText()
            assertTrue(mine.contains("x-scheme-handler/https"))
            assertTrue(mine.contains("Icon=" + File(lib, "ogre-browser.png").absolutePath))
            assertTrue(File(apps, "ogre-browser-ogre-browser.desktop").readText().contains("Hidden=true"))
            assertTrue(ran.any { it.first() == "update-desktop-database" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun devRunNeverRegisters() {
        var ran = false
        val registrar = OsRegistrar(osName = "Windows 11", launcher = null, runner = { ran = true; "" })
        assertFalse(registrar.canRegister)
        assertFalse(registrar.ensureRegistered())
        assertFalse(ran)
    }

    @Test
    fun windowsRegistrationImportsOneRegFile() {
        val tmp = Files.createTempDirectory("ogre-regw").toFile()
        try {
            var cmd: List<String>? = null
            var content: ByteArray? = null
            val registrar = OsRegistrar(
                osName = "Windows 11",
                launcher = exe,
                runner = { c -> cmd = c; content = File(c.last()).readBytes(); "ok" },
                tempDir = tmp,
            )
            assertTrue(registrar.ensureRegistered())
            assertEquals(listOf("reg", "import"), cmd!!.take(2))
            // UTF-16LE with BOM, CRLF line ends; temp file removed.
            assertEquals(0xFF.toByte(), content!![0])
            assertEquals(0xFE.toByte(), content!![1])
            val text = String(content!!, 2, content!!.size - 2, Charsets.UTF_16LE)
            assertTrue(text.contains("\r\n"))
            assertTrue(tmp.listFiles()!!.isEmpty())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun launchLinksKeepOnlyWebPages() {
        assertEquals(
            listOf("https://example.com", "HTTP://a.b"),
            LaunchLinks.from(arrayOf("https://example.com", "--flag", "file:///etc/passwd", "HTTP://a.b", "javascript:alert(1)")),
        )
    }

    @Test
    fun secondLaunchForwardsLinksToThePrimary() {
        val dir = Files.createTempDirectory("ogre-si").toFile()
        try {
            val primary = SingleInstance(dir)
            assertTrue(primary.tryBecomePrimary())
            val got = java.util.concurrent.LinkedBlockingQueue<List<String>>()
            primary.listen { got.put(it) }

            val second = SingleInstance(dir)
            assertFalse(second.tryBecomePrimary())
            assertTrue(second.forward(listOf("https://example.com/a", "https://example.com/b")))
            assertEquals(
                listOf("https://example.com/a", "https://example.com/b"),
                got.poll(5, java.util.concurrent.TimeUnit.SECONDS),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stalePortOwnedBySomethingElseIsNotAHandOff() {
        val dir = Files.createTempDirectory("ogre-si3").toFile()
        java.net.ServerSocket(0, 4, java.net.InetAddress.getLoopbackAddress()).use { other ->
            try {
                File(dir, "instance.port").writeText("${other.localPort}\nsome-old-token\n")
                // Accept and stay silent, like an unrelated program would.
                Thread { runCatching { other.accept().use { it.getInputStream().readBytes() } } }
                    .apply { isDaemon = true }.start()
                assertFalse(SingleInstance(dir).forward(listOf("https://example.com"), attempts = 1))
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun handOffWithoutTheTokenIsIgnored() {
        val dir = Files.createTempDirectory("ogre-si2").toFile()
        try {
            val primary = SingleInstance(dir)
            assertTrue(primary.tryBecomePrimary())
            val got = java.util.concurrent.LinkedBlockingQueue<List<String>>()
            primary.listen { got.put(it) }
            val port = File(dir, "instance.port").readLines()[0].toInt()
            java.net.Socket(java.net.InetAddress.getLoopbackAddress(), port).use { s ->
                s.getOutputStream().write("wrong-token\nhttps://evil.example\n".toByteArray())
            }
            assertEquals(null, got.poll(1, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            dir.deleteRecursively()
        }
    }
}
