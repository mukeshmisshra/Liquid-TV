package com.liquidtv.launcher.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroArtTest {
    @Test fun `wide art fills the frame and is cut evenly at the sides`() =
        assertArrayEquals(intArrayOf(50, 0, 590, 300), HeroArtView.coverCrop(640, 300, 540, 300))

    @Test fun `art taller than the frame is cut evenly at top and bottom`() =
        assertArrayEquals(intArrayOf(0, 60, 640, 420), HeroArtView.coverCrop(640, 480, 1280, 720))

    @Test fun `the cut keeps the frame's shape and stays inside the picture`() {
        for (bw in listOf(300, 480, 640, 1280)) for (bh in listOf(169, 300, 360, 720)) {
            val (l, t, r, b) = HeroArtView.coverCrop(bw, bh, 437, 238)
            assertTrue(l >= 0 && t >= 0 && r <= bw && b <= bh)
            assertEquals(437.0 / 238, (r - l).toDouble() / (b - t), 0.03)
        }
    }

    @Test fun `the sweep starts at the old picture and ends at the new one without turning back`() {
        assertEquals(0f, HeroArtView.eased(0f), 0f)
        assertEquals(1f, HeroArtView.eased(1f), 0f)
        val steps = (0..100).map { HeroArtView.eased(it / 100f) }
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test fun `only a stuttering TV loses the glass`() {
        assertFalse(HeroArtView.tooSlow(54, 900))
        assertFalse(HeroArtView.tooSlow(27, 900))
        assertTrue(HeroArtView.tooSlow(15, 900))
        assertFalse(HeroArtView.tooSlow(0, 0))
    }
}
