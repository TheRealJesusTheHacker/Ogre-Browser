#!/usr/bin/env python3
"""Sentinel Browser — blocking-list membership proof.

For every probe in test-page.html this script answers, with
evidence, "is this domain on a list the browser actually
enforces?":

LEG A — GeckoView Enhanced Tracking Protection (Strict).
Mozilla publishes the tracking-protection lists through Remote
Settings (collection: tracking-protection-lists). The lists are
shavar "digest256" chunks: an ASCII header line
(a:<chunk>:32:<bytes>) followed by concatenated SHA-256 hashes,
where each hash is of the string "<domain>/" — verified against
the live payload on 2026-11-12. This script downloads the current
lists, verifies each attachment's SHA-256 against the hash
Mozilla publishes in the collection record, and checks probe
domains (and their parent domains — the url-classifier matches a
listed domain's subdomains) for membership.

LEG B — uBlock Origin's bundled lists, in the EXACT tree the app
ships (app/src/main/assets/extensions/ublock-origin). A probe is
covered when a network rule (||domain^ …) naming the domain or a
parent domain exists in one of the default-enabled lists
(uBlock filters, EasyList, EasyPrivacy, Peter Lowe's, URLhaus).

Output is a table; PROGRAM-RECORD.md records the run's numbers.
Exit code is non-zero if the control probe is covered by any
list (the harness would be invalid) or if any attachment hash
fails to verify.
"""
import hashlib
import json
import os
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
CACHE = os.path.join(HERE, "lists-cache")
RS = "https://firefox.settings.services.mozilla.com/v1"
ATTACH = "https://firefox-settings-attachments.cdn.mozilla.net/"

ETP_LISTS = [
    "ads-track-digest256",
    "analytics-track-digest256",
    "base-track-digest256",
    "content-track-digest256",
    "base-cryptomining-track-digest256",
    "base-fingerprinting-track-digest256",
    "base-email-track-digest256",
    "content-email-track-digest256",
    "social-tracking-protection-digest256",
    "social-tracking-protection-facebook-digest256",
]

PROBES = {
    "www.google-analytics.com": "Analytics (Google Analytics)",
    "doubleclick.net": "Ads (DoubleClick)",
    "pagead2.googlesyndication.com": "Ads (Google Syndication)",
    "sb.scorecardresearch.com": "Analytics (ScorecardResearch)",
    "example.org": "CONTROL (must be on NO list)",
}


def parents(domain):
    parts = domain.split(".")
    return [".".join(parts[i:]) for i in range(len(parts) - 1)]


def fetch_etp():
    os.makedirs(CACHE, exist_ok=True)
    with urllib.request.urlopen(
        f"{RS}/buckets/main/collections/tracking-protection-lists/records",
        timeout=60,
    ) as r:
        records = json.load(r)["data"]
    payloads = {}
    for rec in records:
        att = rec.get("attachment", {})
        name = att.get("filename", "")
        if name not in ETP_LISTS or name in payloads:
            continue
        path = os.path.join(CACHE, name)
        with urllib.request.urlopen(ATTACH + att["location"], timeout=60) as r:
            data = r.read()
        digest = hashlib.sha256(data).hexdigest()
        if digest != att["hash"]:
            print(f"HASH FAILURE {name}: got {digest}, published {att['hash']}")
            sys.exit(2)
        with open(path, "wb") as f:
            f.write(data)
        nl = data.index(b"\n")
        payloads[name] = data[nl + 1:]
        print(f"ETP list {name}: {att['size']} B, sha256 verified ({digest[:16]}…)")
    missing = [n for n in ETP_LISTS if n not in payloads]
    if missing:
        print(f"WARNING: lists not fetched: {missing}")
    return payloads


def etp_member(domain, payloads):
    hits = []
    for cand in parents(domain):
        h = hashlib.sha256(f"{cand}/".encode()).digest()
        for name, payload in payloads.items():
            if h in payload:
                hits.append(f"{name.replace('-digest256','')} (as {cand})")
                break
    return hits


def ublock_lists():
    root = os.path.join(REPO, "app/src/main/assets/extensions/ublock-origin/assets")
    files = []
    for sub in ("ublock", "thirdparties"):
        d = os.path.join(root, sub)
        for dirpath, _dirs, names in os.walk(d):
            for n in names:
                if n.endswith((".txt", ".min.txt")) or n == "easylist.txt" or n.endswith(".txt"):
                    files.append(os.path.join(dirpath, n))
    return files


def ublock_member(domain, files):
    hits = []
    cands = parents(domain)
    for path in files:
        try:
            text = open(path, encoding="utf-8", errors="ignore").read()
        except OSError:
            continue
        for cand in cands:
            if f"||{cand}^" in text or f"||{cand}/" in text or f"||{cand}$" in text:
                hits.append(f"{os.path.basename(path)} (as {cand})")
                break
    return hits


def main():
    payloads = fetch_etp()
    files = ublock_lists()
    print(f"\nuBlock bundled list files searched: {len(files)}")
    print(f"\n{'probe':34s} {'ETP strict lists':44s} uBlock bundled lists")
    print("-" * 120)
    bad = False
    for domain, label in PROBES.items():
        a = etp_member(domain, payloads)
        b = ublock_member(domain, files)
        print(f"{domain:34s} {('; '.join(a) if a else '—'):44s} {'; '.join(sorted(set(b))) if b else '—'}")
        if domain == "example.org" and (a or b):
            bad = True
    print("-" * 120)
    if bad:
        print("INVALID HARNESS: the control probe is on a block list.")
        sys.exit(1)
    print("Control probe is clean; harness valid.")


if __name__ == "__main__":
    main()
