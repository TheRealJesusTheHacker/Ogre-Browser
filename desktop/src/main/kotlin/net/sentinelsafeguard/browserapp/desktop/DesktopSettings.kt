package net.sentinelsafeguard.browserapp.desktop

import net.sentinelsafeguard.browserapp.data.JsonFile

// ---------------------------------------------------------------------------
// Desktop-only settings, in the same JsonFile discipline as the
// shared stores. The settings the two editions share (search
// engine, clear-on-exit, per-site choices) live in the SHARED
// stores; only what has no Android meaning lives here.
// ---------------------------------------------------------------------------

class DesktopSettings(private val store: JsonFile) {

    /** Desktop has no OS animator-scale signal like Android's, so
     *  reduced motion is the user's own switch here. When on, the
     *  Ogre mark never plays and UI motion resolves to the reduced
     *  path — the family motion law, with an honest source. */
    var reduceMotion: Boolean
        get() = store.read().optBoolean("reduceMotion", false)
        set(value) {
            store.write(store.read().put("reduceMotion", value))
        }

    /** Set when the owner dismisses the Home default-browser
     *  banner (1.3.0, parity item 10): the banner never reappears
     *  after dismissal (the shared DefaultBrowser rule), and it
     *  never appears while Ogre is the default. */
    var defaultBrowserBannerDismissed: Boolean
        get() = store.read().optBoolean("defaultBrowserBannerDismissed", false)
        set(value) {
            store.write(store.read().put("defaultBrowserBannerDismissed", value))
        }

    /** Set by Clear Browsing Data: CEF exposes no live cache-clear
     *  call to JCEF, so the disk cache is deleted at the next start
     *  (before the engine initializes) and this flag is consumed.
     *  The clear-data copy says exactly this. */
    var cacheWipePending: Boolean
        get() = store.read().optBoolean("cacheWipePending", false)
        set(value) {
            store.write(store.read().put("cacheWipePending", value))
        }
}
