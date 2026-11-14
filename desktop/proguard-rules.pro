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
