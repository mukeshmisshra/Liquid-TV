package com.liquidtv.launcher.ui

import com.liquidtv.launcher.data.AppRepository
import com.liquidtv.launcher.data.GenreBucket
import com.liquidtv.launcher.data.LiveChannel
import com.liquidtv.launcher.data.MediaItem
import com.liquidtv.launcher.data.MyChannels
import com.liquidtv.launcher.data.Platform
import com.liquidtv.launcher.data.PlayLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The layout review of 27 December: what of it can be checked without a screen. */
class LayoutReviewTest {
    private fun channel(name: String, quality: String = "", id: String = "", country: String = "in") =
        LiveChannel(name, "", "News", "https://x/${name.hashCode()}/$quality", true, quality, false, country = country, channelId = id)

    private fun names(list: List<LiveChannel>) = list.map { it.name }

    @Test fun `a channel and its HD twin are one card with the better picture`() {
        val list = listOf(channel("9XM"), channel("Aaj Tak", "576p"), channel("Aaj Tak HD", "1080p"), channel("Aastha"))
        assertEquals(listOf("9XM", "Aaj Tak HD", "Aastha"), names(MyChannels.shelf(list, emptyList())))
    }

    @Test fun `a twin that is off is shown only when it is alone`() {
        val sd = channel("Aaj Tak", "576p")
        val hd = channel("Aaj Tak HD", "1080p")
        assertEquals(listOf("Aaj Tak"), names(MyChannels.shelf(listOf(sd, hd), emptyList()) { it === hd }))
        assertEquals(listOf("Aaj Tak HD"), names(MyChannels.shelf(listOf(hd), emptyList()) { it === hd }))
    }

    @Test fun `the same name in two countries stays two channels`() =
        assertEquals(2, MyChannels.shelf(listOf(channel("CNN", country = "us"), channel("CNN", country = "in")), emptyList()).size)

    @Test fun `the owner's channels come first, the rest keep their order`() {
        val list = listOf(channel("9XM"), channel("Aaj Tak", id = "AajTak.in"), channel("Aaj Tak HD", "1080p", "AajTakHD.in"), channel("Zee News"), channel("B4U"))
        val shown = MyChannels.shelf(list, listOf("zee news", "aajtak.in", "gone"))
        assertEquals(listOf("Zee News", "Aaj Tak", "9XM", "B4U"), names(shown))
    }

    private fun item(title: String) = MediaItem(title, title, 2024, "8", "2h", GenreBucket.values().first(), emptyList(), Platform.NETFLIX, null, "", 0, 0)

    private val tops = listOf(0, 390, 590, 1140)
    private fun tail(scrollY: Int, top: Int, max: Int = 1000) =
        snappedScroll(scrollY, 0, top, top + 170, tops, 640, max, ownScreen = 590 until 1130, tail = 1140 to 850)

    @Test fun `the last row shows with the whole row above it`() {
        assertEquals(850 - 590, tail(590, 1190))
        assertEquals(0, tail(850, 1190))
        assertEquals("back up: the trending part from its start", 590 - 850, tail(850, 900))
        assertEquals("never past the end of the page", 800 - 590, tail(590, 1190, max = 800))
    }

    @Test fun `titles on the owner's list go last in Trending`() {
        val items = listOf("Inception", "Dune", "Kalki").map { item(it) }
        assertEquals(listOf("Dune", "Kalki", "Inception"), savedLast(items, setOf("inception")).map { it.title })
        assertEquals(items, savedLast(items, emptySet()))
    }

    @Test fun `navy lettering gets a light plate, white letters on a dark box do not`() {
        assertTrue(LiquidTheme.luminance(75, 75, 150) < 0.09)
        assertTrue(LiquidTheme.luminance(230, 30, 40) > 0.09)
        // Counted on the channels' real logos.
        assertTrue("ABC News", LiquidTheme.wantsLightPlate(all = 249, pale = 0, dark = 147))
        assertFalse("Aaj Tak", LiquidTheme.wantsLightPlate(all = 1007, pale = 222, dark = 191))
        assertFalse("Aaj Ki Khabar", LiquidTheme.wantsLightPlate(all = 750, pale = 255, dark = 308))
        assertFalse("Zee News", LiquidTheme.wantsLightPlate(all = 118, pale = 0, dark = 22))
    }

    @Test fun `the TV's own tuner is not called like the Live TV tab`() {
        assertEquals("TV Tuner", AppRepository.shownName("com.mediatek.wwtv.tvcenter", "Live TV"))
        assertEquals("Live TV", AppRepository.shownName("app.livetv.home", "Live TV"))
        assertEquals("Netflix", AppRepository.shownName("com.netflix.ninja", "Netflix"))
    }

    private fun answer(vararg nodes: String) = """{"data":{"popularTitles":{"edges":[${nodes.joinToString(",") { """{"node":$it}""" }}]}}}"""
    private fun node(type: String, title: String, year: Int, picture: String?) =
        """{"objectType":"$type","content":{"title":"$title","originalReleaseYear":$year,"backdrops":[${picture?.let { """{"backdropUrl":"$it"}""" }.orEmpty()}]}}"""

    @Test fun `the picture is of the right title, or there is none`() {
        val json = answer(node("SHOW", "Dune", 2024, "/backdrop/1/s640/a.jpg"), node("MOVIE", "Dune", 1984, "/backdrop/2/s640/b.jpg"), node("MOVIE", "Dune", 2021, "/backdrop/3/s640/c.jpg"))
        assertEquals("https://images.justwatch.com/backdrop/3/s640/c.jpg", PlayLinks.pickPicture(json, "Dune", 2021, true))
        assertNull(PlayLinks.pickPicture(json, "Dune", 2001, true))
        assertNull("no picture there", PlayLinks.pickPicture(answer(node("MOVIE", "Dune", 2021, null)), "Dune", 2021, true))
        assertNull("only JustWatch's own pictures", PlayLinks.pickPicture(answer(node("MOVIE", "Dune", 2021, "https://evil/x.jpg")), "Dune", 2021, true))
        assertNull(PlayLinks.pickPicture("not json", "Dune", 2021, true))
    }
}
