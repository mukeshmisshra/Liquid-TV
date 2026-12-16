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

    @Test fun soundLabel_matchesModesAndKeepsMusicCleanAtNight() {
        assertTrue(PictureTuning.soundLabel(PictureTuning.MUSIC, night = true).contains("Bass 65"))
        assertFalse(PictureTuning.soundLabel(PictureTuning.MUSIC, night = true).contains("Night Voice+"))
        assertTrue(PictureTuning.soundLabel(PictureTuning.MOVIE, night = true).contains("Night Voice+"))
        assertTrue(PictureTuning.soundLabel(PictureTuning.GAME, night = true).contains("Zero-Delay"))
    }

    @Test fun hdrAndSdrModeMapping_roundTripsAllSevenSlots() {
        val pairs = listOf(
            PictureTuning.MUSIC to 14,
            PictureTuning.STANDARD to 15,
            PictureTuning.VIVID to 16,
            PictureTuning.SPORT to 17,
            PictureTuning.MOVIE to 18,
            PictureTuning.GAME to 19,
            PictureTuning.ENERGY to 20
        )
        for ((sdr, hdr) in pairs) {
            assertEquals(sdr, PictureTuning.baseMode(hdr))
            assertEquals(hdr, PictureTuning.hardwareModeForCurrent(cur = 20, logicalMode = sdr))
            assertEquals(sdr, PictureTuning.hardwareModeForCurrent(cur = 3, logicalMode = sdr))
            assertTrue(PictureTuning.isManaged(hdr))
        }
        assertEquals(6, PictureTuning.hardwareModeForCurrent(cur = 5, logicalMode = PictureTuning.MOVIE))
    }

    @Test fun youtubeMovieScene_routesToMovieNotMusicOrSport() {
        assertTrue(AutoPictureMode.isMovieTitle("com.google.android.youtube.tv", " bumblebee vs optimus prime [4k] transformers scene hdr "))
    }
}
