plugins {
    id("com.android.application")
    // AGP 9 has built-in Kotlin support: the org.jetbrains.kotlin.android
    // plugin is refused by AGP 9.0+ and must not be applied. The Compose
    // compiler plugin is still applied explicitly.
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---------------------------------------------------------------------------
// Release signing — the owner's custodied key only, never the debug key
// (the family pattern; secret names match the release-environment
// secrets sealed into the family repos, identical to the Command,
// Mail and Academy app repos).
//
// Signing material comes ONLY from the environment; nothing secret is
// stored in this repo:
//   SENTINEL_APP_KEYSTORE           path to the owner's PKCS12 keystore file
//   SENTINEL_APP_KEYSTORE_PASSWORD  keystore password
//   SENTINEL_APP_KEY_ALIAS          key alias inside the keystore
//   SENTINEL_APP_KEY_PASSWORD       key password
//
// All four set  -> release builds sign with the owner's key.
// Some set      -> configuration fails: a half-set signing setup is a
//                  mistake, not a mode. No fallback key exists.
// None set      -> release builds stay UNSIGNED (compile proof only);
//                  the signed* task below refuses to run.
// ---------------------------------------------------------------------------
val signingEnvNames = listOf(
    "SENTINEL_APP_KEYSTORE",
    "SENTINEL_APP_KEYSTORE_PASSWORD",
    "SENTINEL_APP_KEY_ALIAS",
    "SENTINEL_APP_KEY_PASSWORD",
)
val signingEnv = signingEnvNames.associateWith { System.getenv(it) }
val presentSigningEnv = signingEnv.filterValues { !it.isNullOrBlank() }
val releaseSigningReady = presentSigningEnv.size == signingEnvNames.size

if (presentSigningEnv.isNotEmpty() && !releaseSigningReady) {
    throw GradleException(
        "Ogre Browser release signing is only partly configured. Set all four of " +
            signingEnvNames.joinToString(", ") + " — or none of them. " +
            "A signed build needs the owner's custodied keystore; there is no fallback key."
    )
}

android {
    namespace = "net.sentinelsafeguard.browserapp"
    // GeckoView 160's AAR metadata requires compileSdk 37 minor 2 (and
    // androidx.core 1.19.1 requires AGP 9.1+) — the current engine sets the
    // toolchain floor; the build runs AGP 9.5.1 / Gradle 9.6. targetSdk
    // stays 35: runtime behavior is unchanged.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    // Pinned explicitly so the seeded toolchain's build-tools (37.0.0,
    // matching the 37.2 platform) is the one the build uses.
    buildToolsVersion = "37.0.0"

    androidResources {
        // Crew-2 audit SB2-04 (evidence-driven): with AGP 9.5.1's
        // DEFAULT ignore-assets list, mergeReleaseAssets silently
        // dropped the bundled uBlock Origin tree's entire
        // _locales directory — 72 files, every locale's
        // messages.json — from the APK (merged output 594 of 666
        // files; aapt2 link on the same tree keeps them, so the
        // drop is in AGP's merge, not aapt and not the source
        // tree, which is byte-identical to the signed XPI's
        // manifest). Setting the pattern list EXPLICITLY to the
        // documented aapt defaults restores all 666 files in the
        // merged output (verified on the build box, merge task
        // only, before this was committed to the tree).
        ignoreAssetsPatterns.addAll(
            listOf(
                "!.svn", "!.git", "!.ds_store", "!*.scc", ".*",
                "!CVS", "!thumbs.db", "!picasa.ini", "!*~",
            ),
        )
    }

    defaultConfig {
        applicationId = "net.sentinelsafeguard.ogrebrowser"
        minSdk = 26
        targetSdk = 35
        // 1.0.0 (2026-11-12, owner order — the completed product):
        // a real GeckoView browser (the engine Tor Browser is
        // built on; Android WebView is not used anywhere in this
        // app). Normal + Private tabs on isolated engine session
        // contexts, and Tor tabs SHIPPED via a two-process design:
        // GeckoView proxy prefs are runtime-global, so Tor tabs
        // live in a separate :tor process whose own Gecko runtime
        // is pinned to the on-device Tor SOCKS proxy (Guardian
        // tor-android) before any session exists — the main
        // process never creates a Tor session and never sets proxy
        // prefs. Privacy defaults are engine-level on BOTH
        // runtimes from one shared builder: Enhanced Tracking
        // Protection STRICT, Total Cookie Protection cookie
        // behaviour, HTTPS-Only Mode, Global Privacy Control,
        // fingerprinting protection, query-parameter stripping.
        // Basic-auth prompts and video fullscreen are implemented;
        // uBlock Origin 1.76.0's CODE ships unmodified as a built-in
        // WebExtension (GPL-3.0; see third-party/ublock-origin/)
        // on top of ETP for ad blocking, its load state and real
        // metadata reported honestly in the shields panel. Shields
        // counts come only from the engine's content-blocking
        // callbacks. One data file is deliberately NOT upstream's:
        // the asset registry (assets/assets.json) is pinned to the
        // bundled list snapshots — see the 1.3.8 entry below.
        // 1.0.1 (2026-11-13, owner visual report on 1.0.0): the
        // top chrome rebuilt — the omnibox is a full-width pill
        // with the security indicator inside its leading edge
        // (ui/Omnibox.kt + ui/ChromeLogic.kt carry the root-cause
        // record), and the home surface gained its search field
        // and quick actions. No engine/privacy/Tor changes.
        // 1.1.0 (2026-11-13, owner's first real-web test):
        // background media playback — GeckoView's media session
        // wired to a mediaPlayback foreground service + the
        // framework media session (lock-screen controls), so
        // media keeps playing with the screen off; an audio-focus
        // contract forwarded into the engine; a Background
        // playback setting (default on) that is honest about the
        // service's bounds. Plus per-site settings: desktop site
        // and tracking protection are saved per site (normal tabs
        // only), shown with their source in the site panel, and
        // a disclosed built-in compatibility rule gives
        // music.youtube.com the desktop site by default (the
        // evidence is in PROGRAM-RECORD.md).
        // 1.2.0 (2026-11-13, owner order): COMPLETE RENAME —
        // Sentinel Browser is now OGRE BROWSER. applicationId
        // net.sentinelsafeguard.browserapp ->
        // net.sentinelsafeguard.ogrebrowser (a NEW package: this
        // release is a fresh install, it does not upgrade 1.1.1
        // in place; the custody signer is unchanged). Launcher
        // label and every user-visible product string renamed
        // EN+ES; repo renamed to Ogre-Browser. The internal
        // Kotlin namespace stays net.sentinelsafeguard.browserapp
        // (source organization only — Android identity is the
        // applicationId, which IS renamed), the SENTINEL_APP_*
        // signing env names stay (custodied identifiers). The
        // browser also gets its OWN Ogre logo (owner branding
        // change, same day): the Sentinel Safeguard logo is OUT
        // of the app entirely — the Ogre logo carries the home
        // hero and About — and Sentinel Safeguard LLC remains
        // only as a copyright text line in About. No engine,
        // privacy, Tor-transport, or data change.
        // 1.3.8 (2026-12-01, estate audit D-03): uBlock Origin's
        // asset registry is PINNED to the bundled snapshots. The
        // bundled assets/assets.json now names ONLY the list copies
        // shipped inside the extension (12 entries: uBlock filters,
        // badware, privacy, unbreak, quick-fixes, badlists, EasyList,
        // EasyPrivacy, Peter Lowe's, URLhaus, the public suffix list,
        // and the registry itself) — every remote contentURL/cdnURLs,
        // every patchURLs prefix (the diff updater's fetch path),
        // and every updateAfter timer is stripped, and the 62
        // registry entries that had no bundled copy (all
        // off-by-default optional/regional lists) are removed, so
        // the extension cannot fetch them either. Filter lists now
        // change only when the app is updated. uBO's code is
        // untouched; SHIPPED-FILES.sha256 records the one deliberate
        // data-file deviation. (In-tree version fields read
        // 1.2.2/vc8 before this bump — stale since the 1.3.x line
        // shipped from the release pipeline; this restores them to
        // the shipped lineage + 1.)
        versionCode = 19
        versionName = "1.4.0"

        // GeckoView ships every ABI in one AAR; the owner's device
        // class is arm64-v8a, so the APK carries only that ABI's
        // native libraries (libxul for the other ABIs would add
        // ~170 MB of dead weight to every download).
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(signingEnv.getValue("SENTINEL_APP_KEYSTORE")!!)
                storePassword = signingEnv.getValue("SENTINEL_APP_KEYSTORE_PASSWORD")
                keyAlias = signingEnv.getValue("SENTINEL_APP_KEY_ALIAS")
                keyPassword = signingEnv.getValue("SENTINEL_APP_KEY_PASSWORD")
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            // Obfuscation + shrinking for every release build. The
            // keep rules in proguard-rules.pro are deliberate and
            // enumerated; the mapping file R8 emits is archived by
            // CI as a build artifact and is NEVER committed (it is
            // the deobfuscation key for release crash reports).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/NOTICE.md",
                "META-INF/LICENSE.md",
                "META-INF/INDEX.LIST",
            )
        }
    }
}

