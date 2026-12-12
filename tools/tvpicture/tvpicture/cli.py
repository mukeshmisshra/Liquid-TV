"""Command line: python3 -m tvpicture <command> ...

  status                          current mode, its values and a plain description
  survey [mode ...]               visit modes and describe each (screen switches modes)
  set KEY=VALUE [KEY=VALUE ...]   change allowed keys on the current mode
  temp warm|standard|cool|user    colour temperature of the current mode
  wb [gain=R,G,B] [offset=R,G,B]  2-point white balance (50 = neutral)
  basic [contrast=N] [brightness=N] [saturation=N] [sharpness=N] [backlight=N]
  mode NAME                       switch picture mode
  backup [label] / restore FILE   save / write back all picture values
  custom-create NAME BASE [KEY=VALUE ...]   save a recipe from a mode + changes
  custom-list / custom-apply NAME          apply a recipe onto the User mode
  keys                            list every allowed key with its range
"""
import json
import sys

from . import core

BASIC = {"contrast": "picture_contrast", "brightness": "picture_brightness", "saturation": "picture_saturation",
         "sharpness": "picture_sharpness", "backlight": "picture_backlight", "tint": "picture_hue"}


def _pairs(args):
    out = {}
    for a in args:
        k, _, v = a.partition("=")
        if not v:
            raise core.TvError(f"expected KEY=VALUE, got '{a}'")
        out[BASIC.get(k, k)] = int(v)
    return out


def _rgb(text):
    r, g, b = (int(x) for x in text.split(","))
    return {"red": r, "green": g, "blue": b}


def _show_changes(ch):
    if not ch:
        print("nothing changed (values were already set)")
    for k, (old, new) in ch.items():
        print(f"{core.KEYS[k][0]:<28} {old} -> {new}")


def main(argv=None):
    a = list(sys.argv[1:] if argv is None else argv)
    if not a or a[0] in ("-h", "--help", "help"):
        print(__doc__)
        return 0
    cmd, rest = a[0], a[1:]
    try:
        if cmd == "status":
            v = core.read_all()
            m = v.get("picture_mode")
            print(f"Mode: {core.MODES.get(m, m)}\n{core.describe(v)}\n")
            for k, (label, *_r) in core.KEYS.items():
                is_cms = k.startswith("tv_picture_color_tune_") and "_gain_" not in k and "_offset_" not in k
                if k in v and not is_cms:
                    print(f"  {label:<28} {v[k]}")
        elif cmd == "survey":
            modes = [core.mode_id(x) for x in rest] or None
            for name, info in core.survey_modes(modes).items():
                print(f"{name:<14} {info['summary']}")
        elif cmd == "set":
            _show_changes(core.set_values(_pairs(rest)))
        elif cmd == "basic":
            _show_changes(core.set_values(_pairs(rest)))
        elif cmd == "temp":
            _show_changes(core.set_temperature(rest[0]))
        elif cmd == "wb":
            kw = {}
            for x in rest:
                k, _, v = x.partition("=")
                kw[k] = _rgb(v)
            _show_changes(core.set_white_balance(kw.get("gain"), kw.get("offset")))
        elif cmd == "mode":
            core.switch_mode(core.mode_id(" ".join(rest)))
            print("mode:", core.MODES[core.current_mode()])
        elif cmd == "backup":
            print(core.backup(rest[0] if rest else "manual"))
        elif cmd == "restore":
            _show_changes(core.restore(rest[0]))
        elif cmd == "custom-create":
            r = core.create_custom_from_mode(rest[0], rest[1], _pairs(rest[2:]))
            print(json.dumps(r, indent=1))
        elif cmd == "custom-list":
            for n, r in core.list_custom().items():
                print(f"{n:<16} based on {r['based_on']}: {core.describe(r['values'])}")
        elif cmd == "custom-apply":
            _show_changes(core.apply_custom(rest[0]))
        elif cmd == "keys":
            for k, (label, lo, hi, per_mode, notes) in core.KEYS.items():
                scope = "per mode" if per_mode else "TV-wide" if per_mode is False else "scope not verified"
                print(f"{k:<46} {lo}..{hi:<4} {scope:<18} {label}{' - ' + notes if notes else ''}")
        else:
            print(f"unknown command '{cmd}'\n{__doc__}")
            return 2
    except core.TvError as e:
        print("error:", e, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
