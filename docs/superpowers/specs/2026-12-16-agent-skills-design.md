# Jarvis & Friday: six new skills and better teamwork

Date: 2026-12-16. Status: design, approach C chosen by the owner.

## Intent

LiquidTV runs two background agents on a Changhong Android 14 TV with 1 GB RAM:
**Jarvis** (system guardian, `data/TvGuardianAgent.kt`) and **Friday** (bug hunter,
`data/TvContentOptimizerAgent.kt` + `data/BugHunter.kt`). Every ~15 minutes Jarvis plans with
Gemini, runs actions, then Friday scans, plans (only if bugs) and fixes. They share
`AgentTeam` (turns, messages, job hand-offs, job results, glossary), `AgentBrain`
(measured action stats, concrete lessons, tunables, hour-of-day habits) and `AgentNotebook`.

The owner wants the TV to look after itself: the agents should notice more, think before
risky steps, cooperate, and bother the owner less but more usefully.

## Goals (the six skills)

1. **Internet health (Jarvis).** Each cycle measure real connectivity: latency to a
   204 endpoint (e.g. `https://www.google.com/generate_204`) and a small timed download for
   throughput. Store per hour-of-day in `AgentBrain` (like `hourRam`). Speak about it only
   when a pattern is solid (e.g. ≥5 samples in an hour bucket at < 50% of the daily median),
   at most once a day via `AgentBrain.shouldMentionAlert`.
2. **Quiet while watching (Jarvis).** If media is playing (`MediaWatchService` playback state
   PLAYING/BUFFERING) or a non-launcher app is in front with the screen on, postpone heavy
   work: `TRIM_RAM_SOFT` background kills, `SWEEP_STALE_CACHE`, catalog/wallpaper refresh,
   web intel. Exception: `lowMemory == true` still allows the artwork-only trim. Postponed
   work runs in the next idle cycle.
3. **Dead Live TV channels (Friday).** Each cycle probe a small batch (e.g. 15) of channel
   stream URLs with a short HEAD/GET (range 0-1KB, 4 s timeout), only when the TV is idle
   (skill 2) and not on a metered network (`DataSaver.isMetered`). A channel failing 3 checks
   in a row is marked dead and sorted to the end of its lists (not removed); one success
   clears it. State lives in a small JSON file keyed by stream URL.
4. **Who changed the picture (Friday).** When `PictureTuning.drift` is seen, decide if the
   owner changed it: if a remote key press happened in the 2 minutes before the drift was
   first seen (from `RemoteButtonService` / a key timestamp the app records), treat it as the
   owner's choice. **Owner decided: always keep the owner's choice.** The changed values
   (picture and sound keys alike) become the tuning for that picture mode permanently, day
   and night; the night comfort rules in `PictureTuning.expected()` (backlight cap, warm
   colour, low blue light, leveler, dialogue) still apply on top at night as today. Each
   adopted value is written to the notebook (mode, key, old → new) so it is known what changed.
   Otherwise it is the TV: keep the existing repeat back-off (3 restores in 6 h → pause).
5. **Second opinion (teamwork).** Jarvis's risky actions — `TRIM_RAM_SOFT` with background
   kills, `SET_ANIM_TURBO`, `COMFORT_SLEEP_TIMEOUT`, `PROTECT_VOLUME_SAFE` — are not run in
   his turn. They are queued as a proposal for Friday. Friday's existing Gemini turn gets the
   proposal and answers `[REVIEW: ACTION=ok|stop | reason]`; approved ones run right after her
   turn (same place hand-off jobs run). Friday makes no extra Gemini call for a review: if she
   has no Gemini turn this cycle (offline, no key, or no bugs) a code rule decides — run only
   if clearly safe (e.g. RAM below threshold and nothing playing), otherwise skip. Results go
   back to Jarvis via `recordJobResult`.
   For `TRIM_RAM_SOFT` only the background-app kill waits for review; the artwork-cache trim
   stays immediate, so low-RAM protection is never delayed. A rule-added trim (low RAM) is
   reviewed the same way as a Gemini-planned one.
6. **Daily joint report.** Once a day (first idle cycle after 9 AM) build one short Hindi
   report: what both fixed, what they learned (top concrete lessons), what needs the owner
   (open todos with no safe fix, subscriptions expiring). Shown in the Notes sheet and as a
   single toast/notification. It is not spoken aloud. Nothing else changes about per-cycle
   summaries (they are already only stored, not pushed).

## Non-goals

- No new Gemini calls per cycle (approach C). Second opinion rides on Friday's existing call.
- No changes to Private DNS (ControlD HaGeZi stays), the OTA auto-update line in
  `TvGuardianAgent.executeActions`, user data (watched / watchlist), power, or app
  permissions of other apps. (The existing volume-cap and screen-timeout actions stay, but
  only after Friday's review; they are never exercised in on-TV tests.)
- Not removing Live TV channels, only reordering.

## Anti-goals (failure even if it works)

- Agents fighting the owner: re-applying settings the owner chose.
- Making the TV slower while the owner watches (probing, killing apps mid-show).
- Extra chatter: more spoken messages than today.
- Burning Gemini quota or mobile data.

## Constraints

- 1 GB RAM, Android 14, release build (not debuggable), app is the launcher.
- Gemini free key; `postAgentPromptWithWebLookup` already uses thinking (budget 512).
- All agent output parsing is tag-based (`[TAG: ...]`), English in tags, Hindi speech.
- Everything must work offline with safe defaults.

## Approaches considered

- **A. Rules only:** fast, offline, cheap; thinking limited to fixed rules.
- **B. Gemini for every decision:** smartest, but doubles calls, slow, no second opinion offline.
- **C. Hybrid (chosen by owner):** rules for clear cases (quiet-while-watching, dead
  channels, owner-vs-TV changes), Gemini for judgement inside the calls that already exist
  (Friday reviews Jarvis's risky actions; both write the daily report and lessons). Offline,
  rules pick the safe side.

## Left to the builder

- Exact thresholds (batch size, timeouts, pattern rule), file names, where the key-press
  timestamp is recorded, how the report is shown (Notes sheet section + one toast is enough).
- Test on the TV with the "Run Jarvis & Friday" button (Status → Jarvis & Friday notes).
