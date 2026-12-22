package com.liquidtv.launcher.data

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeAdSkipTest {

    // As YouTube on the TV sent them on 2026-12-22 (ids shortened).
    private val adStarts = """["adPlaying",{"currentTime":"0","adSystem":"0","duration":"31.981","adState":"-1","isBumper":"false","adTitle":"","contentVideoId":"v1","isSkipEnabled":"false","adVideoId":"a1","isSkippable":"true"}]"""
    private val adOver = """["onAdStateChange",{"currentTime":"0","adState":"0","isSkipEnabled":"false"}]"""

    private fun news(s: String) = YouTubeAdSkip.adNews(JSONArray(s))

    @Test fun skipsOnlyWhenTheButtonIsOn() {
        assertEquals(YouTubeAdSkip.Ad(playing = true, canSkip = false), news(adStarts))
        assertEquals(YouTubeAdSkip.Ad(playing = true, canSkip = true),
            news("""["onAdStateChange",{"currentTime":"5.1","adState":"1","isSkipEnabled":"true"}]"""))
        assertEquals(YouTubeAdSkip.Ad(playing = false, canSkip = false), news(adOver))
        // Over is over, whatever the button says.
        assertFalse(news("""["onAdStateChange",{"adState":"0","isSkipEnabled":"true"}]""")!!.canSkip)
    }

    @Test fun otherEventsAreNotAds() {
        assertNull(news("""["nowPlaying",{"videoId":"v1","state":"1"}]"""))
        assertNull(news("""["onStateChange",{"state":"1081"}]"""))
        assertNull(news("""["noop"]"""))
        assertNull(news("""["adPlaying"]"""))
    }

    @Test fun readsMessagesOverSeveralLinesAndInHindi() {
        val first = "[[0,[\"c\",\"SID1\",\"\",8]]\n,[1,[\"S\",\"GS1\"]]\n]\n"
        val second = "[[2,[\"nowPlaying\",{\"title\":\"गाना ]\\n[ 12\"}]]\n]\n"
        val r = "${first.length}\n$first${second.toByteArray().size}\n${second}999\n[[3,[\"cut".reader().buffered()
        val a = YouTubeAdSkip.nextMessage(r)!!
        assertEquals("SID1", a.getJSONArray(0).getJSONArray(1).getString(1))
        assertEquals("GS1", a.getJSONArray(1).getJSONArray(1).getString(1))
        assertEquals("nowPlaying", YouTubeAdSkip.nextMessage(r)!!.getJSONArray(0).getJSONArray(1).getString(0))
        assertNull("a message cut off is dropped", YouTubeAdSkip.nextMessage(r))
    }

    @Test fun aRealSkip_fromStartToEnd() {
        // The ad of 17:55 on 2026-12-22: starting, playing, button on, skipped, over.
        val states = listOf("-1" to "false", "1" to "false", "1" to "true", "1082" to "false", "0" to "false")
        val seen = states.map { (st, on) -> news("""["onAdStateChange",{"adState":"$st","isSkipEnabled":"$on"}]""")!! }
        assertEquals(listOf(true, true, true, true, false), seen.map { it.playing })
        assertEquals("one press, at the right moment", listOf(2), seen.indices.filter { seen[it].canSkip })
    }

    @Test fun joiningLinkCarriesTheCodeAndNoVideo() {
        assertEquals("https://www.youtube.com/tv?pairingCode=abc&theme=cl", YouTubeAdSkip.joinLink("abc"))
    }

    @Test fun waitsLongerAfterEachFailure() {
        val waits = (1..8).map { YouTubeAdSkip.retryDelayMs(it) }
        assertEquals(waits.sorted(), waits)
        assertTrue(waits.first() <= 2_000 && waits.last() == 60_000L)
    }
}
