# Jarvis & Friday: Six Skills Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give Jarvis and Friday six new skills: internet health, staying quiet while the owner watches, dead Live TV channels, telling owner-vs-TV picture changes apart, a second opinion before risky actions, and a daily joint report.

**Architecture:** Approach C (hybrid). Each decision rule is a pure Kotlin function in a small file under `data/`, covered by JVM unit tests. Android I/O (network probes, Settings, prefs) wraps those functions. Gemini judgement only rides on the calls that already exist: Friday's turn reviews Jarvis's risky actions.

**Tech Stack:** Kotlin, Android 14 (minSdk as in `app/build.gradle*`), org.json, coroutines, JUnit 4 (new, test-only).

**Spec:** `docs/superpowers/specs/2026-12-16-agent-skills-design.md`

## Global Constraints

- Never touch Private DNS, the `ota_disable_automatic_update` line in `TvGuardianAgent.executeActions`, watched/watchlist data, power, or other apps' permissions.
- No new Gemini calls per cycle.
- Live TV channels are only reordered, never removed.
- Probing only when the TV is idle and `DataSaver.isMetered(context)` is false.
- The daily report is not spoken.
- Tags in English (`[TAG: ...]`). Speech and report in Devanagari Hindi.
- Build: `cd LiquidTV && export JAVA_HOME=~/dev-tools/jdk/amazon-corretto-17.jdk/Contents/Home ANDROID_HOME=~/dev-tools/android-sdk && ~/dev-tools/gradle-8.9/bin/gradle <task> -q`.
- On-TV tests never change real volume, sleep timeout or power, and never mark watched.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. No push.

## Review Focus

1. **Owner opens the picture menu but changes nothing, then the TV drifts on its own.** This must not be adopted as an owner change. The rule needs a key press in the settings UI after the last apply **and** drift; the TV-only case stays on back-off. Test: `ownerChanged_requiresKeyAfterApply` (Task 4).
2. **Live TV list while every probe fails (internet down).** Channels must not all be marked dead. Probes are skipped when the network is not validated. Test: `channelHealth_noProbeWhenOffline` (Task 3).
3. **Low RAM while a show is playing.** The artwork trim still runs at once. Background kills wait. Test: `splitHeavy_lowMemoryWhileWatching` (Task 2).
4. **Friday's reply has no `[REVIEW]` tag for a proposal.** That proposal falls back to the offline rule. It is neither run blindly nor lost. Test: `reviewMissing_usesOfflineRule` (Task 5).
5. **The daily report must fire only once a day.** This holds when the TV is off at 9 AM and turned on at 11 AM, and when the clock crosses midnight. Test: `reportDue_onceAfterNine` (Task 6).

---

### Task 0: Unit-test setup

**Files:**
- Modify: `app/build.gradle*` (add `testImplementation("junit:junit:4.13.2")`)
- Test: `app/src/test/java/com/liquidtv/launcher/data/SmokeTest.kt`

- [ ] **Step 1:** Add the dependency, plus a test `smoke() { assertEquals(2, 1 + 1) }`.
- [ ] **Step 2:** Run `gradle testReleaseUnitTest`. Expected: BUILD SUCCESSFUL, 1 test passed.
- [ ] **Step 3:** Commit with message "Add JVM unit tests".

### Task 1: Internet health (Jarvis)

**Files:**
- Create: `app/src/main/java/com/liquidtv/launcher/data/NetHealth.kt`
- Modify: `data/AgentBrain.kt`, `data/TvGuardianAgent.kt`
- Test: `app/src/test/java/com/liquidtv/launcher/data/NetHealthTest.kt`

**Interfaces:**
- Produces:
  - `NetHealth.slowHours(samplesByHour: Map<Int, List<Int>>, minSamples: Int = 5, ratio: Double = 0.5): List<Int>`. The samples are kbps.
  - `suspend NetHealth.measure(context): Sample?`, where `data class Sample(latencyMs: Int, kbps: Int)`.
  - `AgentBrain.recordNetSample(context, hour: Int, kbps: Int)` and `AgentBrain.netSamples(context): Map<Int, List<Int>>`. These keep the last 10 samples per hour.

- [ ] **Step 1: Write the failing tests.**
  - `slowHours_flagsHourBelowHalfMedian`: hours 0..20 hold five samples of 10000 each, and hour 21 holds five samples of 4000. The expected result is `[21]`.
  - `slowHours_needsFiveSamples`: hour 21 holds only four samples of 4000. The expected result is `[]`.
