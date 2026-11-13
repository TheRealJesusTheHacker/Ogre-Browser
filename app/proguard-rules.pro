# Sentinel Browser release keep rules — deliberate and enumerated.
# GeckoView drives its Java layer through JNI and reflection
# (org.mozilla.gecko.* entry points are looked up by name from the
# native side); shrinking must not rename or remove them.
-keep class org.mozilla.gecko.** { *; }
-keep class org.mozilla.geckoview.** { *; }
# The app's own classes are referenced from the manifest and from
# Compose runtime reflection; keep names for app entry points.
-keep class net.sentinelsafeguard.browserapp.BrowserApplication { *; }
-keep class net.sentinelsafeguard.browserapp.MainActivity { *; }
-dontwarn org.mozilla.geckoview.**
# Tor (1.0.0): TorService is manifest-referenced and driven by the
# tor binary through JNI; jtorctl is its control-connection layer.
# Both are kept whole, like the GeckoView layer above.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }
-keep class net.sentinelsafeguard.browserapp.tor.TorActivity { *; }
-keep class net.sentinelsafeguard.browserapp.tor.TorKeeperService { *; }
# Background media playback (1.1.0): manifest-referenced service.
-keep class net.sentinelsafeguard.browserapp.media.MediaPlaybackService { *; }
-dontwarn org.torproject.jni.**
-dontwarn net.freehaven.tor.control.**