// AGP 9 built-in Kotlin: JVM target is set on the kotlin extension
// (the android.kotlinOptions block was removed in AGP 9).
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

configurations.configureEach {
    resolutionStrategy {
        // The lifecycle force documented at the anchors above.
        force(
            "androidx.lifecycle:lifecycle-common:2.8.7",
            "androidx.lifecycle:lifecycle-common-java8:2.8.7",
            "androidx.lifecycle:lifecycle-process:2.8.7",
            "androidx.lifecycle:lifecycle-runtime:2.8.7",
            "androidx.lifecycle:lifecycle-runtime-ktx:2.8.7",
            "androidx.lifecycle:lifecycle-viewmodel:2.8.7",
            "androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7",
            "androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7",
            "androidx.lifecycle:lifecycle-livedata-core:2.8.7",
        )
    }
}

val verifyReleaseSigning by tasks.registering {
    group = "verification"
    description = "Fails unless the owner's release signing is fully configured in the environment."
    doLast {
        if (!releaseSigningReady) {
            throw GradleException(
                "No signed Ogre Browser build can be made here: the signing environment is not set. " +
                    "Set SENTINEL_APP_KEYSTORE, SENTINEL_APP_KEYSTORE_PASSWORD, " +
                    "SENTINEL_APP_KEY_ALIAS and SENTINEL_APP_KEY_PASSWORD from the owner's " +
                    "custodied keystore secrets, then run the signed task again. Unsigned and " +
                    "debug-signed builds are compile proofs only — never releases."
            )
        }
    }
}

