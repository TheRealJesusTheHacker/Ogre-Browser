import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.URI
import java.security.MessageDigest

plugins {
    kotlin("jvm") version "2.0.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20"
    id("org.jetbrains.compose") version "1.7.3"
}

// ---------------------------------------------------------------------------
// Ogre Browser Desktop 1.0.0 — Compose Multiplatform port of the Ogre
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
version = "1.0.0"

val jcefVersion = "jcef-17e805a+cef-152.0.6+g708dc14+chromium-152.0.7977.83"

val sharedMain = listOf(
    "tabs/TabModels.kt",
    "data/Stores.kt",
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
    "SiteSettingsTest.kt",
    "TorConnectionsTest.kt",
    "TorLogicTest.kt",
)

// --- Tor daemon payload -----------------------------------------------------
// The Tor Project's expert bundle for linux-x86_64 (Tor Browser
// 16.0.1). The tarball is fetched once into tools/ (or seeded there
// by the build route) and ALWAYS verified against the sha256 the
// Tor Project publishes in that release's sha256sums-signed-build.txt
// before anything is extracted from it. Only the daemon, its three
// bundled libraries and the GeoIP data ship — no pluggable
// transports, no debug binaries.
val torBundleName = "tor-expert-bundle-linux-x86_64-16.0.1.tar.gz"
val torBundleSha256 = "7039cb16060ab22e669852e55774d894b55f25ea8bd0ab7194d3478429a58725"
val torBundleFile = layout.projectDirectory.file("tools/$torBundleName")

val fetchTorBundle = tasks.register("fetchTorBundle") {
    outputs.file(torBundleFile)
    doLast {
        val f = torBundleFile.asFile
        if (!f.exists()) {
            f.parentFile.mkdirs()
            val url = URI(
                "https://dist.torproject.org/torbrowser/16.0.1/$torBundleName",
            ).toURL()
            url.openStream().use { input ->
                f.outputStream().use { input.copyTo(it) }
            }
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
        include(
            "tor/tor",
            "tor/libcrypto.so.3",
            "tor/libssl.so.3",
            "tor/libevent-2.1.so.7",
            "data/geoip",
            "data/geoip6",
        )
        eachFile { path = "tor-dist/$path" }
    }
    into(layout.buildDirectory.dir("torDist"))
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
// out of the repo's brand dir (no copies in the tree to drift).
val prepareBrandResources = tasks.register<Copy>("prepareBrandResources") {
    from(project.file("../brand")) {
        include("ogre-logo-512.png", "sentinel-browser-icon-master.png")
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
    // The desktop engine: Chromium Embedded Framework via JCEF.
    // jcefmaven's builder extracts the natives from the classpath
    // bundle below into the per-user install dir at first run —
    // no runtime download. CEF is BSD-licensed; JCEF is BSD-style;
    // jcefmaven is Apache-2.0.
    implementation("me.friwi:jcefmaven:152.0.6")
    runtimeOnly("me.friwi:jcef-natives-linux-amd64:$jcefVersion")
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(17)
}

tasks.withType<Test>().configureEach {
    useJUnit()
    testLogging { events("passed", "failed", "skipped") }
}

compose.desktop {
    application {
        mainClass = "net.sentinelsafeguard.browserapp.desktop.MainKt"
        buildTypes.release.proguard {
            configurationFiles.from("proguard-rules.pro")
        }
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Exe)
            packageName = "ogre-browser"
            packageVersion = "1.0.0"
            description = "Ogre Browser — privacy-first desktop browser from Sentinel Safeguard LLC"
            vendor = "Sentinel Safeguard LLC"
            linux {
                packageName = "ogre-browser"
                appCategory = "Network"
                iconFile.set(project.file("../brand/sentinel-browser-icon-master.png"))
            }
            windows {
                packageName = "Ogre Browser"
                iconFile.set(project.file("../brand/sentinel-browser-icon-master.png"))
                dirChooser = true
                menuGroup = "Sentinel Safeguard"
                upgradeUuid = "7c2e9a41-3b6d-4f8e-a1c5-9d2b4e6f8a03"
            }
        }
    }
}
