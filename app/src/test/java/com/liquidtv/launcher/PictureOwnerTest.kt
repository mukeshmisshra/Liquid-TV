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

    @Test fun soundLabel_saysWhatIsSet_andAtmosOnlyWhereItCanBe() {
        val music = PictureTuning.soundOf(PictureTuning.MUSIC)
        assertEquals("Dolby Music · Bass 65", PictureTuning.soundLabel(music, atmosApp = false))
        assertEquals("Dolby Movie · Voice Low · Bass 55 · Atmos ready",
            PictureTuning.soundLabel(PictureTuning.soundOf(PictureTuning.MOVIE), atmosApp = true))
        // The owner's own value shows, and Atmos switched off is said so.
        assertEquals("Dolby Music · Bass 70 · Atmos off",
            PictureTuning.soundLabel(music + mapOf("sound_bass" to 70, "sound_advanced_dolby_atmos" to 0), atmosApp = true))
        assertTrue(AutoPictureMode.canSendAtmos("com.netflix.ninja"))
        assertFalse(AutoPictureMode.canSendAtmos("com.google.android.youtube.tv"))
        assertFalse(AutoPictureMode.canSendAtmos(null))
    }

    private fun at(h: Int, m: Int) = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m)
    }

    @Test fun evening_dimsInSmallStepsAndMeetsTheNight() {
        assertEquals(0, PictureTuning.eveningStep(at(18, 59)))
        assertEquals(1, PictureTuning.eveningStep(at(19, 0)))
        assertEquals(12, PictureTuning.eveningStep(at(21, 59)))
        assertEquals(0, PictureTuning.eveningStep(at(22, 0)))
        fun light(step: Int, v: Int = 100, hdr: Boolean = false, own: Boolean = false) =
            PictureTuning.dimmed(v, night = false, evening = step, hdr = hdr, ownerSet = own)
        assertEquals(100, light(0))
        val steps = (0..PictureTuning.EVENING_STEPS).map { light(it) }
        assertTrue(steps.zipWithNext().all { (a, b) -> a - b in 1..3 })
        assertEquals(PictureTuning.dimmed(100, night = true, evening = 0, hdr = false, ownerSet = false), steps.last())
        assertEquals(85, light(12, hdr = true))
        // Movie's own 90 waits until the evening comes below it; the owner's own light stays until night.
        assertEquals(90, light(4, v = 90))
        assertEquals(95, light(12, v = 95, own = true))
        assertEquals(75, PictureTuning.dimmed(95, night = true, evening = 0, hdr = false, ownerSet = true))
    }

    @Test fun nightBass_isLowerAndTheOwnersNightChoiceIsKept() {
        assertEquals(55, PictureTuning.nightBass(65))
        assertEquals(45, PictureTuning.nightBass(50))
        assertEquals(40, PictureTuning.nightBass(40))
        for (v in 0..90) assertEquals(v, PictureTuning.nightBass(PictureTuning.dayBass(v)))
    }

    @Test fun nightValuesLeftInTheMorning_areNotTheOwners() {
        val night = mapOf("picture_backlight" to 75, "picture_color_temperature" to 3, "picture_contrast" to 55)
        assertTrue(PictureTuning.notOurs(night, listOf(night)).isEmpty())
        // Only what the owner really moved counts.
        assertEquals(mapOf("picture_contrast" to 60), PictureTuning.notOurs(night + ("picture_contrast" to 60), listOf(night)))
        // Warm picked by day, after LiquidTV wrote the day's values, is theirs.
        val day = mapOf("picture_backlight" to 100, "picture_color_temperature" to 2)
        assertEquals(mapOf("picture_color_temperature" to 3), PictureTuning.notOurs(day + ("picture_color_temperature" to 3), listOf(day)))
    }

    @Test fun oldNightLeftovers_areUndone_ownChoicesStay() {
        assertEquals(mapOf("picture_contrast" to 60), PictureTuning.withoutNightLeftovers(
            mapOf("picture_backlight" to 75, "picture_color_temperature" to 3, "picture_contrast" to 60)))
        val own = mapOf("picture_backlight" to 80, "picture_color_temperature" to 3)
        assertEquals(own, PictureTuning.withoutNightLeftovers(own))
    }

    @Test fun liveChannels_getTheirOwnMode() {
        fun mode(group: String) = AutoPictureMode.liveKind(group)?.mode
        assertEquals(PictureTuning.STANDARD, mode("News"))
        assertEquals(PictureTuning.STANDARD, mode("Business;News"))
        assertEquals(PictureTuning.SPORT, mode("Sports;Undefined"))
        assertEquals(PictureTuning.MUSIC, mode("Music"))
        assertEquals(PictureTuning.MOVIE, mode("Movies"))
        assertEquals(null, mode("Religious"))
        assertEquals(PictureTuning.NEWS_SOUND, PictureTuning.soundProfile(PictureTuning.STANDARD, news = true))
        assertEquals(PictureTuning.VIVID, PictureTuning.soundProfile(PictureTuning.VIVID, news = true))
        assertEquals(PictureTuning.STANDARD, PictureTuning.soundProfile(PictureTuning.STANDARD, news = false))
    }

    @Test fun everySound_setsTheEqualizerInsideTheTvsOwnRange() {
        val modes = listOf(PictureTuning.MOVIE, PictureTuning.SPORT, PictureTuning.VIVID, PictureTuning.STANDARD,
            PictureTuning.GAME, PictureTuning.ENERGY, PictureTuning.MUSIC, PictureTuning.NEWS_SOUND)
        for (m in modes) {
            val eq = PictureTuning.soundOf(m).filterKeys { it.startsWith("sound_equalizer_detail_") }
            assertEquals(5, eq.size)
            assertTrue(eq.values.all { it in 0..30 })
        }
        assertEquals(PictureTuning.soundOf(PictureTuning.MOVIE), PictureTuning.soundOf(PictureTuning.VIVID))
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

    @Test fun hlgSongs_useTheSlotsThisTvGivesThem() {
        // Read on the TV with an HLG song playing: 55 Standard, 56 Vivid, 57 Sport, 58 Movie, 59 Game, 60 Energy.
        val slots = listOf(PictureTuning.MUSIC, PictureTuning.STANDARD, PictureTuning.VIVID, PictureTuning.SPORT,
            PictureTuning.MOVIE, PictureTuning.GAME, PictureTuning.ENERGY)
        slots.forEachIndexed { i, mode ->
            assertEquals(mode, PictureTuning.baseMode(54 + i))
            assertEquals(54 + i, PictureTuning.hardwareModeForCurrent(cur = 55, logicalMode = mode))
            assertTrue(PictureTuning.isHdrMode(54 + i) && PictureTuning.isManaged(54 + i))
            // Back on ordinary video the ordinary number is used again.
            assertEquals(mode, PictureTuning.hardwareModeForCurrent(cur = 0, logicalMode = 54 + i))
        }
        listOf(35, 53, 61).forEach { assertFalse(PictureTuning.isHdrMode(it) || PictureTuning.isManaged(it)) }
        // Each kind of signal is told apart, so a new kind makes Auto decide again.
        assertEquals(4, listOf(9, 18, 58, 6).map { PictureTuning.signalOf(it) }.toSet().size)
        assertEquals(PictureTuning.signalOf(0), PictureTuning.signalOf(9))
    }

    @Test fun songs_areKnownByTheirLabelToo() {
        val yt = "com.google.android.youtube.tv"
        fun song(title: String, channel: String?) = AutoPictureMode.isMusicVideo(yt, " ${title.lowercase()} ", channel)
        val daddy = "Daddy Cool (KING Version) | Shah Rukh Khan, Kareena | Sachin-Jigar, Arijit, Boney M, Shilpa, Kumaar"
        assertTrue(song(daddy, "T-Series and 3 more"))
        assertFalse("the title alone doesn't say it", song(daddy, null))
        for (c in listOf("Zee Music Company", "Sony Music India", "SonyMusicIndiaVEVO", "Saregama Music", "Tips Official", "Arijit Singh - Topic", "Speed Records"))
            assertTrue(c, song("Some Name | Some Singer", c))
        // The same labels' trailers, and channels that only sound like one, are not songs.
        assertFalse(song("Baaghi 4 | Official Trailer", "T-Series"))
        assertFalse(song("Animal Planet OLED Demo HDR 8K Ultra HD Dolby Vision 60fps", "8K Clarity"))
        assertFalse(song("Kohli in the nets", "Musical Chairs Productions"))
        assertFalse(AutoPictureMode.isMusicVideo("com.netflix.ninja", " x ", "T-Series"))
    }

    @Test fun youtubeMovieScene_routesToMovieNotMusicOrSport() {
        assertTrue(AutoPictureMode.isMovieTitle("com.google.android.youtube.tv", " bumblebee vs optimus prime [4k] transformers scene hdr "))
    }
}
