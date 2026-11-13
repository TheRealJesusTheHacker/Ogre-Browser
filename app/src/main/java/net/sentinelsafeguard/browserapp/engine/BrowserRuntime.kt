package net.sentinelsafeguard.browserapp.engine

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.StorageController

// ---------------------------------------------------------------------------
// The MAIN process's Gecko runtime, and the privacy posture it is
// created with (the posture itself lives in SharedRuntimeSettings,
// shared verbatim with the :tor process's runtime so neither can
// drift weaker than the other).
//
// This object is MAIN-PROCESS ONLY. Nothing in the :tor process
// may call it — doing so would create a second, UNPROXIED runtime
// in the Tor process. The Tor process uses TorRuntime instead.
// (Grep-provable: BrowserRuntime is referenced only from
// main-process classes.)
//
// TELEMETRY: GeckoView uploads only through a delegate the APP
// supplies. This app supplies NONE — no telemetry delegate, no
// crash handler, no crash pull — in either process.
// ---------------------------------------------------------------------------

object BrowserRuntime {
    const val UBLOCK_LOCATION = ExtensionsInstaller.UBLOCK_LOCATION
    const val UBLOCK_ID = ExtensionsInstaller.UBLOCK_ID

    @Volatile
    private var runtime: GeckoRuntime? = null

    val installer = ExtensionsInstaller()
    val ublockState: StateFlow<ExtensionState> = installer.state

    fun get(context: Context): GeckoRuntime {
        runtime?.let { return it }
        synchronized(this) {
            runtime?.let { return it }
            val created = GeckoRuntime.create(
                context.applicationContext,
                SharedRuntimeSettings.build(),
            )
            runtime = created
            installer.install(created)
            return created
        }
    }

    fun storage(context: Context): StorageController = get(context).storageController

    /** Clear-data: the engine's own clearing APIs. Returns the
     *  engine's completion signal — the UI reports success ONLY
     *  when this completes without error. */
    fun clearEngineData(context: Context, onDone: (Boolean) -> Unit) {
        val flags = StorageController.ClearFlags.COOKIES or
            StorageController.ClearFlags.NETWORK_CACHE or
            StorageController.ClearFlags.IMAGE_CACHE or
            StorageController.ClearFlags.DOM_STORAGES or
            StorageController.ClearFlags.AUTH_SESSIONS or
            StorageController.ClearFlags.SITE_SETTINGS or
            StorageController.ClearFlags.ALL_CACHES
        storage(context).clearData(flags).accept(
            { onDone(true) },
            { onDone(false) },
        )
    }

    /** Wipes one tab's storage context (private tabs on close;
     *  Tor contexts are wiped through the Tor runtime, in the
     *  :tor process, by TorRuntime.clearContext). */
    fun clearContext(context: Context, contextId: String) {
        storage(context).clearDataForSessionContext(contextId)
    }
}
