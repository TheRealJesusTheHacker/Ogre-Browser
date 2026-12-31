import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.URI
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import org.jetbrains.compose.desktop.application.tasks.AbstractJvmToolOperationTask

plugins {
    kotlin("jvm") version "2.0.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20"
    id("org.jetbrains.compose") version "1.7.3"
}

// ---------------------------------------------------------------------------
// Ogre Browser Desktop 1.5.0 — Compose Multiplatform port of the Ogre
// Browser Android app.
//
// THE ENGINE FACT (see README.md for the full evaluation): GeckoView
// has no desktop target, so the desktop edition embeds Chromium via
// JCEF (me.friwi jcefmaven, CEF 152.0.6 / Chromium 152.0.7977.83,
// hash-pinned in this build's verification-metadata.xml). Everything
// the Android app decides in pure logic is COMPILED FROM THE SAME
// SOURCES here (tab model, stores, site settings, Tor readiness +
// failure model + connection parsers, chrome logic, theme) — the
// desktop code adds only the engine host, the Tor daemon manager,
// and the desktop chrome. The Android module is a separate build
// and is untouched by this file.
// ---------------------------------------------------------------------------

group = "net.sentinelsafeguard.browserapp"
version = "1.7.0"

val jcefVersion = "jcef-17e805a+cef-152.0.6+g708dc14+chromium-152.0.7977.83"

val sharedMain = listOf(
    "tabs/TabModels.kt",
    "data/Stores.kt",
    // Added by the Android crew for 1.1.0 (folder field +
    // importFavorites in Stores.kt, shared Favorites import
    // parser). If this file is not present yet in ../app, the
    // include simply matches nothing and the desktop-only parser
    // (desktop/FavoritesImportDesktop.kt) carries the feature;
    // the entry must land with / before that file ships.
    "data/FavoritesImport.kt",
    // Parity Release A (Desktop 1.2.0), Slice 0: the snapshot
    // advanced to Android 1.3.6 (bab2aae). Recommendations is the
    // bundled Sentinel link set behind the Favorites screen's
    // Recommendation tab (items 1+3); SessionPersistence is the
    // pure tab-session format whose wiring ships in Release B.
    // data/SessionFile.kt is synced into the snapshot tree for
    // currency but deliberately NOT compiled here: it is bound
    // to android.content.Context, so the desktop carries its own
    // File-based twin (desktop data/SessionFile.kt) — the same
    // split the audit's item 5 prescribes.
    "data/Recommendations.kt",
    "data/SessionPersistence.kt",
    // Parity Release B (Desktop 1.3.0), item 10: the Home
    // default-browser banner's decision object — pure, no
    // Android types (the platform facts are gathered by the
    // desktop's own DefaultBrowserHelper; this object only
    // decides, exactly as on the phone). The file already sits
    // in the synced snapshot tree; this release starts
    // COMPILING it here — the snapshot anchor does not move.
    "data/DefaultBrowser.kt",
    "data/SiteSettings.kt",
    "tor/TorLogic.kt",
    "tor/TorFailure.kt",
    "tor/TorTabSync.kt",
    "tor/TorConnections.kt",
    "ui/MotionLogic.kt",
    "ui/ChromeLogic.kt",
    "ui/theme/Theme.kt",
)

val sharedTests = listOf(
    "BrowserLogicTest.kt",
    "ChromeLogicTest.kt",
    "StoresTest.kt",
    // Companion to data/FavoritesImport.kt above (Android crew,
    // 1.1.0) — same landing note applies.
    "FavoritesImportTest.kt",
    // Parity Release A (Desktop 1.2.0), Slice 0: the 1.3.x pins
    // that ride the newly synced shared files — the toolbar /
    // shield-face / favorites-tab pins (ToolbarLogicTest), the
    // bundled-links pins (RecommendationsTest) and the session
    // format pins (SessionPersistenceTest, whose File-based IO
    // runs against the desktop SessionFile/TorSyncFile twins).
    "ToolbarLogicTest.kt",
    "RecommendationsTest.kt",
    "SessionPersistenceTest.kt",
    // Parity Release B (Desktop 1.3.0), item 10: the banner
    // decision pins ride the newly compiled DefaultBrowser.kt.
    "DefaultBrowserTest.kt",
    "SiteSettingsTest.kt",
    "TorConnectionsTest.kt",
    "TorLogicTest.kt",
)

