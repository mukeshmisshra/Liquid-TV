package com.liquidtv.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureOwnerTest {
    @Test fun ownerChanged_requiresKeyAfterApply() {
        assertFalse(PictureTuning.ownerChanged(lastSettingsKeyMs = 0, lastApplyMs = 1000, lastCleanScanMs = 0))
        assertTrue(PictureTuning.ownerChanged(lastSettingsKeyMs = 2000, lastApplyMs = 1000, lastCleanScanMs = 0))
    }

    @Test fun overridesBeforeNightRules() {
        val merged = PictureTuning.merge(mapOf("a" to 1, "b" to 2), mapOf("b" to 5, "c" to 9))
        assertEquals(mapOf("a" to 1, "b" to 5), merged)
    }

    @Test fun ownerChanged_settingsVisitCountsOnce() {
        // A clean scan (or an adoption) after the visit uses it up: later TV drift is the TV's.
        assertFalse(PictureTuning.ownerChanged(lastSettingsKeyMs = 2000, lastApplyMs = 1000, lastCleanScanMs = 3000))
        assertTrue(PictureTuning.ownerChanged(lastSettingsKeyMs = 4000, lastApplyMs = 1000, lastCleanScanMs = 3000))
    }

    @Test fun newOwnerValues_skipsAlreadyKept() {
        val live = mapOf("backlight" to 80, "contrast" to 50)
        val want = mapOf("backlight" to 40, "contrast" to 45)
        assertEquals(mapOf("contrast" to 50), PictureTuning.newOwnerValues(live, want, stored = mapOf("backlight" to 80)))
    }
}
