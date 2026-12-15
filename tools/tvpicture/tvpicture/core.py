"""Read, explain and change the Changhong TV's picture settings over ADB.

Everything here goes through `adb shell settings get/put global ...`, the same keys the
TV's own Settings app and the LiquidTV launcher use. Only keys listed in KEYS can be
written, values are clamped to their range, and every write session starts with a backup.
"""
import json
import os
import shutil
import subprocess
import time

ADB = os.environ.get("TV_ADB", shutil.which("adb") or os.path.expanduser("~/platform-tools/adb"))
DEVICE = os.environ.get("TV_SERIAL", "")  # empty = find the TV on the Wi-Fi by itself
TV_MODEL = os.environ.get("TV_MODEL", "AI_PONT")
_resolved = None
HERE = os.path.dirname(os.path.abspath(__file__))
DATA = os.path.join(os.path.dirname(HERE), "data")

MODES = {0: "User", 7: "Standard", 3: "Vivid", 2: "Sport", 9: "Movie", 10: "Game", 11: "Energy Saving"}
MODE_IDS = {v.lower().split()[0]: k for k, v in MODES.items()}  # "user", "standard", ... "energy"

# key -> (label, min, max, per_mode, notes)
KEYS = {
    "picture_backlight": ("Backlight", 0, 100, True, "panel light output"),
    "picture_brightness": ("Brightness (black level)", 0, 100, True, "50 = neutral; raises/lowers shadows"),
    "picture_contrast": ("Contrast", 0, 100, True, "white level"),
    "picture_saturation": ("Saturation", 0, 100, True, "colour intensity"),
    "picture_hue": ("Tint", -50, 50, True, "0 = neutral; - green / + red"),
    "picture_sharpness": ("Sharpness", 0, 20, True, "edge enhancement; 0 = none"),
    "picture_color_temperature": ("Colour temperature", 0, 3, True, "0 User, 1 Cool, 2 Standard, 3 Warm"),
    "picture_gamma": ("Gamma", 1, 3, True, "1 Dark, 2 Middle, 3 Bright"),
    "tv_picture_advance_video_mjc_effect": ("Motion smoothing (MEMC)", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_video_local_contrast_control": ("Local contrast", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_video_blue_stretch": ("Blue stretch", 0, 1, True, "pushes whites towards blue"),
    "tv_picture_video_game_mode": ("Game mode (low latency)", 0, 1, True, ""),
    "tv_picture_video_noise_reduction": ("Noise reduction", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_advance_video_dnr": ("Digital noise reduction", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_advance_video_mpeg_nr": ("MPEG (block) noise reduction", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_video_adaptive_luma_control": ("Adaptive luma (dynamic brightness)", 0, 3, True, "0 Off .. 3 High"),
    "tv_picture_video_aisr": ("AI super resolution", 0, 3, False, "TV-wide"),
    "tv_picture_video_low_bluelight": ("Low blue light", 0, 3, False, "TV-wide eye comfort"),
    # 2-point white balance (50 = neutral). Gain = bright end, offset = dark end.
    "tv_picture_color_tune_gain_red": ("WB gain red", 0, 100, None, "50 = neutral"),
    "tv_picture_color_tune_gain_green": ("WB gain green", 0, 100, None, "50 = neutral"),
    "tv_picture_color_tune_gain_blue": ("WB gain blue", 0, 100, None, "50 = neutral"),
    "tv_picture_color_tune_offset_red": ("WB offset red", 0, 100, None, "50 = neutral"),
    "tv_picture_color_tune_offset_green": ("WB offset green", 0, 100, None, "50 = neutral"),
    "tv_picture_color_tune_offset_blue": ("WB offset blue", 0, 100, None, "50 = neutral"),
}
# Colour management (hue / saturation / brightness per colour), 50 = neutral.
for _c in ("red", "green", "blue", "cvan", "megenta", "yellow", "flesh_tone"):
    for _a in ("hue", "saturation", "brightness"):
        KEYS[f"tv_picture_color_tune_{_a}_{_c}"] = (f"CMS {_a} {_c.replace('cvan', 'cyan').replace('megenta', 'magenta')}", 0, 100, None, "50 = neutral")

TEMP_NAMES = {0: "User", 1: "Cool", 2: "Standard", 3: "Warm"}
GAMMA_NAMES = {1: "Dark", 2: "Middle", 3: "Bright"}


class TvError(RuntimeError):
    pass


def _adb(*args, timeout=15):
    return subprocess.run([ADB, *args], capture_output=True, text=True, timeout=timeout)


def _online_tvs():
    """Serials of connected devices whose model is the TV, mDNS names first."""
    found = []
    for line in _adb("devices", "-l").stdout.splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device" and f"model:{TV_MODEL}" in line:
            found.append(parts[0])
    return sorted(found, key=lambda s: "._adb-tls-connect." not in s)


def _dnssd_lines(*args, wait=3):
    """Run macOS dns-sd for a few seconds (it never exits by itself) and return its output."""
    if not shutil.which("dns-sd"):
        return []
    p = subprocess.Popen(["dns-sd", *args], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    time.sleep(wait)
    p.kill()
    return p.communicate()[0].splitlines()


def _dnssd_addresses():
    """ip:port of every wireless-debugging device the Mac can see on this Wi-Fi."""
    addrs = []
    names = {l.split()[-1] for l in _dnssd_lines("-B", "_adb-tls-connect._tcp", "local.")
             if " Add " in l and "_adb-tls-connect" in l}
    for name in names:
        host = port = None
        for l in _dnssd_lines("-L", name, "_adb-tls-connect._tcp", "local.", wait=2):
            if "can be reached at" in l:
                hp = l.split("can be reached at", 1)[1].split()[0]
                host, _, port = hp.rpartition(":")
        if not host:
            continue
        for l in _dnssd_lines("-G", "v4", host, wait=2):
            parts = l.split()
            if host.rstrip(".") in l and len(parts) >= 6 and parts[-2].count(".") == 3:
                addrs.append(f"{parts[-2]}:{port}")
                break
    return addrs


def find_tv():
    """Find the TV on the current Wi-Fi, whatever its IP and port are now.

    The TV advertises itself on the network (wireless debugging, mDNS); adb
    connects to it by that name, which survives IP and port changes."""
    global _resolved
    if DEVICE:
        if _adb("-s", DEVICE, "get-state").returncode != 0:
            _adb("connect", DEVICE, timeout=10)
        return DEVICE
    if _resolved and _resolved in _online_tvs():
        return _resolved
    tvs = _online_tvs()
    if not tvs:
        _adb("start-server")
        for attempt in range(3):
            for line in _adb("mdns", "services").stdout.splitlines():
                parts = line.split()
                if len(parts) >= 3 and "_adb-tls-connect._tcp" in parts[1]:
                    _adb("connect", parts[2], timeout=10)
            tvs = _online_tvs()
            if tvs:
                break
            for addr in _dnssd_addresses():  # macOS sees the TV even when adb's own mDNS does not
                _adb("connect", addr, timeout=10)
                # The announced TLS port can be stale after Wi-Fi reconnects; the TV also keeps
                # classic adb on 5555, which works once this Mac is authorised.
                _adb("connect", addr.rsplit(":", 1)[0] + ":5555", timeout=10)
            tvs = _online_tvs()
            if tvs:
                break
            time.sleep(2)
    if not tvs:
        raise TvError("TV not found on this Wi-Fi. Check: TV and Mac on the same Wi-Fi, "
                      "TV on, and Wireless debugging enabled in the TV's Developer options.")
    _resolved = tvs[0]
    return _resolved


def adb_shell(cmd, timeout=20):
    r = subprocess.run([ADB, "-s", find_tv(), "shell", cmd], capture_output=True, text=True, timeout=timeout)
    if r.returncode != 0:
        raise TvError((r.stderr or r.stdout).strip() or f"adb exited {r.returncode}")
    return r.stdout


def read_all():
    """Every key in KEYS plus picture_mode, in one adb call."""
    out = {}
    for line in adb_shell("settings list global").splitlines():
        k, _, v = line.partition("=")
        if k in KEYS or k == "picture_mode":
            try:
                out[k] = int(v)
            except ValueError:
                pass
    return out


def current_mode():
    return int(adb_shell("settings get global picture_mode").strip())


def mode_id(name_or_id):
    s = str(name_or_id).strip().lower()
    if s.lstrip("-").isdigit() and int(s) in MODES:
        return int(s)
    if s.split()[0] in MODE_IDS:
        return MODE_IDS[s.split()[0]]
    raise TvError(f"unknown picture mode '{name_or_id}' (use one of: {', '.join(MODES.values())})")


def switch_mode(mode, settle=2.5):
    # Only a number reaches the shell command: a backup file's value could be anything, e.g.
    # "3; reboot". Names and number strings must be a known mode.
    if isinstance(mode, bool) or not isinstance(mode, int):
        mode = mode_id(mode)
    adb_shell(f"settings put global picture_mode {int(mode)}")
    time.sleep(settle)  # the TV loads that mode's stored values


# ---------- backups ----------

def backup(label="manual"):
    os.makedirs(os.path.join(DATA, "backups"), exist_ok=True)
    snap = read_all()
    stamp = time.strftime("%Y%m%d-%H%M%S") + f"-{int(time.time() * 1000) % 1000:03d}"
    path = os.path.join(DATA, "backups", f"{stamp}-{label}.json")
    n = 1
    while os.path.exists(path):  # never overwrite an older backup
        n += 1
        path = os.path.join(DATA, "backups", f"{stamp}-{n}-{label}.json")
    with open(path, "w") as f:
        json.dump(snap, f, indent=1, sort_keys=True)
    return path


_backed_up = False


def _ensure_backup():
    global _backed_up
    if not _backed_up:
        backup("auto")
        _backed_up = True


def restore(path):
    """Writes back the values of a backup for the mode that is current in it."""
    with open(path) as f:
        snap = json.load(f)
    mode = snap.get("picture_mode")
    if mode is not None and mode != current_mode():
        switch_mode(mode)  # checked there: only a mode number reaches the TV's shell
    return set_values({k: v for k, v in snap.items() if k in KEYS}, backup_first=False)


# ---------- writes ----------

def set_values(values, backup_first=True):
    """values: {key: int}. Returns {key: (old, new)} for keys that changed."""
    bad = [k for k in values if k not in KEYS]
    if bad:
        raise TvError(f"not an allowed picture key: {', '.join(bad)}")
    if backup_first:
        _ensure_backup()
    before = read_all()
    changed = {}
    cmds = []
    for k, v in values.items():
        _, lo, hi, _, _ = KEYS[k]
        v = max(lo, min(hi, int(v)))
        if before.get(k) != v:
            cmds.append(f"settings put global {k} {v}")
            changed[k] = (before.get(k), v)
    if cmds:
        adb_shell(" ; ".join(cmds))
    return changed


def set_temperature(name):
    m = {"cool": 1, "standard": 2, "warm": 3, "user": 0}
    if name.lower() not in m:
        raise TvError("temperature must be warm, standard, cool or user")
    return set_values({"picture_color_temperature": m[name.lower()]})


def set_white_balance(gain=None, offset=None):
    """gain / offset: dicts like {"red": 52, "green": 50, "blue": 47} (50 = neutral)."""
    vals = {}
    for kind, d in (("gain", gain or {}), ("offset", offset or {})):
        for c, v in d.items():
            vals[f"tv_picture_color_tune_{kind}_{c}"] = v
    return set_values(vals)


# ---------- understanding a mode ----------

def describe(values):
    """Plain-language description of how a set of values makes the picture look."""
    g = values.get
    notes = []
    t = g("picture_color_temperature")
    notes.append({3: "warm whites (slightly yellow/red, film-like, easier on the eyes)",
                  2: "neutral whites", 1: "cool whites (bluish, punchy in bright rooms)",
                  0: "user white balance"}.get(t, "unknown temperature"))
    gm = g("picture_gamma")
    if gm is not None:
        notes.append({1: "deep shadows (dark gamma, best in a dim room)", 2: "balanced shadows",
                      3: "lifted shadows (bright gamma, for bright rooms)"}.get(gm, ""))
    sat = g("picture_saturation")
    if sat is not None:
        notes.append("natural colour" if sat <= 52 else "boosted colour" if sat <= 60 else "very strong colour")
    con = g("picture_contrast")
    if con is not None:
        notes.append("normal contrast" if con <= 55 else "high contrast")
    sh = g("picture_sharpness")
    if sh is not None:
        notes.append("no artificial sharpening" if sh == 0 else "light sharpening" if sh <= 7 else "strong sharpening (can add halos)")
    if g("tv_picture_advance_video_mjc_effect"):
        notes.append(f"motion smoothing level {g('tv_picture_advance_video_mjc_effect')}")
    if g("tv_picture_video_blue_stretch"):
        notes.append("blue stretch on (whites pushed blue)")
    if g("tv_picture_video_game_mode"):
        notes.append("low-latency game processing")
    bl = g("picture_backlight")
    if bl is not None:
        notes.append(f"backlight {bl}%")
    wb = [g(f"tv_picture_color_tune_{k}_{c}") for k in ("gain", "offset") for c in ("red", "green", "blue")]
    if all(v is not None for v in wb) and any(v != 50 for v in wb):
        notes.append("custom white balance (gain R/G/B {}/{}/{}, offset {}/{}/{})".format(*wb))
    return "; ".join(n for n in notes if n)


def survey_modes(modes=None):
    """Visits each mode, records its values, then returns to the starting mode.
    The screen changes picture mode while this runs."""
    start = current_mode()
    out = {}
    try:
        for m in modes or MODES:
            switch_mode(m)
            vals = read_all()
            out[MODES[m]] = {"values": vals, "summary": describe(vals)}
    finally:
        switch_mode(start, settle=1.0)
    return out


# ---------- custom modes ----------
# The TV has fixed modes; the "User" mode is the free slot. A custom mode is a saved recipe
# (base values + changes) that is written onto User mode when applied.

def _custom_path():
    os.makedirs(DATA, exist_ok=True)
    return os.path.join(DATA, "custom_modes.json")


def list_custom():
    p = _custom_path()
    return json.load(open(p)) if os.path.exists(p) else {}


def save_custom(name, values, based_on=None):
    bad = [k for k in values if k not in KEYS]
    if bad:
        raise TvError(f"not an allowed picture key: {', '.join(bad)}")
    allm = list_custom()
    allm[name] = {"based_on": based_on, "values": {k: int(v) for k, v in values.items()}}
    with open(_custom_path(), "w") as f:
        json.dump(allm, f, indent=1, sort_keys=True)
    return allm[name]


def create_custom_from_mode(name, base_mode, overrides=None):
    """Copies a mode's current values (visits it briefly), applies overrides, saves the recipe."""
    base = mode_id(base_mode)
    start = current_mode()
    try:
        switch_mode(base)
        vals = {k: v for k, v in read_all().items() if k in KEYS and KEYS[k][3] is not False}
    finally:
        switch_mode(start, settle=1.0)
    vals.update(overrides or {})
    return save_custom(name, vals, based_on=MODES[base])


def liquidtv_music_tuning(on):
    """The LiquidTV launcher uses User as its tuned "Music" mode and re-applies that tuning within
    seconds of a change. off = leave User alone (same as "Tuning: Original" for Music in its
    picture-mode popup); on = tune it again. Does nothing when LiquidTV is not running."""
    try:
        adb_shell("am broadcast -a com.liquidtv.launcher.SHOW_PICTURE_MODE --es musicTuning "
                  + ("expert" if on else "original"))
    except TvError:
        pass


def apply_custom(name):
    recipe = list_custom().get(name)
    if recipe is None:
        raise TvError(f"no custom mode named '{name}'")
    _ensure_backup()
    # Otherwise LiquidTV's Music tuning overwrites the recipe 1.5-4.5 s after the switch to User.
    liquidtv_music_tuning(False)
    if current_mode() != 0:
        switch_mode(0)
    return set_values(recipe["values"], backup_first=False)
