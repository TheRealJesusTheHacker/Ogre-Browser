<p align="center">
  <img src="brand/ogre-logo-256.png" width="160" alt="Ogre Browser logo">
</p>

<h1 align="center">Ogre Browser</h1>

<p align="center">
  <b>The privacy-first browser from Sentinel Safeguard.</b><br>
  Real tracker &amp; ad blocking · Tor tabs that fail closed · Private tabs that write nothing · Your tabs, right where you left them.
</p>

<p align="center">
  <a href="https://github.com/TheRealJesusTheHacker/Ogre-Browser/releases/latest"><b>⬇ Download the latest release</b></a>
</p>

---

## Download

| Platform | File | Notes |
|---|---|---|
| **Android** 8.0+ | `Ogre-Browser-<version>.apk` | GeckoView engine, Tor tabs, uBlock Origin built in |
| **Windows** 10/11 (x64) | `Ogre-Browser-Desktop-<version>.exe` | Installer, choose your own install folder |
| **Linux** (Debian / Ubuntu, x64) | `Ogre-Browser-Desktop-<version>.deb` | `sudo apt install ./Ogre-Browser-Desktop-<version>.deb` |

Every release lists the SHA-256 of each file. Check your download against it before you install.

## Why Ogre

**Blocking that actually blocks.** On Android, Enhanced Tracking Protection runs on *Strict* at the engine level, and uBlock Origin 1.76.0 runs as a built-in extension (unmodified code, filter lists pinned to the snapshots bundled with the app). On desktop, the same filter lists are compiled into network rules (99,790 blocked domains plus 134,170 path-, type- and party-scoped rules) and cosmetic element-hiding rules. The Shields panel counts only what the engine really blocked.

**Three kinds of tab, actually separated.**
- **Normal:** your everyday browsing.
- **Private:** no history, no favorites, storage wiped on close. This is enforced in the tab model, the engine host *and* the data stores.
- **Tor:** runs in a separate process whose engine is pinned to the Tor proxy before any page exists. A Tor tab **never** loads without Tor. `.onion` addresses typed into a normal tab are routed to Tor, never leaked to clearnet DNS.

**Persistent tabs.** Close the browser and come back to the same normal and Tor tabs, with the one you had selected still selected. Saved tabs load lazily: only the tab you're looking at loads at launch, and the rest load the first time you open them. Private tabs are never saved. Turn on *Clear browsing data on exit* and nothing is kept at all.

**Privacy defaults that are engine settings, not promises.** HTTPS-Only mode, Total Cookie Protection, Global Privacy Control, fingerprinting protection and tracking-parameter stripping (utm_*, click IDs and more).

**Zero telemetry.** There's no analytics or crash-reporting SDK anywhere in the dependency graph. The update check runs only when you open Settings or About (or tap it), goes only to Sentinel's own domain, and never runs inside Tor.

**Everyday completeness.** Favorites with folders and import (Chrome, Firefox, HTML), history, downloads with honest progress, find-in-page, desktop mode, video fullscreen, background playback, per-site settings, and an English/Spanish interface.

## Editions

| | Android | Desktop (Windows / Linux) |
|---|---|---|
| Engine | GeckoView 160 (Mozilla) | Chromium 152 via JCEF |
| Blocking | ETP Strict + uBlock Origin | Bundled uBO lists → network + cosmetic rules |
| Tor | `:tor` process, tor-android | Second CEF process, bundled Tor daemon |
| Persistent tabs | ✅ (lazy restore) | ✅ (lazy restore) |

Desktop specifics, including the engine evaluation and its trade-offs, are in [`desktop/README.md`](desktop/README.md).

## Build from source

- **Android:** see [`BUILDING.md`](BUILDING.md) (JDK 17, Gradle wrapper, Android SDK 37.2). `./gradlew testDebugUnitTest assembleRelease`
- **Desktop:** `cd desktop && ./gradlew test packageReleaseDeb` (Linux) or `gradlew.bat packageReleaseExe` (Windows)
- **Everything at once:** the **Release all** GitHub Actions workflow builds, tests and signs the APK, DEB and EXE, then publishes them to one release.

Dependencies are hash-pinned (`gradle/verification-metadata.xml`). A build that resolves an artifact with an unexpected hash fails.

## Security

See [`SECURITY.md`](SECURITY.md) for the threat model, what each tab kind does and doesn't protect against, and how to report a vulnerability.

## Licences

Ogre Browser © Sentinel Safeguard LLC. Bundled third-party components keep their own licences: GeckoView (MPL-2.0), uBlock Origin (GPL-3.0, see `third-party/ublock-origin/`), tor-android (BSD-3-Clause), JCEF/CEF (BSD-3-Clause).
