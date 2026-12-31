package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.CreationGuard
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import net.sentinelsafeguard.browserapp.engine.TorWebRtcGuard
import org.cef.browser.CefBrowser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import javax.swing.SwingUtilities
import javax.swing.Timer

/** What happens to a tab that is used while Chromium is still
 *  creating its browser. */
class TabsBeforeCreationTest {

    private val loaded = ArrayList<String>()

    private val browser = proxy(CefBrowser::class.java) { name, args ->
        when (name) {
            "loadURL" -> { loaded += args!![0] as String; null }
            "getURL" -> "about:blank"
            "getIdentifier" -> -1
            else -> null
        }
    }

    private fun <T> proxy(type: Class<T>, answer: (String, Array<Any?>?) -> Any?): T = type.cast(
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args!![0]
                else -> answer(method.name, args)
                    ?: if (method.returnType == Boolean::class.javaPrimitiveType) false else null
            }
        },
    )

    private fun host(proxyServer: String?): CefHost {
        val none = File("unused")
        return CefHost(EngineConfig(none, none, none, proxyServer), proxy(CefHostEvents::class.java) { _, _ -> null })
    }

    private fun field(name: String) = CefHost::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun <K, V> CefHost.map(name: String) = field(name).get(this) as MutableMap<K, V>

    @Test
    fun aTorTabLoadsNothingBeforeTheWebRtcGuardIsVerified() {
        val host = host("socks5://127.0.0.1:1")
        val creating = CreationGuard(Timer(100, null), { true })
        host.map<String, CefBrowser>("browsers")["t"] = browser
        host.map<CefBrowser, CreationGuard>("creating")[browser] = creating

        host.navigate("t", "https://a.example/")
        assertNull("must not load on arrival either", creating.nextUrl)
        assertEquals("https://a.example/", host.map<String, String>("heldTorLoads")["t"])

        (field("torWebRtcGuard").get(host) as TorWebRtcGuard).recordEarlyAttempt(null)
        host.navigate("t", "https://a.example/")
        assertEquals("waits for its browser", "https://a.example/", creating.nextUrl)
        assertEquals(emptyList<String>(), loaded)

        host.map<CefBrowser, CreationGuard>("creating").clear()
        host.navigate("t", "https://b.example/")
        assertEquals(listOf("https://b.example/"), loaded)
        assertEquals(emptyMap<String, String>(), host.map<String, String>("heldTorLoads"))
    }

    @Test
    fun theBootstrapBrowserEndsAlsoWhenItsPrivateTabIsAlreadyClosed() {
        val host = host(null)
        field("bootstrapBrowser").set(host, browser)
        CefHost::class.java.getDeclaredMethod("drainPrivateContexts", CefBrowser::class.java)
            .apply { isAccessible = true }.invoke(host, browser)
        SwingUtilities.invokeAndWait { }
        assertNull("the next private tab must start its own", field("bootstrapBrowser").get(host))
    }
}
