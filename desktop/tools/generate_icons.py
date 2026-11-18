#!/usr/bin/env python3
"""Generate the desktop package icons from the PHONE launcher icon.

Owner order (2026-11-18, Desktop 1.1.2): the desktop app icon must
MATCH the phone icon. The source of truth is the Android launcher
artwork — green concentric onion rings inside a triangle outline on
dark green. This repo carries that artwork's master at
brand/sentinel-browser-icon-master.png (1600x1600); it is verified
pixel-identical to the phone's shipped launcher PNG
(app/src/main/res/mipmap-xxxhdpi/ic_launcher.png in the Android
repo) when downscaled to 192x192, so every render below is the
phone icon itself at full resolution — never a redraw.

This supersedes the 2026-11-15 ruling (desktop package icon = the
geometric Ogre head) FOR THE APP ICON ONLY. The Ogre head remains
the in-app living mark (Home/Tor heroes, OgreLogoDesktop.kt) and
its brand assets are untouched.

Outputs (committed; regenerate after any launcher-art change):
  desktop/packaging/ogre-icon.ico      multi-resolution Windows icon
                                       (16/20/24/32/48/64/128/256,
                                       PNG entries from the master)
  desktop/packaging/ogre-icon-512.png  Linux jpackage icon + the
                                       runtime window/About icon
                                       resource (copied into the jar
                                       by prepareBrandResources)
  desktop/packaging/ogre-icon-256.png  spare PNG render of the set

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
    master = os.path.join(repo, "brand", "sentinel-browser-icon-master.png")
    packaging = os.path.join(repo, "desktop", "packaging")
    ico_out = os.path.join(packaging, "ogre-icon.ico")
    png512_out = os.path.join(packaging, "ogre-icon-512.png")
    png256_out = os.path.join(packaging, "ogre-icon-256.png")

    img = Image.open(master).convert("RGB")
    if img.width != img.height:
        print(f"master is not square: {img.size}", file=sys.stderr)
        return 1
    # The ICO's largest entry is 256; render every entry from a
    # 256 master so no entry is ever an upscale.
    base = img.resize((256, 256), Image.LANCZOS)
    base.save(ico_out, format="ICO", sizes=[(s, s) for s in SIZES])
    print(f"wrote {ico_out} ({os.path.getsize(ico_out)} bytes, sizes {SIZES})")
    img.resize((512, 512), Image.LANCZOS).save(png512_out)
    print(f"wrote {png512_out} ({os.path.getsize(png512_out)} bytes, 512x512)")
    img.resize((256, 256), Image.LANCZOS).save(png256_out)
    print(f"wrote {png256_out} ({os.path.getsize(png256_out)} bytes, 256x256)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
