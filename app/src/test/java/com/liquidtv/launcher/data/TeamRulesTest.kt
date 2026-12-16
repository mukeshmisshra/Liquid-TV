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
}