// --- Tor daemon payload -----------------------------------------------------
// The Tor Project's expert bundle for the BUILD HOST's platform
// (Tor Browser 16.0.1 — Tor 0.4.9.16 on both lines). jpackage only
// ever packages for the host OS, so the bundle is selected by host:
// linux-x86_64 for the .deb build, windows-x86_64 for the .exe
// build. Through 1.0.1 this block named the LINUX bundle
// unconditionally, so the Windows package shipped a Linux ELF
// named "tor"; on the owner's machine the app extracted it and
// CreateProcess refused it (error=193, "%1 is not a valid Win32
// application") — the fail-closed design held and no page loaded,
// but Tor could never start on Windows. Per-OS provisioning here
// plus the verifyTorPayload gate below close that class.
// The tarball is fetched once into tools/ (or seeded there by the
// build route) and ALWAYS verified against the sha256 the Tor
// Project publishes in that release's sha256sums-signed-build.txt
// before anything is extracted from it. Only the daemon, its
// bundled libraries (Linux — the Windows tor.exe is statically
// linked; its import table names only Windows system DLLs and the
// UCRT, so the Windows bundle ships no DLLs) and the GeoIP data
// ship — no pluggable transports, no debug binaries.
val torHostOs = System.getProperty("os.name").lowercase()
val torIsWindows = torHostOs.contains("win")
val torPlatform = if (torIsWindows) "windows-x86_64" else "linux-x86_64"
val torBundleName = "tor-expert-bundle-$torPlatform-16.0.1.tar.gz"
val torBundleSha256 = if (torIsWindows) {
    "9eed3c3ff1fe43df034ce360196c9ec95472560d77ff55614d0cd5120edea27b"
} else {
    "7039cb16060ab22e669852e55774d894b55f25ea8bd0ab7194d3478429a58725"
}
val torBundleFile = layout.projectDirectory.file("tools/$torBundleName")
val torBinaryRel = if (torIsWindows) "tor/tor.exe" else "tor/tor"
val torPayloadFiles = if (torIsWindows) {
    listOf("tor/tor.exe", "data/geoip", "data/geoip6")
} else {
    listOf(
        "tor/tor",
        "tor/libcrypto.so.3",
        "tor/libssl.so.3",
        "tor/libevent-2.1.so.7",
        "data/geoip",
        "data/geoip6",
    )
}

val fetchTorBundle = tasks.register("fetchTorBundle") {
    outputs.file(torBundleFile)
    doLast {
        val f = torBundleFile.asFile
        if (!f.exists()) {
            f.parentFile.mkdirs()
            // dist.torproject.org keeps only CURRENT releases and
            // drops old ones (16.0.1 vanished from it by 2026-12-06,
            // breaking every desktop build); archive.torproject.org
            // keeps every release forever at the same file name. The
            // SHA-256 pin below is the trust anchor either way, and
            // the download goes to a temp file first so an
            // interrupted fetch never leaves a truncated bundle.
            val mirrors = listOf(
                "https://archive.torproject.org/tor-package-archive/torbrowser/16.0.1/$torBundleName",
                "https://dist.torproject.org/torbrowser/16.0.1/$torBundleName",
            )
            val tmp = File(f.parentFile, "${f.name}.part")
            var lastError: Exception? = null
            for (m in mirrors) {
                try {
                    URI(m).toURL().openStream().use { input ->
                        tmp.outputStream().use { input.copyTo(it) }
                    }
                    check(tmp.renameTo(f)) { "could not move $tmp to $f" }
                    lastError = null
                    break
                } catch (e: Exception) {
                    tmp.delete()
                    lastError = e
                    logger.warn("Tor bundle fetch failed from $m: ${e.message}")
                }
            }
            lastError?.let { throw it }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == torBundleSha256) {
            "Tor expert bundle sha256 mismatch: got $actual, want $torBundleSha256"
        }
    }
}

val prepareTorDist = tasks.register<Copy>("prepareTorDist") {
    dependsOn(fetchTorBundle)
    from(tarTree(torBundleFile)) {
        include(torPayloadFiles)
        eachFile { path = "tor-dist/$path" }
    }
    into(layout.buildDirectory.dir("torDist"))
}

