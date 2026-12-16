package com.liquidtv.launcher.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelHealthTest {
    private val u = "http://x/live.m3u8"

    @Test fun threeFailsIsDead() {
        var m = emptyMap<String, Int>()
        repeat(3) { m = ChannelHealth.next(m, u, ok = false) }
        assertTrue(ChannelHealth.isDead(m, u))
    }

    @Test fun successClears() {
        var m = emptyMap<String, Int>()
        repeat(2) { m = ChannelHealth.next(m, u, ok = false) }
        m = ChannelHealth.next(m, u, ok = true)
        assertFalse(ChannelHealth.isDead(m, u))
        assertFalse(m.containsKey(u))
    }

    @Test fun channelHealth_noProbeWhenOffline() {
        assertFalse(ChannelHealth.shouldProbe(validated = false, metered = false, watching = false))
        assertTrue(ChannelHealth.shouldProbe(validated = true, metered = false, watching = false))
        assertFalse(ChannelHealth.shouldProbe(validated = true, metered = true, watching = false))
        assertFalse(ChannelHealth.shouldProbe(validated = true, metered = false, watching = true))
    }

    @Test fun allFailedBatchIsIgnored() {
        val before = mapOf(u to 2)
        val after = ChannelHealth.applyBatch(before, listOf(u to false, "http://y" to false))
        assertTrue(after == before)
        val mixed = ChannelHealth.applyBatch(before, listOf(u to false, "http://y" to true))
        assertTrue(ChannelHealth.isDead(mixed, u))
    }
}
