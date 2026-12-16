package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamRulesTest {
    @Test fun splitHeavy_lowMemoryWhileWatching() {
        val (now, later) = TeamRules.splitHeavy(setOf("TRIM_RAM_SOFT", "KILL_BACKGROUND_APPS"), watching = true)
        assertEquals(setOf("TRIM_RAM_SOFT"), now)
        assertEquals(setOf("KILL_BACKGROUND_APPS"), later)
    }

    @Test fun splitHeavy_idleRunsAll() {
        val all = setOf("TRIM_RAM_SOFT", "KILL_BACKGROUND_APPS", "SWEEP_STALE_CACHE", "SYNC_LOCATION_WEATHER")
        val (now, later) = TeamRules.splitHeavy(all, watching = false)
        assertEquals(all, now)
        assertTrue(later.isEmpty())
    }

    @Test fun isWatching_pausedIsNotWatching() {
        assertFalse(TeamRules.isWatching(playbackRank = 1, screenOn = true))
        assertTrue(TeamRules.isWatching(playbackRank = 3, screenOn = true))
        assertTrue(TeamRules.isWatching(playbackRank = 2, screenOn = true))
        assertFalse(TeamRules.isWatching(playbackRank = 3, screenOn = false))
    }

    @Test fun parseReviews_okAndStop() = assertEquals(
        mapOf("KILL_BACKGROUND_APPS" to true, "SET_ANIM_TURBO" to false),
        TeamRules.parseReviews("ठीक है [REVIEW: KILL_BACKGROUND_APPS=ok | low ram] [REVIEW: SET_ANIM_TURBO=stop]")
    )

    @Test fun reviewMissing_usesOfflineRule() {
        assertTrue(TeamRules.decide("KILL_BACKGROUND_APPS", emptyMap(), availMb = 200, thresholdMb = 260, watching = false))
        assertFalse(TeamRules.decide("PROTECT_VOLUME_SAFE", emptyMap(), availMb = 200, thresholdMb = 260, watching = false))
        assertFalse(TeamRules.decide("KILL_BACKGROUND_APPS", emptyMap(), availMb = 200, thresholdMb = 260, watching = true))
        assertFalse(TeamRules.decide("KILL_BACKGROUND_APPS", mapOf("KILL_BACKGROUND_APPS" to false), availMb = 200, thresholdMb = 260, watching = false))
        assertTrue(TeamRules.decide("SET_ANIM_TURBO", mapOf("SET_ANIM_TURBO" to true), availMb = 500, thresholdMb = 260, watching = false))
    }

    @Test fun speakToUser_dropsCutOffTag() = assertEquals(
        "RAM 276MB है।",
        AgentTeam.speakToUser("RAM 276MB है। [NOTE_WORKING: Monitoring PICTURE_DRIFT_RE")
    )

    @Test fun decide_neverClosesAppsDuringAShow() =
        assertFalse(TeamRules.decide("KILL_BACKGROUND_APPS", mapOf("KILL_BACKGROUND_APPS" to true), availMb = 200, thresholdMb = 260, watching = true))
}
