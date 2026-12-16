package com.liquidtv.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureOwnerTest {
    @Test fun ownerChanged_requiresKeyAfterApply() {
        assertFalse(PictureTuning.ownerChanged(lastSettingsKeyMs = 0, lastApplyMs = 1000))
        assertTrue(PictureTuning.ownerChanged(lastSettingsKeyMs = 2000, lastApplyMs = 1000))
    }

    @Test fun overridesBeforeNightRules() {
        val merged = PictureTuning.merge(mapOf("a" to 1, "b" to 2), mapOf("b" to 5, "c" to 9))
        assertEquals(mapOf("a" to 1, "b" to 5), merged)
    }
}
