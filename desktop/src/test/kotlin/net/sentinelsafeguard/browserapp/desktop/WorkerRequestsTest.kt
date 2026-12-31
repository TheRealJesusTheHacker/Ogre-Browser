package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import org.cef.handler.CefRequestContextHandler
import org.cef.network.CefRequest
import org.cef.network.CefRequest.ResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** A service worker's or shared worker's request reaches a private
 *  tab's context handler with no browser and no frame. The handler
 *  must still answer: when it throws, Chromium sends the request
 *  without blocking, cookie rules or the GPC header. */
class WorkerRequestsTest {

    @Test
    fun aPrivateContextJudgesRequestsThatHaveNoBrowser() {
        val events = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(CefHostEvents::class.java),
        ) { _, method, _ -> if (method.returnType == Boolean::class.javaPrimitiveType) true else null } as CefHostEvents
        val none = File("unused")
        val host = CefHost(EngineConfig(none, none, none, null), events)
        val handler = Class.forName(CefHost::class.java.name + "\$ContextResourceHandler")
            .getDeclaredConstructor(CefHost::class.java, String::class.java)
            .apply { isAccessible = true }
            .newInstance(host, "tab") as CefRequestContextHandler
        // A request object without the native library behind it.
        val unsafe = Class.forName("sun.misc.Unsafe")
            .getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
        val request = unsafe.allocateInstance(Class.forName("org.cef.network.CefRequest_N")) as CefRequest

        val decided = handler.getResourceRequestHandler(
            null, null, request, false, false, "http://page.example", null,
        )
        assertNotNull(decided)
        assertNotNull(decided.getCookieAccessFilter(null, null, request))
    }

    /** In a normal tab the same requests reach no handler at all;
     *  they are judged where Chromium asks who serves the address. */
    private fun normalTabs(vararg shieldsOff: String): (String, ResourceType, String, String) -> Int? {
        val events = Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(CefHostEvents::class.java),
        ) { _, method, _ -> if (method.name == "unprotectedSites") shieldsOff.toSet() else null } as CefHostEvents
        val none = File("unused")
        val host = CefHost(EngineConfig(none, none, none, null), events)
        return { url, type, referrer, site -> host.judgeWorkerRequest(url, type, "GET", referrer, site) }
    }

    @Test
    fun aWorkerInANormalTabCannotReachAListedHost() {
        val judge = normalTabs()
        val page = "https://news.example/"
        assertNotNull(judge("https://doubleclick.net/x", ResourceType.RT_XHR, page, page))
        assertNotNull(judge("https://ad.doubleclick.net/x.js", ResourceType.RT_SCRIPT, page, page))
        assertNotNull(judge("https://doubleclick.net/x", ResourceType.RT_XHR, "", ""))
        // java.net.URI refuses these addresses, Chromium does not.
        assertNotNull(judge("https://ad.doubleclick.net/x?a=1|2", ResourceType.RT_XHR, page, page))
        assertNotNull(judge("https://doubleclick.net:8443/x?100%", ResourceType.RT_XHR, page, page))
        assertNull(judge("https://news.example/api", ResourceType.RT_XHR, page, page))
        assertNull(judge("https://news.example/sw.js", ResourceType.RT_SERVICE_WORKER, page, page))
    }

    @Test
    fun shieldsOffForTheSiteFreesItsWorkersOnly() {
        val judge = normalTabs("www.news.example")
        fun blocked(referrer: String, site: String) = judge("https://doubleclick.net/x", ResourceType.RT_XHR, referrer, site) != null
        assertEquals(false, blocked("https://www.news.example/", "https://news.example/"))
        assertEquals(true, blocked("https://news.example/", "https://news.example/"))
        assertEquals(true, blocked("https://evilwww.news.example/", "https://news.example/"))
        // A page may hide its address; its site is still known.
        assertEquals(false, blocked("", "https://news.example/"))
        assertEquals(true, blocked("", "https://other.example/"))
    }

    /** What a service worker passes on for its page always arrives
     *  as XHR, so an exception for scripts must count as well. */
    @Test
    fun anExceptionForTheOriginalTypeIsHonoured() {
        val judge = normalTabs()
        // @@||2mdn.net/instream/html5/ima3.js$script,domain=earthtv.com|zdnet.com
        val ima = "https://s0.2mdn.net/instream/html5/ima3.js"
        assertNull(judge(ima, ResourceType.RT_XHR, "https://www.zdnet.com/", "https://zdnet.com/"))
        assertNotNull(judge(ima, ResourceType.RT_XHR, "https://news.example/", "https://news.example/"))
    }

    /** The lists name 127.0.0.1; a local page's own worker is not
     *  a tracker. */
    @Test
    fun aLocalPagesOwnWorkerStillWorks() {
        val judge = normalTabs()
        assertNull(judge("http://127.0.0.1:8080/api", ResourceType.RT_XHR, "http://127.0.0.1:8080/", "http://127.0.0.1/"))
        assertNotNull(judge("http://127.0.0.1:8080/api", ResourceType.RT_XHR, "https://news.example/", "https://news.example/"))
    }
}