- [ ] **Step 2:** Run `gradle testReleaseUnitTest`. Expected: FAIL (unresolved `NetHealth`).
- [ ] **Step 3: Implement.**
  - `slowHours` compares the median of each hour that has at least `minSamples` samples with the median of all samples.
  - `measure` times a GET to `https://www.google.com/generate_204` (4 s timeout) for the latency.
  - It then times a 256 KB download from `https://speed.cloudflare.com/__down?bytes=262144` (8 s timeout) for the kbps.
  - `measure` returns null when either request fails.
  - On a metered network (`DataSaver.isMetered`) it skips the download and records the latency only.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5: Wire it into Jarvis.**
  - In `runOptimizationCycle`, when online and not watching (Task 2), measure and record.
  - Add a line `Internet: <kbps>kbps, <ms>ms; slow hours: [..]` to `diag.reportText`.
  - When `slowHours` is not empty and `AgentBrain.shouldMentionAlert(context, "net_slow_<hours>")`, append to the summary: `"Wi-Fi अक्सर <h> बजे धीमा रहता है (<kbps> kbps)।"`.
- [ ] **Step 6:** Build, then commit with message "Jarvis measures internet health".

### Task 2: Quiet while watching (Jarvis)

**Files:**
- Create: `data/TeamRules.kt`
- Modify: `MediaWatchService.kt`, `data/TvGuardianAgent.kt`, `data/TvContentOptimizerAgent.kt`
- Test: `TeamRulesTest.kt`

**Interfaces:**
- Produces:
  - `MediaWatchService.playbackRank: Int`, a companion `@Volatile` field set in `report()` from `activityRank`.
  - `TeamRules.isWatching(playbackRank: Int, screenOn: Boolean): Boolean`. It is true when the screen is on and the rank is 2 or more.
  - `TeamRules.HEAVY = setOf("KILL_BACKGROUND_APPS", "SWEEP_STALE_CACHE", "SYNC_LOCATION_WEATHER", "WEB_SYNC_TECH")`.
  - `TeamRules.splitHeavy(actions: Set<String>, watching: Boolean): Pair<Set<String>, Set<String>>`. It returns the actions to run now and the actions to postpone.
- Consumes: the new action `KILL_BACKGROUND_APPS`. Split it out of `TRIM_RAM_SOFT` in `executeActions`: `TRIM_RAM_SOFT` keeps only the artwork trim, and `KILL_BACKGROUND_APPS` keeps the kill and its `isKillBackgroundWorthIt` guard. `buildEffectiveActions` adds both when RAM is low.

- [ ] **Step 1: Write the failing tests.**
  - `splitHeavy_lowMemoryWhileWatching`: the input is `{TRIM_RAM_SOFT, KILL_BACKGROUND_APPS}` with watching set to true. The expected result is now `{TRIM_RAM_SOFT}` and postponed `{KILL_BACKGROUND_APPS}`.
  - `splitHeavy_idleRunsAll`: with watching set to false, everything runs now.
  - `isWatching_pausedIsNotWatching`: rank 1 returns false.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3:** Implement `TeamRules` and `playbackRank`. In the Jarvis cycle, run only the actions in `now`. In Friday's content upkeep (step 4 of `runPartnerCycle`), skip catalog, web intel and wallpaper while watching.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5:** Build, then commit with message "Jarvis stays quiet while a show is playing".

### Task 3: Dead Live TV channels (Friday)

**Files:**
- Create: `data/ChannelHealth.kt`
- Modify: `data/LiveTvRepository.kt` (sorting), `data/TvContentOptimizerAgent.kt`
- Test: `ChannelHealthTest.kt`

**Interfaces:**
- Produces:
  - `ChannelHealth.next(fails: Map<String, Int>, url: String, ok: Boolean): Map<String, Int>`. A success removes the entry. A failure adds 1.
  - `ChannelHealth.isDead(fails: Map<String, Int>, url: String): Boolean`. It is true at 3 or more.
  - `suspend ChannelHealth.probeBatch(context, channels: List<LiveChannel>, batch: Int = 15): Int`. It returns the number checked. The state is stored in `filesDir/livetv/health.json`, together with a cursor so that each run continues where the last one stopped.
  - `ChannelHealth.deadUrls(context): Set<String>`.
- The probe is a GET with `Range: bytes=0-1023` and 4 s connect/read timeouts. It counts as OK for HTTP 200, 206 or 3xx followed to 2xx.

