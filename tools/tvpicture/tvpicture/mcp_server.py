"""Minimal MCP server (stdio, JSON-RPC 2.0) so an AI assistant can read and tune the TV picture.

No dependencies (works on Python 3.9). Run:  python3 -m tvpicture.mcp_server
It must run on a computer on the same Wi-Fi as the TV, because it talks to the TV over ADB.
"""
import json
import sys
import traceback

from . import core

PROTOCOL = "2024-11-05"


def _obj(props, required=()):
    return {"type": "object", "properties": props, "required": list(required)}


RGB = _obj({"red": {"type": "integer"}, "green": {"type": "integer"}, "blue": {"type": "integer"}})

TOOLS = [
    ("tv_picture_status", "Current picture mode, all picture values and a plain-language description of the look.",
     _obj({}), lambda a: _status()),
    ("tv_picture_survey", "Visit picture modes (the TV screen switches modes briefly) and describe each one's colour. "
     "Optional 'modes': list of names (Movie, Sport, Vivid, Standard, Game, Energy, User).",
     _obj({"modes": {"type": "array", "items": {"type": "string"}}}),
     lambda a: {n: i["summary"] for n, i in core.survey_modes([core.mode_id(m) for m in a.get("modes", [])] or None).items()}),
    ("tv_set_picture_mode", "Switch the TV picture mode.", _obj({"mode": {"type": "string"}}, ["mode"]),
     lambda a: (core.switch_mode(core.mode_id(a["mode"])), core.MODES[core.current_mode()])[1]),
    ("tv_set_color_temperature", "Set colour temperature of the current mode: warm, standard, cool or user.",
     _obj({"temperature": {"type": "string", "enum": ["warm", "standard", "cool", "user"]}}, ["temperature"]),
     lambda a: _changes(core.set_temperature(a["temperature"]))),
    ("tv_set_white_balance", "2-point RGB white balance, 0-100 with 50 neutral. 'gain' adjusts bright whites, "
     "'offset' adjusts near-black. Example: gain {red: 50, green: 50, blue: 46} makes whites less blue.",
     _obj({"gain": RGB, "offset": RGB}), lambda a: _changes(core.set_white_balance(a.get("gain"), a.get("offset")))),
    ("tv_set_basic", "Set contrast, brightness, saturation, sharpness, backlight or tint on the current mode.",
     _obj({k: {"type": "integer"} for k in ("contrast", "brightness", "saturation", "sharpness", "backlight", "tint")}),
     lambda a: _changes(core.set_values({_BASIC[k]: v for k, v in a.items() if k in _BASIC}))),
    ("tv_set_values", "Set any allowed picture key (see tv_list_keys) on the current mode.",
     _obj({"values": {"type": "object", "additionalProperties": {"type": "integer"}}}, ["values"]),
     lambda a: _changes(core.set_values(a["values"]))),
    ("tv_list_keys", "Every picture key this server may change, with range and meaning.", _obj({}),
     lambda a: {k: {"label": l, "min": lo, "max": hi, "notes": n} for k, (l, lo, hi, _, n) in core.KEYS.items()}),
    ("tv_backup", "Save all picture values to a backup file.", _obj({"label": {"type": "string"}}),
     lambda a: core.backup(a.get("label", "mcp"))),
    ("tv_restore", "Write back a backup file made by tv_backup.", _obj({"path": {"type": "string"}}, ["path"]),
     lambda a: _changes(core.restore(a["path"]))),
    ("tv_custom_create", "Save a custom picture recipe: copy a base mode's values and apply changes.",
     _obj({"name": {"type": "string"}, "base_mode": {"type": "string"},
           "changes": {"type": "object", "additionalProperties": {"type": "integer"}}}, ["name", "base_mode"]),
     lambda a: core.create_custom_from_mode(a["name"], a["base_mode"], a.get("changes"))),
    ("tv_custom_list", "List saved custom picture recipes.", _obj({}), lambda a: core.list_custom()),
    ("tv_custom_apply", "Apply a saved custom recipe onto the TV's User picture mode.",
     _obj({"name": {"type": "string"}}, ["name"]), lambda a: _changes(core.apply_custom(a["name"]))),
]
_BASIC = {"contrast": "picture_contrast", "brightness": "picture_brightness", "saturation": "picture_saturation",
          "sharpness": "picture_sharpness", "backlight": "picture_backlight", "tint": "picture_hue"}
_BY_NAME = {t[0]: t for t in TOOLS}


def _status():
    v = core.read_all()
    return {"mode": core.MODES.get(v.get("picture_mode")), "description": core.describe(v), "values": v}


def _changes(ch):
    return {"changed": {k: {"from": o, "to": n} for k, (o, n) in ch.items()}} if ch else {"changed": {}}


def _reply(mid, result=None, error=None):
    msg = {"jsonrpc": "2.0", "id": mid}
    if error:
        msg["error"] = error
    else:
        msg["result"] = result
    sys.stdout.write(json.dumps(msg) + "\n")
    sys.stdout.flush()


def handle(req):
    method, mid, params = req.get("method"), req.get("id"), req.get("params") or {}
    if method == "initialize":
        return _reply(mid, {"protocolVersion": params.get("protocolVersion", PROTOCOL),
                            "capabilities": {"tools": {}},
                            "serverInfo": {"name": "tv-picture", "version": "1.0"}})
    if method == "tools/list":
        return _reply(mid, {"tools": [{"name": n, "description": d, "inputSchema": s} for n, d, s, _ in TOOLS]})
    if method == "tools/call":
        tool = _BY_NAME.get(params.get("name"))
        if not tool:
            return _reply(mid, error={"code": -32602, "message": f"unknown tool {params.get('name')}"})
        try:
            out = tool[3](params.get("arguments") or {})
            return _reply(mid, {"content": [{"type": "text", "text": json.dumps(out, ensure_ascii=False, indent=1)}]})
        except Exception as e:  # report tool errors to the model, keep the server alive
            return _reply(mid, {"content": [{"type": "text", "text": f"error: {e}"}], "isError": True})
    if method == "ping":
        return _reply(mid, {})
    if mid is not None:  # unknown request; notifications (no id) are ignored
        _reply(mid, error={"code": -32601, "message": f"method not found: {method}"})


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            handle(json.loads(line))
        except Exception:
            traceback.print_exc(file=sys.stderr)


if __name__ == "__main__":
    main()