tasks.register("signedRelease") {
    group = "build"
    description = "Builds the signed release APK with the owner's keystore (refuses without it)."
    dependsOn(verifyReleaseSigning, "assembleRelease")
}

tasks.configureEach {
    if (name == "assembleRelease") {
        mustRunAfter(verifyReleaseSigning)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    // Lifecycle anchors at the family's pinned 2.8.7.
    //
    // GeckoView 160's graph requires lifecycle-common and
    // lifecycle-process at 2.11.0, and AndroidX's own alignment
    // constraints would then drag the WHOLE lifecycle family to
    // 2.11.0 — and with it the Compose runtime to 1.11.x, off the
    // family's verified BOM (2024.12.01 / Compose 1.7.6). So the
    // family is FORCED to 2.8.7 below. The force is evidence-based, and
    // the evidence is in PROGRAM-RECORD.md: GeckoView 160's entire
    // lifecycle surface is one class (GeckoRuntime$LifecycleListener)
    // calling ProcessLifecycleOwner.get(), LifecycleOwner
    // .getLifecycle() and Lifecycle observer registration — APIs
    // unchanged since long before 2.8.7. No post-2.8.7 lifecycle
    // member is referenced anywhere in the AAR's classes.
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    constraints {
        implementation("androidx.core:core-ktx:1.19.1")
        implementation("androidx.arch.core:core-common:2.2.0")
        implementation("androidx.arch.core:core-runtime:2.2.0")
    }

    // 1.9.0: androidx.core 1.19.1 (GeckoView's graph) requires
    // coroutines-core 1.9.0; declared here at the version that
    // actually resolves rather than the family apps' older 1.8.1.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // THE ENGINE. GeckoView 160 (Mozilla, MPL-2.0), consumed as the
    // published AAR, unmodified. sha256 of the AAR is pinned in
    // gradle/verification-metadata.xml and recorded in
    // PROGRAM-RECORD.md: edb6b8ec37c329c070a4827d4910d2022a332a334a9421f6a87e3903eb5a8a12
    implementation("org.mozilla.geckoview:geckoview:160.0.20261104181552")

    // TOR TRANSPORT (1.0.0; daemon upgraded 1.1.1). Guardian
    // Project tor-android 0.4.9.14 (BSD-3-Clause family; AAR
    // sha256
    // 28ff2bb6d4d42eabe57183dedd7a97fce77e8ce4b6f5af6fa03993b3ca054edd,
    // pinned in verification metadata). The 1.1.1 upgrade
    // evidence (PROGRAM-RECORD ladder rung (e)): 0.4.7.14's
    // arm64 libtor.so has 4 KB LOAD alignment — unloadable on
    // a 16 KB-page device, a total silent Tor failure — while
    // 0.4.9.14's is 16 KB-aligned (0x4000) on every segment,
    // with an IDENTICAL TorService API surface (actions,
    // extras, getSocksPort/getInfo/getTorControlConnection —
    // javap-diffed) and the same jtorctl 0.4.5.7. Its POM
    // declares jtorctl + localbroadcastmanager; both are ALSO
    // declared explicitly here, because TorService's bytecode
    // hard-references them — explicit beats transitive for the
    // two classes whose absence kills the status channel:
    // - info.guardianproject:jtorctl:0.4.5.7 — the
    //   net.freehaven.tor.control.* control-connection classes
    //   TorService constructs and calls (javap-verified method
    //   set: <init>(InputStream,OutputStream), launchThread,
    //   authenticate, addRawEventListener, setEvents, getInfo,
    //   removeRawEventListener — all present in 0.4.5.7).
    // - androidx.localbroadcastmanager:localbroadcastmanager:
    //   1.1.0 — TorService.broadcastStatus calls
    //   LocalBroadcastManager BEFORE its context broadcast; the
    //   class must exist or no status broadcast ever lands.
    implementation("info.guardianproject:tor-android:0.4.9.14")
    implementation("info.guardianproject:jtorctl:0.4.5.7")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // The real org.json implementation for host-side unit tests:
    // android.jar's copy is a stub that throws, and the stores'
    // privacy gates deserve tests that actually run. TEST ONLY —
    // this artifact never enters the app (the device uses the
    // platform's org.json).
    testImplementation("org.json:json:20240303")
}