- [ ] **Step 1: Write the failing tests.**
  - `threeFailsIsDead`: three calls to `next(fail)` give `isDead == true`.
  - `successClears`: two fails followed by one success give `isDead == false` and no entry left.
  - `channelHealth_noProbeWhenOffline`: `ChannelHealth.shouldProbe(validated = false, metered = false, watching = false) == false`, and `shouldProbe(true, false, false) == true`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Friday calls `probeBatch` in step 4 of `runPartnerCycle` when `shouldProbe(...)` is true.
  - `LiveTvRepository`'s list sort (line ~153) adds a first key `url in deadUrls` (dead last), read once per `load`.
  - When the number of dead channels grows, Friday adds a notebook done line `"Live TV: N dead channels moved down"`.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5:** Build, then commit with message "Friday moves dead Live TV channels down".

### Task 4: Owner vs TV picture changes (Friday)

The spec's "key press in the 2 minutes before the drift was first seen" cannot work as written, because the scan runs only every 15 min. The rule below is the builder's refinement of the same intent.

**Files:**
- Modify: `RemoteButtonService.kt`, `PictureTuning.kt`, `data/BugHunter.kt`
- Test: `PictureOwnerTest.kt`

**Interfaces:**
- Produces:
  - `RemoteButtonService.lastSettingsKeyMs: Long`, a companion `@Volatile` field. It is set in `onKeyEvent` when the last `TYPE_WINDOW_STATE_CHANGED` package is in `SETTINGS_UI_PACKAGES`.
  - `PictureTuning.lastApplyMs: Long`, set in `applyFor` whenever a value was written.
  - `PictureTuning.ownerChanged(lastSettingsKeyMs: Long, lastApplyMs: Long): Boolean = lastSettingsKeyMs > lastApplyMs`.
  - `PictureTuning.adoptOwnerValues(c, mode): List<String>`. It stores the live values of the drifted keys as per-mode overrides in prefs `picture_owner_overrides` (JSON `{mode: {key: value}}`) and returns lines like `"backlight 60->45"`.
  - `expected()` applies the overrides **before** the night rules, so the night rules still apply on top.

- [ ] **Step 1: Find the picture-menu package.** Open the TV's picture settings by hand (Settings → Picture). Run `adb shell dumpsys window | grep mCurrentFocus`. Put the package(s) seen there into `SETTINGS_UI_PACKAGES`, along with `com.android.tv.settings`. Change nothing on the TV.
- [ ] **Step 2: Write the failing tests.**
  - `ownerChanged_requiresKeyAfterApply`: `(0, 1000)` gives false and `(2000, 1000)` gives true.
  - `overridesBeforeNightRules`: a pure helper `PictureTuning.merge(base: Map<String, Int>, overrides: Map<String, Int>): Map<String, Int>` takes overrides over base. This test needs `expected` to be refactored to use `merge` first.
- [ ] **Step 3:** Run the tests. Expected: FAIL.
- [ ] **Step 4: Implement.** In `BugHunter.scan` step 3, handle drift that passes `ownerChanged` before the repeat back-off: call `adoptOwnerValues`, put each returned line into the notebook done list as `"Kept owner's picture choice (mode M): <line>"`, and do not raise an issue.
- [ ] **Step 5:** Run the tests. Expected: PASS.
- [ ] **Step 6:** Build, then commit with message "Friday keeps the owner's own picture changes".

### Task 5: Second opinion (teamwork)

**Files:**
- Modify: `data/TeamRules.kt`, `data/AgentTeam.kt`, `data/TvGuardianAgent.kt`, `data/TvContentOptimizerAgent.kt`, `data/CatalogRepository.kt` (Friday prompt)
- Test: `TeamRulesTest.kt`

**Interfaces:**
- Produces:
  - `TeamRules.RISKY = setOf("KILL_BACKGROUND_APPS", "SET_ANIM_TURBO", "COMFORT_SLEEP_TIMEOUT", "PROTECT_VOLUME_SAFE")`.
  - `TeamRules.parseReviews(text: String): Map<String, Boolean>`. It parses `[REVIEW: ACTION=ok|stop | reason]` (several allowed).
  - `TeamRules.offlineVerdict(action: String, availMb: Long, thresholdMb: Int, watching: Boolean): Boolean`. Only `KILL_BACKGROUND_APPS` can return true, and only when `availMb < thresholdMb && !watching`. Every other action returns false.
  - `AgentTeam.propose(context, actions: Set<String>, why: String)` and `AgentTeam.takeProposals(context): Set<String>`.
  - `AgentTeam.recordReviews(context, reviews: Map<String, Boolean>)` and `AgentTeam.takeReviews(context): Map<String, Boolean>`.

