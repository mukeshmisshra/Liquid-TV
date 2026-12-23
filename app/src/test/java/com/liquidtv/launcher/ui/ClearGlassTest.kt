package com.liquidtv.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clear glass leaves reading to the wallpaper: a bright one is dimmed just enough, a dark one not at all. */
class ClearGlassTest {
    private fun contrastOfWhiteOn(gray: Double): Double {
        val v = gray / 255
        val lum = if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        return 1.05 / (lum + 0.05)
    }

    @Test fun `a dark wallpaper stays as it is`() {
        for (b in 0..108) assertEquals(0, LiquidTheme.extraDim(b))
    }

    @Test fun `white text reads on the bright parts of any wallpaper`() {
        for (b in 0..255) {
            val shown = b * (1 - LiquidTheme.extraDim(b) / 255.0)
            assertTrue("bright $b", contrastOfWhiteOn(shown) >= 4.5)
        }
    }

    @Test fun `see-through keeps the colour and changes only how solid it is`() =
        assertEquals(0x802563EB.toInt(), LiquidTheme.withAlpha(0xFF2563EB.toInt(), 0x80))
}