// --- Tor payload gate -------------------------------------------------------
// Opens the packaged payload and proves it is THIS platform's
// daemon before anything may ship: every pinned payload file is
// present, and the daemon binary carries the host platform's
// magic bytes (MZ for a Windows PE, ELF for Linux). A
// wrong-platform binary fails the build here instead of failing
// on the owner's machine — the 1.0.1 defect this gate exists to
// never repeat. Wired into processResources so every packaging
// route (.deb, .exe, distributable, run) passes through it.
val verifyTorPayload = tasks.register("verifyTorPayload") {
    dependsOn(prepareTorDist)
    val distDir = layout.buildDirectory.dir("torDist/tor-dist")
    inputs.dir(distDir)
    inputs.property("torPlatform", torPlatform)
    doLast {
        val root = distDir.get().asFile
        for (rel in torPayloadFiles) {
            check(File(root, rel).isFile) {
                "tor payload incomplete: $rel missing from the packaged dist"
            }
        }
        val binary = File(root, torBinaryRel)
        val head = binary.inputStream().use { it.readNBytes(4) }
        check(head.size == 4) { "tor payload binary too small: $torBinaryRel" }
        if (torIsWindows) {
            check(head[0] == 0x4D.toByte() && head[1] == 0x5A.toByte()) {
                "Windows tor payload is not a PE binary (no MZ magic in " +
                    "$torBinaryRel) — a wrong-platform daemon would ship"
            }
        } else {
            check(
                head[0] == 0x7F.toByte() && head[1] == 0x45.toByte() &&
                    head[2] == 0x4C.toByte() && head[3] == 0x46.toByte(),
            ) {
                "Linux tor payload is not an ELF binary (no ELF magic in " +
                    "$torBinaryRel) — a wrong-platform daemon would ship"
            }
        }
    }
}

tasks.named("processResources") { dependsOn(verifyTorPayload) }

// --- Engine payload gate ----------------------------------------------------
// The same defect class, second instance: through 1.6.1 the
// dependency below named the LINUX Chromium natives on every
// host, so the Windows package carried 152 MB it could not use
// and jcefmaven fetched the real engine from GitHub at first run
// (the Tor window did so again for every Tor session, over the
// direct connection). The natives now follow the build host, and
// this gate opens the jar that would ship and proves it: exactly
// one natives jar, holding this platform's archive, whose native
// library carries this platform's magic bytes.
val jcefPlatform = if (torIsWindows) "windows-amd64" else "linux-amd64"

fun checkEnginePayload(jars: Collection<File>, where: String) {
    val natives = jars.filter { it.name.startsWith("jcef-natives-") }
    check(natives.size == 1 && natives.single().name.startsWith("jcef-natives-$jcefPlatform-")) {
        "$where must carry the $jcefPlatform engine and no other, found: ${natives.map { it.name }}"
    }
    val library = if (torIsWindows) "jcef.dll" else "libjcef.so"
    val magic = if (torIsWindows) listOf(0x4D, 0x5A) else listOf(0x7F, 0x45, 0x4C, 0x46)
    ZipFile(natives.single()).use { zip ->
        val archive = zip.getEntry("jcef-natives-$jcefPlatform-$jcefVersion.tar.gz")
        check(archive != null) { "$where: no $jcefPlatform engine archive for $jcefVersion in ${natives.single().name}" }
        val tar = GZIPInputStream(zip.getInputStream(archive), 1 shl 16)
        val header = ByteArray(512)
        while (true) {
            check(tar.readNBytes(header, 0, 512) == 512) { "$where: $library missing from the engine archive" }
            val name = String(header, 0, 100).substringBefore('\u0000')
            val size = String(header, 124, 12).trim('\u0000', ' ').ifEmpty { "0" }.toLong(8)
            if (name.substringAfterLast('/') == library) {
                val head = tar.readNBytes(magic.size).map { it.toInt() and 0xFF }
                check(head == magic) { "$where: $library is not a $jcefPlatform binary" }
                break
            }
            tar.skipNBytes((size + 511) / 512 * 512)
        }
    }
}

val verifyEnginePayload = tasks.register("verifyEnginePayload") {
    val classpath = configurations.named("runtimeClasspath")
    inputs.files(classpath)
    val stamp = layout.buildDirectory.file("enginePayload.ok")
    outputs.file(stamp)
    doLast {
        checkEnginePayload(classpath.get().files, "The runtime class path")
        stamp.get().asFile.writeText(jcefPlatform)
    }
}

tasks.named("processResources") { dependsOn(verifyEnginePayload) }

