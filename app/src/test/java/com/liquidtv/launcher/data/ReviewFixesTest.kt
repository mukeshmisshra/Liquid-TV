package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewFixesTest {
    private fun movie(title: String, year: Int) = MediaItem(
        id = "kantara", title = title, year = year, rating = "8.2", runtimeOrSeasons = "2h 30m",
        primaryBucket = GenreBucket.INDIAN, tags = emptyList(), platform = Platform.PRIME,
        directUri = "https://app.primevideo.com/detail?gti=old", synopsis = "First film story.",
        accentColor = 0, secondaryColor = 0, isMovie = true, trailerVideoId = "oldTrailer"
    )

    @Test fun sequel_dropsTheFirstFilmsTrailerLinkAndStory() {
        val l = LatestRelease.Latest(season = 0, year = 2025, firstYear = 2022, title = "Kantara: Chapter 1",
            synopsis = "The legend's origin.", runtime = "2h 48m")
        val out = LatestRelease.apply(movie("Kantara", 2022), l)
        assertEquals("Kantara: Chapter 1", out.title)
        assertEquals("The legend's origin.", out.synopsis)
        assertEquals("2h 48m", out.runtimeOrSeasons)
        assertNull(out.trailerVideoId)
        assertNull(out.directUri)
    }

    @Test fun sequelParse_keepsItsStoryAndRuntime() {
        val json = """{"results":[{"trackName":"Kantara: Chapter 1","releaseDate":"2025-10-02T07:00:00Z",
            "longDescription":"The legend's origin.","trackTimeMillis":10080000}]}"""
        val l = LatestRelease.parseMovieSequel(json, "Kantara", 2022, 2026)!!
        assertEquals("The legend's origin.", l.synopsis)
        assertEquals("2h 48m", l.runtime)
    }

    @Test fun posterCleanup_onlyMatchesThisIdsOwnPosters() {
        assertTrue(ArtworkLoader.isOldPosterOf("live_jw_netflix_tm1", "live_jw_netflix_tm1_a1b2c3.jpg"))
        assertFalse(ArtworkLoader.isOldPosterOf("live_jw_netflix_tm1", "live_jw_netflix_tm12_a1b2c3.jpg"))
        assertFalse(ArtworkLoader.isOldPosterOf("live_jw_netflix_tm1", "live_jw_netflix_tm1_2022_bg.jpg"))
        assertFalse(ArtworkLoader.isOldPosterOf("x", "x_y_a1b2.jpg"))
    }

    @Test fun netflixLink_isTheWatchLinkThatStartsPlaying() {
        val link = PlayLinks.fromDirectUri("https://www.netflix.com/title/80100172", Platform.NETFLIX)
        assertEquals("intent://www.netflix.com/watch/80100172#Intent;scheme=https;package=com.netflix.ninja;S.source=30;end", link)
    }

    @Test fun deeplinkWithoutPackage_getsTheAppsPackage() {
        assertEquals("intent://content/1260063525#Intent;launchFlags=0x00800000;scheme=hotstar;package=in.startv.hotstar;end",
            PlayLinks.normalize("intent://content/1260063525#Intent;launchFlags=0x00800000;scheme=hotstar;end", null, Platform.HOTSTAR))
        assertEquals("intent://content/1971002586#Intent;scheme=hotstar;package=in.startv.hotstar;end",
            PlayLinks.normalize(null, "https://www.hotstar.com/in/shows/bigg-boss/1971002586", Platform.HOTSTAR))
    }

    private val search = """{"data":{"popularTitles":{"edges":[
      {"node":{"objectType":"MOVIE","content":{"title":"Panchayat","originalReleaseYear":2024},"offers":[]}},
      {"node":{"objectType":"SHOW","content":{"title":"Panchayat","originalReleaseYear":2020},"offers":[
        {"monetizationType":"RENT","standardWebURL":"x","deeplinkURL":null,"package":{"shortName":"amz"}},
        {"monetizationType":"FLATRATE","standardWebURL":"https://app.primevideo.com/detail?gti=amzn1.dv.gti.abc","deeplinkURL":"intent://app.primevideo.com/watch?gti=amzn1.dv.gti.abc&time=0&territory=IN#Intent;package=com.amazon.amazonvideo.livingroom;scheme=https;end","package":{"shortName":"prv"}}]}}]}}}"""

    @Test fun pick_findsTheShowsOwnAppLink() {
        val all = Platform.values().map { it.packageName }.toSet()
        val link = PlayLinks.pick(search, "Panchayat Season 5", 2026, isMovie = false, preferred = Platform.PRIME, installed = all)
        assertEquals("intent://app.primevideo.com/watch?gti=amzn1.dv.gti.abc&time=0&territory=IN#Intent;package=com.amazon.amazonvideo.livingroom;scheme=https;end", link)
    }

    @Test fun pick_skipsAppsNotOnTheTv() {
        assertNull(PlayLinks.pick(search, "Panchayat", 2026, isMovie = false, preferred = Platform.PRIME, installed = setOf("com.netflix.ninja")))
    }

    @Test fun sameTitle_matchesLongerOfficialNames() {
        assertTrue(PlayLinks.sameTitle("Kantara: Chapter 1", "Kantara - A Legend: Chapter 1"))
        assertFalse(PlayLinks.sameTitle("Kantara", "Kantara - A Legend: Chapter 1"))
        assertFalse(PlayLinks.sameTitle("Loki", "Lokiverse Origins Behind The Scenes"))
    }

    @Test fun pick_seriesWithAnOddSavedYearStillGetsItsLink() {
        val all = Platform.values().map { it.packageName }.toSet()
        assertEquals("intent://app.primevideo.com/watch?gti=amzn1.dv.gti.abc&time=0&territory=IN#Intent;package=com.amazon.amazonvideo.livingroom;scheme=https;end",
            PlayLinks.pick(search, "Panchayat", 2008, isMovie = false, preferred = Platform.PRIME, installed = all))
    }
}
