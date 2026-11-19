#!/usr/bin/env python3
"""Generate the Ogre Browser Desktop cosmetic-rule files (Desktop 1.5.0).

Companion to generate_blocklist.py / generate_rules.py. Those two
compile the bundled lists' NETWORK rules; this one compiles their
COSMETIC rules — the element-hiding half of uBlock Origin's work —
into data files the desktop cosmetic engine (engine/CosmeticRules.kt)
applies in-page at load time (Parity Release D, the cosmetic half of
the parity audit's NF-1 decomposition):

  hide-generic.txt    generic ## hide selectors, one per line —
                      injected as `selector{display:none!important}`
                      rules on every protected page.
  hide-specific.tsv   host<TAB>selector — ## rules scoped to a host
                      (the host may be an entity spec, `name.*`).
  style-generic.tsv   selector<TAB>declarations — rules whose only
                      action is a trailing :style(...) or a #$# rule,
                      compiled to plain CSS.
  style-specific.tsv  host<TAB>selector<TAB>declarations.
  generic-negated.tsv negations<TAB>kind(H|S|P)<TAB>a<TAB>b — generic
                      rules whose domain list is ALL negations: they
                      apply everywhere EXCEPT the named hosts.
  procedural.tsv      scope<TAB>negations<TAB>chain-json — rules whose
                      argument is a procedural chain the page-side
                      engine evaluates (see JS_OPS). scope is "*" for
                      generic rules or a host spec.
  exceptions.tsv      scope<TAB>negations<TAB>kind(H|S|P)<TAB>value —
                      #@# exceptions: suppresses the hide selector /
                      style selector / procedural chain whose text
                      matches, on the hosts the scope covers.

Sources: the SAME bundled uBlock Origin 1.76.0 lists as the other
generators. Deliberately NOT compiled (the NF-1 residual — counted
below and named in the app's About copy, never silently dropped):

  - scriptlets (##+js(...)) and their exceptions — 10k+ rules whose
    semantics are arbitrary JavaScript injection; not reproduced.
  - procedural chains using operators the in-page engine does not
    implement: :watch-attr, :min-text-length, :if / :if-not,
    :others(), and chains nesting a procedural operator inside
    another operator's argument.
  - selectors that are not safe standalone CSS (unbalanced or
    brace-bearing) — Chromium would drop them; counting them here
    keeps the compiled set exactly what the engine applies.

Procedural support matrix (in-page engine, CosmeticRules.kt):
  :has-text(x) / :contains(x)  element text matches (regex or text)
  :has(sel) / :not(sel)        descendant / self selector tests
  :xpath(expr)                 XPath step from the current set
  :upward(n) / :upward(sel)    ancestor step
  :matches-css(p: v)           computed-style test (+ -before/-after)
  :matches-attr(n = v)         attribute name/value test
  :matches-path(re)            page-URL gate for the whole rule
  :remove()                    action: remove the element
  :style(decls)                action: apply CSS declarations
  :remove-attr(n) / :remove-class(n)
                               actions: strip an attribute / class
Everything else in a chain classifies the rule as residual.

Regenerate: python3 desktop/tools/generate_blocklist.py
            python3 desktop/tools/generate_rules.py
            python3 desktop/tools/generate_cosmetic.py
Outputs:    desktop/src/main/resources/cosmetic/{hide-generic.txt,
            hide-specific.tsv, style-generic.tsv, style-specific.tsv,
            generic-negated.tsv, procedural.tsv, exceptions.tsv}
"""
import json, os, re, sys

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
OUTDIR = os.path.join(ROOT, "desktop/src/main/resources/cosmetic")

# Longest-first so #@?# wins over #@# at the same position.
MARKERS = ["#@?#", "#?#", "#@$#", "#$#", "#@#^", "#@#", "##^", "##"]

