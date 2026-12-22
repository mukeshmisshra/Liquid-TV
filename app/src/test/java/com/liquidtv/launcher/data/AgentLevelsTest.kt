package com.liquidtv.launcher.data

import com.liquidtv.launcher.ForceStop
import com.liquidtv.launcher.Notices
import com.liquidtv.launcher.RuleKeeper
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLevelsTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val now = 1_000 * day
    private val today = 20_000L // a Friday: day 0 was a Thursday, 20000 % 7 = 1

    private val apps = mapOf("netflix" to ("com.netflix.ninja" to "Netflix"), "hotstar" to ("in.startv.hotstar" to "Hotstar"), "smarttube" to ("org.smarttube" to "SmartTube"))
    private fun parse(s: String, at: Int = 15 * 60) = OwnerRules.parse(s, today, at) { apps[it] }

    // ---------- 8: the owner's rules ----------

    @Test fun rule_quieterAtNight() {
        val r = parse("रात 10 बजे के बाद आवाज़ कम रखना")!!
        assertEquals(OwnerRules.Kind.VOLUME_MAX, r.kind)
        assertEquals(22 * 60, r.fromMin); assertEquals(6 * 60, r.toMin); assertEquals(30, r.value); assertEquals(OwnerRules.Days.ALL, r.days)
        assertEquals("रोज़ रात 10 बजे से सुबह 6 बजे तक आवाज़ 30% से ज़्यादा नहीं", OwnerRules.describe(r))
        assertEquals(22 * 60, parse("raat 10 baje ke baad awaaz kam rakhna")!!.fromMin)
        assertEquals(22 * 60, parse("10 baje ke baad volume kam rakha karo")!!.fromMin)
        val p = parse("raat 11 baje se subah 7 baje tak volume 20 se zyada mat rakhna")!!
        assertEquals(23 * 60, p.fromMin); assertEquals(7 * 60, p.toMin); assertEquals(20, p.value)
        val b = parse("10 baje se 6 baje tak awaaz kam rakhna")!!
        assertEquals("ten at night to six in the morning", 22 * 60 to 6 * 60, b.fromMin to b.toMin)
        val d = parse("dopahar 2 baje se 5 baje tak awaaz kam rakhna")!!
        assertEquals(14 * 60 to 17 * 60, d.fromMin to d.toMin)
        assertEquals("4 बजे", 16 * 60, parse("4 baje se volume kam rakhna")!!.fromMin)
        assertEquals(22 * 60 + 30, parse("रात साढ़े दस बजे के बाद आवाज़ धीमी रखना")!!.fromMin)
    }

    @Test fun rule_notForThingsSaidNow() {
        listOf("awaaz kam karo", "volume zyada karo", "आवाज़ कम कर दो", "volume 20 karo", "9 baje ka match lagao", "10 baje wali news chalao", "kal mausam kaisa rahega",
            "raat 9 baje kaun sa match hai", "tv band karo", "netflix kholo", "aaj raat kya dekhein", "what time is it").forEach { assertNull(it, parse(it)) }
    }

    @Test fun rule_sleepAndOpenAndReminder() {
        val s = parse("roz raat 11 baje tv band kar dena")!!
        assertEquals(OwnerRules.Kind.SLEEP_AT, s.kind); assertEquals(23 * 60, s.fromMin); assertEquals(OwnerRules.Days.ALL, s.days)
        val once = parse("raat 11 baje tv band kar dena")!!
        assertEquals(OwnerRules.Days.ONCE, once.days); assertEquals(today, once.day)
        val o = parse("roz shaam 8 baje hotstar kholna")!!
        assertEquals(OwnerRules.Kind.OPEN_APP_AT, o.kind); assertEquals("in.startv.hotstar", o.arg); assertEquals(20 * 60, o.fromMin)
        val r = parse("शाम 6 बजे मुझे दवा लेने की याद दिलाना")!!
        assertEquals(OwnerRules.Kind.REMIND_AT, r.kind); assertEquals(18 * 60, r.fromMin); assertEquals("दवा लेना", r.arg)
        assertEquals("the next nine o'clock there is", 21 * 60, parse("9 baje yaad dilana ki gas band karni hai")!!.fromMin)
        assertEquals("gas band karni hai", parse("9 baje yaad dilana ki gas band karni hai")!!.arg)
        assertEquals("a time already past means tomorrow", today + 1, parse("subah 7 baje dawa yaad dilana")!!.day)
    }

    @Test fun rule_keepAppAndQuiet() {
        val k = parse("smarttube ko kabhi band mat karna")!!
        assertEquals(OwnerRules.Kind.KEEP_APP, k.kind); assertEquals("org.smarttube", k.arg)
        assertNull("an app that isn't there", parse("foo ko kabhi band mat karna"))
        val q = parse("raat 9 baje ke baad pareshan mat karna")!!
        assertEquals(OwnerRules.Kind.NO_NOTICES, q.kind); assertEquals(21 * 60, q.fromMin); assertEquals(7 * 60, q.toMin)
    }

    @Test fun rule_windowsAndDueTimes() {
        val v = OwnerRules.Rule(OwnerRules.Kind.VOLUME_MAX, 22 * 60, 6 * 60)
        assertEquals(today, OwnerRules.windowDay(v, today, 23 * 60))
        assertEquals("after midnight it is still last night's", today - 1, OwnerRules.windowDay(v, today, 2 * 60))
        assertNull(OwnerRules.windowDay(v, today, 12 * 60))
        val weekdays = v.copy(days = OwnerRules.Days.WEEKDAYS)
        assertEquals(today, OwnerRules.windowDay(weekdays, today, 23 * 60))
        assertNull("Saturday night", OwnerRules.windowDay(weekdays, today + 1, 23 * 60))
        assertEquals("Friday's night runs into Saturday", today, OwnerRules.windowDay(weekdays, today + 1, 60))
        val r = OwnerRules.Rule(OwnerRules.Kind.REMIND_AT, 540, 540)
        assertTrue(OwnerRules.isDue(r, today, 545, 180)); assertFalse(OwnerRules.isDue(r, today, 539, 180))
        assertFalse("once a day", OwnerRules.isDue(r.copy(lastRunDay = today), today, 545, 180))
        val once = r.copy(days = OwnerRules.Days.ONCE, day = today)
        assertFalse(OwnerRules.isOver(once, today, 541)); assertTrue(OwnerRules.isOver(once.copy(lastRunDay = today), today, 541)); assertTrue(OwnerRules.isOver(once, today + 1, 0))
        assertFalse("tomorrow's is not over today", OwnerRules.isOver(once.copy(day = today + 1), today, 1400))
        assertEquals(10, OwnerRules.minutesToNext(listOf(r), 530, 15)); assertEquals(15, OwnerRules.minutesToNext(listOf(r), 0, 15))
    }

    @Test fun rule_talkingAboutThem() {
        val a = parse("raat 10 baje ke baad awaaz kam rakhna")!!.copy(id = "a")
        val b = parse("roz subah 7 baje dawa yaad dilana")!!.copy(id = "b")
        assertTrue(OwnerRules.talk("mere niyam batao", listOf(a, b)) is OwnerRules.Talk.ListThem)
        assertNull(OwnerRules.talk("cricket ke niyam batao", listOf(a, b)))
        assertEquals(listOf(a), (OwnerRules.talk("awaaz wala niyam hatao", listOf(a, b)) as OwnerRules.Talk.Remove).found)
        assertEquals(listOf(b), (OwnerRules.talk("7 बजे वाला नियम हटाओ", listOf(a, b)) as OwnerRules.Talk.Remove).found)
        assertTrue((OwnerRules.talk("niyam hatao", listOf(a, b)) as OwnerRules.Talk.Remove).found.isEmpty())
        assertTrue(OwnerRules.talk("saare niyam hata do", listOf(a, b)) is OwnerRules.Talk.RemoveAll)
    }

    @Test fun rule_fromGemini_onlyKnownKinds() {
        val r = OwnerRules.parseTag("VOLUME_MAX | from=22:00 | to=06:00 | days=WEEKDAYS | value=25", today, 0)!!
        assertEquals(1320, r.fromMin); assertEquals(25, r.value); assertEquals(OwnerRules.Days.WEEKDAYS, r.days)
        assertNull(OwnerRules.parseTag("CHANGE_DNS | value=1", today, 0))
        assertNull("no time", OwnerRules.parseTag("SLEEP_AT | days=ALL", today, 0))
        assertNull(OwnerRules.parseTag("SLEEP_AT | from=99:00", today, 0))
        assertEquals("never silent, never full", 95, OwnerRules.parseTag("VOLUME_MAX | from=1:00 | value=900", today, 0)!!.value)
        assertEquals(r.copy(id = "x", overruled = 2, overruledDay = 9), OwnerRules.fromJson(JSONObject(r.copy(id = "x", overruled = 2, overruledDay = 9).toJson().toString())))
        assertEquals(1, RuleKeeper.stepFor(1, 15)); assertEquals(4, RuleKeeper.stepFor(30, 15))
    }

    // ---------- 8: another way ----------

    @Test fun ways_goOnUntilItHelps() = runBlocking {
        var free = 100
        val seen = mutableListOf<Pair<String, Boolean>>()
        fun way(n: String, gain: Int) = Ways.Way(n) { free += gain; if (gain > 0) "$n +$gain" else null }
        val out = Ways.climb(listOf(way("A", 0), way("B", 50), way("C", 200), way("D", 10)), onResult = { n, ok -> seen += n to ok }) { free >= 300 }
        assertEquals("C", out.solvedBy); assertEquals(listOf("A", "B", "C"), out.tried); assertEquals(listOf("B +50", "C +200"), out.did)
        assertEquals(listOf("A" to false, "B" to false, "C" to true), seen)
        val none = Ways.climb(listOf(way("A", 0))) { true }
        assertTrue("nothing is done when all is well", none.tried.isEmpty())
        assertEquals(listOf("B", "A"), Ways.order(listOf("A", "B")) { if (it == "A") 3 else 0 })
    }

    // ---------- 8 and 9: other apps ----------

    @Test fun apps_closedByThemselves() {
        fun closed(front: Long = now - hour, key: Long = now - 10 * min, screen: Long = 0, own: Long = 0, home: Boolean = true) = AppWatch.closedByItself(front, now, maxOf(key, 0), screen, own, home)
        assertTrue(closed())
        assertFalse("a TV that never shows us the Home button", closed(home = false))
        assertFalse("Home or Back was pressed", closed(key = now - 1_000))
        assertFalse("opened and gone at once", closed(front = now - 5_000))
        assertFalse("the TV just woke up", closed(screen = now - 30_000))
        assertFalse("the agents moved it", closed(own = now - 5_000))
        assertFalse("cast from a phone: no key press at all", closed(key = now - 5 * hour))
    }

    @Test fun apps_androidsOwnBoxes() {
        assertEquals(AppWatch.Trouble.HANG, AppWatch.systemBox("android", listOf("Netflix isn't responding", "Close app", "Wait")))
        assertEquals(AppWatch.Trouble.CRASH, AppWatch.systemBox("android", listOf("YouTube keeps stopping")))
        assertEquals(AppWatch.Trouble.HANG, AppWatch.systemBox("android", listOf("Netflix काम नहीं कर रहा है")))
        assertNull("an app's own words", AppWatch.systemBox("com.netflix.ninja", listOf("isn't responding")))
        assertNull(AppWatch.systemBox("android", listOf("Volume")))
    }

    @Test fun apps_whichOneSlowsTheTv() {
        val good = AppWatch.AppCase("good", visits = 6, freeAfterMb = 330.0)
        val heavy = AppWatch.AppCase("heavy", visits = 5, freeAfterMb = 210.0)
        assertNull("one visit proves nothing", AppWatch.slowest(listOf(good, heavy.copy(visits = 1)), now))
        val (app, why) = AppWatch.slowest(listOf(good, heavy), now)!!
        assertEquals("heavy", app.pkg); assertTrue(why, "120 MB" in why)
        val hung = good.copy(events = listOf(now - day to AppWatch.Trouble.HANG, now - 2 * day to AppWatch.Trouble.HANG))
        assertEquals("good", AppWatch.slowest(listOf(hung, heavy.copy(freeAfterMb = 325.0)), now)!!.first.pkg)
        assertEquals(1, AppWatch.troubled(listOf(hung, heavy), now).size)
        assertTrue("a slow internet is not the app's fault", AppWatch.troubled(listOf(good.copy(events = List(9) { now to AppWatch.Trouble.NET })), now).isEmpty())
        assertEquals(hung, AppWatch.fromJson("good", JSONObject(AppWatch.toJson(hung).toString())))
        assertTrue(AppWatch.asksForSlowApp("kaun sa app tv ko slow kar raha hai")); assertTrue(AppWatch.asksForSlowApp("कौन सा ऐप टीवी को धीमा कर रहा है"))
        assertFalse(AppWatch.asksForSlowApp("tv slow kyon hai")); assertFalse(AppWatch.asksForSlowApp("slow songs chalao"))
    }

    @Test fun apps_noClaimOfClosingOnAndroid14() {
        assertTrue(TeamRules.canCloseApps(33)); assertFalse(TeamRules.canCloseApps(34))
        assertEquals(listOf("TRIM_RAM_SOFT", "DROP_OWN_CACHES"), TeamRules.possible(listOf("TRIM_RAM_SOFT", "KILL_BACKGROUND_APPS", "DROP_OWN_CACHES"), false))
    }

    @Test fun forceStop_pressesOnlyTheRightButtons() {
        val w = ForceStop.Words("Force stop", "If you force stop an app, it may misbehave.", "OK")
        fun next(vararg t: String) = ForceStop.next(t.toList(), "YouTube", w)
        assertEquals(ForceStop.Press.FORCE_STOP, next("YouTube", "Version 5", "Open", "Force stop", "Uninstall updates", "Clear data"))
        assertEquals(ForceStop.Press.OK, next("YouTube", "Force stop", "If you force stop an app, it may misbehave.", "OK", "Cancel"))
        assertEquals("another app's page", ForceStop.Press.NOTHING, next("Netflix", "Open", "Force stop"))
        assertEquals("another app's question", ForceStop.Press.NOTHING, next("Netflix", "Force stop", w.warning, "OK", "Cancel"))
        assertEquals("the uninstall question has an OK too", ForceStop.Press.NOTHING, next("YouTube", "Uninstall", "Do you want to uninstall this app?", "OK", "Cancel"))
        assertEquals(ForceStop.Press.NOTHING, next("YouTube", "Force stop", "Clear data", "OK", "Cancel"))
        assertEquals("page still loading", ForceStop.Press.NOTHING, next()); assertEquals(ForceStop.Press.NOTHING, next("YouTube", "Open"))
        assertTrue("always with the owner's yes", Consent.Topic.RESTART_APP.alwaysAsk)
        val h = Consent.History(yes = 9, askedMs = now - day)
        assertEquals(Consent.Next.ASK, Consent.next(h, now, careful = Consent.Topic.RESTART_APP.alwaysAsk))
    }

    @Test fun apps_reopenedSoonAfterClosing() {
        assertEquals(1, SelfRegret.next(0, 2 * min)); assertEquals(3, SelfRegret.next(2, 9 * min)); assertEquals(0, SelfRegret.next(2, hour))
    }

    // ---------- 9: speaking up, yes and no, taking back ----------

    private fun gate(level: Notices.Level = Notices.Level.SOON, question: Boolean = false, over: Boolean = false, on: Boolean = true, watching: Boolean = false, quiet: Boolean = false, key: Long = hour, shown: Int = 0, age: Long = 0) =
        Notices.Gate.decide(level, question, over, on, watching, quiet, key, shown, age)

    @Test fun notices_neverInTheWay() {
        assertEquals(Notices.Verdict.SHOW, gate())
        assertEquals("a show is on", Notices.Verdict.WAIT, gate(watching = true))
        assertEquals("it explains why the show is stuck", Notices.Verdict.SHOW, gate(Notices.Level.NOW, watching = true))
        assertEquals("the owner is pressing keys", Notices.Verdict.WAIT, gate(question = true, key = 1_000))
        assertEquals("owner's quiet hours", Notices.Verdict.DROP, gate(Notices.Level.NOW, quiet = true))
        assertEquals("four a day is enough", Notices.Verdict.DROP, gate(shown = 4))
        assertEquals("old news", Notices.Verdict.DROP, gate(age = 2 * hour))
        assertEquals("what the owner asked for always comes", Notices.Verdict.SHOW, gate(Notices.Level.OWNERS, watching = true, quiet = true, shown = 9))
        assertEquals("screen off", Notices.Verdict.WAIT, gate(Notices.Level.OWNERS, on = false, age = 9 * hour))
    }

    @Test fun consent_learnsFromYesAndNo() {
        var h = Consent.History()
        assertEquals(Consent.Next.ASK, Consent.next(h, now))
        repeat(3) { h = h.with(Consent.Answer.YES, now) }
        assertEquals(Consent.Next.DO_IT, Consent.next(h, now))
        assertEquals("after mistakes they ask again", Consent.Next.ASK, Consent.next(h, now + hour, careful = true))
        h = h.with(Consent.Answer.NO, now)
        assertEquals(Consent.Next.LEAVE, Consent.next(h, now + 6 * day)); assertEquals(Consent.Next.ASK, Consent.next(h, now + 8 * day))
        h = h.with(Consent.Answer.NO, now)
        assertEquals("a second no: a month", Consent.Next.LEAVE, Consent.next(h, now + 29 * day))
        assertEquals("no answer: tomorrow at the earliest", Consent.Next.LEAVE, Consent.next(Consent.History().with(Consent.Answer.NONE, now), now + hour))
    }

    @Test fun selfCheck_takesBackWhatMadeThingsWorse() {
        val c = SelfCheck.Change("X", SelfCheck.Table.GLOBAL, mapOf("a" to "1"), mapOf("a" to "0.25"), now, troubleBefore = 0.0)
        val as0 = mapOf<String, String?>("a" to "0.250")
        assertEquals(SelfCheck.Verdict.WAIT, SelfCheck.judge(c, as0, false, 0, now + hour))
        assertEquals(SelfCheck.Verdict.WAIT, SelfCheck.judge(c, as0, false, 2, now + hour))
        assertEquals(SelfCheck.Verdict.TAKE_BACK, SelfCheck.judge(c, as0, false, 3, now + hour))
        assertEquals("the TV was like that before", SelfCheck.Verdict.WAIT, SelfCheck.judge(c.copy(troubleBefore = 2.0), as0, false, 3, now + hour))
        assertEquals(SelfCheck.Verdict.OWNER_UNDID, SelfCheck.judge(c, mapOf("a" to "1"), true, 0, now + hour))
        assertEquals(SelfCheck.Verdict.FINE, SelfCheck.judge(c, as0, false, 1, now + 4 * day))
        assertEquals(c, SelfCheck.fromJson(JSONObject(SelfCheck.toJson(c).toString())))
    }

    // ---------- 10: never seen before ----------

    private val ram = Normal.Measure.FREE_RAM
    private fun usual() = (0 until 40).fold(Normal.Usual()) { u, i -> u.learn(330.0 + if (i % 2 == 0) 12 else -12) }

    @Test fun normal_noticesWhatIsFarOff() {
        val u = usual()
        assertFalse(u.isOdd(ram, 300.0)); assertTrue(u.isOdd(ram, 180.0)); assertFalse("more memory is no trouble", u.isOdd(ram, 600.0))
        assertFalse("too few readings to know", Normal.Usual().learn(330.0).isOdd(ram, 10.0))
    }

    @Test fun normal_experimentAndLesson() {
        var usual = mapOf(ram to usual())
        var open = emptyList<Normal.Oddity>()
        fun check(v: Double, at: Long) = Normal.step(usual, open, mapOf(ram to v), at) { listOf("YouTube was updated") }.also { usual = it.usual; open = it.open }
        check(180.0, now)
        assertFalse("once can be chance", open.single().confirmed)
        check(175.0, now + 15 * min)
        val o = open.single()
        assertTrue(o.confirmed); assertEquals("DROP_OWN_CACHES", o.nextWay(true)); assertTrue(o.describe(), "YouTube was updated" in o.describe())
        assertEquals("trouble must not become the normal", 330.0, usual[ram]!!.mean, 5.0)
        open = listOf(o.copy(trials = listOf(Normal.Trial("DROP_OWN_CACHES", now))))
        check(178.0, now + 30 * min)
        assertEquals(false, open.single().trials.single().helped); assertEquals("KILL_BACKGROUND_APPS", open.single().nextWay(true))
        assertNull("Android 14 ignores that one, so it is no experiment there", open.single().nextWay(false))
        open = listOf(open.single().copy(trials = open.single().trials + Normal.Trial("KILL_BACKGROUND_APPS", now)))
        check(325.0, now + 45 * min)
        val end = check(330.0, now + 60 * min)
        assertTrue(open.isEmpty())
        val lesson = Normal.lesson(end.closed.single())!!
        assertTrue(lesson, "KILL_BACKGROUND_APPS" in lesson && AgentBrain.isConcrete(lesson))
    }

    @Test fun normal_adoptsWhatStays_andStores() {
        val o = Normal.Oddity(ram, now - 8 * day, 200.0, 330.0, seen = 9, suspects = listOf("a", "b"), trials = listOf(Normal.Trial("X", 5, false), Normal.Trial("Y", 6)), cause = "c")
        val s = Normal.step(mapOf(ram to usual()), listOf(o), mapOf(ram to 200.0), now) { emptyList() }
        assertTrue(s.open.isEmpty()); assertEquals(200.0, s.usual[ram]!!.mean, 0.1)
        assertEquals(o, Normal.oddityFromJson(JSONObject(Normal.toJson(o).toString())))
        assertEquals(mapOf(ram to "probably the YouTube update"), Normal.parseCauses("ठीक है [CAUSE: UNUSUAL_FREE_RAM | probably the YouTube update] [CAUSE: NOPE | x]"))
    }

    // ---------- 10: the record ----------

    @Test fun trust_onlyDaysCanProveIt() {
        fun days(n: Int, wrongAgo: Int? = null) = (0 until n).map { d -> TrustRecord.Day(today - d, if (d == wrongAgo) mapOf(TrustRecord.What.WRONG to 1) else mapOf(TrustRecord.What.FIXED to 1)) }
        assertFalse(TrustRecord.of(days(44), today).isProven); assertTrue(TrustRecord.of(days(45), today).isProven)
        assertFalse("a mistake last week", TrustRecord.of(days(60, wrongAgo = 6), today).isProven); assertTrue(TrustRecord.of(days(60, wrongAgo = 40), today).isProven)
        assertFalse(TrustRecord.of(days(45).map { it.copy(counts = mapOf(TrustRecord.What.TOLD to 1)) }, today).isProven)
        assertTrue(TrustRecord.isCareful(listOf(TrustRecord.Day(today, mapOf(TrustRecord.What.WRONG to 2))), today))
        assertTrue(TrustRecord.describe(TrustRecord.of(days(12), today)), "33 दिन बाकी" in TrustRecord.describe(TrustRecord.of(days(12), today)))
        assertTrue(TeamRules.asksForRecord("jarvis aur friday par kitna bharosa karu")); assertFalse(TeamRules.asksForRecord("jarvis chalao"))
    }

    // ---------- what the owner reads ----------

    @Test fun report_plainWords() {
        assertEquals("Netflix बार-बार अटक या बंद हो रहा है", OwnerReport.pending("Bug APP_TROUBLE: [Netflix] hung 2x, closed by itself 0x, stuck loading 0x in 7 days"))
        val note = "Bug UNUSUAL_LATENESS: how late the TV reacts is 90ms, usually 8ms on this TV; just before it Voice Notes was updated"
        assertEquals("TV सामान्य से धीमा चल रहा है (Voice Notes के update के बाद से)", OwnerReport.pending(note))
        assertNotNull(OwnerReport.notice(note)); assertNull("not worth a card", OwnerReport.notice("Bug APP_CRASH: 1 app crash(es)"))
        assertEquals("Netflix अटक गया था, उसे दोबारा खोला", OwnerReport.done("[Friday] Restarted stuck app: Netflix"))
        assertEquals("apps की फ़ालतू फ़ाइलें हटाकर 340 MB जगह बनाई", OwnerReport.done("[Jarvis] Optimized TV (Cleared other apps' cache files (340MB))"))
    }
}
