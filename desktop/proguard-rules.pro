# ProGuard rules for the desktop RELEASE build (added 2026-11-14 for
# the Windows CI build). The Compose plugin's default release
# configuration aborts on unresolved references; the classes below
# are OPTIONAL integrations referenced by libraries in the graph
# (platform hooks that are absent on a desktop JVM by design — the
# same graph shipped in the Linux .deb). -dontwarn only silences
# the check for those absent optional classes; nothing is kept,
# removed, or obfuscated differently because of this file.
-dontwarn com.github.luben.zstd.**
-dontwarn com.jogamp.openal.**
-dontwarn com.jogamp.openal.util.**
-dontwarn com.sun.javafx.tk.**
-dontwarn javafx.application.**
-dontwarn javafx.beans.property.**
-dontwarn javafx.beans.value.**
-dontwarn javafx.event.**
-dontwarn javafx.geometry.**
-dontwarn javafx.scene.**
-dontwarn javafx.scene.canvas.**
-dontwarn javafx.stage.**
-dontwarn kotlinx.serialization.**
-dontwarn kotlinx.serialization.descriptors.**
-dontwarn kotlinx.serialization.encoding.**
-dontwarn kotlinx.serialization.internal.**
-dontwarn org.brotli.dec.**
-dontwarn org.eclipse.swt.**
-dontwarn org.eclipse.swt.graphics.**
-dontwarn org.eclipse.swt.internal.**
-dontwarn org.eclipse.swt.layout.**
-dontwarn org.eclipse.swt.widgets.**
-dontwarn org.objectweb.asm.**
-dontwarn org.tukaani.xz.**
-dontwarn sun.lwawt.**
-dontwarn sun.lwawt.macosx.**

# Member-level fallout of the same optional bridges (CI run 2): the
# JOGL JavaFX/SWT canvas classes call inherited members of the absent
# superclasses above, and commons-compress's pack200 code references
# the absent ASM classes. Neither path is loaded by the AWT/JCEF
# embedding this app uses.
-dontwarn com.jogamp.newt.javafx.**
-dontwarn com.jogamp.newt.swt.**
-dontwarn com.jogamp.opengl.swt.**
-dontwarn org.apache.commons.compress.harmony.pack200.**

# ---------------------------------------------------------------------
# Coroutines service-loader keeps (Desktop 1.0.3, rider from the
# 2026-11-15 Without-Me proof program). The 1.0.2 release jar's
# kotlinx-coroutines-swing classes were GUTTED by ProGuard (input
# jar 7 classes -> output 0) while the META-INF/services file
# survived naming the missing SwingDispatcherFactory — the same
# gutted-but-latent dispatcher defect class that broke Mail 1.0.1
# and Academy 1.0.2 on fresh Windows installs. The keeps below are
# the audited set Mail 1.0.2 / Academy 1.0.3 shipped: the
# MainDispatcherFactory implementations, the Swing provider
# itself, and the CoroutineExceptionHandler implementations, all
# under their original names. No broad keeps.
# ---------------------------------------------------------------------
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keep class * implements kotlinx.coroutines.internal.MainDispatcherFactory {
    <init>();
}
-keep class kotlinx.coroutines.swing.SwingDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keep class * implements kotlinx.coroutines.CoroutineExceptionHandler {
    <init>();
}

# ---------------------------------------------------------------------
# JCEF native bindings (1.0.3). The JCEF native library resolves
# Java methods by their exact JNI signatures. ProGuard renaming
# ANY org.cef class — or any type appearing in a native method's
# signature — breaks every binding: the 1.0.3 release gate caught
# UnsatisfiedLinkError on CefBrowser_N.N_CreateBrowser (its
# parameter list had been obfuscated), which left every tab
# unable to create a browser. Keep the whole org.cef tree by
# name, and never rename native methods anywhere.
# ---------------------------------------------------------------------
-keep class org.cef.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# JNA finds its own classes, and the methods of a library
# interface, by name (DarkFrame).
-keep class com.sun.jna.** { *; }
-keep interface * extends com.sun.jna.Library { *; }
-dontwarn com.sun.jna.**

# The class names StartupPreload reads ahead: rewritten along with
# the classes, should a release build ever rename them.
-adaptresourcefilecontents startup-classes.txt
