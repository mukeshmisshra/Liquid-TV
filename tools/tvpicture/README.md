# tvpicture

Read, explain and tune the picture of the Changhong AI PONT TV (LiquidTV) over ADB:
picture modes, colour temperature, RGB white balance, contrast/brightness/saturation/sharpness,
and custom picture recipes. Python 3.9+, no extra packages.

The computer running this must be on the same Wi-Fi as the TV (ADB over Wi-Fi). A cloud machine
cannot reach the TV, so GitHub holds the code but the scripts and MCP server run on the Mac.

## Setup

```bash
cd tools/tvpicture
python3 -m tvpicture status
```

The TV is found automatically on whatever Wi-Fi the Mac and TV share: its IP and port can change
(new Wi-Fi, restart) and nothing needs editing. It looks for a connected device of model `AI_PONT`,
and otherwise finds the TV's "wireless debugging" announcement on the network (adb mDNS, then
macOS `dns-sd`) and connects. Needs: TV and Mac on the same Wi-Fi, TV on, Wireless debugging on,
and this Mac paired once. To force one address: `export TV_SERIAL=ip:port`.

## Commands

| Command | What it does |
|---|---|
| `status` | current mode, values, plain description |
| `survey [mode ...]` | visits modes (screen switches) and describes each |
| `temp warm\|standard\|cool` | colour temperature of the current mode |
| `wb gain=R,G,B offset=R,G,B` | 2-point white balance, 50 = neutral |
| `basic contrast=50 brightness=50 saturation=50 sharpness=0` | basic controls |
| `set KEY=VALUE` | any key from `keys` |
| `mode movie` | switch picture mode |
| `backup [label]` / `restore FILE` | save / write back all values |
| `custom-create NAME BASE KEY=VALUE...` | save a recipe from a mode plus changes |
| `custom-apply NAME` | write a recipe onto the TV's User mode |

Every write session saves a backup first in `data/backups/`.

## What was verified on the TV (12 Dec 2026)

- Picture values, temperature and white balance are stored **per picture mode** (changing User
  did not change Standard).
- Values are written and read back correctly; the TV keeps them when switching modes.
- Not measured: the actual light from the panel. Without a colorimeter the white balance can only
  be judged by eye on a grey/white test pattern.
- Ranges for sharpness (0-20) and tint (-50..50) are assumptions; change them in small steps.

## LiquidTV interaction

The LiquidTV launcher re-applies its expert tuning to Movie, Sport, Vivid, Standard, Game, Energy
Saving **and User**, which it uses as its "Music" mode (basic values, brightness, temperature,
gamma, motion, local contrast, and the white-balance gains on most modes). It does this 1.5 s and
4.5 s after every mode switch and on its periodic checks, so changes to those keys are reverted.
Colour-management keys and white-balance offsets are not touched.

- `custom-apply` switches LiquidTV's Music tuning off first (the same as picking "Tuning: Original"
  for Music in LiquidTV's picture-mode popup), so the recipe stays on User. Pick "Tuning: Expert"
  there to get the Music tuning back.
- Before the Music tuning overwrites User values that are not its own, LiquidTV saves them; picking
  "Tuning: Original" for Music puts them back.

## MCP server

`python3 -m tvpicture.mcp_server` speaks MCP over stdio. Tools: `tv_picture_status`,
`tv_picture_survey`, `tv_set_picture_mode`, `tv_set_color_temperature`, `tv_set_white_balance`,
`tv_set_basic`, `tv_set_values`, `tv_list_keys`, `tv_backup`, `tv_restore`, `tv_custom_create`,
`tv_custom_list`, `tv_custom_apply`.

To use it from Claude Code, add to the project's `.mcp.json`:

```json
{"mcpServers": {"tv-picture": {"command": "python3", "args": ["-m", "tvpicture.mcp_server"],
  "env": {"PYTHONPATH": "/absolute/path/to/LiquidTV/tools/tvpicture"}}}}
```
