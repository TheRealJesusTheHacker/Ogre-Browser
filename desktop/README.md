# Ogre Browser Desktop 1.5.0

The desktop edition of Ogre Browser (Linux `.deb` and Windows
`.exe`, shipped together as a pair — see "Windows" below). It is a real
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
| **JCEF / Chromium** (`me.friwi:jcefmaven` 152.0.6 → CEF 152.0.6, Chromium 152.0.7977.83) | **CHOSEN** | `CefResourceRequestHandler.onBeforeResourceLoad` returning true cancels the load (real request blocking with counts); `CefRequestHandler` covers HTTPS upgrade hooks, HTTP auth, and certificate errors (refused, never bypassed); `CefRequestContext.createContext` from CEF UI-thread callbacks gives Private tabs real isolated in-memory contexts; Tor runs in a second process pinned by the `--proxy-server` command-line switch (see the 1.0.3 notes — the binding's dictionary preferences, which an in-process Tor context would need, are unimplementable, proven at the native level); natives ship in a hash-pinned classpath jar (152–171 MB, the one for the package's own OS) extracted locally at first run — no runtime download. (Through 1.6.1 this was untrue on Windows; see "Start and memory".) |
| SWT over WebKitGTK / WebView2 | Rejected | The rendering library is a system package, not bundled (WebKitGTK absent on the target); SWT exposes no subresource-cancellation API (no real blocking or counts) and no per-context proxy (no fail-closed Tor). |
| JavaFX WebKit | Rejected | Years-stale WebKit; no request-interception hooks at all — blocking, per-context proxying, and cookie control are all impossible. |
| GeckoView on desktop | Impossible | No desktop target exists. |

## What the engine choice costs — stated plainly

Chromium via JCEF is **not** GeckoView, and this edition does not
pretend otherwise:

