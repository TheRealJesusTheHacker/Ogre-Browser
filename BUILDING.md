# Building Ogre Browser (Android)

For the desktop edition see `desktop/README.md`; to build and
publish all three packages at once, run the **Release all**
GitHub Actions workflow.

## Toolchain

The current engine sets the toolchain floor (GeckoView 160's AAR
metadata requires compileSdk 37.2 and AGP ≥ 9.1):

- JDK 17
- Gradle **9.6.0** via the wrapper — do not substitute a system
  Gradle; the wrapper version is part of the verified build.
- Android Gradle Plugin **9.5.1**, Kotlin **2.4.21** (Compose
  compiler plugin; AGP 9's built-in Kotlin — the standalone
  `org.jetbrains.kotlin.android` plugin is refused by AGP 9 and
  is not applied)
- Android SDK platform **37.2** (`compileSdk 37.2`), build-tools
  **37.0.0** (pinned in `app/build.gradle.kts`), `targetSdk 35`,
  `minSdk 26`

`local.properties` (git-ignored) points at your SDK:

```properties
sdk.dir=/path/to/android-sdk
```

## Dependency verification

`gradle/verification-metadata.xml` pins the SHA-256 of every
artifact the verified build resolves — the `--require-hashes`
discipline. A build that resolves an artifact not matching its
pin fails. When dependencies change, regenerate and review the
metadata in the same commit; never widen or delete pins to make
a build pass.

The graph includes GeckoView (`org.mozilla.geckoview:geckoview`)
from maven.mozilla.org; its AAR's SHA-256
(`edb6b8ec37c329c070a4827d4910d2022a332a334a9421f6a87e3903eb5a8a12`)
is pinned like every other artifact. The Tor transport is
`info.guardianproject:tor-android:0.4.7.14` (AAR sha256
`40de20a868190f121b955a764088aab9df1c0a17a9cab722f8fedbfac850b9c9`)
plus its two bytecode-required companions, declared explicitly
because its POM declares none:
`info.guardianproject:jtorctl:0.4.5.7` and
`androidx.localbroadcastmanager:localbroadcastmanager:1.1.0`.

One build-lever is load-bearing and recorded in
`app/build.gradle.kts`: `androidResources.ignoreAssetsPatterns`
is set explicitly to the documented aapt defaults — AGP 9.5.1's
default list silently drops the bundled uBlock Origin tree's
`_locales` directory (72 files) during asset merging.

## Builds

```sh
# Unit tests + unsigned compile proofs (debug and release):
./gradlew testDebugUnitTest assembleDebug assembleRelease

# The signed release (requires the owner's signing environment):
./gradlew signedRelease
```

## Signing

Release signing reads four environment variables, exactly as named
in `app/build.gradle.kts`:

- `SENTINEL_APP_KEYSTORE` (path to the PKCS12 keystore)
- `SENTINEL_APP_KEYSTORE_PASSWORD`
- `SENTINEL_APP_KEY_ALIAS`
- `SENTINEL_APP_KEY_PASSWORD`

All four set → release builds sign with the owner's key. Some set →
configuration fails on purpose. None set → release assembles
unsigned (compile proof only), and the signed task refuses to run.
**Never commit a keystore or a password.**

The family signing certificate (all Sentinel apps) has SHA-256
fingerprint
`e30cf3915a9a8774025d04bf3625748219ca4b9ea67bf5779cbca0a8b1f1e28d`;
if an APK's signer differs, it is not a Sentinel release.
