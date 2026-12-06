# Security — Ogre Browser

This is the short form of Ogre Browser's security posture,
current as of Android 1.3.9 / Desktop 1.5.0. The full evidence
record (dependency/hash table, permission justifications,
network posture, backup exclusions, no-WebView proof, telemetry
proof) is kept in Sentinel Safeguard's private program record.

- Engine: GeckoView, consumed **unmodified** as the published
  AAR (MPL-2.0). No WebView anywhere in the tree.
- Permissions declared in the app manifest: `INTERNET`,
  `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC` and `POST_NOTIFICATIONS` — the
  last three exist solely for the Tor foreground service that
  keeps Tor alive while Tor tabs are open. The merged APK
  additionally carries `WAKE_LOCK` and `MODIFY_AUDIO_SETTINGS`
  from the unmodified GeckoView AAR's own manifest (both
  normal-protection-level) and androidx's signature-level
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. Nothing else.
  Pages' device-permission requests (camera, microphone,
  location, notifications) are denied by the permission delegate;
  the app holds no such permission to grant.
- Exported surface: only `MainActivity` (launcher + VIEW for
  http/https links, which are scheme-checked in code).
  `TorActivity` (separate `:tor` process), `TorKeeperService`
  and the Tor library's `TorService` are all `exported=false`
  in the merged manifest.
- Tor fail-closed: the main process never creates a Tor session
  and never sets proxy prefs; the `:tor` process's runtime is
  handed out only after its full proxy-pref batch succeeds, and
  TorActivity independently probes the SOCKS port before use and
  while open. Loss of Tor closes Tor sessions rather than loading
  anything unproxied. The app's proxy object refuses non-loopback
  hosts by construction.
- Network: the app's own stack forbids cleartext
  (`network_security_config.xml`, `usesCleartextTraffic=false`);
  web traffic rides the engine's HTTPS-Only Mode — HTTP addresses
  are upgraded, and what cannot be upgraded fails closed. A page
  that nonetheless arrives over plain HTTP shows the warning
  indicator; it is never dressed up as secure. The Tor runtime
  additionally disables DNS-over-HTTPS (`network.trr.mode=5`) so
  DNS cannot bypass the SOCKS proxy.
- Data: tabs/history/bookmarks/downloads/settings live in
  app-private storage; Android backup and device transfer exclude
  every domain. Private tabs store nothing persistently by
  construction (tab model + store-side gates, unit-pinned) — the
  one stated exception is a deliberately downloaded file, saved
  to Downloads and listed there. Clear Browsing Data reaches
  every context: open private tabs are closed (wiping their
  contexts), Tor tabs and Tor files are removed, and the Tor
  engine context is wiped immediately if Tor space is open or
  before the first load the next time Tor starts.
- Telemetry: none. No analytics/ads SDK in the graph (audited per
  release); no telemetry or crash delegate is supplied to the
  engine; the Application class initializes nothing.
- Third-party code shipped: uBlock Origin 1.76.0 — its code
  byte-identical to upstream (file manifest in
  `third-party/ublock-origin/`), GPL-3.0, its license carried
  in-repo and inside the extension tree itself; Guardian Project
  tor-android (BSD-3-Clause family) as the Tor transport.
- uBlock Origin filter lists — PINNED, no runtime updates
  (estate audit D-03, 2026-12-01, Android 1.3.8): upstream uBO
  refreshes its filter lists, its differential patches, and the
  asset registry that names the list sources from third-party
  CDNs at runtime. Those lists decide what the browser blocks, so
  an unpinned list channel would make the blocking claims in this
  file only as strong as GitHub raw / jsDelivr / GitHub Pages.
  The bundled registry
  (`app/src/main/assets/extensions/ublock-origin/assets/assets.json`)
  is therefore frozen to the snapshots shipped in the app: only
  the 12 assets with bundled copies remain, every remote
  `contentURL`/`cdnURLs`, `patchURLs` prefix, and `updateAfter`
  timer is stripped, and registry entries without a bundled copy
  (all off-by-default) are removed so they cannot be fetched
  either. Lists change only when the app itself is updated. The
  registry is the one deliberate deviation from upstream's file
  set; its shipped-manifest hash is updated to match, and the
  remaining remote strings in it are human-clicked support /
  instruction links in the extension dashboard — never fetched
  by any code path.
- Update check (Android 1.3.8, owner UPDATE STANDARD
  2026-12-01): Settings and About check Sentinel's own versions
  feed (`https://sentinelsafeguard.net/api/versions.json`) and
  recommend a newer build with a button to the products page;
  the app never downloads or installs an update itself. The
  privacy shape is deliberate: there is NO launch beacon — the
  check runs when Settings or About is opened (once per
  process) or when the user taps "Check now"; the request is a
  plain HTTPS GET to Sentinel's own domain from the app process,
  never through Tor, never through the browsing engine, and
  carries no identifier beyond the request itself; Tor space
  never runs it. Comparison is by versionCode only, and a feed
  entry naming a different package under Ogre's slug is ignored.
