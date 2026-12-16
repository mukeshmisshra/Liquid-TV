package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LatestReleaseTest {
    private val tvmaze = """{"name":"Panchayat","premiered":"2020-04-03","_embedded":{"seasons":[
        {"number":1,"premiereDate":"2020-04-03"},{"number":4,"premiereDate":"2025-06-24"},
        {"number":5,"premiereDate":"2026-12-03"},{"number":6,"premiereDate":"2027-06-01"},{"number":7,"premiereDate":null}]}}"""

    private fun item(title: String, year: Int, seasons: String, movie: Boolean = false) = MediaItem(
        id = "x", title = title, year = year, rating = "9", runtimeOrSeasons = seasons,
        primaryBucket = GenreBucket.THRILLER, tags = emptyList(), platform = Platform.PRIME, directUri = null,
        synopsis = "", accentColor = 0, secondaryColor = 0, isMovie = movie
    )

    @Test fun parse_latestAiredSeasonOnly() {
        val l = LatestRelease.parse(tvmaze, today = "2026-12-16")!!
        assertEquals(5, l.season)
        assertEquals(2026, l.year)
        assertEquals(2020, l.firstYear)
    }

    @Test fun apply_updatesOldSeasonAndTitle() {
        val l = LatestRelease.Latest(season = 5, year = 2026, firstYear = 2020)
        val out = LatestRelease.apply(item("Panchayat Season 4", 2024, "4 Seasons"), l)
        assertEquals("Panchayat Season 5", out.title)
        assertEquals(2026, out.year)
        assertEquals("5 Seasons", out.runtimeOrSeasons)
    }

    @Test fun apply_rejectsAShowThatStartedLater() {
        // "Criminal Justice" (2008, UK) must not take the Indian show of 2019's seasons.
        val l = LatestRelease.Latest(season = 4, year = 2025, firstYear = 2019)
        val old = item("Criminal Justice", 2008, "1 Season")
        assertEquals(old, LatestRelease.apply(old, l))
    }

    @Test fun apply_leavesMoviesAndNewerData() {
        val l = LatestRelease.Latest(season = 2, year = 2023, firstYear = 2020)
        val movie = item("Jawan", 2023, "2h 49m", movie = true)
        assertEquals(movie, LatestRelease.apply(movie, l))
        val newer = item("Show", 2025, "3 Seasons")
        assertEquals(newer, LatestRelease.apply(newer, l))
    }

    @Test fun parse_extractsNewestSeasonPoster() {
        val json = """{"name":"Panchayat","premiered":"2020-04-03","image":{"medium":"https://img/show.jpg"},"_embedded":{"seasons":[
            {"number":3,"premiereDate":"2024-05-28","image":{"medium":"https://img/s3.jpg"}},
            {"number":5,"premiereDate":"2026-12-03","image":{"medium":"https://img/s5.jpg"}}]}}"""
        val l = LatestRelease.parse(json, today = "2026-12-16")!!
        assertEquals(5, l.season)
        assertEquals("https://img/s5.jpg", l.posterUrl)
        val updated = LatestRelease.apply(item("Panchayat Season 3", 2024, "3 Seasons"), l)
        assertEquals("Panchayat Season 5", updated.title)
        assertEquals("5 Seasons", updated.runtimeOrSeasons)
        assertEquals("https://img/s5.jpg", updated.posterUrl)
    }

    @Test fun parseMovieSequel_upgradesReleasedSequelAndSkipsUnrelated() {
        val itunes = """{"results":[
            {"trackName":"Kantara: Chapter 1","releaseDate":"2025-10-02T07:00:00Z","artworkUrl100":"https://img/100x100bb.jpg"},
            {"trackName":"Kantara Documentary","releaseDate":"2026-01-01T07:00:00Z","artworkUrl100":"https://img/doc100x100bb.jpg"}
        ]}"""
        val seq = LatestRelease.parseMovieSequel(itunes, "Kantara", 2022, 2026)!!
        assertEquals("Kantara: Chapter 1", seq.title)
        assertEquals(2025, seq.year)
        assertEquals("https://img/600x900bb.jpg", seq.posterUrl)
        val updated = LatestRelease.apply(item("Kantara", 2022, "2h 28m", movie = true), seq)
        assertEquals("Kantara: Chapter 1", updated.title)
        assertEquals(2025, updated.year)
        assertEquals("https://img/600x900bb.jpg", updated.posterUrl)

        val bad = """{"results":[{"trackName":"Inception Behind The Scenes","releaseDate":"2025-01-01T00:00:00Z"}]}"""
        assertNull(LatestRelease.parseMovieSequel(bad, "Inception", 2010, 2026))
    }

    @Test fun parse_badJson() = assertNull(LatestRelease.parse("nope", today = "2026-12-16"))

    @Test fun parseJustWatchPlatformTrending_parsesPlatformAndExcludesFakeItems() {
        val repo = CatalogRepository()
        val jwJson = """{"data":{"popularTitles":{"edges":[
            {"node":{"id":"tm1","objectType":"SHOW","content":{"title":"Dhindora","originalReleaseYear":2021,"posterUrl":"/poster/1/{profile}/a.{format}","shortDescription":"Comedy","genres":[{"shortName":"cmy"}],"scoring":{"imdbScore":8.8}}}},
            {"node":{"id":"tm2","objectType":"MOVIE","content":{"title":"Drishyam: The Conclusion","originalReleaseYear":2026,"posterUrl":"/poster/2/{profile}/b.{format}","shortDescription":"Thriller","genres":[{"shortName":"trl"}],"scoring":{"imdbScore":8.4}}}}
        ]}}}"""
        val parsed = repo.parseJustWatchPlatformTrending(jwJson, Platform.NETFLIX)
        assertEquals(2, parsed.size)
        assertEquals("live_jw_netflix_tm1", parsed[0].id)
        assertEquals("https://images.justwatch.com/poster/1/s332/a.jpg", parsed[0].posterUrl)
        assertEquals(Platform.NETFLIX, parsed[1].platform)
        assertEquals(2026, parsed[1].year)

        // Ensure curated platform filter never mixes in wrong-platform items
        val netflixList = repo.getTrendingByPlatform(Platform.NETFLIX)
        assertEquals(0, netflixList.count { it.platform != Platform.NETFLIX })
    }
}