- **Blocking is network-rule based (deepened in 1.4.0), with
  the cosmetic half added in 1.5.0.**
  Requests are judged per request against the *same* filter
  lists the Android edition bundles with uBlock Origin
  (EasyList, EasyPrivacy, uBlock's lists, URLHaus): 99,790
  blocked domains as the flat fast path, plus 134,170 compiled
  path-scoped and typed rules — a rule for one ad script on a
  host blocks that script, not the host; a `$script`-only rule
  blocks scripts, not images — with scoped exceptions
  (`@@||host/path…`) honored at the same granularity, including
  over the flat domain list. Fingerprinting and cryptomining
  services are blocked and counted as their own shield
  categories. And the elements those ads live in are hidden
  in the page: 47,201 cosmetic rules compiled from the same
  lists (element-hiding selectors, style rules, and the
  procedural rules this engine can evaluate in the page),
  applied while a site's protection is on — including to
  content the page adds later — with the lists' `#@#`
  exceptions honored. What is still **not** here: scriptlet
  injection and dynamic filtering — this is not uBlock
  Origin, and the app's own About and Shields surfaces say
  exactly that.
- **Enhanced Tracking Protection, reproduced piece by piece.**
  GeckoView's ETP suite has no desktop equivalent, so its
  parts are rebuilt individually: query-parameter stripping
  (tracking parameters — fbclid, gclid, the utm_* family, and
  the lists' own 232 `$removeparam` directives — are removed
  from addresses before pages load), the Global Privacy
  Control signal (the `Sec-GPC` header on every request and
  `navigator.globalPrivacyControl`), fingerprinting and
  cryptomining blocking (above), third-party cookies refused
  while a site's protection is on, and HTTPS upgrades with no
  fallback. **Not reproduced:** bounce/redirect tracking
  protection — that part of ETP is named here as a remainder,
  not silently claimed.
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
  sources — specifically its **1.3.6 sources (commit bab2aae)**:
  the snapshot this build compiles from is the Android tree at
  that release, and it advances with each parity release. The
  shared unit suites run here too: the phone's current pins
  plus the desktop pins — **246/246 green** at 1.5.0.
- **The toolbar is the phone's toolbar (1.2.0).** In both
  windows: the shield with its blocked-count badge, beside it
  the dedicated Favorites star — a navigation button to
  Favorites (add/remove favorite lives in the 3-dot menu, as
  on the phone) — and the 3-dot menu itself. The main window's
  menu follows the phone's order: New tab / New private tab /
  New Tor tab / Forward / Add|Remove favorite / Favorites /
  History / Downloads / Find / Clear browsing data / Settings /
  About, with desktop's own Reopen closed tab and Zoom entries
  kept. The Tor window's menu carries exactly the phone's
  three destinations: Favorites opens inside the Tor window,
  Settings and About hand back to the main window over the
  session channel.
- **The emerald shield (1.2.0).** The shield and the 3-dot
  button render in the estate emerald (#00E676) in both
  windows: the shield is an emerald OUTLINE at rest and SOLID
  emerald once it has blocked anything on the tab — the face
  bound to the badge's own condition by the shared chrome
  logic, so face and badge always agree, as on the phone.
- **The Recommendation tab (1.2.0).** Favorites carries the
  phone's two tabs — yours, and Recommendations: the same
  eight bundled Sentinel links in the owner's order (main
  site, Products, Trust, Command, Academy, the Command demo,
  the Yelp listing, Sentinel Mail), compiled into the app,
  never in the favorites store, with no edit or remove
  affordance. In the Tor window the same two tabs ride an
  in-space, read-only Favorites surface whose taps load
  through Tor.
- **Persistent tabs (1.3.0).** Your Normal and Tor tabs are
  kept across leaving and closing the app, and restored on
  the next launch — the same tab-session file format the
  phone uses (only each tab's address and title are kept,
  nothing else). **Private tabs are never kept**: they are
  excluded from the file at three independent layers, so a
  private tab cannot be written to disk or restored from it.
  Restored Normal tabs load when you look at them (the
  selected one at launch, the rest when selected); restored
  Tor tabs sit in the tray as records and load only inside
  the Tor window, after Tor is READY again — never before.
  Clear-on-exit governs outright: while it is on, no session
  is written and nothing is restored, and turning it on
  deletes any kept session immediately.
- **Home is the phone's Home (1.3.0).** The quick actions
  are the phone's 2×2 icon tiles (New private tab / New Tor
  tab / Favorites / History) with the family press motion;
  below them, the first five favorites are listed as
  tappable rows — on Normal tabs only, because a private or
  Tor home never displays the saved list. The Tor window's
  home carries the same tile form with Tor space's own
  actions (New Tor tab and Favorites inside the space;
  Settings and About hand back to the main window, as its
  menu does). And when Ogre is not your default browser,
  Home offers the choice once — a dismissible banner that
  never appears while Ogre is the default and never
  reappears after dismissal (the Settings section's
  default-browser controls remain, unchanged).
- **Blocking depth I (1.4.0).** The desktop's request
  blocking now runs the lists' network rules, not just their
  host names: path-scoped and typed rules fire at the
  granularity the lists wrote them, scoped exceptions unblock
  exactly what they name, tracking parameters are stripped
  from addresses, the GPC signal is sent, and fingerprinting
  / cryptomining services count as their own shield
  categories. The remaining distance to the phone's blocking
  was cosmetic filtering — closed by 1.5.0, below — and the
  named NF-1 residual (scriptlets, dynamic filtering).
- **Blocking depth II (1.5.0).** The lists' cosmetic rules
  are compiled and applied in the page: ad elements are
  hidden or collapsed the way the phone hides them, on
  content added after load too, and the Shields panel counts
  the hidden elements as their own labeled figure — separate
  from blocked requests, which remain the only thing the
  shield badge counts.
- **Tab kinds:** Normal, Private (own in-memory engine context,
  wiped on close, writes nothing anywhere), and Tor.
