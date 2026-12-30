package com.liquidtv.launcher.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The findings of the full code review that can be checked without a TV. */
class CodeReviewFixesTest {
    /** A pin of a removed app stood unseen between two tiles: moving past it looked like a button that did nothing. */
    @Test
    fun movedPinsKeepTheShownOrderAndUnseenPinsGoBehind() {
        val saved = listOf("netflix", "removed.app", "vlc", "livetv")
        assertEquals(listOf("livetv", "netflix", "vlc", "removed.app"), pinOrder(saved, listOf("livetv", "netflix", "vlc")))
        assertEquals(listOf("vlc", "netflix"), pinOrder(listOf("netflix", "vlc"), listOf("vlc", "netflix")))
    }

    private val today = 20_000L
    private fun hm(h: Int, m: Int = 0) = h * 60 + m
    private fun tag(s: String, at: Int, asked: String = "") = OwnerRules.parseTag(s, today, at, asked) { null }!!
    private fun said(s: String, at: Int) = OwnerRules.parse(s, today, at) { null }!!

    // ---------- one-day rules land on the day they were meant for ----------

    @Test fun onceRule_aWindowThatHoldsNowBeganToday() {
        val night = "VOLUME_MAX|from=22:00|to=06:00|days=ONCE|value=20"
        assertEquals("said at half past ten, for this night", today, tag(night, hm(22, 30)).day)
        assertEquals("said in the afternoon", today, tag(night, hm(15)).day)
        val afterMidnight = tag(night, hm(1))
        assertEquals("said at one: the night that began yesterday", today - 1, afterMidnight.day)
        assertEquals(today - 1, OwnerRules.windowDay(afterMidnight, today, hm(1)))
        assertFalse(OwnerRules.isOver(afterMidnight, today, hm(1)))
        assertEquals("a day window that is over: tomorrow's", today + 1, tag("VOLUME_MAX|from=14:00|to=17:00|days=ONCE", hm(18)).day)
        assertEquals("a day window that holds now", today, tag("VOLUME_MAX|from=14:00|to=17:00|days=ONCE", hm(15)).day)
    }

    @Test fun onceRule_wholeDayAndTomorrow() {
        assertEquals("no notices today", today, tag("NO_NOTICES|days=ONCE", hm(9)).day)
        assertEquals("the tag can't say tomorrow, the owner did", today + 1, tag("NO_NOTICES|days=ONCE", hm(9), asked = "kal mujhe disturb mat karna").day)
        val kal = said("kal mujhe pareshan mat karna", hm(9))
        assertEquals(OwnerRules.Kind.NO_NOTICES, kal.kind); assertEquals(today + 1, kal.day)
        assertEquals(today, said("aaj mujhe pareshan mat karna", hm(9)).day)
        assertEquals("tonight still counts at one in the morning", today - 1, said("aaj subah 6 baje tak awaaz kam rakhna", hm(1)).day)
        assertEquals("until tomorrow morning begins tonight", today, said("kal subah 6 baje tak awaaz kam rakhna", hm(22, 30)).day)
    }

    @Test fun onceRule_aTimeAlreadyPastIsTomorrows() {
        assertEquals(today, OwnerRules.onceDay(hm(23), hm(23), today, hm(22)))
        assertEquals(today + 1, OwnerRules.onceDay(hm(7), hm(7), today, hm(9)))
        assertEquals(today + 1, OwnerRules.onceDay(hm(23), hm(23), today, hm(22), tomorrow = true))
    }

    // ---------- Jarvis and Friday ----------

