# Ogre Browser Desktop 1.0.2

The desktop edition of Ogre Browser (Linux `.deb` shipped; Windows
`.exe` packaging is prepared — see "Windows" below). It is a real
browser client of the open web with the Ogre identity and the
strongest privacy posture its engine genuinely supports. Every
claim in this file is one the shipped build keeps; where the
desktop engine is weaker than the Android edition's GeckoView,
this file says so in plain words.

## The engine question — evaluated, not assumed

The Android edition runs on GeckoView, which has **no desktop
target** (Android-only AAR + native libxul). Four embeddable
engines were evaluated against the actual artifacts (API surface
verified with `javap` on the real jars, not from documentation):

| Candidate | Verdict | Evidence |
|---|---|---|
| **JCEF / Chromium** (`me.friwi:jcefmaven` 152.0.6 → CEF 152.0.6, Chromium 152.0.7977.83) | **CHOSEN** | `CefRequestContext.createContext` + `setPreference` (per-context proxy prefs — real Tor contexts); `CefResourceRequestHandler.onBeforeResourceLoad` returning true cancels the load (real request blocking with counts); `CefRequestHandler` covers HTTPS upgrade hooks, HTTP auth, and certificate errors (refused, never bypassed); natives ship in a hash-pinned classpath jar (152 MB) extracted locally at first run — no runtime download. |
| SWT over WebKitGTK / WebView2 | Rejected | The rendering library is a system package, not bundled (WebKitGTK absent on the target); SWT exposes no subresource-cancellation API (no real blocking or counts) and no per-context proxy (no fail-closed Tor). |
| JavaFX WebKit | Rejected | Years-stale WebKit; no request-interception hooks at all — blocking, per-context proxying, and cookie control are all impossible. |
| GeckoView on desktop | Impossible | No desktop target exists. |

## What the engine choice costs — stated plainly

Chromium via JCEF is **not** GeckoView, and this edition does not
pretend otherwise:

- **Blocking is domain-level.** Requests to listed tracker/ad
  domains are cancelled before they load, using a list of 99,790
  hosts generated from the *same* filter lists the Android
  edition bundles with uBlock Origin (EasyList, EasyPrivacy,
  uBlock's lists, URLHaus — host-wide rules only). There is **no
  cosmetic filtering, no scriptlet injection, and no per-element
  blocking**: this is not uBlock Origin, and the app's own About
  and Shields surfaces say exactly that.
- **No Enhanced Tracking Protection.** The GeckoView ETP suite
  (fingerprinting resistance, query-parameter stripping, bounce
  protection, GPC) has no equivalent here. What exists instead:
  domain blocking (above), third-party cookies refused while a
  site's protection is on, and HTTPS upgrades with no fallback.
- **HTTPS posture:** main-frame `http://` navigations are
  upgraded to `https://` before anything loads; if the secure
  version fails, the load fails — there is no silent fallback.
  Loopback and `.onion` are exempt by design.
- **Find in page** highlights and navigates matches, but this
  JCEF build exposes no match-count callback, so the chrome
  shows no count rather than inventing one.
- **No background media service.** The Android edition's
  locked-screen playback is an Android capability; there is no
  desktop equivalent and no control pretending otherwise.
- **Desktop sites are the only sites** — Chromium here serves
  the desktop web everywhere; there is no mobile-UA mode and no
  per-site desktop-mode toggle (the Android compat rule for
  music.youtube.com is meaningless on desktop and is not
  presented as a feature).

## What is identical to the phone

- **The logic is the same code.** The tab model and its privacy
  rules, the bookmark/history/download stores (with their
  store-side privacy gates), per-site protection choices, the
  Tor readiness reducer and failure model, the Tor connection
  parsers, the chrome logic, the string tables (EN/ES), and the
  Emerald Depth theme are compiled from the Android app's own
  sources. The shared unit suites run here too: 65 of the
  phone's pins plus 7 desktop pins, 72/72.
- **Tab kinds:** Normal, Private (own in-memory engine context,
  wiped on close, writes nothing anywhere), and Tor.
- **Tor is real and fail-closed.** A bundled Tor daemon (Tor
  0.4.9.16, Tor Project expert bundle 16.0.1, sha256-verified at
  build time) runs locally; READY requires both the daemon's
  bootstrap-complete signal *and* a live probe of its SOCKS port
  — the same rule as the phone. The Tor engine context is
  created only at READY with its proxy preference applied first;
  if the engine refuses the preference, the start fails at the
  PREFS stage and no context exists. Leaving READY disposes the
  context and closes every Tor tab session. A Tor tab without
  Tor loads **nothing** — there is no direct-connection fallback
  state. The daemon ships its GeoIP data, so the Tor Connections
  view (live control-connection data, never stored) can show
  relay countries — one honest plus over the phone, whose daemon
  ships none. **Not shipped:** pluggable transports / bridges
  (the transports are not in the package), and this is not the
  Tor Browser fingerprint-resistance package — the app says so.
- **The Ogre mark** is concept A with the owner's approved
  living treatment, mirrored constant-for-constant: on Home it
  plays once (glow 0.21 → 0.30, 1.5 s in / 1.9 s out) and then
  the still rests permanently; the artwork never transforms.
  The Sentinel logo is not in this app; Sentinel Safeguard LLC
  appears only as the © line in About, as on the phone.
- **Downloads** are fetched by the engine with the page's own
  session into your Downloads folder and recorded for every tab
  kind — a saved file is a deliberate act; its record matches
  the file's existence (the phone's SB2-06 disposition).