- **Tor is real and fail-closed — and since 1.0.3 it browses
  in a second process.** A bundled Tor daemon (Tor 0.4.9.16,
  Tor Project expert bundle 16.0.1, sha256-verified at build
  time) runs locally, owned by the main window's process; READY
  requires both the daemon's bootstrap-complete signal *and* a
  live probe of its SOCKS port — the same rule as the phone.
  When a Tor tab is asked for at READY, a **second Ogre Browser
  process** (the Tor window) is launched with
  `--proxy-server=socks5://127.0.0.1:<port>` for its whole
  engine and its own user-data directory inside a per-session
  folder: cookies, cache and storage never mix with the main
  window's profile in either direction. The main window keeps
  the tab model and shows a session surface for Tor tabs; the
  Tor window holds the actual pages. Teardown is ordered
  fail-closed — the Tor window exits *before* the daemon stops,
  and the child also exits on its own if the proxy stops
  answering (three failed live probes), if the main process
  dies, or when its last Tor tab closes; its profile is wiped
  at exit by the child and again by the parent. The Tor
  window's engine has **no direct-connection route at all** —
  its only network configuration is the proxy switch, so a dead
  proxy means failed loads, never direct ones. A Tor tab
  without READY loads **nothing**. The daemon ships its GeoIP
  data, so the Tor Connections view (live control-connection
  data, never stored) can show relay countries — one honest
  plus over the phone, whose daemon ships none. **Not shipped:**
  pluggable transports / bridges (the transports are not in
  the package), and this is not the Tor Browser
  fingerprint-resistance package — the app says so.
- **Private tabs are really isolated (fixed in 1.0.3).** A
  private tab's in-memory context is created inside a CEF
  callback — the CEF UI thread, the only thread the pinned
  binding accepts context creation on. Through 1.0.2, context
  creation was attempted from the UI thread of the app and, on
  Windows, silently failed, so private tabs fell back to the
  shared (global) context and were **not** isolated there. In
  1.0.3 there is no fallback: if the isolated context cannot
  be created, the tab gets no browser and shows an isolation
  failure instead of browsing un-isolated.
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
  The stores include the tab-session file 1.3.0 restores
  from: it holds only the addresses and titles of Normal and
  Tor tabs (Private tabs are never written to it), and it is
  not kept at all while clear-on-exit is on.
  Downloads go to the XDG Downloads folder. The Tor session
  directory (`tor-session/` inside it) holds the two processes'
  sync files and the Tor window's own engine profile for one
  Tor session; it is wiped and recreated per session, and a
  stale one left by a crash is wiped at the next start.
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
(158 components, generated from the resolved graph and then
enforced). The Tor bundle enters only through a sha256 check
against the Tor Project's published sum.

```
./gradlew test           # shared pins + desktop pins (incl. the 1.1.0
                         # Favorites import / default-browser suites)
./gradlew packageDeb     # build/compose/binaries/main/deb/
./gradlew packageExe     # Windows only (see below)
```

## Start and memory (1.6.2)

- **The window comes first.** Home is drawn, then the engine
  starts; a page asked for earlier shows "Starting the browsing
  engine" and loads when it is up. Each phase is written to
  `instance.log` as a name and milliseconds, never an address.
  The Tor window starts the same way and logs to its own session
  directory, which is wiped. Background threads load and verify
  the classes Home needs ahead of the drawing thread
  (`StartupPreload.kt`).
- **The Windows package carries the Windows engine.** Through
  1.6.1 it carried the Linux one and fetched its own from GitHub
  at first run. The natives now follow the build host, the
  `verifyEnginePayload` gate opens the jar and the finished
  application image to prove it, and the download route is
  removed from the app.
- **One Chromium browser per tab** (`CreationGuard.kt`). JCEF
  repeated its create request every 100 ms until Chromium
  answered; on a busy disk that left extra hidden copies of the
  page running.
- **The filter lists stay bytes** (`HostTable.kt`,
  `FilterRules.kt`): the same rules and decisions, checked
  against the previous engine, in about a quarter of the memory.
