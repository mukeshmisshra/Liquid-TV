package com.liquidtv.launcher.data

import com.liquidtv.launcher.ui.distinctTitles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Titles are shown with the platform and picture they really have, never invented ones. */
class ContentTrustTest {
    private fun show(web: String?, network: String?) = JSONObject().apply {
        web?.let { put("webChannel", JSONObject().put("name", it)) }
        network?.let { put("network", JSONObject().put("name", it)) }
    }

    @Test fun tvMazeShow_getsItsRealPlatform() {
        assertEquals(Platform.NETFLIX, platformFromTvMaze(show("Netflix", null)))
        assertEquals(Platform.PRIME, platformFromTvMaze(show("Prime Video", null)))
        assertEquals(Platform.HOTSTAR, platformFromTvMaze(show("Disney+ Hotstar", null)))
        assertEquals(Platform.SONYLIV, platformFromTvMaze(show("SonyLIV", null)))
    }

    @Test fun tvMazeShow_onNoneOfTheServices_isLeftOut() {
        // The 2001 BBC "Messiah" was shown as a Prime Video title.
        assertNull(platformFromTvMaze(show(null, "BBC One")))
        assertNull(platformFromTvMaze(show(null, null)))
    }

    @Test fun artworkSearch_skipsAShowThatStartedLater() {
        // "Messiah" (2001): the Netflix one from 2020 comes first in the search, the BBC one second.
        assertEquals(1, ArtworkLoader.chooseTvMazeMatch(listOf(2020, 2001), 2001))
    }

    @Test fun artworkSearch_acceptsAShowListedByItsLatestSeason() {
        assertEquals(0, ArtworkLoader.chooseTvMazeMatch(listOf(2020), 2025))
        assertEquals(0, ArtworkLoader.chooseTvMazeMatch(listOf(2026), 2025))
    }

    @Test fun artworkSearch_givesNothingRatherThanTheWrongShow() {
        assertNull(ArtworkLoader.chooseTvMazeMatch(listOf(2020, 2019), 2001))
        assertEquals(1, ArtworkLoader.chooseTvMazeMatch(listOf(2020, null), 2001))
    }

    private fun item(id: String, title: String, p: Platform) = MediaItem(
        id = id, title = title, year = 2008, rating = "8.0", runtimeOrSeasons = "7 Seasons",
        primaryBucket = GenreBucket.THRILLER, tags = emptyList(), platform = p, directUri = null,
        synopsis = "", accentColor = 0, secondaryColor = 0, isMovie = false
    )

    @Test fun row_showsEachTitleOnce() {
        val row = listOf(item("a", "The Mentalist", Platform.PRIME), item("b", "Dark", Platform.NETFLIX), item("c", " the mentalist", Platform.NETFLIX))
        assertEquals(listOf("a", "b"), distinctTitles(row).map { it.id })
    }

    @Test fun story_paragraphsDoNotRunTogether() {
        assertEquals("crimes are carried out. A fast-tracked inspector", plainSummary("<p>crimes are carried out.</p><p>A fast-tracked inspector</p>"))
        assertEquals("carried out. A fast", fixSentenceSpacing("carried out.A fast"))
        assertEquals("Made in the U.S.A today", fixSentenceSpacing("Made in the U.S.A today"))
    }
}
