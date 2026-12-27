package com.liquidtv.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The page stops at the start of a section, never with a hero cut in half. */
class PageSnapTest {
    // Greeting + hero, pinned apps, three poster rows; a 640 px high page.
    private val tops = listOf(0, 390, 590, 840, 1090)
    private val viewport = 640
    private val maxScroll = 700

    private fun snap(scrollY: Int, delta: Int, top: Int, bottom: Int) =
        snappedScroll(scrollY, delta, top, bottom, tops, viewport, maxScroll)

    @Test fun `a visible card moves nothing`() = assertEquals(0, snap(0, 0, 440, 540))

    @Test fun `going down past the hero hides all of it, not half`() =
        assertEquals(390, snap(0, 185, 630, 800))

    @Test fun `going down never hides the focused row's own heading`() {
        // The next section start would be the row below the focused one: keep Android's own scroll.
        assertEquals(230, snap(390, 230, 630, 1230))
    }

    @Test fun `going down stops at the end of the page`() =
        assertEquals(300, snap(390, 300, 1130, 1300))

    @Test fun `the trending part is a screen that stays still`() {
        fun own(scrollY: Int, delta: Int, top: Int, max: Int = 1090) = snappedScroll(scrollY, delta, top, top + 170, tops, viewport, max, ownScreen = 1090 until 1560)
        // From the row above onto its filters: all of it comes into view, though a few pixels would do.
        assertEquals(1090 - 840, own(840, 12, 1100))
        // Its two rows, down and up again: nothing moves.
        assertEquals(0, own(1090, 0, 1180))
        assertEquals(0, own(1090, 40, 1400))
        assertEquals("not past the end of the page", 700 - 590, own(590, 12, 1100, max = 700))
        // On down to the row below it, and back: that one scrolls like any other row.
        assertEquals(120, own(1090, 120, 1600, max = 1210))
        assertEquals(1090 - 1210, own(1210, 0, 1400, max = 1210))
        // Back up out of it: as anywhere else.
        assertEquals(840 - 1090, own(1090, 870 - 1090, 896))
    }

    @Test fun `going up shows the row's heading`() =
        assertEquals(590 - 700, snap(700, 630 - 26 - 700, 630, 800))

    @Test fun `going up to the hero's buttons shows the whole hero`() =
        assertEquals(-390, snap(390, 300 - 26 - 390, 300, 340))

    @Test fun `without sections the page scrolls as Android asks`() =
        assertEquals(185, snappedScroll(0, 185, 630, 800, emptyList(), viewport, maxScroll))
}