- **On Windows** the package sets a 512 MB Java heap limit,
  smaller collector tables, and turns off Java2D's own Direct3D
  device and window copy, which draw nothing visible here.
- **Stores replace their file on Windows.** Through 1.6.1
  history, favorites, settings and the tab session kept their
  first write there and refused every later one.

- **Tabs opened together all load.** In the Tor window every tab
  but one stayed blank when several were restored, and a private
  tab could report failed isolation because of another one that
  was closed quickly or opened 15 seconds earlier.
- **Chromium's page preloading is off**, in every tab and in the
  Tor window. A page could use it to reach a listed host past the
  handlers that decide requests.

Two kinds of request do not pass those handlers. What a service
worker or shared worker asks for in a normal tab is judged where
Chromium asks who serves an address (`WorkerRequests` in
`CefHost.kt`), by the same rules, and refused there. WebSocket and
WebTransport connections are refused by Chromium itself, from rules
written into the profile out of the same lists
(`SocketShield.kt`): a small extension with two rule files and no
script that runs by itself, which no page can load or ask.

Known limit: a WebSocket still reaches a listed host from a private
tab, from the Tor window, and in a normal tab when a service worker
or shared worker opens it. The Tor window does not judge worker
requests either. Blocked worker requests are not counted for a tab.

Known limit: Chromium is not told when a tab is in the
background. JCEF's call for it does nothing on Windows and
Linux, so background pages keep running at full speed.

## 1.5.0 — Blocking depth II (Parity Release D)

The fourth and final release of the Desktop Parity Program:
the cosmetic half of the audit's item 7, completing the NF-1
decomposition's user-visible work (uBlock Origin cannot run
in the pinned JCEF binding, so its functions are reproduced
piece by piece — 1.4.0 did the network half, this release
does the in-page half):

- **Cosmetic rules, compiled from the same lists.** A new
  generator (`tools/generate_cosmetic.py`) compiles the
  bundled lists' cosmetic rules into `resources/cosmetic/`:
  47,201 compiled rows — 13,941 generic element-hiding
  selectors, 27,630 host-scoped hide selectors (uBO entity
  specs like `amazon.*` match across TLDs), 1,263 style
  rules, 4,350 procedural chains, and 17 generic rules with
  negated domains — with 1,383 `#@#` exceptions applied at
  payload assembly, so an unhide rule suppresses exactly the
  selector or chain it names, on exactly the hosts it names.