## Data and credentials

- All app data lives in one per-user directory:
  `~/.local/share/ogre-browser/` (XDG) — stores (JSON), engine
  profile/cache, JCEF install, Tor payload + daemon data.
  Downloads go to the XDG Downloads folder.
- **Credential storage, honestly:** the browser keeps no
  credential vault of its own. HTTP-auth answers are handed to
  the site for that request only and never stored. Site
  passwords live in Chromium's profile store, which on Linux
  encrypts with a key kept in the app's own profile directory
  (Chromium's standard Linux behavior without a system keyring
  integration) — that is **obfuscation-grade, not a keyring**;
  on a multi-user machine, treat saved site passwords
  accordingly. This build does not integrate libsecret/KWallet.

## Build & packaging

Standalone Gradle build (Gradle 8.9, Kotlin 2.0.20, CMP 1.7.3,
JDK 17) in this `desktop/` directory — the Android build is a
separate build and is untouched by it. Dependencies are
hash-pinned in `desktop/gradle/verification-metadata.xml`
(136 components, generated from the resolved graph and then
enforced). The Tor bundle enters only through a sha256 check
against the Tor Project's published sum.

```
./gradlew test           # 72 tests: 65 shared pins + 7 desktop pins
./gradlew packageDeb     # build/compose/binaries/main/deb/
./gradlew packageExe     # Windows only (see below)
```

## Windows

The `.exe` ships from the `desktop-windows.yml` GitHub Actions
workflow (jpackage is host-bound, so the Windows installer is
built on a Windows runner: `packageReleaseExe` from `desktop/`,
JDK 17) and is published with the `.deb` on the repo's
`desktop-v*` GitHub releases and the sentinelsafeguard.net
mirror.

**1.0.2 fixes three owner-reported defects from the first real
Windows install:**

- **Tor could not start on Windows.** Through 1.0.1 the build
  bundled the LINUX Tor expert bundle in both packages; the
  Windows app extracted a Linux ELF named `tor` and
  CreateProcess refused it (error=193). The fail-closed design
  held — no page loaded without Tor — but Tor never started.
  The build now provisions the expert bundle per host platform
  (windows-x86_64 on Windows, linux-x86_64 on Linux; same Tor
  0.4.9.16, each sha256-verified at build time against the Tor
  Project's published sums), the runtime resolves the per-OS
  executable name (`tor/tor.exe` / `tor/tor`), and a
  `verifyTorPayload` build gate asserts the packaged daemon's
  magic bytes (MZ / ELF) and payload completeness so a
  wrong-platform binary can never ship again. The Windows
  `tor.exe` is statically linked (system DLLs + UCRT only), so
  the Windows payload is `tor.exe` + GeoIP data.
- **The app icon was the default placeholder.** jpackage on
  Windows requires a `.ico`; the packaging pointed at a PNG,
  which it silently ignores. The package icon is now the Ogre
  mark (concept A ogre head) on both platforms:
  `desktop/packaging/ogre-logo.ico` (multi-resolution, generated
  from `brand/ogre-logo-master.png` by
  `desktop/tools/generate_icons.py`) on Windows and
  `brand/ogre-logo-512.png` on Linux; the window icon matches.
- **No visible new-tab control.** The tab strip's `+` only
  opened a menu. It is now a visible, styled button that
  creates a tab on click (the Ctrl+T action, with a "New tab"
  tooltip); long-press keeps the Normal / Private / Tor menu.