# Operators that SPLIT a cosmetic argument into base + chain, and
# that the in-page engine implements.
JS_OPS = {
    "has-text", "contains", "xpath", "upward",
    "matches-css", "matches-css-before", "matches-css-after",
    "matches-attr", "matches-path",
}
# Action operators: also split points; at most one, and it must be
# the chain's last operator. remove-attr / remove-class are plain
# DOM operations the in-page engine performs exactly.
ACTION_OPS = {"remove", "style", "remove-attr", "remove-class"}
# Native CSS pseudo-classes allowed inside a chain's operator
# region (evaluated by the engine via matches/querySelector).
NATIVE_CHAIN_OPS = {"has", "not", "is", "where", "matches"}
# Operators that classify a chain as residual when they appear
# anywhere in it (named in stats).
RESIDUAL_OPS = {
    "watch-attr", "min-text-length", "if", "if-not", "shadowd",
    "others", "add-class", "set-attr", "set-constant", "href",
    "real-css",
}
ALL_OPS = JS_OPS | ACTION_OPS | NATIVE_CHAIN_OPS | RESIDUAL_OPS
# Tokens whose presence NESTED inside a base selector or an op
# argument makes the rule unreproducible (native :has/:not/:is are
# fine anywhere — Chromium and querySelector evaluate them).
NONNATIVE_OPS = JS_OPS | ACTION_OPS | RESIDUAL_OPS

stats = {k: 0 for k in (
    "lines_cosmetic", "scriptlet", "scriptlet_exception",
    "hide_generic", "hide_specific", "hide_generic_negated",
    "style_generic", "style_specific", "style_generic_negated",
    "procedural", "procedural_generic", "procedural_generic_negated",
    "exception_hide", "exception_style", "exception_procedural",
    "residual_op", "residual_nested", "residual_invalid_selector",
    "residual_multi_action", "residual_bad_chain", "residual_style_rule",
)}
residual_op_names = {}


def find_marker(line):
    """First cosmetic marker in the line -> (index, marker) or None."""
    for i in range(len(line) - 1):
        if line[i] != "#":
            continue
        for m in MARKERS:
            if line.startswith(m, i):
                return i, m
    return None


def _walk(s, i, want_split):
    """Shared scanner. With want_split=True, returns the index of
    the first top-level `:op(` whose op is a procedural/action/
    residual operator at or after i (paren depth measured from i),
    or -1. Backslash escapes the next character everywhere (CSS
    escapes and regex escapes alike); quotes and regex literals
    are tracked so their contents never count."""
    depth = 0
    quote = None
    regex = False
    charclass = False
    prev_significant = ""
    while i < len(s):
        c = s[i]
        if c == "\\":
            i += 2
            continue
        if quote:
            if c == quote:
                quote = None
            i += 1
            continue
        if regex:
            if c == "[":
                charclass = True
            elif c == "]":
                charclass = False
            elif c == "/" and not charclass:
                regex = False
            i += 1
            continue
        if c in "\"'":
            quote = c
        elif c == "/" and prev_significant in ("", "(", ",", "=", ":", "!"):
            regex = True
            charclass = False
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
        elif c == ":" and depth == 0 and want_split:
            m = re.match(r":([a-z][a-z0-9-]*)\(", s[i:])
            if m and m.group(1) in NONNATIVE_OPS:
                return i
        if not c.isspace():
            prev_significant = c
        i += 1
    return -1


def scan_split(s):
    """Index of the first top-level procedural `:op(` — where the
    base selector ends and the chain begins — or -1."""
    return _walk(s, 0, True)


