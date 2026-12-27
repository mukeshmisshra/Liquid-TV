package com.liquidtv.launcher.data

/**
 * Plain decision rules shared by Jarvis and Friday (no Android types, so they are unit-tested).
 */
object TeamRules {

    /** Work that slows the TV down or touches other apps: postponed while a show is playing. */
    val HEAVY = setOf("KILL_BACKGROUND_APPS", "SWEEP_STALE_CACHE", "SYNC_LOCATION_WEATHER", "CLEAR_OWN_CACHE", "FREE_APP_CACHES")

    /** Playing (3) or loading/seeking (2) with the screen on; paused (1) is not watching. */
    fun isWatching(playbackRank: Int, screenOn: Boolean): Boolean = screenOn && playbackRank >= 2

    fun canCloseApps(sdk: Int): Boolean = sdk < 34

    /** [ways] without the ones this Android ignores. */
    fun possible(ways: List<String>, canCloseApps: Boolean): List<String> = if (canCloseApps) ways else ways - "KILL_BACKGROUND_APPS"

    /** Jarvis actions that change something the owner notices: they run only after Friday's review. */
    val RISKY = setOf("KILL_BACKGROUND_APPS", "COMFORT_SLEEP_TIMEOUT", "PROTECT_VOLUME_SAFE")

    private val REVIEW = Regex("""\[REVIEW:\s*([A-Z_]+)\s*=\s*(ok|stop)\b[^\]]*\]""", RegexOption.IGNORE_CASE)

    /** Friday's verdicts: [REVIEW: ACTION=ok|stop | reason] -> ACTION to approved. */
    fun parseReviews(text: String): Map<String, Boolean> =
        REVIEW.findAll(text).associate { it.groupValues[1].uppercase() to it.groupValues[2].equals("ok", ignoreCase = true) }