// --- JVM class archive (Windows) ---------------------------------------------
// The JDK ships a class data archive that lets the JVM map its own
// classes ready-made. jlink (JDK 17) leaves it out of the runtime
// it builds, so the installed app parsed every one of them from
// the runtime image at every start. One JVM call on the finished
// runtime puts it back (11 MB). The jlinked runtime has no java
// launcher, so the build JDK's is lent to it for that one call.
tasks.withType<AbstractJvmToolOperationTask>().configureEach {
    if (torIsWindows && name == "createRuntimeImage") {
        doLast {
            val image = destinationDir.get().asFile
            val lent = File(image, "bin/java.exe")
            val keep = lent.exists()
            if (!keep) File(javaHome.get(), "bin/java.exe").copyTo(lent)
            try {
                val dump = ProcessBuilder(lent.path, "-Xshare:dump").redirectErrorStream(true).start()
                val output = dump.inputStream.bufferedReader().readText()
                check(dump.waitFor() == 0 && File(image, "bin/server/classes.jsa").isFile) {
                    "class data archive was not created: $output"
                }
            } finally {
                if (!keep) lent.delete()
            }
        }
    }
}

// And once more on the finished application image, which is what
// the installers wrap (ProGuard rewrites every jar in between).
tasks.withType<AbstractJvmToolOperationTask>().configureEach {
    if (name == "createDistributable" || name == "createReleaseDistributable") {
        doLast {
            checkEnginePayload(destinationDir.get().asFile.walk().filter { it.extension == "jar" }.toList(), name)
        }
    }
}

// --- Generated string tables ------------------------------------------------
// The desktop chrome reads the SAME EN/ES copy as the phone: the
// tables are parsed from app/src/main/res/values{,-es}/strings.xml
// at build time, so desktop copy cannot drift from Android copy.
// Desktop-only strings live in DesktopCopy.kt (clearly separated).
val generateDesktopStrings = tasks.register("generateDesktopStrings") {
    val enFile = file("../app/src/main/res/values/strings.xml")
    val esFile = file("../app/src/main/res/values-es/strings.xml")
    val outDir = layout.buildDirectory.dir("generated/desktopStrings")
    inputs.files(enFile, esFile)
    outputs.dir(outDir)
    doLast {
        fun parse(f: File): List<Pair<String, String>> {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(f)
            val nodes = doc.getElementsByTagName("string")
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                // Android string escapes (\' \" \n) are resource-
                // format escapes: resolve them to the real
                // characters here so the desktop tables carry the
                // same text the phone renders (ktEscape below then
                // re-escapes for Kotlin source).
                val value = n.textContent
                    .replace("\\n", "\n")
                    .replace("\\'", "'")
                    .replace("\\\"", "\"")
                out += n.attributes.getNamedItem("name").nodeValue to value
            }
            return out
        }
        fun ktEscape(s: String): String = s
            .replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
            .replace("\n", "\\n").replace("\r", "").replace("\t", "\\t")
        val en = parse(enFile)
        val es = parse(esFile)
        require(en.map { it.first } == es.map { it.first }) {
            "EN/ES string key order/sets differ — parity broken"
        }
        fun table(name: String, pairs: List<Pair<String, String>>): String = buildString {
            appendLine("    val $name: Map<String, String> = mapOf(")
            for ((k, v) in pairs) appendLine("        \"$k\" to \"${ktEscape(v)}\",")
            appendLine("    )")
        }
        val out = outDir.get()
            .dir("net/sentinelsafeguard/browserapp/desktop")
            .file("GeneratedStrings.kt").asFile
        out.parentFile.mkdirs()
        out.writeText(buildString {
            appendLine("package net.sentinelsafeguard.browserapp.desktop")
            appendLine()
            appendLine("// GENERATED at build time from the Android app's strings.xml")
            appendLine("// (values + values-es) — the desktop copy IS the phone copy.")
            appendLine("object GeneratedStrings {")
            append(table("EN", en))
            append(table("ES", es))
            appendLine("}")
        })
    }
}

// The Ogre logo + the owner-picked launcher icon master, copied
// out of the repo's brand dir (no copies in the tree to drift),
// plus the generated desktop app-icon PNG (packaging/ogre-icon-512.png,
// rendered from the phone launcher master by
// desktop/tools/generate_icons.py) that the window icon and the
// About screen load as a resource.
val prepareBrandResources = tasks.register<Copy>("prepareBrandResources") {
    from(project.file("../brand")) {
        include("ogre-logo-512.png", "sentinel-browser-icon-master.png")
    }
    from(project.file("packaging")) {
        include("ogre-icon-512.png")
    }
    into(layout.buildDirectory.dir("brandRes"))
}

