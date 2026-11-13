package net.sentinelsafeguard.browserapp.tor

import android.content.Context
import net.sentinelsafeguard.browserapp.engine.ExtensionsInstaller
import net.sentinelsafeguard.browserapp.engine.SharedRuntimeSettings
import net.sentinelsafeguard.browserapp.tabs.SessionContexts
import net.sentinelsafeguard.browserapp.tabs.TorProxy
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

// ---------------------------------------------------------------------------
// The :tor process's Gecko runtime. THIS PROCESS ONLY — the main
// process never touches it, and this file never touches
// BrowserRuntime (which would create an unproxied runtime here).
//
// Creation order is load-bearing:
//   1. validate the SOCKS port (> 0, loopback proxy object),
//   2. create the runtime with the shared privacy posture and a
//      SEPARATE Gecko profile directory argument,
//   3. BEFORE any session loads a URI, batch-apply the proxy prefs
//      via GeckoPreferenceController (USER branch — javap-verified
//      PREF_BRANCH_USER = 0) and await every result.
// Any pref failure fails the whole runtime: no session is created.
//
// GeckoPreferenceController is runtime-global INSIDE a process;
// this process hosts only Tor sessions, so pinning its proxy prefs
// cannot leak into normal/private browsing (separate process,
// separate runtime).
// ---------------------------------------------------------------------------

object TorRuntime {
    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    var proxy: TorProxy? = null
        private set

    @Volatile
    var profileArgumentUsed: Boolean = false
        private set

    @Volatile
    var prefsApplied: Boolean = false
        private set

    val installer = ExtensionsInstaller()

    /** The exact pref set pinning this runtime to the Tor SOCKS
     *  proxy. network.trr.mode=5 disables DNS-over-HTTPS in this
     *  runtime so DNS cannot bypass SOCKS (socks_remote_dns also
     *  routes name resolution through the proxy). */
    fun proxyPrefs(proxy: TorProxy): List<GeckoPreferenceController.SetGeckoPreference<*>> {
        val branch = GeckoPreferenceController.PREF_BRANCH_USER
        return listOf(
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.type", 1, branch),
            GeckoPreferenceController.SetGeckoPreference.setStringPref("network.proxy.socks", proxy.host, branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.socks_port", proxy.port, branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.proxy.socks_version", 5, branch),
            GeckoPreferenceController.SetGeckoPreference.setBoolPref("network.proxy.socks_remote_dns", true, branch),
            GeckoPreferenceController.SetGeckoPreference.setStringPref("network.proxy.no_proxies_on", "", branch),
            GeckoPreferenceController.SetGeckoPreference.setIntPref("network.trr.mode", 5, branch),
        )
    }

    /** Honors a pending clear-data wipe (SB2-03): if the main
     *  process's Clear Browsing Data left the marker, the Tor
     *  session context is cleared NOW — this runs inside
     *  createBlocking, before the caller can create any session
     *  or load any page — and the marker is consumed. */
    private fun honorPendingWipe(context: Context, rt: GeckoRuntime) {
        val marker = File(context.filesDir, TorSyncFile.WIPE_FILE_NAME)
        if (marker.exists()) {
            runCatching {
                rt.storageController.clearDataForSessionContext(SessionContexts.TOR_CONTEXT)
            }
            runCatching { marker.delete() }
        }
    }

    /** Creates (once) the Tor runtime and blocks until the proxy
     *  prefs are confirmed applied. Returns null on any failure —
     *  the caller shows the error state; NO session may be made. */
    fun createBlocking(context: Context, socksPort: Int): GeckoRuntime? {
        runtime?.let {
            if (prefsApplied) {
                honorPendingWipe(context, it)
                return it
            }
        }
        synchronized(this) {
            val existing = runtime
            if (existing != null) {
                if (prefsApplied) {
                    honorPendingWipe(context, existing)
                    return existing
                }
                // A previous attempt created the runtime but the
                // prefs batch failed: NO session was ever made
                // (get() stayed null), and the batch may simply
                // be retried on the same runtime. Still fail-closed:
                // until a batch fully succeeds, this returns null.
                val retryProxy = proxy
                    ?: runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull()
                    ?: return null
                proxy = retryProxy
                if (!applyProxyPrefs(retryProxy)) return null
                prefsApplied = true
                honorPendingWipe(context, existing)
                installer.install(existing)
                return existing
            }
            if (socksPort <= 0) return null
            val torProxy = runCatching { TorProxy("127.0.0.1", socksPort) }.getOrNull() ?: return null
            proxy = torProxy
            val appContext = context.applicationContext
            val profileDir = File(appContext.filesDir, "gecko-profile-tor")
            val created = try {
                profileArgumentUsed = true
                GeckoRuntime.create(
                    appContext,
                    SharedRuntimeSettings.build(arrayOf("-profile", profileDir.absolutePath)),
                )
            } catch (t: Throwable) {
                // Recorded fallback (PROGRAM-RECORD.md): if the
                // -profile argument is refused, retry WITHOUT it.
                // The two runtimes then share the default profile
                // location — a recorded risk, never hidden, and
                // never a retry loop.
                profileArgumentUsed = false
                runCatching {
                    GeckoRuntime.create(appContext, SharedRuntimeSettings.build())
                }.getOrNull() ?: return null
            }
            runtime = created
            if (!applyProxyPrefs(torProxy)) {
                return null
            }
            prefsApplied = true
            honorPendingWipe(context, created)
            installer.install(created)
            return created
        }
    }

    private fun applyProxyPrefs(torProxy: TorProxy): Boolean {
        val latch = CountDownLatch(1)
        val outcome = AtomicReference<Boolean?>(null)
        GeckoPreferenceController.setGeckoPrefs(proxyPrefs(torProxy)).accept(
            { map ->
                // Map<String, Boolean>: per-pref success flags.
                outcome.set(map != null && map.values.all { it })
                latch.countDown()
            },
            {
                outcome.set(false)
                latch.countDown()
            },
        )
        val finished = runCatching { latch.await(15, TimeUnit.SECONDS) }.getOrDefault(false)
        return finished && outcome.get() == true
    }

    fun get(): GeckoRuntime? = if (prefsApplied) runtime else null

    fun clearContext(contextId: String) {
        runtime?.storageController?.clearDataForSessionContext(contextId)
    }
}
