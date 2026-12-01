# Ogre Browser

A privacy-first Android browser from Sentinel Safeguard — a sold
security product, built to the owner's standing criterion:
*feature rich, premium and polished, while security. We sell
security.*

- **Engine:** GeckoView 160 (Mozilla, MPL-2.0) — the engine family
  Tor Browser is built on. Android WebView is not used anywhere:
  it has no real tracking protection and no Tor path.
- **Tracking & ad blocking, two real layers:** Enhanced Tracking
  Protection on STRICT at the engine level, plus uBlock Origin
  1.76.0 shipped as a built-in WebExtension — its code
  **unmodified**, its filter-list registry pinned to the list
  snapshots bundled in the app (no runtime list, patch, or
  registry updates; lists change only with app updates —
  see SECURITY.md)
  (GPL-3.0 — see `third-party/ublock-origin/`). The Shields panel
  counts come only from the engine's own blocking callbacks; the
  extension's load state is reported as the engine reports it,
  never assumed. Its options dashboard is reachable from the
  Shields panel when the engine exposes it.
- **Tabs with real isolation:** Normal, Private and Tor tab kinds
  on separate engine storage contexts. Private tabs write nothing —
  no history, no bookmarks, storage wiped on close — enforced in
  the tab model, the engine host, and again inside the data
  stores. (One stated exception: a file you deliberately download
  is saved to the device Downloads folder and listed in Downloads,
  whatever kind of tab it came from.)
- **Tor tabs, shipped:** Tor tabs live in a separate `:tor`
  process whose Gecko runtime is pinned to the on-device Tor
  SOCKS proxy (Guardian Project tor-android) before any session
  exists, and they fail closed — a Tor tab never loads without
  Tor. Tor tab addresses persist in the tab tray by design; Tor
  tabs never write history or bookmarks, and their engine context
  is wiped when the last Tor tab closes or when browsing data is
  cleared.
- **Everyday completeness:** HTTP basic-auth prompts (credentials
  are never saved), video fullscreen, find-in-page, desktop-mode
  toggle, downloads with honest progress, bookmarks, history.
- **Privacy defaults that are engine settings, not promises:**
  HTTPS-Only Mode, Total Cookie Protection, Global Privacy
  Control, fingerprinting protection, query-parameter stripping.
  Telemetry: none — no analytics or crash-reporting SDK exists in
  the dependency graph, and no telemetry delegate is supplied to
  the engine.
- **Emerald Depth** family design (near-black + emerald, zero
  purple), EN/ES chrome parity, ≥48dp targets.

Version **1.0.0** was the completed product, released as
Sentinel Browser. **Renamed at 1.2.0 (2026-11-13, owner order):
the browser is now OGRE BROWSER** — new package
`net.sentinelsafeguard.ogrebrowser` (a fresh install; it does
not upgrade the old package in place), same custody signer,
same engine, same Tor. Releases 1.0.0–1.1.1 shipped under the
Sentinel Browser name and stay in the record under it. The
full design record, architecture, feature ledger,
dependency/hash table and security evidence live in
`../PROGRAM-RECORD.md`; measurement harnesses live in
`verification/`.
