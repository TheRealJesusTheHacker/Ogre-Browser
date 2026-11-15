#!/usr/bin/env python3
"""Ogre Browser 1.2.2 Android proof driver (WITHOUT-ME R-2).

Drives the SHIPPED release APK on an emulator via adb + uiautomator
dumps. Records per-assert verdicts in $OUT/result.txt. Exits 0 only
if the full bar is met; partial results stay partial.
"""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

PKG = "net.sentinelsafeguard.ogrebrowser"
MAIN = PKG + "/net.sentinelsafeguard.browserapp.MainActivity"
OUT = os.environ.get("OUT", "proof-out")
TOR_WAIT = int(os.environ.get("TOR_WAIT", "420"))
os.makedirs(OUT, exist_ok=True)

results = {}
notes = []
# Preserve workflow-written lines (digest/install) already in result.txt.
_rt = os.path.join(OUT, "result.txt")
if os.path.exists(_rt):
    for _line in open(_rt):
        _line = _line.strip()
        if "=" in _line and not _line.startswith("note_"):
            _k, _v = _line.split("=", 1)
            results[_k] = _v

def rec(key, val, note=""):
    results[key] = val
    if note:
        notes.append(f"{key}: {note}")
    flush()

def flush():
    with open(os.path.join(OUT, "result.txt"), "w") as fh:
        for k, v in results.items():
            fh.write(f"{k}={v}\n")
        for n in notes:
            fh.write(f"note_{n}\n")

def adb(*args, timeout=60, check=False):
    r = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args} failed: {r.stdout} {r.stderr}")
    return r

def dump(name):
    path = f"/sdcard/{name}.xml"
    adb("shell", "uiautomator", "dump", path, timeout=90)
    r = adb("exec-out", "cat", path, timeout=60)
    xml = r.stdout
    with open(os.path.join(OUT, name + ".xml"), "w") as fh:
        fh.write(xml)
    return xml

def shot(name):
    r = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
    with open(os.path.join(OUT, name + ".png"), "wb") as fh:
        fh.write(r.stdout)

def nodes(xml):
    try:
        root = ET.fromstring(xml)
    except Exception:
        return []
    return list(root.iter("node"))

def texts(xml):
    return [(n.get("text") or "") for n in nodes(xml)] + \
           [(n.get("content-desc") or "") for n in nodes(xml)]

def has(xml, *subs):
    ts = texts(xml)
    return any(any(s in t for t in ts) for s in subs)

