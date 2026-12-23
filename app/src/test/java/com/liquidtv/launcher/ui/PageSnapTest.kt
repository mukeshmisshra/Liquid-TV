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

    @Test fun `going up shows the row's heading`() =
        assertEquals(590 - 700, snap(700, 630 - 26 - 700, 630, 800))

    @Test fun `going up to the hero's buttons shows the whole hero`() =
        assertEquals(-390, snap(390, 300 - 26 - 390, 300, 340))

    @Test fun `without sections the page scrolls as Android asks`() =
        assertEquals(185, snappedScroll(0, 185, 630, 800, emptyList(), viewport, maxScroll))
}
