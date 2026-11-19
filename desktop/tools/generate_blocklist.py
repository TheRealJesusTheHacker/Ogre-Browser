#!/usr/bin/env python3
"""Generate the Ogre Browser Desktop domain blocklist.

Source: the filter lists BUNDLED with the Android edition's uBlock
Origin 1.76.0 tree (app/src/main/assets/extensions/ublock-origin) —
the same lists, applied on desktop as domain-level request blocking
(the desktop engine does not run uBlock; see desktop/README.md for
the exact claim). Only host-wide rules (||domain^...) are
extracted; @@ exception rules for the same hosts remove them.
Scoped rules (paths, types, $domain=, scoped exceptions) are
compiled by generate_rules.py into rules.tsv and enforced by the
desktop rule engine (Desktop 1.4.0).

Regenerate: python3 desktop/tools/generate_blocklist.py
Output:     desktop/src/main/resources/blocklist/domains.txt
"""
import os, re, sys

ROOT = os.path.join(os.path.dirname(__file__), "..", "..")
UBO = os.path.join(ROOT, "app/src/main/assets/extensions/ublock-origin/assets")
SOURCES = [
    "ublock/filters.min.txt",
    "ublock/privacy.min.txt",
    "ublock/badware.min.txt",
    "ublock/quick-fixes.min.txt",
    "ublock/unbreak.min.txt",
    "thirdparties/easylist/easylist.txt",
    "thirdparties/easylist/easyprivacy.txt",
    "thirdparties/urlhaus-filter/urlhaus-filter-online.txt",
]
HOST_OK = re.compile(r"^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

def extract(line):
    """||host<sep>... -> host, or None.

    Only HOST-WIDE rules count: the character right after the host
    must be ^, $ or end-of-line. A "/" there means the rule is
    scoped to one path (||mozilla.org/page/pixel.gif blocks a
    pixel, not mozilla.org) and extracting the host would block a
    whole domain the list never named — so path rules are skipped,
    as are wildcard hosts. An optioned host-wide rule
    (||host^$third-party) still lands here: the flat list is the
    fast path and keeps the behavior every desktop release
    through 1.3.0 shipped. Since 1.4.0 the SAME rule is also
    compiled into rules.tsv (generate_rules.py), and scoped
    exceptions there are honored over this flat list at runtime —
    the granularity is added by the rule engine, never by
    weakening this file.
    """
    if not line.startswith("||"):
        return None
    rest = line[2:]
    m = re.split(r"([\^/\$\*\|\s])", rest, maxsplit=1)
    host = m[0].strip().lower().rstrip(".")
    sep = m[1] if len(m) > 1 else ""
    if sep not in ("^", "$", ""):
        return None
    if host.startswith("*."):
        host = host[2:]
    if "*" in host or not HOST_OK.match(host):
        return None
    return host

def extract_exception(line):
    """@@||host or @@||host^, EXACTLY -> host, else None.

    Scoped exceptions (@@||host^$script,domain=x, or @@||host^*/a
    path) unblock one rule shape or path in uBlock; treating them
    as host-wide removals would punch holes the lists never
    intended (the first pass removed doubleclick.net and
    google-analytics.com entirely, and a path exception removed
    scorecardresearch.com). Only a bare exception — nothing after
    the host but an optional ^ — removes a host here.
    """
    body = line[2:] if line.startswith("||") else None
    if body is None:
        return None
    host = extract(line)
    if host is None:
        return None
    if body == host or body == host + "^":
        return host
    return None

def main():
    blocked, excepted = set(), set()
    per_source = {}
    for rel in SOURCES:
        path = os.path.join(UBO, rel)
        n0 = len(blocked)
        with open(path, encoding="utf-8", errors="replace") as f:
            for raw in f:
                line = raw.strip()
                if line.startswith("@@"):
                    h = extract_exception(line[2:])
                    if h: excepted.add(h)
                elif line.startswith("||"):
                    h = extract(line)
                    if h: blocked.add(h)
        per_source[rel] = len(blocked) - n0
    removed = blocked & excepted
    blocked -= excepted
    out = os.path.join(ROOT, "desktop/src/main/resources/blocklist/domains.txt")
    with open(out, "w", encoding="utf-8") as f:
        f.write("# Ogre Browser Desktop — domain blocklist (generated, do not edit by hand)\n")
        f.write("# Generator: desktop/tools/generate_blocklist.py\n")
        f.write("# Sources: the filter lists bundled with the Android edition's uBlock Origin 1.76.0:\n")
        for rel in SOURCES:
            f.write(f"#   {rel} (+{per_source[rel]} hosts)\n")
        f.write(f"# Exception rules (@@) removed {len(removed)} hosts. Total blocked hosts: {len(blocked)}\n")
        f.write("# Applied as domain-level request blocking (host-wide rules; scoped\n")
        f.write("# rules and exceptions are added by rules.tsv — see generate_rules.py).\n")
        for d in sorted(blocked):
            f.write(d + "\n")
    print(f"blocked={len(blocked)} exceptions_removed={len(removed)}")
    for probe in ("google-analytics.com", "doubleclick.net",
                  "pagead2.googlesyndication.com", "sb.scorecardresearch.com"):
        print(f"  probe IN  {probe}: {probe in blocked}")
    for probe in ("example.org", "mozilla.org", "duckduckgo.com", "wikipedia.org"):
        print(f"  probe OUT {probe}: {probe not in blocked}")

if __name__ == "__main__":
    sys.exit(main())