def scan_op_at(s, i):
    """Parse `:name(args)` at position i -> (name, arg, next_index)
    or None. The argument is scanned with balanced parens, quote,
    regex and backslash awareness."""
    m = re.match(r":([a-z][a-z0-9-]*)\(", s[i:])
    if not m:
        return None
    name = m.group(1)
    j = i + m.end()
    start = j
    depth = 1
    quote = None
    regex = False
    charclass = False
    prev_significant = "("
    while j < len(s) and depth > 0:
        c = s[j]
        if c == "\\":
            j += 2
            continue
        if quote:
            if c == quote:
                quote = None
            j += 1
            continue
        if regex:
            if c == "[":
                charclass = True
            elif c == "]":
                charclass = False
            elif c == "/" and not charclass:
                regex = False
            j += 1
            continue
        if c in "\"'":
            quote = c
        elif c == "/" and prev_significant in ("(", ",", "=", ":", "!"):
            regex = True
            charclass = False
        elif c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return name, s[start:j], j + 1
        if not c.isspace():
            prev_significant = c
        j += 1
    return None


def tokenize_chain(arg):
    """Split a chain argument into items: ("sel", text) and
    ("op", name, arg) in source order. The first item is always a
    "sel" (possibly empty). Returns None when the shape is not a
    clean alternation."""
    split = scan_split(arg)
    if split < 0:
        return None
    items = [("sel", arg[:split])]
    rest = arg[split:]
    while rest:
        if rest.startswith(":"):
            parsed = scan_op_at(rest, 0)
            if parsed is None:
                return None
            name, oparg, nxt = parsed
            items.append(("op", name, oparg))
            rest = rest[nxt:]
        elif rest[0].isspace() or rest[0] in ">+~":
            nxt_split = _walk(rest, 0, True)
            seg = rest if nxt_split < 0 else rest[:nxt_split]
            items.append(("sel", seg))
            rest = "" if nxt_split < 0 else rest[nxt_split:]
        else:
            return None
    return items


def contains_op_token(text):
    """A NON-NATIVE procedural token anywhere in text (used to
    detect nesting inside a base selector or an op arg)."""
    for m in re.finditer(r":([a-z][a-z0-9-]*)\(", text):
        if m.group(1) in NONNATIVE_OPS:
            return m.group(1)
    return None


def selector_safe(sel):
    """A selector we dare put in a stylesheet or a query: non-empty,
    no braces OUTSIDE quoted strings (a brace inside an attribute
    value is legal CSS and inert in a sheet), no newlines, balanced
    (), [] and quotes."""
    if not sel or "\n" in sel:
        return False
    depth_p = depth_b = 0
    quote = None
    i = 0
    while i < len(sel):
        c = sel[i]
        if c == "\\":
            i += 2
            continue
        if quote:
            if c == quote:
                quote = None
        elif c in "\"'":
            quote = c
        elif c in "{}":
            return False
        elif c == "(":
            depth_p += 1
        elif c == ")":
            depth_p -= 1
            if depth_p < 0:
                return False
        elif c == "[":
            depth_b += 1
        elif c == "]":
            depth_b -= 1
            if depth_b < 0:
                return False
        i += 1
    return depth_p == 0 and depth_b == 0 and quote is None


def split_brace_rule(arg):
    """A `##` argument carrying a raw CSS block — `selector { decls }`
    with nothing after the closing brace — is a style rule some
    lists write with the hide marker. -> (selector, decls) or None."""
    start = None
    quote = None
    i = 0
    while i < len(arg):
        c = arg[i]
        if c == "\\":
            i += 2
            continue
        if quote:
            if c == quote:
                quote = None
        elif c in "\"'":
            quote = c
        elif c == "{":
            start = i
            break
        i += 1
    if start is None:
        return None
    m = re.match(r"^(.*)\}\s*$", arg[start + 1:], re.DOTALL)
    if not m or "{" in m.group(1) or "}" in m.group(1):
        return None
    sel, decls = arg[:start].strip(), m.group(1).strip()
    if not sel or not decls:
        return None
    return sel, decls


