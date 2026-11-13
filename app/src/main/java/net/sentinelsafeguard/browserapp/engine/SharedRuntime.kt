package net.sentinelsafeguard.browserapp.engine

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

// ---------------------------------------------------------------------------
// The runtime posture shared by BOTH Gecko runtimes (the main
// process's runtime and the :tor process's Tor runtime). One
// builder, so the Tor runtime can never silently drift to a weaker
// privacy posture than the main one — same ETP STRICT, same cookie
// behaviour, same HTTPS-Only, same everything. The only intended
// differences are the profile argument (Tor runtime) and the proxy
// prefs applied afterwards (Tor runtime only, via
// GeckoPreferenceController — a per-process channel).
// ---------------------------------------------------------------------------

enum class ExtensionState { LOADING, READY, FAILED, UNKNOWN }

object SharedRuntimeSettings {
    fun build(profileArguments: Array<String>? = null): GeckoRuntimeSettings {
        val contentBlocking = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .enhancedTrackingProtectionCategory(ContentBlocking.EtpCategory.STRICT)
            .cookiePurging(true)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .strictSocialTrackingProtection(true)
            .build()
        val builder = GeckoRuntimeSettings.Builder()
            .contentBlocking(contentBlocking)
            .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
            .globalPrivacyControlEnabled(true)
            .javaScriptEnabled(true)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .consoleOutput(false)
            .loginAutofillEnabled(false)
            .webManifest(false)
        if (profileArguments != null) builder.arguments(profileArguments)
        return builder.build()
            .setGlobalPrivacyControl(true)
            .setFingerprintingProtection(true)
            .setFingerprintingProtectionPrivateBrowsing(true)
    }
}

/** Installs the bundled uBlock Origin WebExtension on one runtime
 *  and retains the extension object, so surfaces can read its real
 *  metadata (version, options page) from the engine instead of
 *  guessing. Each process/runtime gets its OWN installer instance
 *  — extension state is per-runtime. */
class ExtensionsInstaller {
    companion object {
        const val UBLOCK_LOCATION = "resource://android/assets/extensions/ublock-origin/"
        const val UBLOCK_ID = "uBlock0@raymondhill.net"
    }

    private val _state = MutableStateFlow(ExtensionState.UNKNOWN)
    val state: StateFlow<ExtensionState> = _state

    @Volatile
    var extension: WebExtension? = null
        private set

    fun install(runtime: GeckoRuntime) {
        _state.value = ExtensionState.LOADING
        runtime.webExtensionController.ensureBuiltIn(UBLOCK_LOCATION, UBLOCK_ID).accept(
            { ext ->
                extension = ext
                _state.value =
                    if (ext != null) ExtensionState.READY else ExtensionState.FAILED
            },
            { _state.value = ExtensionState.FAILED },
        )
    }

    /** The extension's options/dashboard URL, if the engine's
     *  metadata exposes one. javap on GeckoView 160:
     *  WebExtension$MetaData has public final String optionsPageUrl
     *  and baseUrl — the loadable dashboard URL is baseUrl +
     *  optionsPageUrl when both are present. Null otherwise, and
     *  callers must then show NO dashboard button. */
    fun optionsPageUrl(): String? {
        val meta = extension?.metaData ?: return null
        val page = meta.optionsPageUrl?.takeIf { it.isNotBlank() } ?: return null
        if (page.startsWith("http") || page.startsWith("moz-extension")) return page
        val base = meta.baseUrl?.takeIf { it.isNotBlank() } ?: return null
        return base.trimEnd('/') + "/" + page.trimStart('/')
    }

    fun extensionVersion(): String? = extension?.metaData?.version?.takeIf { it.isNotBlank() }
}
