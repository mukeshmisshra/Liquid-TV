package com.liquidtv.launcher.data

/**
 * Plain decision rules shared by Jarvis and Friday (no Android types, so they are unit-tested).
 */
object TeamRules {

    /** Work that slows the TV down or touches other apps: postponed while a show is playing. */
    val HEAVY = setOf("KILL_BACKGROUND_APPS", "SWEEP_STALE_CACHE", "SYNC_LOCATION_WEATHER", "WEB_SYNC_TECH")

    /** Playing (3) or loading/seeking (2) with the screen on; paused (1) is not watching. */
    fun isWatching(playbackRank: Int, screenOn: Boolean): Boolean = screenOn && playbackRank >= 2

    /** Splits [actions] into (run now, postpone to the next idle cycle). */
    fun splitHeavy(actions: Set<String>, watching: Boolean): Pair<Set<String>, Set<String>> =
        if (!watching) actions to emptySet() else actions.partition { it !in HEAVY }.let { it.first.toSet() to it.second.toSet() }
}