def classify_arg(arg):
    """Classify one cosmetic argument.
    -> ("hide", selector)
       ("style", selector, declarations)
       ("procedural", chain-dict)
       ("residual", reason)  reason in residual_* stat keys

    Chain-dict (v2): {"steps":[{"c":combinator,"sel":selector,
    "ops":[[name,arg],...]}, ...], "a":action, "s":action-arg?,
    "g":[matches-path gate regexes]?}. The first step's combinator
    is "root"; later steps carry "desc"/"child"/"next"/"siblings".
    """
    brace = split_brace_rule(arg)
    if brace is not None:
        sel, decls = brace
        if contains_op_token(sel):
            return ("residual", "residual_nested")
        if not selector_safe(sel):
            return ("residual", "residual_invalid_selector")
        return ("style", sel, decls)

    items = tokenize_chain(arg)
    if items is None:
        # No procedural split point: a plain CSS selector — unless
        # a procedural token is nested inside it (e.g. within
        # :has(...)), which neither the sheet nor the chain
        # grammar reproduces.
        base = arg.strip()
        if contains_op_token(base):
            return ("residual", "residual_nested")
        if not selector_safe(base):
            return ("residual", "residual_invalid_selector")
        return ("hide", base)

    # Validate operators and nesting before building steps.
    for item in items:
        if item[0] == "op":
            name, oparg = item[1], item[2]
            if name in RESIDUAL_OPS:
                residual_op_names[name] = residual_op_names.get(name, 0) + 1
                return ("residual", "residual_op")
            if name not in JS_OPS | ACTION_OPS | NATIVE_CHAIN_OPS | {"matches-path"}:
                residual_op_names["unknown:" + name] = \
                    residual_op_names.get("unknown:" + name, 0) + 1
                return ("residual", "residual_op")
            if contains_op_token(oparg):
                return ("residual", "residual_nested")
        else:
            if contains_op_token(item[1]):
                return ("residual", "residual_nested")

    gates = []
    action = "hide"
    action_arg = None
    steps = []
    cur = None  # current step dict under construction

    def flush():
        nonlocal cur
        if cur is not None:
            steps.append(cur)
            cur = None

    for pos, item in enumerate(items):
        if item[0] == "sel":
            raw = item[1]
            text = raw.strip()
            if pos == 0:
                if text and text[-1] in ">+~":
                    # `div > :has-text(x)` — the operator applies
                    # to the elements the combinator reaches.
                    comb = {">": "child", "+": "next",
                            "~": "siblings"}[text[-1]]
                    steps.append({"c": "root",
                                  "sel": text[:-1].strip(), "ops": []})
                    cur = {"c": comb, "sel": "", "ops": []}
                else:
                    cur = {"c": "root", "sel": text, "ops": []}
                    if raw != raw.rstrip() and text:
                        # `div :has-text(x)` — a trailing space
                        # before the first operator is a descendant
                        # step in the lists' grammar.
                        steps.append(cur)
                        cur = {"c": "desc", "sel": "", "ops": []}
                continue
            if not text:
                continue  # spacing between operators
            if action != "hide":
                return ("residual", "residual_multi_action")
            comb = "desc"
            if text[0] in ">+~":
                comb = {">": "child", "+": "next", "~": "siblings"}[text[0]]
                text = text[1:].strip()
            if not text or not selector_safe(text):
                return ("residual", "residual_invalid_selector")
            flush()
            cur = {"c": comb, "sel": text, "ops": []}
        else:
            name, oparg = item[1], item[2].strip()
            if name == "matches-path":
                gates.append(oparg)
                continue
            if name in ACTION_OPS:
                if action != "hide":
                    return ("residual", "residual_multi_action")
                action = name
                if name == "style":
                    action_arg = oparg
                elif name in ("remove-attr", "remove-class"):
                    action_arg = oparg
                continue
            if action != "hide":
                return ("residual", "residual_multi_action")
            if cur is None:
                cur = {"c": "root", "sel": "", "ops": []}
            cur["ops"].append([name, oparg])
    flush()

    if not steps:
        return ("residual", "residual_bad_chain")
    first = steps[0]
    if not first["sel"] and not first["ops"] and len(steps) == 1:
        # Nothing but (possibly) gates: no rule to apply.
        return ("residual", "residual_bad_chain")
    # An empty selector on an operator-carrying step is meaningful
    # to the engine (all elements in the step's scope); a root or
    # combinator step with a real selector must be safe CSS.
    for st in steps:
        if st["sel"] and not selector_safe(st["sel"]):
            return ("residual", "residual_invalid_selector")
    if action == "style" and len(steps) == 1 and not steps[0]["ops"] \
            and steps[0]["c"] == "root" and not gates:
        # Pure :style() rule: plain CSS with declarations.
        if not selector_safe(steps[0]["sel"]) or not action_arg:
            return ("residual", "residual_invalid_selector")
        return ("style", steps[0]["sel"], action_arg)
    for st in steps:
        st.pop("ops") if not st["ops"] else None
    chain = {"steps": steps, "a": action}
    if action_arg:
        chain["s"] = action_arg
    if gates:
        chain["g"] = gates
    return ("procedural", chain)


