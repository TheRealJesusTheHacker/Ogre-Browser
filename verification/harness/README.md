# Blocking measurement harness

Two legs of evidence, because a shield number is only honest if
it can be checked two ways.

## Leg 1 — static list proof (runnable anywhere)

```sh
python3 verification/harness/check_lists.py
```

Downloads Mozilla's current tracking-protection lists from
Remote Settings (verifying each attachment's SHA-256 against the
hash Mozilla publishes), and searches the uBlock Origin lists
bundled in the shipped extension tree. For each probe in
`test-page.html` it prints which lists cover the domain.

**Result of the 2026-11-12 run** (recorded in PROGRAM-RECORD.md):
all four ad/tracker probes are covered by BOTH the ETP Strict
list set and uBlock's bundled lists; the control probe
(example.org) is covered by neither — the harness is valid.

## Leg 2 — on-device measurement (the runtime proof)

Static membership proves the lists; only a device proves the
engine enforces them with THIS app's settings. Protocol:

1. Serve this folder on the test network:
   `python3 -m http.server 8000` in this directory, or copy
   `test-page.html` to any local static host.
2. On the device, open Sentinel Browser, load the page.
3. Wait ~8 seconds for the table to settle. Expected verdicts
   with the shipped defaults (ETP Strict + uBlock active):
   - Analytics (Google Analytics): **Blocked**
   - Ads (DoubleClick): **Blocked**
   - Ads (Google Syndication): **Blocked**
   - Analytics (ScorecardResearch): **Blocked**
   - Control (example.org): **Loaded** — if not, the run is
     invalid (network), not a blocking result.
4. Open the Shields panel: the blocked count for the tab must be
   ≥ the number of probes the ENGINE blocked (uBlock's blocks are
   the extension's own and are not in the engine's callback
   count — the panel says exactly that).
5. Baseline leg: turn OFF "Protection on this tab" in Shields
   and reload — the ETP-covered probes should now load (uBlock
   may still block them; that difference is itself the two-layer
   evidence). Record both runs.

The Phase 1 record states plainly which legs have run: Leg 1 ran
2026-11-12 (above). Leg 2 is the first item of the device
rehearsal when the parent directs the release route.