- **Applied in the page, on live content too.** The host
  injects a small engine script into every frame at load
  start, gated on the tab's per-site Shields switch (the
  same switch that gates network blocking; toggling it
  un-hides or re-applies live). The script installs the
  page's hide/style rules as a stylesheet, evaluates the
  procedural chains (`:has-text`/`:contains`, `:has`/`:not`
  chains, `:xpath`, `:upward`, `:matches-css`,
  `:matches-attr`, `:matches-path` gates, and the
  `:remove()`/`:style()`/`:remove-attr()`/`:remove-class()`
  actions), and re-runs on DOM mutations, so elements a page
  inserts after load are hidden too. The script counts the
  elements it hides and reports the total back; the Shields
  panel shows it as its own labeled row ("Page elements
  hidden (cosmetic)") — the shield badge keeps counting
  blocked requests only.
- **The residual, counted and named — not dropped.**
  Scriptlets (`##+js`, 10,428 rules) are not reproduced:
  running list-supplied JavaScript in pages is a different
  trust decision than hiding elements, and it stays part of
  the standing NF-1 residual with dynamic filtering and the
  `$redirect`/`$csp` options. Procedural chains that nest
  one operator inside another operator's argument (129) and
  chains using `:others()` or `:watch-attr` (69) are not
  compiled; the About copy names them.

**Parity close.** With this release the Desktop Parity
Program (Releases A–D) is complete: the desktop pair looks
and functions the same as the Android reference, engine
difference notwithstanding — the owner's standard. The
About panel's delta list now contains only: the find-count
line (NF-2, the program's one engine-blocked item), the
NF-1 residual line (scriptlets, dynamic filtering,
`$redirect`/`$csp`, and the unimplemented procedural
operators named above), the Tor fingerprint line (NF-3,
shared with Android), the background-media line (NF-4,
platform capability), and the credential-storage honesty
note (unrelated to parity; it stays). Everything else in
the audit's delta list was closed by Releases A–D.

## 1.4.0 — Blocking depth I (Parity Release C)

The third release of the Desktop Parity Program: the network
half of the audit's item 7, and of the NF-1 decomposition (the
course adopted under the owner's standard — uBlock Origin
cannot run in the pinned JCEF binding, so its functions are
reproduced piece by piece):

- **Scoped network rules.** A new generator
  (`tools/generate_rules.py`) compiles the bundled lists'
  path-scoped and typed `||` rules and their scoped `@@`
  exceptions into `resources/blocklist/rules.tsv` (134,170
  rules), indexed by host in a new engine (`FilterRules`) that
  decides every request in the CEF resource handler at the
  lists' own granularity: path, resource type, first/third
  party, `$domain=`, `$method=`, `$important` precedence, and
  `$badfilter` twins removed at generation. The flat domain
  list (99,790 hosts, byte-identical to 1.3.0's) remains the
  fast path underneath; a scoped exception is honored over it,
  as the lists intend.
- **Query-parameter stripping.** Main-frame addresses are
  stripped of tracking parameters before load — the built-in
  click ids (fbclid, gclid, msclkid, …), the whole utm_*
  family, and the lists' own 232 `$removeparam` directives —
  in the navigation funnel both processes share, with the
  standing loopback/.onion exemptions.
- **Global Privacy Control.** Every request carries
  `Sec-GPC: 1`, and each document gets
  `navigator.globalPrivacyControl === true` at load start —
  the same signal the phone's runtime sends.
- **Fingerprinting / cryptomining categories.** The ETP
  list-based categories are folded in as shield categories of
  their own: a reviewed set of fingerprinting-service and
  browser-mining-service hosts named by the bundled lists'
  own rules (verified at generation — a host that is not
  named by a rule, or not blocked, fails the build of the
  data files). Blocked counts stay honest: a blocked request
  counts once, under its host's category.
- **Not in this release:** cosmetic filtering (Release D),
  and the NF-1 residual — scriptlets, dynamic filtering,
  `$redirect`/`$csp` response-shaping (redirect rules are
  compiled as blocks: the request never reaches the network
  either way; CSP-injection rules are not reproduced).

## 1.3.0 — Session & Home parity (Parity Release B)

The second release of the Desktop Parity Program, closing
the audit's items 5, 4 (Home half), 8 and 10, plus the Tor
bootstrap-deadline alignment named in item 6:

- **Tab persistence (item 5).** The shared tab-session
  format (compiled here since Release A, with the desktop's
  File-based IO twin) is wired: the controller persists on
  every tab-model change through its publish choke point,
  coalesced by the serialized form, and restores at launch
  before any browser exists — merging a surviving Tor child
  write-back (a crashed run's `tor-session-live.json`) over
  the session's Tor slice before the stale session directory
  is wiped, exactly as the phone merges its handoff.
  Clear-on-exit governance is the phone's: no write, no
  restore, delete-on-toggle, delete-at-shutdown.
- **Home favorites section (item 4).** Home lists the first
  five favorites as tappable rows, suppressed on ephemeral
  (Private/Tor) homes. Import/export needed no work (at
  parity since 1.1.0, Chromium JSON besides). The favorites
  bar under the omnibox — a desktop surface the phone does
  not have — is unchanged.
- **Quick-action tiles (item 8).** Both Home surfaces carry
  the phone's tile form (icon tiles, 2×2, the M-01 press
  sink on the family ease, resolved through the desktop's
  own reduced-motion switch). The Tor home's tiles are Tor
  space's own set; there is no History tile there because
  Tor tabs write no history. The Ogre mark's living
  treatment is untouched.
- **Default-browser banner (item 10).** Home gains the
  phone's dismissible banner, decided by the phone's own
  decision object — `data/DefaultBrowser.kt` now compiles
  here from the same snapshot (its pins ride the suite) —
  driven by the desktop helper's read-back-verified status,
  with dismissal persisted in the desktop settings. The
  registration machinery itself was already complete
  (Linux xdg set + read-back verify; the honest Windows
  Settings route).
- **Tor bootstrap deadline (item 6 delta).** 120 s → 90 s,
  the phone's own deadline, so both editions give a slow
  network the same time before reporting failure.

The shared-sources snapshot anchor does **not** move in
this release (still Android 1.3.6 / bab2aae). Android
1.3.7's only shared-file delta is ChromeLogic's chrome-bar
composition (item 1, closed here in 1.2.0); nothing in it
touches items 4, 5, 8 or 10. Full desktop suite at this
release: **209/209** (the 192 of 1.2.0, the shared
default-browser pins, and the new session/Home pins —
including file-level proof that a private tab never reaches
the session file's bytes and a NORMAL+TOR restore
round-trip).

## 1.2.0 — Chrome parity (Parity Release A)

The first release of the Desktop Parity Program (owner order
2026-11-18: the desktop edition is to match Android 1.3.6
feature-for-feature — "even a different engine, still looks
and functional the same"). Release A closes the audit's
chrome items 1–3:

- **Slice 0 — the shared sources are current again.** The
  snapshot the desktop compiles from had predated the entire
  Android 1.3.x line; it is now the Android tree at 1.3.6
  (bab2aae), the shared list gains the bundled-links data and
  the tab-session format, and the shared test pins advance
  with it (the toolbar/shield/tab pins, the recommendations
  pins, the session-format pins). Favorites folders converged
  onto the store's own folder field — the desktop sidecar
  file is migrated once and retired — and the desktop's twin
  .onion gate retired in favor of the shared one.
- **Toolbar, both spaces (item 1).** The star beside the
  shield is the Favorites navigation star in both windows;
  add/remove favorite moved into the main window's menu
  (rebalanced to the phone's order, Forward included); the
  Tor window gained the star and a 3-dot menu with exactly
  the three shared destinations — Favorites in-space,
  Settings/About handed back to the main window over a new
  sequenced request on the session channel.
- **Emerald icons (item 2).** Shield + 3-dot in the estate
  emerald in both windows; the shield's face (outline at
  rest, solid when active) is the shared logic bound to the
  blocked-count badge condition.
- **Recommendation tab (item 3).** The two-tab Favorites
  surface in both spaces, the eight bundled Sentinel links
  compiled in and non-editable, opening through Tor in the
  Tor window.

The Tor window's fail-closed rules are untouched: the new
menu is never a load path (favorites load through the Tor
window's own funnel; the surface request names a main-window
panel and nothing else). New desktop pins render-check both
windows' chrome sources, so a toolbar missing in one space
fails the suite — the Android 1.3.7 lesson, applied. Full
desktop suite at this release: **192/192** (the 122 pins of
1.1.2, the advanced shared pins from the 1.3.6 snapshot, and
the new chrome-parity pins).

## 1.1.2 — Icon unification (desktop icon = phone icon)

Owner order 2026-11-18: the Windows/desktop icon must match the
phone icon. Every surface that functions as the APP ICON now
carries the Android launcher artwork (green concentric onion
rings inside a triangle outline on dark green), rendered from
its master `brand/sentinel-browser-icon-master.png` — verified
pixel-identical to the phone's shipped `ic_launcher.png` at
192×192 — by `desktop/tools/generate_icons.py`:

- Windows: `desktop/packaging/ogre-icon.ico` (16/20/24/32/48/64/
  128/256) for jpackage and the NSIS installer.
- Linux: `desktop/packaging/ogre-icon-512.png` for jpackage
  (installed as the `.deb`'s app icon / `.desktop` entry icon).
- Window/taskbar icon (main + Tor child windows) and the About
  screen's product icon load the same `ogre-icon-512.png`.

The old `packaging/ogre-logo.ico` (Ogre head) is retired. The
geometric Ogre head itself is NOT gone: it remains the in-app
living mark on the Home/Tor heroes (`OgreLogoDesktop.kt`) with
its breathing treatment, per the owner's standing spec — it
simply no longer serves as the app icon. No functional changes;
the 1.1.1 Tor fixes carry over unchanged.

## 1.1.1 — Tor fix release (audit D-01..D-06)

Fixes from the desktop Tor audit of the 1.1.0 tree
(`TOR-AUDIT-DESKTOP-1.3.1`); no feature changes, and no
fail-closed rule weakened:

- **D-01 (HIGH):** a `.onion` address typed or opened in a
  Normal/Private tab was handed to the main engine for a direct
  load, leaking the onion name to clearnet DNS. Now the load
  funnel routes `.onion` to Tor space (a Tor tab opens for it,
  immediately or the moment Tor is READY), the tab-open, popup
  and browser-ensure paths carry the same gate, and the engine
  cancels any onion navigation in the main process as a
  backstop. An onion name never reaches the main engine.
- **D-02 (HIGH):** the Tor child's WebRTC leak guard was
  best-effort — a refused preference only printed to a log and
  browsing continued. Now the preference must be applied AND
  verified (read back) before any Tor page loads: Tor browsers
  wait parked on `about:blank`, and if the verdict attempt on
  the CEF UI thread fails, the Tor session ends FAILED and
  browses nothing. (Normal/private tabs make no such claim —
  they use Chromium's standard WebRTC behavior, and the About
  panel now says exactly that.)
- **D-03:** the Tor child verifies the transport itself with a
  real SOCKS5 handshake before its engine starts; a failed
  handshake is a FAILED boot, exit 3, no engine.
- **D-04:** the whole Tor session directory is wiped when a
  session ends — the child wipes everything but the final
  status the parent still has to read (and the parent-owned
  log); the parent wipes the rest after reading it. No Tor
  URLs or titles in plaintext outlive a session.
- **D-05:** the daemon manager's stop→start race is closed
  with a start generation: a stale worker can no longer tear
  down a newer session.
- **D-06:** the SOCKS5 handshake probe has a unit pin (a bare
  TCP listener that says nothing must fail it), and the shared
  readiness copy now calls the probe what it is — a SOCKS5
  handshake, not a "TCP connect probe".

## 1.1.0 — Favorites, import/export, default browser

- **Bookmarks are now called Favorites** everywhere in the UI
  (the shared string values flow in from the Android tables;
  desktop-only overrides live in DesktopCopy). The data is
  untouched: the same shared store and the same
  `stores/bookmarks.json` file, so every existing bookmark is
  simply a favorite now — no migration. The chrome gains a
  **Favorites panel** (grouped by folder, add/remove the current
  page) and a **favorites bar** under the omnibox.
- **Import Favorites** (in the Favorites panel, file chooser)
  reads Netscape HTML exports (folder nesting via `<H3>`,
  `ADD_DATE`), Firefox JSON backups (nested `children`,
  `dateAdded`), and Chromium `Bookmarks` JSON (`roots` →
  bookmark_bar/other/synced; `date_added` is microseconds since
  1601 and is converted). Only http(s) entries import,
  duplicates by URL are skipped, folders are preserved, and the
  panel reports added/skipped counts. Folder assignments from a
  desktop import live in a desktop sidecar
  (`stores/favorite-folders.json`) so the shared store format is
  not forked. **Export** writes a Netscape HTML bookmark file
  with folders preserved.
- **Default browser:** Settings shows the real status and a
  "Set as default browser" action. Since 1.6.1 the installed app
  registers itself as a browser per user at every launch, once
  the window is up
  (`OsRegistration.kt`, no admin rights): on Windows the
  `OgreBrowserHTML` ProgId, `StartMenuInternet\Ogre Browser`
  Capabilities (http/https) and `RegisteredApplications`; on
  Linux `~/.local/share/applications/ogre-browser.desktop` with
  `Exec=... %u` and the http/https scheme handlers. On Linux the
  action runs `xdg-settings set default-web-browser
  ogre-browser.desktop` and verifies by reading the value back.
  On Windows there is no silent set — the action opens Default
  Apps on Ogre's own page and the user confirms; status is read
  from the http UserChoice ProgId.
- **One Ogre at a time:** a second launch (a link clicked in
  another app) hands its http(s) links to the running window
  over an authenticated loopback socket and exits, so two
  engines never share one profile (`SingleInstance.kt`). The
  first launch accepts hand-offs before its window exists and
  keeps them until it does; if a running Ogre does not answer
  for 30 seconds, the second launch says so and exits.
- Shared-source note: the desktop build also lists the Android
  crew's 1.1.0 shared files (`data/FavoritesImport.kt`,
  `FavoritesImportTest.kt`) in its shared source/test lists;
  until those files land in `../app`, those includes match
  nothing and the desktop parser above carries the feature.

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
  which it silently ignores. The package icon was then the Ogre
  mark (concept A ogre head) on both platforms through 1.1.1;
  since 1.1.2 it is the phone launcher icon — see the 1.1.2
  section above (`desktop/packaging/ogre-icon.ico` on Windows,
  `desktop/packaging/ogre-icon-512.png` on Linux; the window
  icon matches).
- **No visible new-tab control.** The tab strip's `+` only
  opened a menu. It is now a visible, styled button that
  creates a tab on click (the Ctrl+T action, with a "New tab"
  tooltip); long-press keeps the Normal / Private / Tor menu.

**1.0.3 — Tor moves to a second process; two latent defect
classes closed:**

- **In-process Tor was unimplementable with the pinned engine
  binding** (proven at the native level in the 2026-11-15
  first-launch proof program): the binding's context
  operations are gated to the CEF UI thread, which app code
  cannot post to, and its *dictionary* preferences — the proxy
  preference is one — fail on every OS, thread and value shape
  (`Trying to set a preference of type DICTIONARY to value of
  type NULL`, CEF 146 and 152 alike). The 1.0.2 design (an
  in-process Tor context with a proxy preference) therefore
  could never work. 1.0.3 implements the second-process design
  described above: the Tor window's engine is pinned by
  command line, needs no preferences, and gets real process
  isolation as a by-product. The main process's engine
  structurally cannot create a Tor browser at all.
- **Private tabs silently un-isolated on Windows** — fixed as
  described above (UI-thread context creation, no fallback).
- **Coroutines dispatcher keeps.** The 1.0.2 release jar's
  `kotlinx-coroutines-swing` classes were gutted by ProGuard
  (input jar 7 classes → output 0) while the services file
  naming the missing dispatcher provider survived — the same
  latent defect class that broke sibling apps on fresh Windows
  installs. The desktop ProGuard rules now carry the audited
  keeps set (the same one Mail 1.0.2 / Academy 1.0.3 shipped),
  and the packaged jar is class-audited against its input.
- **JCEF native-binding keeps.** The first on-box release
  (ProGuard) package exposed a third latent defect: ProGuard
  obfuscated a type inside the JNI signature of
  `CefBrowser_N.N_CreateBrowser`, so the native library could
  not resolve it (`UnsatisfiedLinkError`) and no browser could
  be created at all — invisible in 1.0.2 because its Linux
  package shipped the unprocessed `packageDeb` artifact and
  its Windows proof never loaded a page. The rules now keep
  the whole `org.cef.**` tree by name and never rename native
  methods; the release gate loads a real page to prove it.