def parse_domains(text):
    """Domain list -> (positives, negatives). Empty text = generic."""
    pos, neg = [], []
    for part in text.split(","):
        p = part.strip().lower()
        if not p:
            continue
        if p.startswith("~"):
            neg.append(p[1:])
        else:
            pos.append(p)
    return pos, neg


def main():
    hide_generic = set()
    hide_specific = set()       # (host, selector)
    style_generic = {}          # selector -> declarations
    style_specific = set()      # (host, selector, declarations)
    generic_negated = set()     # (negations-joined, kind, a, b)
    procedural = set()          # (scope, negations-joined, json)
    exceptions = set()          # (scope, negations-joined, kind, value)

    for rel in SOURCES:
        path = os.path.join(UBO, rel)
        with open(path, encoding="utf-8", errors="replace") as f:
            for raw in f:
                line = raw.strip()
                if not line or line.startswith("!") or line.startswith("["):
                    continue
                found = find_marker(line)
                if not found:
                    continue
                idx, marker = found
                stats["lines_cosmetic"] += 1
                domains_text = line[:idx]
                arg = line[idx + len(marker):].strip()
                is_exception = marker.startswith("#@")
                is_style_marker = marker in ("#$#", "#@$#")
                pos, neg = parse_domains(domains_text)
                neg_key = ",".join(sorted(neg))

                if arg.startswith("+js(") or arg == "+js":
                    stats["scriptlet_exception" if is_exception
                          else "scriptlet"] += 1
                    continue

                if is_style_marker:
                    # #$# arg shape: selector { declarations }
                    m = re.match(r"^(.*?)\{(.*)\}\s*$", arg, re.DOTALL)
                    if not m or not selector_safe(m.group(1).strip()):
                        stats["residual_style_rule"] += 1
                        continue
                    sel, decls = m.group(1).strip(), m.group(2).strip()
                    if is_exception:
                        for scope in (pos or ["*"]):
                            exceptions.add((scope, neg_key, "S", sel))
                        stats["exception_style"] += 1
                    elif pos:
                        for h in pos:
                            style_specific.add((h, sel, decls))
                        stats["style_specific"] += 1
                    elif neg:
                        generic_negated.add((neg_key, "S", sel, decls))
                        stats["style_generic_negated"] += 1
                    else:
                        style_generic[sel] = decls
                        stats["style_generic"] += 1
                    continue

                result = classify_arg(arg)
                kind = result[0]
                if kind == "residual":
                    stats[result[1]] += 1
                    continue

                if is_exception:
                    if kind == "hide":
                        value = result[1]
                        for scope in (pos or ["*"]):
                            exceptions.add((scope, neg_key, "H", value))
                        stats["exception_hide"] += 1
                    elif kind == "style":
                        for scope in (pos or ["*"]):
                            exceptions.add((scope, neg_key, "S", result[1]))
                        stats["exception_style"] += 1
                    elif kind == "procedural":
                        value = json.dumps(result[1], ensure_ascii=False,
                                           separators=(",", ":"), sort_keys=True)
                        for scope in (pos or ["*"]):
                            exceptions.add((scope, neg_key, "P", value))
                        stats["exception_procedural"] += 1
                    continue

                if kind == "hide":
                    sel = result[1]
                    if pos:
                        for h in pos:
                            hide_specific.add((h, sel))
                        stats["hide_specific"] += 1
                    elif neg:
                        generic_negated.add((neg_key, "H", sel, ""))
                        stats["hide_generic_negated"] += 1
                    else:
                        hide_generic.add(sel)
                        stats["hide_generic"] += 1
                elif kind == "style":
                    sel, decls = result[1], result[2]
                    if pos:
                        for h in pos:
                            style_specific.add((h, sel, decls))
                        stats["style_specific"] += 1
                    elif neg:
                        generic_negated.add((neg_key, "S", sel, decls))
                        stats["style_generic_negated"] += 1
                    else:
                        style_generic[sel] = decls
                        stats["style_generic"] += 1
                elif kind == "procedural":
                    value = json.dumps(result[1], ensure_ascii=False,
                                       separators=(",", ":"), sort_keys=True)
                    if pos:
                        for h in pos:
                            procedural.add((h, "", value))
                        stats["procedural"] += 1
                    elif neg:
                        procedural.add(("*", neg_key, value))
                        stats["procedural_generic_negated"] += 1
                    else:
                        procedural.add(("*", "", value))
                        stats["procedural_generic"] += 1

    os.makedirs(OUTDIR, exist_ok=True)

    def write(name, header, rows):
        with open(os.path.join(OUTDIR, name), "w", encoding="utf-8") as f:
            for h in header:
                f.write(h + "\n")
            for r in rows:
                f.write(r + "\n")

    HDR = ["# Ogre Browser Desktop — cosmetic rules (generated, do not edit by hand)",
           "# Generator: desktop/tools/generate_cosmetic.py — sources: the filter lists",
           "# bundled with the Android edition's uBlock Origin 1.76.0."]
    write("hide-generic.txt", HDR + ["# One generic ## hide selector per line."],
          sorted(hide_generic))
    write("hide-specific.tsv", HDR + ["# host<TAB>selector"],
          sorted(f"{h}\t{s}" for h, s in hide_specific))
    write("style-generic.tsv", HDR + ["# selector<TAB>declarations"],
          sorted(f"{s}\t{d}" for s, d in style_generic.items()))
    write("style-specific.tsv", HDR + ["# host<TAB>selector<TAB>declarations"],
          sorted(f"{h}\t{s}\t{d}" for h, s, d in style_specific))
    write("generic-negated.tsv",
          HDR + ["# negations<TAB>kind(H|S)<TAB>selector<TAB>declarations"],
          sorted(f"{n}\t{k}\t{a}\t{b}" for n, k, a, b in generic_negated))
    write("procedural.tsv", HDR + ["# scope<TAB>negations<TAB>chain-json"],
          sorted(f"{s}\t{n}\t{j}" for s, n, j in procedural))
    write("exceptions.tsv",
          HDR + ["# scope<TAB>negations<TAB>kind(H|S|P)<TAB>value"],
          sorted(f"{s}\t{n}\t{k}\t{v}" for s, n, k, v in exceptions))

    print("stats:", dict(stats))
    print("residual_op_names:", residual_op_names)
    print(f"hide_generic={len(hide_generic)} hide_specific={len(hide_specific)} "
          f"style_generic={len(style_generic)} style_specific={len(style_specific)} "
          f"generic_negated={len(generic_negated)} procedural={len(procedural)} "
          f"exceptions={len(exceptions)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