    fun stripReviews(text: String): String = text.replace(Regex("""\[REVIEW:[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()

    /** With no review from Friday: only closing background apps on low RAM, and never during a show. */
    fun offlineVerdict(action: String, availMb: Long, thresholdMb: Int, watching: Boolean): Boolean =
        action == "KILL_BACKGROUND_APPS" && availMb < thresholdMb && !watching

    /** Friday's review decides; without one the offline rule does. */
    fun decide(action: String, reviews: Map<String, Boolean>, availMb: Long, thresholdMb: Int, watching: Boolean): Boolean =
        if (watching && action in HEAVY) false else reviews[action] ?: offlineVerdict(action, availMb, thresholdMb, watching)

    /** Splits [actions] into (run now, postpone to the next idle cycle). */
    fun splitHeavy(actions: Set<String>, watching: Boolean): Pair<Set<String>, Set<String>> =
        if (!watching) actions to emptySet() else actions.partition { it !in HEAVY }.let { it.first.toSet() to it.second.toSet() }

    // ---------- when to work ----------

    /** Spacing of background cycles: a sleeping TV needs far fewer checks than one in use. */
    fun cycleIntervalMs(metered: Boolean, screenOn: Boolean): Long = when {
        metered -> if (screenOn) DataSaver.METERED_AGENT_INTERVAL_MS else 2 * DataSaver.METERED_AGENT_INTERVAL_MS
        !screenOn -> 60 * 60_000L
        else -> 15 * 60_000L
    }

    /**
     * A TV that was just switched on is checked when the last check is at least this old, on a phone
     * hotspot too: the regular two hours there could leave the first half hour of use unwatched.
     * What costs data (new shows, Gemini, speed test) keeps its own, longer spacing.
     */
    const val WAKE_CHECK_GAP_MS = 30 * 60_000L

    private const val MIN_THINK_GAP_MS = 45 * 60_000L
    private const val SAME_STATE_THINK_MS = 6 * 3600_000L

    /**
     * Whether an agent should ask Gemini now. It used to ask every 15 minutes whatever had happened;
     * now it asks when the TV's state is one it has not thought about in the last 6 hours, for the
     * daily reflection, or when the owner asked. [blockedUntilMs]: Gemini failed lately (often the
     * day's free quota, which the owner's own questions need too).
     */
    fun shouldAskGemini(
        nowMs: Long,
        lastAskedMs: Long,
        stateAskedMs: Long,
        blockedUntilMs: Long,
        ownerAsked: Boolean,
        reflectionDue: Boolean,
        metered: Boolean
    ): Boolean {
        if (ownerAsked) return true
        if (nowMs < blockedUntilMs) return false
        if (nowMs - lastAskedMs in 0 until MIN_THINK_GAP_MS) return false
        val again = if (metered) SAME_STATE_THINK_MS * 2 else SAME_STATE_THINK_MS
        return reflectionDue || nowMs - stateAskedMs !in 0 until again
    }

    /** Pause after [failures] failed Gemini calls in a row: 30 min, doubling up to 4 hours. */
    fun geminiPauseMs(failures: Int): Long =
        if (failures <= 0) 0L else (30 * 60_000L shl (failures - 1).coerceAtMost(3)).coerceAtMost(4 * 3600_000L)

    /**
     * Whether trending shows are due for a refresh. Best done in the quiet hour
     * before the TV is usually switched on; put off during hours the internet is known to be slow.
     */
    fun contentRefreshDue(ageMs: Long, metered: Boolean, beforeUsualStart: Boolean, slowHour: Boolean): Boolean {
        val hours = when {
            slowHour -> 12
            metered -> 8
            beforeUsualStart -> 2
            else -> 5
        }
        return ageMs < 0 || ageMs >= hours * 3600_000L
    }

    // ---------- what is worth doing ----------

    private const val RETRY_USELESS_MS = 7 * 24 * 3600_000L

    /**
     * Learned verdict on a memory action. Judged by its recent gain, and an action found useless gets
     * another try after a week: the TV changes, and one bad spell used to switch it off for good.
     */
    fun isWorthIt(measuredRuns: Int, recentGainMb: Double, minGainMb: Int, msSinceLastRun: Long): Boolean =
        measuredRuns < 5 || recentGainMb >= minGainMb || msSinceLastRun >= RETRY_USELESS_MS

    /** Newer results count more: a running average that leans 30% on the latest one. */
    fun blendGain(previous: Double?, latestMb: Long): Double = if (previous == null) latestMb.toDouble() else previous * 0.7 + latestMb * 0.3

    private val STATUS_LINE = Regex("""^(AdBlock: |City synced: )|MB RAM free$|^Live trending|^Cleaned \d+ old cache files \(0MB\)""")

    /** The actions Jarvis's instructions to Gemini offer, and the only ones its plan may ask for. */
    val PLAN_ACTIONS = linkedSetOf(
        "ENABLE_ADBLOCK", "SET_ANIM_SNAPPY", "SWEEP_STALE_CACHE", "TRIM_RAM_SOFT", "SYNC_LOCATION_WEATHER", "KEEP_WIFI_AWAKE", "COMFORT_SLEEP_TIMEOUT", "PROTECT_VOLUME_SAFE"
    )

    /** "SWEEP_STALE_CACHE, none" from Gemini's [AGENT_ACTIONS: …] tag as a set of known actions. */
    fun plannedActions(list: String): Set<String> = list.split(',').map { it.trim().uppercase() }.filter { it in PLAN_ACTIONS }.toSet()

    /** The lines that say something was changed, without the ones that only state how things are. */
    fun realWork(lines: List<String>): List<String> = lines.filterNot { STATUS_LINE.containsMatchIn(it) }

    /**
     * Days until free storage falls to [floorMb], from one reading per day (day number to free MB);
     * null while it isn't clearly shrinking, there are under 4 days of readings, or it is over a month off.
     */
    fun daysUntilFull(samples: List<Pair<Long, Long>>, floorMb: Long): Int? {
        val s = samples.sortedBy { it.first }
        if (s.size < 4 || s.last().first - s.first().first < 4) return null
        val mx = s.map { it.first.toDouble() }.average()
        val my = s.map { it.second.toDouble() }.average()
        val slope = s.sumOf { (it.first - mx) * (it.second - my) } / s.sumOf { (it.first - mx) * (it.first - mx) }
        if (slope > -20.0) return null
        val days = (s.last().second - floorMb) / -slope
        return days.takeIf { it <= 30 }?.coerceAtLeast(0.0)?.toInt()
    }

    // ---------- the owner's questions ----------

    private val AGENT_NAME = Regex("""\b(jarvis|friday|agents?)\b|जार्विस|जर्विस|फ्राइडे|फ़्राइडे|एजेंट""", RegexOption.IGNORE_CASE)
    private val DID_WHAT = Regex("""\bkya\s+(kya\s+)?(kiya|kia|theek|thik|fix)|\bwhat\s+(did|has|have|do|does)\s+(the\s+)?(jarvis|friday|agents?)\b|क्या\s+(क्या\s+)?(किया|ठीक)|\breport\b|रिपोर्ट""", RegexOption.IGNORE_CASE)
    // "haal hi me" (recently) is about shows, not about how the TV is doing.
    private val TV_HEALTH = Regex("""\b(tv|t v)\s+(ki|ka|ke|health|report)\b.*?(\b(report|health|sehat)\b|\bhaal\b(?!\s+hi))|\btv\s+(report|health)\b|(टीवी|tv)\s+(की|का)\s+(रिपोर्ट|सेहत|हाल(?!\s*ही)(?![\p{L}\p{M}]))""", RegexOption.IGNORE_CASE)
    private val ABOUT_A_FILM = Regex("""iron\s*man|avengers|marvel|movie|film|आयरन|फ़िल्म|फिल्म|मूवी""", RegexOption.IGNORE_CASE)

    private val RECORD = Regex("""\b(bharosa|bharose|record|rikard|trust|kitne number|kitne marks|galti|galtiyan)\b|भरोस|रिकॉर्ड|रिकार्ड|कितने नंबर|कितने मार्क्स|गलती|गलतियाँ""", RegexOption.IGNORE_CASE)

    /** "Jarvis aur Friday par kitna bharosa karu?": answered from their own record. */
    fun asksForRecord(q: String): Boolean = AGENT_NAME.containsMatchIn(q) && RECORD.containsMatchIn(q) && !ABOUT_A_FILM.containsMatchIn(q)

    /** "Jarvis ne kya kiya?", "TV ki report batao": answered from the agents' own report. */
    fun asksForReport(q: String): Boolean =
        !ABOUT_A_FILM.containsMatchIn(q) && (AGENT_NAME.containsMatchIn(q) && DID_WHAT.containsMatchIn(q) || TV_HEALTH.containsMatchIn(q))
}