sourceSets {
    main {
        kotlin {
            // (src/main/kotlin is the default srcDir — adding it
            // again would double-register every file.)
            srcDir("../app/src/main/java/net/sentinelsafeguard/browserapp")
            // Include patterns are relative to EACH srcDir root: the
            // shared list selects files under the browserapp package
            // dir; the net/** pattern selects this module's own code.
            include(sharedMain + "net/sentinelsafeguard/browserapp/**/*.kt")
            srcDir(generateDesktopStrings.map { it.outputs.files })
        }
        resources {
            // (src/main/resources is the default srcDir.)
            srcDir(prepareBrandResources.map { it.outputs.files })
            srcDir(prepareTorDist.map { it.outputs.files })
        }
    }
    test {
        kotlin {
            // (src/test/kotlin is the default srcDir.)
            srcDir("../app/src/test/java/net/sentinelsafeguard/browserapp")
            include(sharedTests + "net/sentinelsafeguard/browserapp/**/*.kt")
        }
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.json:json:20240303")
    // One Windows call, for the title bar color (DarkFrame).
    implementation("net.java.dev.jna:jna:5.15.0")
    // The desktop engine: Chromium Embedded Framework via JCEF.
    // jcefmaven's builder extracts the natives from the classpath
    // bundle below into the per-user install dir at first run —
    // no runtime download (CefHost removes jcefmaven's download
    // mirrors, and verifyEnginePayload proves the bundle is the
    // build host's own). CEF is BSD-licensed; JCEF is BSD-style;
    // jcefmaven is Apache-2.0.
    implementation("me.friwi:jcefmaven:152.0.6")
    runtimeOnly("me.friwi:jcef-natives-$jcefPlatform:$jcefVersion")
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(17)
}

tasks.withType<Test>().configureEach {
    useJUnit()
    testLogging { events("passed", "failed", "skipped") }
    // The shared pins locate the Android res tree as
    // "app/src/main/res" (SessionPersistenceTest's copy pin,
    // StringsParityTest's shape): run the suite from the repo
    // root so those candidates resolve against the synced
    // snapshot. The desktop pins already carry repo-root
    // candidates of their own (TorFixes111Test), and nothing in
    // the suite depends on the project dir as working dir.
    workingDir = layout.projectDirectory.dir("..").asFile
}

compose.desktop {
    application {
        mainClass = "net.sentinelsafeguard.browserapp.desktop.MainKt"
        // Memory, Windows only: that is where it was measured (an
        // 8 GB PC). The Tor window is the same launcher and gets the
        // same options.
        if (torIsWindows) {
            jvmArgs += listOf(
                // Java2D draws nothing the user sees — Skia draws the
                // window, Chromium the page — but by default it opens
                // its own Direct3D 9 device, and Swing keeps a copy of
                // the whole window to draw into (30 MB at 4K).
                "-Dsun.java2d.d3d=false",
                "-Dawt.nativeDoubleBuffering=true",
                // The live heap is 10 MB at Home and about 35 MB with
                // pages. Unset, Java may take a quarter of the PC's
                // memory and seldom gives any back.
                "-Xmx512m",
                "-XX:MinHeapFreeRatio=10",
                "-XX:MaxHeapFreeRatio=30",
                // The default commits 32 MB for this one table.
                "-XX:MarkStackSize=262144",
                "-XX:ConcGCThreads=1",
                // Not here: fewer ParallelGCThreads and Serial GC save
                // a little more but showed the window later.
            )
        }
        buildTypes.release.proguard {
            configurationFiles.from("proguard-rules.pro")
        }
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Exe)
            packageName = "ogre-browser"
            packageVersion = "1.7.0"
            description = "Ogre Browser — privacy-first desktop browser from Sentinel Safeguard LLC"
            vendor = "Sentinel Safeguard LLC"
            // The package icon is the PHONE launcher icon (green
            // onion rings in a triangle) on both platforms — owner
            // order 2026-11-18 (Desktop 1.1.2) supersedes the
            // 2026-11-15 Ogre-head ruling for the app icon; the
            // Ogre head remains the in-app living mark. Windows
            // REQUIRES the .ico form — through 1.0.1 this pointed
            // at a PNG, which jpackage silently ignores on Windows,
            // so the installer/taskbar showed the default
            // placeholder icon. Both icon files are generated from
            // brand/sentinel-browser-icon-master.png (the Android
            // launcher master) by desktop/tools/generate_icons.py
            // (committed output).
            linux {
                packageName = "ogre-browser"
                appCategory = "Network"
                iconFile.set(project.file("packaging/ogre-icon-512.png"))
            }
            windows {
                packageName = "Ogre Browser"
                iconFile.set(project.file("packaging/ogre-icon.ico"))
                dirChooser = true
                menuGroup = "Sentinel Safeguard"
                upgradeUuid = "7c2e9a41-3b6d-4f8e-a1c5-9d2b4e6f8a03"
            }
        }
    }
}