- [ ] **Step 1: Write the failing tests.**
  - `parseReviews_okAndStop`: `"[REVIEW: KILL_BACKGROUND_APPS=ok | low ram] [REVIEW: SET_ANIM_TURBO=stop]"` gives `{KILL_BACKGROUND_APPS: true, SET_ANIM_TURBO: false}`.
  - `reviewMissing_usesOfflineRule`: for an action with no review, `decide(action, reviews = emptyMap(), availMb = 200, threshold = 260, watching = false)` is true for `KILL_BACKGROUND_APPS` and false for `PROTECT_VOLUME_SAFE`. `decide` is a pure `TeamRules.decide(...)`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Jarvis: the risky actions in `now` are removed and sent to `propose`.
  - Friday's snapshot lists them as `"Jarvis proposes: X (why) — answer [REVIEW: X=ok|stop | reason]"`. Add one sentence to her system prompt explaining REVIEW.
  - Parse and `recordReviews` after her reply, and strip the tags from her speech.
  - After Friday returns, Jarvis runs the risky actions for which `decide` is true, through `executeActions`. Each result goes back with `recordJobResult(context, "Jarvis", action, ...)`.
  - Friday makes no extra Gemini call.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5:** Build, then commit with message "Risky Jarvis actions need Friday's OK".

### Task 6: Daily joint report

**Files:**
- Create: `data/DailyReport.kt`
- Modify: `data/AgentNotebook.kt` (fields `dailyReport`, `dailyReportAtMs`), `data/TvGuardianAgent.kt`, `MainActivity.kt` (Notes sheet section + one toast)
- Test: `DailyReportTest.kt`

**Interfaces:**
- Produces:
  - `DailyReport.isDue(lastAtMs: Long, now: java.util.Calendar): Boolean`. It is true when now is 09:00 or later and `lastAtMs` falls on an earlier calendar day.
  - `DailyReport.build(fixed: List<String>, lessons: List<String>, needsOwner: List<String>): String`. Each list gives at most 3 lines, in Hindi with fixed headings `"कल क्या ठीक किया:"`, `"क्या सीखा:"` and `"आपकी ज़रूरत:"`. A heading with nothing under it is omitted. When all three are empty the text is `"सब ठीक चल रहा है, आपकी कोई ज़रूरत नहीं।"`.
  - `AgentNotebook.setDailyReport(context, text)`, `AgentNotebookSnapshot.dailyReport`, `dailyReportAtMs`.

- [ ] **Step 1: Write the failing tests.**
  - `reportDue_onceAfterNine`: with now at 08:59 the result is false. With now at 11:00 and last time yesterday it is true. With now at 11:00 and last time today at 09:30 it is false. With now at 00:30 and last time yesterday it is false.
  - `build_omitsEmptySections`: `build(listOf("Wi-Fi ठीक"), emptyList(), emptyList())` contains `"कल क्या ठीक किया:"` and does not contain `"आपकी ज़रूरत:"`.
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - At the end of `runOptimizationCycle`, when `isDue` and not watching, build the report:
    - `fixed` is the notebook done items from the last 24 h.
    - `lessons` is the top 3 `AgentBrain.lessons` by confidence.
    - `needsOwner` is the open todos plus subscription alerts.
  - Save it with `setDailyReport`.
  - `MainActivity` shows it as the first section `"आज की रिपोर्ट"` in the Jarvis & Friday Notes sheet, and shows one `Toast.LENGTH_LONG` the first time it sees a new `dailyReportAtMs`.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5:** Build, then commit with message "Daily joint report from Jarvis and Friday".

### Task 7: On-TV check

- [ ] Install with `adb -s 10.44.216.247:44247 install -r app/build/outputs/apk/release/app-release.apk`. Bring LiquidTV to the front, then open Status → Jarvis & Friday notes → Run Jarvis & Friday.
- [ ] Check `logcat -s LiquidTV_Agent LiquidTV_Agent2`. The internet line must appear in Jarvis's telemetry, there must be no crash, and Friday must report that she probed channels.
- [ ] Play a YouTube video, then run again. The log must show the heavy actions postponed.
- [ ] Open the Live TV tab. It must load, and its order must not change for channels that are alive.
- [ ] Do not test the volume, sleep or picture-adopt paths on the TV. Write down what was not exercised.