def tap_text(xml, *subs, exact=False):
    for n in nodes(xml):
        label = (n.get("text") or "") or (n.get("content-desc") or "")
        ok = (label in subs) if exact else any(s in label for s in subs)
        if ok:
            b = n.get("bounds") or ""
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
            if not m:
                continue
            x1, y1, x2, y2 = map(int, m.groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            return label
    return None

def swipe_up():
    adb("shell", "input", "swipe", "540", "1800", "540", "700", "300")

def find_checked_for_label(xml, label):
    """True if the radio/checkbox in the same parent row as `label` is checked."""
    try:
        root = ET.fromstring(xml)
    except Exception:
        return None
    parent = {c: p for p in root.iter() for c in p}
    for n in root.iter("node"):
        if (n.get("text") or "") == label:
            p = parent.get(n)
            if p is None:
                return None
            for sib in p.iter("node"):
                if sib.get("checked") in ("true", "false"):
                    return sib.get("checked") == "true"
            return None
    return None

def wait_dump(name, subs, timeout_s, interval=8):
    t0 = time.time()
    last = ""
    while time.time() - t0 < timeout_s:
        last = dump(name)
        if has(last, *subs):
            return last, time.time() - t0
        time.sleep(interval)
    return last, time.time() - t0

def open_menu():
    xml = dump("tmp_menu_src")
    if tap_text(xml, "Menu", exact=False):
        time.sleep(2)
        return dump("tmp_menu")
    return xml

def main():
    rec("driver", "started")
    # --- launch / alive ---
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    adb("shell", "am", "start", "-n", MAIN)
    xml, waited = wait_dump("01_home", ["Ogre Browser"], 120)
    alive = adb("shell", "pidof", PKG).stdout.strip()
    rec("launch_alive", "PASS" if (alive and has(xml, "Ogre Browser")) else "FAIL",
        f"pid={alive!r} waited={waited:.0f}s home_texts={[t for t in texts(xml) if t][:12]}")
    shot("01_home")
    if results["launch_alive"] != "PASS":
        rec("verdict", "PARTIAL-launch-failed")
        return 1

    # --- open Tor tab via overflow menu ---
    menu = open_menu()
    tapped = tap_text(menu, "New Tor tab", exact=True)
    if not tapped:
        swipe_up(); time.sleep(1)
        menu = dump("tmp_menu2")
        tapped = tap_text(menu, "New Tor tab", exact=True)
    rec("tor_tab_tap", "PASS" if tapped else "FAIL", f"tapped={tapped!r}")
    if not tapped:
        rec("verdict", "PARTIAL-no-tor-tab-entry")
        return 1

    # --- POST_NOTIFICATIONS dialog (API 33+): tap Don't allow if shown ---
    dialog_seen = "not_shown"
    t0 = time.time()
    while time.time() - t0 < 25:
        xml = dump("tmp_perm")
        if has(xml, "Don't allow", "Don’t allow"):
            tap_text(xml, "Don't allow", "Don’t allow")
            dialog_seen = "shown_tapped_dont_allow"
            time.sleep(2)
            break
        if has(xml, "Tor connected", "Connecting to Tor"):
            break
        time.sleep(3)
    rec("notification_dialog", dialog_seen)

    # --- Tor connected, bounded wait ---
    t0 = time.time()
    connected = False
    failed_stage = ""
    last = ""
    while time.time() - t0 < TOR_WAIT:
        last = dump("tmp_tor_poll")
        if has(last, "Tor connected"):
            connected = True
            break
        if has(last, "Tor failed"):
            failed_stage = "tor_status_failed_text_present"
            # keep polling a little in case of transient retry display
        time.sleep(10)
    tor_wait = time.time() - t0
    dump("02_tor_state"); shot("02_tor_state")
    fail_lines = [t for t in texts(last) if t and ("Tor" in t or "fail" in t.lower() or "error" in t.lower())]
    rec("tor_connected", "PASS" if connected else "FAIL",
        f"wait={tor_wait:.0f}s failed_stage={failed_stage!r} tor_texts={fail_lines[:10]}")
    if not connected:
        rec("verdict", "PARTIAL-tor-not-connected")
        return 1

    # --- Tor Connections populated ---
    xml = dump("03_tor_ready_home")
    tapped = tap_text(xml, "Tor connections", exact=True)
    if not tapped:
        rec("connections_populated", "FAIL", "no 'Tor connections' button on Tor home")
        rec("verdict", "PARTIAL-connections-unreachable")
        return 1
    time.sleep(4)
    xml, waited = wait_dump("04_connections", ["Circuits", "Circuit"], 90)
    shot("04_connections")
    conn_texts = [t for t in texts(xml) if t]
    populated = any(t.startswith("Circuit ") or t.startswith("IP ") for t in conn_texts) \
        and not has(xml, "No circuits are built right now")
    rec("connections_populated", "PASS" if populated else "FAIL",
        f"texts={conn_texts[:25]}")
    # back out of connections
    adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(2)

    # --- leave Tor space, back to main window ---
    xml = dump("tmp_after_conn")
    if has(xml, "Close Tor space"):
        tap_text(xml, "Close Tor space")
    else:
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(3)
    xml, _ = wait_dump("05_main_again", ["Ogre Browser", "Search or enter address"], 60)

    # --- persistence part 1: load example.com in a normal tab + bookmark ---
    xml = dump("tmp_addr_src")
    tapped = tap_text(xml, "Search or enter address")
    if tapped:
        time.sleep(1)
        adb("shell", "input", "text", "example.com")
        time.sleep(1)
        adb("shell", "input", "keyevent", "KEYCODE_ENTER")
    else:
        adb("shell", "am", "start", "-a", "android.intent.action.VIEW",
            "-d", "https://example.com", PKG)
    time.sleep(8)
    # wait until menu offers Bookmark this page (hasPage)
    bookmarked = False
    for _ in range(10):
        menu = open_menu()
        if has(menu, "Bookmark this page"):
            tap_text(menu, "Bookmark this page", exact=True)
            bookmarked = True
            time.sleep(2)
            break
        if has(menu, "Remove bookmark"):
            bookmarked = True
            break
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(5)
    rec("bookmark_action", "PASS" if bookmarked else "FAIL")

    # --- persistence part 2: search engine -> Brave Search ---
    menu = open_menu()
    if tap_text(menu, "Settings", exact=True):
        time.sleep(3)
        changed = False
        for _ in range(12):
            xml = dump("tmp_settings")
            if has(xml, "Brave Search"):
                tap_text(xml, "Brave Search", exact=True)
                time.sleep(2)
                changed = True
                break
            swipe_up(); time.sleep(1)
        rec("settings_change_action", "PASS" if changed else "FAIL")
        adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(2)
    else:
        rec("settings_change_action", "FAIL", "Settings entry not found in menu")

    # --- force-stop + relaunch: verify persistence ---
    adb("shell", "am", "force-stop", PKG); time.sleep(2)
    adb("shell", "am", "start", "-n", MAIN)
    xml, _ = wait_dump("06_relaunch_home", ["Ogre Browser"], 120)
    shot("06_relaunch_home")

    menu = open_menu()
    bm_ok = False; bm_texts = []
    if tap_text(menu, "Bookmarks", exact=True):
        time.sleep(3)
        xml = dump("07_bookmarks_after_relaunch"); shot("07_bookmarks_after_relaunch")
        bm_texts = [t for t in texts(xml) if t]
        bm_ok = any("example" in t.lower() for t in bm_texts)
        adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(2)
    rec("persistence_bookmarks", "PASS" if bm_ok else "FAIL", f"texts={bm_texts[:20]}")

    menu = open_menu()
    st_ok = False; st_note = ""
    if tap_text(menu, "Settings", exact=True):
        time.sleep(3)
        for _ in range(12):
            xml = dump("08_settings_after_relaunch")
            if has(xml, "Brave Search"):
                chk = find_checked_for_label(xml, "Brave Search")
                st_ok = chk is True
                st_note = f"brave_radio_checked={chk}"
                break
            swipe_up(); time.sleep(1)
        shot("08_settings_after_relaunch")
    rec("persistence_settings", "PASS" if st_ok else "FAIL", st_note)

    full = all(results.get(k) == "PASS" for k in
               ("launch_alive", "tor_connected", "connections_populated",
                "persistence_bookmarks", "persistence_settings"))
    rec("verdict", "PASS" if full else "PARTIAL")
    return 0 if full else 1

if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as e:  # record, never fake
        rec("driver_exception", repr(e))
        rec("verdict", "PARTIAL-driver-exception")
        sys.exit(1)
    finally:
        flush()
