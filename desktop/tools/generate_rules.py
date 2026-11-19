#!/usr/bin/env python3
"""Generate the Ogre Browser Desktop scoped-rule files (Desktop 1.4.0).

Companion to generate_blocklist.py. That generator extracts the
PURE host-wide rules into domains.txt; this one compiles everything
else the bundled lists express at network level into three files
the desktop rule engine (engine/FilterRules.kt) enforces at
request time, at the same granularity the lists wrote:

  rules.tsv        path-scoped and typed || rules + scoped @@
                   exceptions, indexed by host. Columns:
                   kind(B|E) host regex types party domains flags
                   (types/domains are comma/pipe lists, "-" = any;
                   flags: i=important, m=match-case,
                   method=<verb> when a $method= constraint held)
  categories.tsv   host -> shield category (2=fingerprinting,
                   3=cryptomining) for the reviewed service hosts
                   below — the ETP list categories, derived from
                   the bundled lists' own rules (see CATEGORIES).
  removeparams.tsv $removeparam directives from the lists:
                   scope(host or *) then either a parameter name
                   or a /regex/ matched against "name=value".

Sources: the SAME bundled uBlock Origin 1.76.0 lists as
generate_blocklist.py. Deliberately NOT compiled (the parity
audit's NF-1 residual — named in the app's About copy, not
silently dropped): cosmetic ## rules (Release D), scriptlets,
$csp / $permissions / $header / $urlskip rules (response-shaping,
not request blocking), generic (non-||) patterns, wildcard-host
rules, and $webrtc-only rules. $redirect rules ARE compiled as
blocking rules: uBlock serves a local neutered resource so the
request never reaches the network; cancelling the request
reproduces exactly that network effect.

$badfilter rules remove their twin block rule here, as in uBlock.

Regenerate: python3 desktop/tools/generate_blocklist.py
            python3 desktop/tools/generate_rules.py
Outputs:    desktop/src/main/resources/blocklist/{rules,
            categories,removeparams}.tsv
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
OUTDIR = os.path.join(ROOT, "desktop/src/main/resources/blocklist")
HOST_OK = re.compile(r"^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

# Filter type option -> engine type name (FilterRules.ReqType).
TYPES = {
    "script": "SCRIPT", "image": "IMAGE", "stylesheet": "STYLESHEET",
    "css": "STYLESHEET", "font": "FONT", "media": "MEDIA",
    "xmlhttprequest": "XHR", "xhr": "XHR", "subdocument": "SUBDOCUMENT",
    "frame": "SUBDOCUMENT", "sub_frame": "SUBDOCUMENT",
    "document": "DOCUMENT", "doc": "DOCUMENT", "object": "OBJECT",
    "ping": "PING", "beacon": "PING", "websocket": "WEBSOCKET",
    "other": "OTHER", "object-subrequest": "OBJECT",
}
# Options whose presence makes a rule response-shaping rather than
# request-blocking (NF-1 residual): the rule is dropped, counted.
DROP_OPTIONS = {"csp", "permissions", "header", "urlskip", "denyallow", "to"}
# Options consumed silently (the block itself is the reproduction).
STRIP_OPTIONS = {"redirect", "redirect-rule", "empty", "mp4", "media"}

# Reviewed category hosts (ETP's list-based fingerprinting /
# cryptomining components). Each host below is a fingerprinting-
# or browser-mining SERVICE named by || rules in the bundled
# lists — not a keyword match (coinbase.com is an exchange, not a
# miner; it is deliberately absent). The generator VERIFIES every
# host: it must appear as a || rule host in the sources and must
# land in the blocked set, or generation fails loudly.
CATEGORIES = {
    # Fingerprinting services (FingerprintJS / Fingerprint.com
    # and peers).
    "fingerprint.com": 2, "c.fingerprint.com": 2,
    "dashboard.fingerprint.com": 2, "fpc.fingerprint.com": 2,
    "fingerprintjs.com": 2, "fpcdn.io": 2, "fpjs.io": 2,
    "fpjscdn.net": 2, "openfpcdn.io": 2, "ufpcdn.com": 2,
    "ipfingerprint.com": 2, "app.deviceidfinder.com": 2,
    # Browser-mining services.
    "authedwebmine.cz": 3, "browsermine.com": 3, "coinimp.com": 3,
    "coinimp.net": 3, "coinpot.co": 3, "crypto-webminer.com": 3,
    "jscoinminer.com": 3, "jsecoin.com": 3, "lightminer.co": 3,
    "minero.cc": 3, "monerominer.rocks": 3, "nfwebminer.com": 3,
    "webmine.cz": 3, "webminepool.com": 3, "webminerpool.com": 3,
    "coinnebula.com": 3, "brominer.com": 3,
}

stats = {k: 0 for k in (
    "block", "exception", "pure_hostwide", "bare_exception",
    "badfilter_removed", "dropped_residual", "dropped_webrtc_only",
    "dropped_wildcard", "dropped_generic", "removeparam",
)}


def split_options(body):
    """Split 'pattern$options' at the first '$' whose tail parses
    as an option list; return (pattern, options-string or '')."""
    i = body.find("$")
    while i >= 0:
        tail = body[i + 1:]
        if tail and all(
            re.match(r"^~?[a-z0-9_-]+(=.*)?$", tok) for tok in tail.split(",")
        ):
            return body[:i], tail
        i = body.find("$", i + 1)
    return body, ""


def parse_options(optstr):
    """-> (types:set|None, negtypes:set, party:str, domains:str,
    flags:set, method:str|None, removeparam:str|None) or None to
    drop the rule (residual option present)."""
    types, negtypes = set(), set()
    party, domains, method, removeparam = "", "", None, None
    flags = set()
    if not optstr:
        return types, negtypes, party, domains, flags, method, removeparam
    for tok in optstr.split(","):
        neg = tok.startswith("~")
        t = tok[1:] if neg else tok
        if "=" in t:
            key, val = t.split("=", 1)
            if key == "domain":
                domains = val
            elif key == "method":
                if not neg:
                    method = val.split("|")[0].lower()
            elif key == "removeparam":
                removeparam = val
            elif key in DROP_OPTIONS:
                return None
            # redirect= / csp handled above / misc key=value: strip.
            continue
        if t in TYPES:
            (negtypes if neg else types).add(TYPES[t])
        elif t in ("1p", "first-party"):
            party = "3p" if neg else "1p"
        elif t in ("3p", "third-party"):
            party = "1p" if neg else "3p"
        elif t == "important":
            flags.add("i")
        elif t == "match-case":
            flags.add("m")
        elif t == "badfilter":
            flags.add("badfilter")
        elif t in STRIP_OPTIONS or t in DROP_OPTIONS:
            if t in DROP_OPTIONS:
                return None
        elif t == "webrtc":
            flags.add("webrtc-only")
        # Unknown bare tokens (e.g. 'all', 'popunder'): the block
        # stands without the nuance — keep the rule.
    return types, negtypes, party, domains, flags, method, removeparam


def to_regex(pattern):
    """ABP pattern remainder -> regex source. '^' is the separator
    class, '*' any run, a trailing '|' anchors the end."""
    out = []
    for i, ch in enumerate(pattern):
        if ch == "*":
            out.append(".*")
        elif ch == "^":
            out.append(r"(?:[^a-zA-Z0-9_\-.%]|$)")
        elif ch == "|" and i == len(pattern) - 1:
            out.append("$")
        elif ch == "|":
            out.append(r"\|")
        else:
            out.append(re.escape(ch))
    return "".join(out)


def compile_rule(line, exception):
    """One || line -> output row tuple, or None (counted)."""
    body = line[2:]
    m = re.split(r"([\^/\$\*\|\s])", body, maxsplit=1)
    host = m[0].strip().lower().rstrip(".")
    if "*" in host or not HOST_OK.match(host):
        stats["dropped_wildcard"] += 1
        return None
    pattern, optstr = split_options(body[len(m[0]):])
    parsed = parse_options(optstr)
    if parsed is None:
        stats["dropped_residual"] += 1
        return None
    types, negtypes, party, domains, flags, method, removeparam = parsed
    if removeparam is not None:
        return ("RP", host, removeparam)
    if "webrtc-only" in flags and not types:
        stats["dropped_webrtc_only"] += 1
        return None
    if types and negtypes:
        types -= negtypes
    elif negtypes and not types:
        types = set(TYPES.values()) - negtypes
    if pattern in ("", "^") and not optstr:
        # Pure host-wide: domains.txt territory (block) or a bare
        # exception already applied there.
        stats["bare_exception" if exception else "pure_hostwide"] += 1
        return None
    match_case = "m" in flags
    regex = to_regex(pattern if match_case else pattern.lower())
    if method:
        flags.add("method=" + method)
    key = (host, regex, ",".join(sorted(types)), party, domains,
           "i" in flags, exception)
    return ("RULE", key, "E" if exception else "B", host, regex,
            ",".join(sorted(types)) or "-", party or "-",
            domains or "-", ",".join(sorted(flags - {"badfilter"})) or "-",
            "badfilter" in flags)


def main():
    rules, badfilter_keys, removeparams = [], set(), []
    seen_hosts = set()
    for rel in SOURCES:
        path = os.path.join(UBO, rel)
        with open(path, encoding="utf-8", errors="replace") as f:
            for raw in f:
                line = raw.strip()
                if not line or line.startswith("!") or line.startswith("["):
                    continue
                if "##" in line or "#@#" in line or "#?#" in line:
                    continue  # cosmetic: Release D / NF-1 residual
                exception = line.startswith("@@")
                body = line[2:] if exception else line
                if body.startswith("||"):
                    hm = re.split(r"([\^/\$\*\|\s])", body[2:], maxsplit=1)
                    seen_hosts.add(hm[0].strip().lower().rstrip("."))
                    r = compile_rule(body, exception)
                    if r is None:
                        continue
                    if r[0] == "RP":
                        removeparams.append((r[1], r[2]))
                        stats["removeparam"] += 1
                    elif r[-1]:  # badfilter: remove the twin later
                        badfilter_keys.add(r[1])
                    else:
                        rules.append(r)
                        stats["exception" if exception else "block"] += 1
                elif "$removeparam=" in body or body.startswith("*$"):
                    # Generic removeparam (e.g. *$removeparam=utm_x).
                    _, optstr = split_options(body)
                    parsed = parse_options(optstr)
                    if parsed and parsed[6] is not None:
                        removeparams.append(("*", parsed[6]))
                        stats["removeparam"] += 1
                    else:
                        stats["dropped_generic"] += 1
                else:
                    stats["dropped_generic"] += 1
    kept = []
    seen_rows = set()
    for r in rules:
        if r[1] in badfilter_keys and r[2] == "B":
            stats["badfilter_removed"] += 1
            continue
        rowkey = (r[2], r[3], r[4], r[5], r[6], r[7], r[8])
        if rowkey in seen_rows:
            continue
        seen_rows.add(rowkey)
        kept.append(r)
    kept.sort(key=lambda r: (r[3], r[2], r[4]))

    # Category verification: named in the lists AND blocked.
    domains_path = os.path.join(OUTDIR, "domains.txt")
    blocked_hosts = set()
    with open(domains_path, encoding="utf-8") as f:
        for ln in f:
            s = ln.strip()
            if s and not s.startswith("#"):
                blocked_hosts.add(s)
    rule_hosts = {r[3] for r in kept if r[2] == "B"}
    for host, cat in CATEGORIES.items():
        if host not in seen_hosts:
            print(f"FATAL: category host {host} not named by any || rule")
            return 1
        if host not in blocked_hosts and host not in rule_hosts:
            print(f"FATAL: category host {host} is not blocked")
            return 1

    with open(os.path.join(OUTDIR, "rules.tsv"), "w", encoding="utf-8") as f:
        f.write("# Ogre Browser Desktop — scoped network rules (generated, do not edit by hand)\n")
        f.write("# Generator: desktop/tools/generate_rules.py — sources: the filter lists bundled\n")
        f.write("# with the Android edition's uBlock Origin 1.76.0 (same set as domains.txt).\n")
        f.write("# Columns: kind(B|E) host regex types party domains flags\n")
        for r in kept:
            f.write("\t".join((r[2], r[3], r[4], r[5], r[6], r[7], r[8])) + "\n")
    with open(os.path.join(OUTDIR, "categories.tsv"), "w", encoding="utf-8") as f:
        f.write("# Ogre Browser Desktop — shield categories (generated; see generate_rules.py)\n")
        f.write("# host<TAB>category  (2=fingerprinting, 3=cryptomining)\n")
        for host in sorted(CATEGORIES):
            f.write(f"{host}\t{CATEGORIES[host]}\n")
    with open(os.path.join(OUTDIR, "removeparams.tsv"), "w", encoding="utf-8") as f:
        f.write("# Ogre Browser Desktop — $removeparam directives from the bundled lists\n")
        f.write("# scope(host or *)<TAB>parameter name or /regex/\n")
        for scope, val in sorted(set(removeparams)):
            f.write(f"{scope}\t{val}\n")
    print("stats:", dict(stats))
    print(f"rules_kept={len(kept)} removeparams={len(set(removeparams))} "
          f"categories={len(CATEGORIES)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
