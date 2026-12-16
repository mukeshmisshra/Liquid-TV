package com.liquidtv.launcher.data

/**
 * Plain decision rules shared by Jarvis and Friday (no Android types, so they are unit-tested).
 */
object TeamRules {

    /** Work that slows the TV down or touches other apps: postponed while a show is playing. */
    val HEAVY = setOf("KILL_BACKGROUND_APPS", "SWEEP_STALE_CACHE", "SYNC_LOCATION_WEATHER", "WEB_SYNC_TECH")

    /** Playing (3) or loading/seeking (2) with the screen on; paused (1) is not watching. */
    fun isWatching(playbackRank: Int, screenOn: Boolean): Boolean = screenOn && playbackRank >= 2

    /** Jarvis actions that change something the owner notices: they run only after Friday's review. */
    val RISKY = setOf("KILL_BACKGROUND_APPS", "SET_ANIM_TURBO", "COMFORT_SLEEP_TIMEOUT", "PROTECT_VOLUME_SAFE")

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
}
