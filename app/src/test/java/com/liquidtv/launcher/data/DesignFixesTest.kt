package com.liquidtv.launcher.data

import com.liquidtv.launcher.PictureTuning
import com.liquidtv.launcher.PictureTuning.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure rules behind the 17 design fixes of 22 Dec. */
class DesignFixesTest {

    @Test fun motion_choiceWinsOverTuning_exceptInGame() {
        assertEquals(1, PictureTuning.motionValue(null, 1, game = false))
        assertEquals(0, PictureTuning.motionValue(Motion.CINEMA, 2, game = false))
        assertEquals(2, PictureTuning.motionValue(Motion.SMOOTH, 2, game = false))
        assertEquals(1, PictureTuning.motionValue(Motion.SMOOTH, 0, game = false))
        assertEquals(0, PictureTuning.motionValue(Motion.SMOOTH, 0, game = true))
    }

    @Test fun sameName_picksTheShowOfOurYear() {
        // TVMaze's answer for "Akka": Japan 2014, India 2026, then a Swedish show from 2012.
        val years = listOf(2014, 2026, 2012)
        assertEquals(1, ArtworkLoader.chooseTvMazeMatch(years, 2026, listOf(true, true, false)))
        assertEquals(0, ArtworkLoader.chooseTvMazeMatch(years, 2026))
        // A different name from our year doesn't jump the queue.
        assertEquals(0, ArtworkLoader.chooseTvMazeMatch(listOf(2014, 2026), 2026, listOf(true, false)))
    }

    private fun channel(name: String, id: String, url: String) =
        LiveChannel(name, "", "Business", url, false, "", false, channelId = id)

    @Test fun businessFeeds_onePerChannel_noEventFeeds() {
        val kept = LiveTvRepository.oneFeedPerChannel(listOf(
            channel("Bloomberg TV Asia", "BloombergTV.us", "a"),
            channel("Bloomberg TV", "BloombergTV.us", "b"),
            channel("Bloomberg TV Asia Live Event", "BloombergTVAsiaLiveEvent.us", "c"),
            channel("Ausbiz TV", "AusbizTV.au", "d"),
            channel("No Id One", "", "e"),
            channel("No Id Two", "", "f")
        ))
        assertEquals(listOf("b", "d", "e", "f"), kept.map { it.streamUrl })
    }

    @Test fun report_isPlainHindi_neverJargon() {
        assertNotNull(OwnerReport.done("[Friday] Bug fixes: Picture tuning restored (mode 0)"))
        assertNull(OwnerReport.done("Bug scan: 0 found"))
        assertNull(OwnerReport.done("Media listener re-enabled (still down)"))
        assertNull(OwnerReport.pending("Tune TMDB rate limit"))
        val line = OwnerReport.pending("Bug PICTURE_DRIFT: sharpness 6 want 3")!!
        assertFalse(line.contains("PICTURE_DRIFT"))
    }

    @Test fun details_castAndStoryAreReadable() {
        assertEquals("Allu Arjun", ArtworkLoader.starringFrom("The film stars Allu Arjun in the titular role, alongside X."))
        assertEquals("Ajay Devgn, Akshaye Khanna, Tabu",
            ArtworkLoader.starringFrom("The film stars Ajay Devgn, Akshaye Khanna and Tabu in lead roles."))
        assertEquals("", ArtworkLoader.starringFrom("A film about stars."))
        assertEquals("A & B are \"here\".", ArtworkLoader.plainText("<p><b>A &amp; B</b> are &quot;here&quot;.</p>"))
        val long = "One sentence here. ".repeat(60)
        val fit = ArtworkLoader.fitStory(long)
        assertTrue(fit.length <= 620 && fit.endsWith("."))
    }

    private fun contrastWithWhite(color: Int): Double {
        fun lin(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        val l = 0.2126 * lin(color shr 16 and 255) + 0.7152 * lin(color shr 8 and 255) + 0.0722 * lin(color and 255)
        return 1.05 / (l + 0.05)
    }

    @Test fun platformBadges_whiteTextIsReadable() {
        Platform.values().forEach { assertTrue("${it.name} ${contrastWithWhite(it.badgeColor)}", contrastWithWhite(it.badgeColor) >= 4.5) }
    }
}
