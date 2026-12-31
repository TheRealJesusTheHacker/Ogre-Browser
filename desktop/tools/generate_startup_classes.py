#!/usr/bin/env python3
"""Class-load log -> resources/startup-classes.txt (see StartupPreload.kt).

Usage: generate_startup_classes.py x.log
where x.log comes from a run with -Xlog:class+load:file=x.log that was
closed at Home. Keeps the classes read from jars, in load order, up to
the engine start; leaves out the ones the JVM makes at run time.
"""
import pathlib
import re
import sys

OUT = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/startup-classes.txt"

names = []
for line in open(sys.argv[1], encoding="utf-8", errors="replace"):
    m = re.search(r"\] (\S+) source: (?:file|jar):", line)
    if not m:
        continue
    name = m.group(1)
    if name.startswith(("org.cef.", "me.friwi.")):
        break
    if "Preload" not in name and "$$Lambda" not in name and "/0x" not in name:
        names.append(name)
OUT.write_text("\n".join(names) + "\n", encoding="utf-8", newline="\n")
print(len(names), "classes ->", OUT)
