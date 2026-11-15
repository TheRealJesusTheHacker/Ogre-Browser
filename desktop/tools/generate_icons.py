#!/usr/bin/env python3
"""Generate the desktop package icons from the Ogre brand master.

Owner ruling (2026-11-15): the desktop package icon is the Ogre
mark — concept A, the geometric ogre head (brand/ogre-logo-master.png)
— not the Android launcher's onion-rings master, and never a
placeholder. Through desktop 1.0.1 the Windows packaging pointed
jpackage at a PNG; jpackage on Windows requires a .ico and silently
fell back to the default placeholder icon the owner saw in his
taskbar.

Outputs (committed; regenerate after any brand-master change):
  desktop/packaging/ogre-logo.ico   multi-resolution Windows icon
                                    (16/20/24/32/48/64/128/256, PNG
                                    entries rendered from the master)

The Linux package icon needs no generated file: the build points
jpackage at brand/ogre-logo-512.png directly.

Requires Pillow (pip install pillow). Run from the repo root:
  python3 desktop/tools/generate_icons.py
"""
import os
import sys

from PIL import Image

SIZES = [16, 20, 24, 32, 48, 64, 128, 256]


def main() -> int:
    here = os.path.dirname(os.path.abspath(__file__))
    repo = os.path.abspath(os.path.join(here, "..", ".."))
    master = os.path.join(repo, "brand", "ogre-logo-master.png")
    out = os.path.join(repo, "desktop", "packaging", "ogre-logo.ico")

    img = Image.open(master).convert("RGB")
    if img.width != img.height:
        print(f"master is not square: {img.size}", file=sys.stderr)
        return 1
    # The ICO's largest entry is 256; render every entry from a
    # 256 master so no entry is ever an upscale.
    base = img.resize((256, 256), Image.LANCZOS)
    base.save(out, format="ICO", sizes=[(s, s) for s in SIZES])
    print(f"wrote {out} ({os.path.getsize(out)} bytes, sizes {SIZES})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