    @Test fun experiment_thatFoundNothingToDoIsNotRepeated() {
        val o = Normal.Oddity(Normal.Measure.FREE_RAM, 1, 200.0, 330.0, seen = 2)
        val first = o.nextWay(canCloseApps = true)!!
        val after = with(Normal) { o.withTrial(first, changed = false, now = 5) }
        assertEquals("done, and not the cure", false, after.trials.single().helped)
        assertTrue("the next way has its turn", after.nextWay(canCloseApps = true) != first)
        assertEquals("one that changed something is judged later", null, with(Normal) { o.withTrial(first, changed = true, now = 5) }.trials.single().helped)
        assertEquals("counted once", after, with(Normal) { after.withTrial(first, changed = true, now = 9) })
    }

    @Test fun ownersUndo_isSeenHoweverLate() {
        val ours = mapOf("scale" to "0.25")
        assertTrue("months later", SelfCheck.ownerMovedAway(ours, setAtMs = 100, live = mapOf("scale" to "1.0"), settingsVisitMs = 9_000_000_000))
        assertFalse("the TV itself dropped it", SelfCheck.ownerMovedAway(ours, 100, mapOf("scale" to "1.0"), settingsVisitMs = 50))
        assertFalse("still ours", SelfCheck.ownerMovedAway(ours, 100, mapOf("scale" to "0.250"), settingsVisitMs = 200))
        assertFalse("never set by us", SelfCheck.ownerMovedAway(emptyMap(), 0, emptyMap(), settingsVisitMs = 200))
    }

    @Test fun plan_onlyKnownActions() {
        assertEquals(setOf("SWEEP_STALE_CACHE", "TRIM_RAM_SOFT"), TeamRules.plannedActions("sweep_stale_cache, CLEAR_OWN_CACHE, TRIM_RAM_SOFT, FREE_APP_CACHES"))
        assertEquals(emptySet<String>(), TeamRules.plannedActions("NONE"))
    }

    @Test fun report_closedByLowMemoryIsNotJustLowMemory() {
        assertEquals("TV की memory कम पड़ने से LiquidTV बार-बार बंद हुआ", OwnerReport.pending("Bug APP_KILLED_LOW_RAM: closed 4 times in 24h"))
        assertEquals("TV की memory कम पड़ रही है", OwnerReport.pending("Bug LOW_RAM: 120 MB free"))
    }

    // ---------- pictures ----------

    @Test fun picture_savedWholeOrNotAtAll() {
        val dir = Files.createTempDirectory("whole").toFile()
        try {
            val f = File(dir, "a.jpg").apply { writeText("old") }
            assertTrue(WholeFile.save(f, byteArrayOf(1, 2, 3)))
            assertArrayEquals(byteArrayOf(1, 2, 3), f.readBytes())
            assertEquals("nothing left beside it", listOf("a.jpg"), dir.list()!!.toList())
            assertFalse("a folder that is gone", WholeFile.save(File(dir, "gone/b.jpg"), byteArrayOf(1)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun aDownloadThatIsTooBigIsDropped() {
        val file = ByteArray(40_000) { it.toByte() }
        assertArrayEquals(file, file.inputStream().readAtMost(40_000))
        assertNull(file.inputStream().readAtMost(39_999))
        // A site that never stops sending.
        val endless = object : java.io.InputStream() {
            override fun read() = 1
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        assertNull(endless.readAtMost())
    }

    @Test fun onlyARoughPlaceLeavesTheTv() {
        assertEquals(28.6, coarse(28.613939), 0.0)
        assertEquals(-33.9, coarse(-33.868820), 0.0)
        val catalog = CatalogRepository()
        assertEquals(Triple(28.6, 77.2, "New Delhi"), catalog.placeFromIpAnswer("""{"success":true,"latitude":28.613939,"longitude":77.209021,"city":"New Delhi"}"""))
        // Blocked or unknown: no place, rather than somebody else's city.
        assertNull(catalog.placeFromIpAnswer("""{"success":false,"message":"reserved range"}"""))
        assertNull(catalog.placeFromIpAnswer("""{"success":true,"city":"Delhi"}"""))
        assertNull(catalog.placeFromIpAnswer("<html>blocked</html>"))
    }
}
