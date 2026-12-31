package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.engine.CefHost
import net.sentinelsafeguard.browserapp.engine.CefHostEvents
import net.sentinelsafeguard.browserapp.engine.EngineConfig
import org.cef.handler.CefRequestContextHandler
import org.cef.network.CefRequest
import org.junit.Assert.assertNotNull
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
}
