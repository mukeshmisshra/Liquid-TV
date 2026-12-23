package com.liquidtv.launcher.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentUpgradeTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val now = 1_000 * day

    // ---------- when to work and when to ask Gemini ----------

    private fun ask(last: Long = 0, state: Long = 0, blocked: Long = 0, owner: Boolean = false, reflect: Boolean = false, metered: Boolean = false) =
        TeamRules.shouldAskGemini(now, last, state, blocked, owner, reflect, metered)

    @Test fun gemini_isAskedOnlyAboutSomethingNew() {
        assertTrue("first time ever", ask())
        assertFalse("same state an hour later", ask(last = now - hour, state = now - hour))
        assertTrue("same state after 6 hours", ask(last = now - 7 * hour, state = now - 7 * hour))
        assertTrue("a state not seen before", ask(last = now - hour, state = 0))
        assertFalse("a new state right after the last call waits", ask(last = now - 10 * min, state = 0))
        assertFalse("metered links wait twice as long", ask(last = now - 7 * hour, state = now - 7 * hour, metered = true))
        assertTrue("the daily reflection", ask(last = now - 2 * hour, state = now - 2 * hour, reflect = true))
    }

    @Test fun gemini_pausesAfterFailures_butNeverForTheOwner() {
        assertFalse(ask(blocked = now + 1))
        assertTrue(ask(blocked = now + 1, owner = true))
        assertEquals(0L, TeamRules.geminiPauseMs(0))
        assertEquals(30 * min, TeamRules.geminiPauseMs(1))
        assertEquals(hour, TeamRules.geminiPauseMs(2))
        assertEquals(4 * hour, TeamRules.geminiPauseMs(4))
        assertEquals(4 * hour, TeamRules.geminiPauseMs(50))
    }

    /** A quiet day with a check every 15 minutes: 96 Gemini calls before, 4 now. */
    @Test fun gemini_quietDayCostsFourCalls() {
        var last = 0L
        var asked = 0
        for (t in now until now + day step 15 * min) {
            if (TeamRules.shouldAskGemini(t, last, last, 0, ownerAsked = false, reflectionDue = false, metered = false)) { asked++; last = t }
        }
        assertEquals(4, asked)
    }

    @Test fun cycles_areRareWhileTheTvSleeps() {
        assertEquals(15 * min, TeamRules.cycleIntervalMs(metered = false, screenOn = true))
        assertEquals(hour, TeamRules.cycleIntervalMs(metered = false, screenOn = false))
        assertEquals(2 * hour, TeamRules.cycleIntervalMs(metered = true, screenOn = true))
        assertEquals("a sleeping TV on a hotspot", 4 * hour, TeamRules.cycleIntervalMs(metered = true, screenOn = false))
        assertTrue("switched on 37 min after the last check", 37 * min >= TeamRules.WAKE_CHECK_GAP_MS)
    }

    @Test fun content_refreshesBeforeTheUsualStart_andAvoidsSlowHours() {
        assertTrue(TeamRules.contentRefreshDue(3 * hour, metered = false, beforeUsualStart = true, slowHour = false))
        assertFalse(TeamRules.contentRefreshDue(3 * hour, metered = false, beforeUsualStart = false, slowHour = false))
        assertTrue(TeamRules.contentRefreshDue(6 * hour, metered = false, beforeUsualStart = false, slowHour = false))
        assertFalse(TeamRules.contentRefreshDue(6 * hour, metered = false, beforeUsualStart = true, slowHour = true))
    }

    // ---------- learning ----------

    @Test fun uselessAction_getsAnotherTryAfterAWeek() {
        assertTrue("not measured enough yet", TeamRules.isWorthIt(3, 0.0, 15, hour))
        assertFalse(TeamRules.isWorthIt(9, 4.0, 15, hour))
        assertTrue(TeamRules.isWorthIt(9, 30.0, 15, hour))
        assertTrue(TeamRules.isWorthIt(9, 4.0, 15, 8 * day))
    }

    @Test fun gain_followsRecentResults() {
        var g: Double? = null
        repeat(20) { g = TeamRules.blendGain(g, 0) }
        repeat(6) { g = TeamRules.blendGain(g, 60) }
        assertTrue("lifetime average would say 14, not $g", g!! > 45)
    }

    @Test fun storage_forecastNeedsAClearTrend() {
        val shrinking = (0L..6L).map { it to 2000L - it * 100 }
        assertEquals(7, TeamRules.daysUntilFull(shrinking, 700))
        assertNull("steady", TeamRules.daysUntilFull((0L..6L).map { it to 1900L + it % 2 }, 700))
        assertNull("too few days", TeamRules.daysUntilFull(shrinking.take(3), 700))
        assertNull("over a month off", TeamRules.daysUntilFull((0L..6L).map { it to 9000L - it * 30 }, 700))
    }

    /** Local hour numbers of [days] days; the TV is on from 20 to 22 h. Checks run at [everyMin]-minute steps. */
    private fun evenings(days: Int, checksPerHour: Int = 1): Habits {
        val start = 24L * 20_000 // a Wednesday, 00 h
        var h = Habits.fromJson(null)
        for (d in 0 until days) for (hr in 0..23) repeat(checksPerHour) { h = h.observe(start + d * 24 + hr, hr in 20..22) }
        return h
    }

    @Test fun habits_learnTheEvening() {
        val h = evenings(7)
        val wed = 24L * 20_007 // next Wednesday
        assertFalse(Habits.isWeekend(wed))
        assertEquals(true, h.usuallyOn(wed + 20))
        assertEquals(false, h.usuallyOn(wed + 15))
        assertTrue(h.isBeforeUsualStart(wed + 19))
        assertFalse(h.isBeforeUsualStart(wed + 21))
        assertTrue(h.describe(), h.describe().startsWith("weekdays 20-22h"))
        assertNull("two days are not a habit yet", evenings(2).usuallyOn(wed + 20))
    }

    @Test fun habits_countEachHourOnce_andSleepAsUnused() {
        assertEquals(evenings(7).toJson().toString(), evenings(7, checksPerHour = 4).toJson().toString())
        val start = 24L * 20_000
        var h = Habits.fromJson(null)
        // Only the evening checks run; the TV is unplugged or asleep in between.
        for (d in 0..4) for (hr in 20..22) h = h.observe(start + d * 24 + hr, true)
        h = h.observe(start + 5 * 24 + 20, true)
        assertEquals(false, h.usuallyOn(start + 7 * 24 + 10))
        assertEquals(true, h.usuallyOn(start + 7 * 24 + 21))
        assertEquals(h.toJson().toString(), Habits.fromJson(JSONObject(h.toJson().toString())).toJson().toString())
    }

    @Test fun habits_weekendIsApart() {
        val saturday = Habits.hourNumber(java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply {
            clear(); set(2026, java.util.Calendar.DECEMBER, 19, 12, 0)
        }.timeInMillis, java.util.TimeZone.getTimeZone("UTC"))
        assertTrue(Habits.isWeekend(saturday))
        assertTrue(Habits.isWeekend(saturday + 24))
        assertFalse(Habits.isWeekend(saturday + 48))
        assertFalse(Habits.isWeekend(saturday - 24))
    }

    // ---------- Friday's case file ----------

    @Test fun bug_isOneEpisodeUntilItIsGone() {
        var c = BugLedger.Case("MEDIA_WATCH_UNBOUND")
        repeat(5) { c = c.seen(now + it * 15 * min, BugLedger.Cause.UNKNOWN) }
        assertEquals(1, c.episodes.size)
        c = c.gone().seen(now + 5 * hour, BugLedger.Cause.UNKNOWN)
        assertEquals(2, c.episodes.size)
    }

    @Test fun repeatOffender_givesALessonWithItsMeasuredCause() {
        var c = BugLedger.Case("MEDIA_WATCH_UNBOUND")
        assertNull(c.lesson(now, "REBIND_MEDIA_WATCH"))
        for (i in 0..3) c = c.gone().seen(now - i * hour, if (i < 3) BugLedger.Cause.AFTER_UPDATE else BugLedger.Cause.UNKNOWN)
        assertEquals(BugLedger.Cause.AFTER_UPDATE, c.mainCause(now))
        val lesson = c.lesson(now, "REBIND_MEDIA_WATCH")!!
        assertTrue(lesson, lesson.contains("right after an app update") && lesson.contains("4 times"))
        assertTrue("the Brain must accept it: $lesson", AgentBrain.isConcrete(lesson))
        assertTrue(AgentBrain.isConcrete(BugLedger.Case("APP_FROZE", List(3) { now to BugLedger.Cause.UNKNOWN }).lesson(now, null)!!))
        assertEquals("", BugLedger.Case("X").describe(now))
    }

    @Test fun failingFix_isTriedLessAndLessOften() {
        var c = BugLedger.Case("REMOTE_SERVICE_DEAD", open = true).tried(now, worked = false)
        assertEquals(now + 30 * min, c.nextTryMs)
        c = c.tried(now, false).tried(now, false).tried(now, false)
        assertEquals(now + day, c.nextTryMs)
        assertTrue(c.describe(now).contains("last 4 fixes failed"))
        assertEquals(0L, c.tried(now, worked = true).nextTryMs)
        assertEquals("a bug that went away starts afresh", 0, c.gone().failedFixes)
        assertEquals(c, BugLedger.caseFromJson(c.id, JSONObject(c.toJson().toString())))
    }

    @Test fun cause_isOnlyWhatWasMeasured() {
        assertEquals(BugLedger.Cause.AFTER_UPDATE, BugLedger.causeOf(5 * min, 10 * day, lowRam = true))
        assertEquals(BugLedger.Cause.AFTER_RESTART, BugLedger.causeOf(day, 5 * min, lowRam = false))
        assertEquals(BugLedger.Cause.LOW_RAM, BugLedger.causeOf(day, day, lowRam = true))
        assertEquals(BugLedger.Cause.UNKNOWN, BugLedger.causeOf(day, day, lowRam = false))
    }

    @Test fun bugId_isFoundInEveryNoteForm() {
        assertEquals("APP_CRASH", BugLedger.idIn("Bug APP_CRASH: 1 app crash"))
        assertEquals("REMOTE_SERVICE_DEAD", BugLedger.idIn("Bug not fixed by Friday REMOTE_SERVICE_DEAD: still down"))
        assertNull(BugLedger.idIn("Keep 1GB RAM above 250MB"))
        assertNull(BugLedger.idIn("Bug: mic is slow"))
    }

    // ---------- Friday's new eyes ----------

    @Test fun freezesAndLowMemoryKills_areSeen() {
        fun exit(ago: Long, k: BugHunter.Exit.Kind, visible: Boolean = true) = BugHunter.Exit(now - ago, k, visible)
        val low = BugHunter.Exit.Kind.LOW_RAM
        assertEquals(listOf("APP_FROZE"), BugHunter.exitIssues(listOf(exit(hour, BugHunter.Exit.Kind.FROZE)), now).map { it.id })
        assertTrue("one low-memory close is normal", BugHunter.exitIssues(listOf(exit(hour, low)), now).isEmpty())
        assertEquals(listOf("APP_KILLED_LOW_RAM"), BugHunter.exitIssues(List(3) { exit(hour, low) }, now).map { it.id })
        assertTrue("in the background nobody noticed", BugHunter.exitIssues(List(5) { exit(hour, low, visible = false) }, now).isEmpty())
        assertTrue("updates and old ones don't count", BugHunter.exitIssues(listOf(exit(hour, BugHunter.Exit.Kind.OTHER), exit(2 * day, BugHunter.Exit.Kind.FROZE)), now).isEmpty())
    }

    @Test fun micErrors_areCountedOverADay_withTheirCause() {
        fun log(vararg e: Pair<Long, Int>) = e.joinToString(",") { "${now - it.first}:${it.second}" }
        assertNull(BugHunter.voiceTrouble(log(hour to 2, 5 * hour to 2), now))
        val t = BugHunter.voiceTrouble(log(hour to 2, 5 * hour to 1, 9 * hour to 8), now)!!
        assertTrue(t, t.startsWith("3 mic errors") && t.contains("2 of them because the internet"))
        assertNull("yesterday's are over", BugHunter.voiceTrouble(log(hour to 2, 5 * hour to 2, 30 * hour to 2), now))
        assertNull(BugHunter.voiceTrouble("", now))
    }

    @Test fun crashNote_staysUntilAnUpdate() {
        assertFalse(BugHunter.isNoteFinished("APP_CRASH", now - hour, appUpdatedAt = now - day, now = now))
        assertTrue(BugHunter.isNoteFinished("APP_CRASH", now - hour, appUpdatedAt = now - min, now = now))
        assertTrue(BugHunter.isNoteFinished("APP_CRASH", now - 8 * day, appUpdatedAt = 0, now = now))
        assertTrue(BugHunter.isNoteFinished("LOW_RAM", now - min, appUpdatedAt = 0, now = now))
    }

    // ---------- notebook and report ----------

    private fun note(prefix: String, at: Long, text: String) = AgentNoteItem("${prefix}_$at", "", text)

    @Test fun notebook_keepsThreeDays() {
        val done = (0..60).map { note("d", now - it * 2 * hour, "n$it") }.reversed()
        val kept = AgentNotebook.keepDone(done, now)
        assertEquals("n0", kept.last().text)
        assertTrue(kept.all { now - AgentNotebook.writtenAt(it) < 3 * day })
        assertEquals(36, kept.size)
    }

    @Test fun notebook_choresNeverPushABugOut() {
        val bug = note("t", now - 20 * day, "Bug APP_CRASH: x")
        val old = note("t", now - 20 * day, "old chore")
        val chores = (1..14).map { note("t", now - it, "chore $it") }
        val kept = AgentNotebook.keepTodos(listOf(bug, old) + chores, now)
        assertEquals(10, kept.size)
        assertTrue(bug in kept)
        assertFalse(old in kept)
    }

    @Test fun report_neverClaimsWorkThatWasNotDone() {
        assertNull(OwnerReport.done("[Jarvis] Optimized TV (AdBlock: Strict, 300MB RAM free, City synced: Pune)"))
        assertNull(OwnerReport.done("[Jarvis] Optimized TV (RAM tuned (240->246MB free))"))
        assertNull("the owner took it off the list", OwnerReport.done("[Jarvis & Friday] Completed: Bug WIFI_NO_INTERNET: x"))
        assertEquals("पुरानी फ़ाइलें हटाकर 34 MB जगह बनाई", OwnerReport.done("[Jarvis] Optimized TV (Cleaned 45 old cache files (34MB))"))
        assertNull(OwnerReport.done("[Jarvis] Optimized TV (Cleaned 2 old cache files (0MB))"))
        assertEquals("बंद पड़े apps हटाकर 60 MB memory खाली की", OwnerReport.done("[Jarvis] Optimized TV (Background apps closed (240->300MB free))"))
        assertNotNull(OwnerReport.done("[Friday] Completed: Bug WIFI_NO_INTERNET: x"))
        assertEquals("TV की storage करीब 6 दिन में भर जाएगी", OwnerReport.pending("Bug STORAGE_FILLING: at the present rate storage runs low in 6 days (1300MB free now)"))
        assertEquals("LiquidTV अटक गया था", OwnerReport.pending("Bug APP_FROZE: LiquidTV stopped responding 1 time(s) in 24h"))
    }

    @Test fun realWork_leavesOutStatusLines() = assertEquals(
        listOf("AdBlock turned back on: Strict", "RAM tuned (200->230MB free)"),
        TeamRules.realWork(listOf("AdBlock: Strict", "300MB RAM free", "City synced: Pune", "AdBlock turned back on: Strict", "RAM tuned (200->230MB free)"))
    )

    @Test fun report_canBeSpoken() = assertEquals(
        "क्या ठीक किया: रिमोट ठीक किया। सब चल रहा है।",
        DailyReport.spoken("क्या ठीक किया:\n• रिमोट ठीक किया\nसब चल रहा है।")
    )

    // ---------- the owner's questions ----------

    @Test fun voice_reportQuestions() {
        listOf("jarvis ne kya kiya", "friday ne aaj kya kya theek kiya", "tv ki report batao", "tv ka haal batao", "what did jarvis do today",
            "जार्विस ने क्या किया", "टीवी की सेहत बताओ", "dono agent ki report do").forEach { assertTrue(it, TeamRules.asksForReport(it)) }
        listOf("iron man me jarvis ne kya kiya", "jarvis chalao", "what should i do on friday", "friday ko kaunsi movie aayegi", "tv pe haal hi me aaye show",
            "tv slow kyon hai", "फिलहाल टीवी पर क्या है", "aaj ki news report").forEach { assertFalse(it, TeamRules.asksForReport(it)) }
    }

    @Test fun tvHealth_line() {
        val l = TvHealth.format(300, 913, false, 1.9, 42_000, listOf(21), listOf("Auto picture mode बंद पड़ा है"))
        assertTrue(l, l.contains("300MB free of 913MB") && l.contains("42.0 Mbps") && l.contains("21:00") && l.contains("Auto picture mode"))
        assertTrue(TvHealth.format(300, 913, false, 1.9, 0, emptyList(), emptyList()).endsWith("no open problems."))
    }

    // ---------- storage ----------

    @Test fun store_survivesARestart_andABrokenWrite() {
        val dir = Files.createTempDirectory("agents").toFile()
        try {
            AgentStore.save(dir, "x.json", AgentStore.load(dir, "x.json").put("a", 1))
            assertEquals("not on disk before the write", 1, AgentStore.load(dir, "x.json").getInt("a"))
            AgentStore.flush()
            AgentStore.forget()
            assertEquals(1, AgentStore.load(dir, "x.json").getInt("a"))
            // The plug pulled mid-write leaves a half-written temp file; the real one is untouched.
            File(dir, "x.json.tmp").writeText("{\"a\":")
            AgentStore.forget()
            assertEquals(1, AgentStore.load(dir, "x.json").getInt("a"))
        } finally {
            AgentStore.forget()
            dir.deleteRecursively()
        }
    }
}
