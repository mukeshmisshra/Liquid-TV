package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Standing rules the owner gave by voice ("रात 10 बजे के बाद आवाज़ कम रखना"): understood here, kept
 * until taken back, and carried out by [com.liquidtv.launcher.RuleKeeper]. Only the kinds below
 * exist, so a rule can never make the agents do anything else. The language part has no Android
 * types and is unit-tested.
 */
object OwnerRules {

    enum class Kind {
        /** Volume no higher than value % inside the window. */ VOLUME_MAX,
        /** Standby at that time, after a minute's warning. */ SLEEP_AT,
        /** Show [Rule.arg] at that time. */ REMIND_AT,
        /** Open the app [Rule.arg] at that time, when the TV is on. */ OPEN_APP_AT,
        /** Never close the app [Rule.arg] to free memory. */ KEEP_APP,
        /** No messages from the agents inside the window. */ NO_NOTICES
    }

    enum class Days { ALL, WEEKDAYS, WEEKENDS, ONCE }

    /** [fromMin], [toMin]: minutes after midnight. [day]: the day number of a ONCE rule. */
    data class Rule(
        val kind: Kind,
        val fromMin: Int = 0,
        val toMin: Int = 0,
        val days: Days = Days.ALL,
        val value: Int = 0,
        val arg: String = "",
        val label: String = "",
        val day: Long = 0L,
        val id: String = "",
        val lastRunDay: Long = -1L,
        /** Nights in a row the owner turned the volume back up after this rule lowered it. */
        val overruled: Int = 0,
        val overruledDay: Long = -1L
    ) {
        /** Same rule again (said twice, or with a new number) replaces the old one. */
        fun sameSlot(o: Rule) = kind == o.kind && arg.equals(o.arg, true) &&
            (kind in setOf(Kind.VOLUME_MAX, Kind.KEEP_APP, Kind.NO_NOTICES) || (fromMin == o.fromMin && days == o.days))

        fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("from", fromMin).put("to", toMin).put("days", days.name)
            .put("value", value).put("arg", arg).put("label", label).put("day", day).put("id", id).put("ran", lastRunDay).put("over", overruled).put("overDay", overruledDay)
    }

    fun fromJson(o: JSONObject): Rule? {
        val kind = Kind.values().firstOrNull { it.name == o.optString("kind") } ?: return null
        return Rule(kind, o.optInt("from"), o.optInt("to"), Days.values().firstOrNull { it.name == o.optString("days") } ?: Days.ALL,
            o.optInt("value"), o.optString("arg"), o.optString("label"), o.optLong("day"), o.optString("id"), o.optLong("ran", -1L), o.optInt("over"), o.optLong("overDay", -1L))
    }

    // ---------- understanding ----------

    private val NUMBER_WORDS = listOf(
        listOf("ek", "एक"), listOf("do", "दो"), listOf("teen", "tin", "तीन"), listOf("char", "chaar", "चार"),
        listOf("paanch", "panch", "पांच", "पाँच"), listOf("chhe", "chhah", "chah", "che", "छह", "छः", "छे", "छ"), listOf("saat", "सात"),
        listOf("aath", "आठ"), listOf("nau", "नौ"), listOf("das", "दस"), listOf("gyarah", "gyara", "ग्यारह"), listOf("barah", "baarah", "बारह")
    ).flatMapIndexed { i, ws -> ws.map { it to i + 1 } }.toMap()

    /** Lower case, plain digits, and one spelling for letters with a nukta (ज़ and ज). */
    fun tidy(text: String): String {
        val s = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace("\u093C", "")
        return Normalizer.normalize(s, Normalizer.Form.NFC)
            .map { if (it in '०'..'९') '0' + (it - '०') else it }.joinToString("")
            .replace(Regex("""[।,.!?"]+(?=\s|$)"""), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun words(vararg w: String) = Regex("(?<![\\p{L}\\p{M}\\p{N}])(?:${w.joinToString("|")})(?![\\p{L}\\p{M}\\p{N}])")

    private const val PERIOD = "subah|सुबह|savere|सवेरे|morning|dopahar|dopeher|दोपहर|afternoon|shaam|sham|शाम|evening|raat|rat|रात|night"
    private const val HALF = "saadhe|sadhe|saade|साढे|sava|सवा|paune|पौने"
    private val TIME = Regex(
        "(?:(?<![\\p{L}\\p{M}])($PERIOD)\\s+(?:ko\\s+|को\\s+|ke\\s+|के\\s+)?)?(?:(?<![\\p{L}\\p{M}])($HALF)\\s+)?" +
            "(?:(\\d{1,2})(?::(\\d{2}))?|(?<![\\p{L}\\p{M}])(${NUMBER_WORDS.keys.sortedByDescending { it.length }.joinToString("|")}))\\s*" +
            "(baje|bje|बजे|बजकर|am|pm|a\\.m|p\\.m|o'clock)(?![\\p{L}\\p{M}])"
    )

    /** [bare]: said without morning or evening ("10 बजे"). */
    data class Time(val min: Int, val range: IntRange, val after: String, val bare: Boolean)

    /** Clock times in [s] in order. [evening]: without "सुबह/रात" a late-looking hour means the night. */
    fun times(s: String, evening: Boolean): List<Time> = TIME.findAll(s).mapNotNull { m ->
        val (period, half, digits, mins, word, unit) = m.destructured
        var h = digits.toIntOrNull() ?: NUMBER_WORDS[word] ?: return@mapNotNull null
        var mi = mins.toIntOrNull() ?: 0
        if (h > 23 || mi > 59) return@mapNotNull null
        if (h <= 12) {
            val pm = when {
                unit.startsWith("p") -> h != 12
                unit.startsWith("a") -> { if (h == 12) h = 0; false }
                period in setOf("raat", "rat", "रात", "night") -> { if (h == 12) h = 0; h in 6..11 }
                period in setOf("shaam", "sham", "शाम", "evening") -> h != 12
                period in setOf("dopahar", "dopeher", "दोपहर", "afternoon") -> h in 1..5
                period.isNotEmpty() -> false
                evening -> { if (h == 12) h = 0; h in 4..11 }
                else -> h in 1..4
            }
            if (pm) h += 12
        }
        when (half) {
            "" -> Unit
            "sava", "सवा" -> mi = 15
            "paune", "पौने" -> { h = (h + 23) % 24; mi = 45 }
            else -> mi = 30
        }
        Time(h * 60 + mi, m.range, s.substring(m.range.last + 1).trimStart().substringBefore(' '), period.isEmpty() && h <= 23 && digits.toIntOrNull().let { it == null || it <= 12 } && !unit.startsWith("a") && !unit.startsWith("p"))
    }.toList()

    private val VOLUME = words("awaaz", "awaz", "aawaz", "aawaaz", "volume", "sound", "आवाज", "वॉल्यूम", "वाल्यूम", "साउंड")
    private val LESS = words("kam", "low", "lower", "dheemi", "dhimi", "dheema", "dhima", "कम", "धीमी", "धीमा", "zyada", "jyada", "ज्यादा", "upar", "ऊपर", "above", "more")
    private val KEEP = words("rakhna", "rakho", "rakhiye", "rakhiyega", "rakh", "rakhe", "rakha", "keep", "रखना", "रखो", "रखिए", "रखिएगा", "रख", "रखे", "रखा", "mat", "मत", "na", "ना", "never")
    private val DAILY = words("roz", "roj", "rozana", "har din", "har raat", "har subah", "hamesha", "daily", "every day", "every night", "always",
        "रोज", "रोजाना", "हर दिन", "हर रात", "हर सुबह", "हमेशा")
    private val TODAY = words("aaj", "आज", "today", "tonight", "abhi", "अभी")
    private val TOMORROW = words("kal", "कल", "tomorrow")
    private val WEEKEND = words("weekend", "weekends", "shanivar", "ravivar", "itwar", "sunday", "saturday", "शनिवार", "रविवार", "इतवार", "वीकेंड")
    private val WEEKDAY = words("weekday", "weekdays", "somvar se shukravar", "सोमवार से शुक्रवार")
    private val TV = words("tv", "t v", "टीवी", "टी वी")
    private val OFF = words("band", "off", "sula", "बंद", "ऑफ", "सुला")
    private val REMIND = words("yaad dila", "yaad dilana", "yaad dila dena", "yaad dilao", "yaad dila do", "remind", "remind me", "याद दिला", "याद दिलाना", "याद दिलाओ")
    private val OPEN = words("khol", "kholna", "kholo", "khol dena", "chala", "chalana", "chala dena", "laga", "lagana", "laga dena", "open",
        "खोल", "खोलना", "खोलो", "चला", "चलाना", "लगा", "लगाना")
    private val NEVER = words("kabhi", "never", "कभी", "hamesha", "हमेशा")
    private val DONT = words("mat", "na", "nahi", "nahin", "don't", "dont", "never", "मत", "ना", "नहीं")
    private val NOTICES = words("pareshan", "disturb", "notice", "notices", "suchna", "soochna", "message", "messages", "notification", "notifications",
        "परेशान", "डिस्टर्ब", "सूचना", "संदेश", "मैसेज", "नोटिफिकेशन")
    private val QUESTION = words("kya", "kaise", "kyon", "kyun", "kaun", "kaunsa", "how", "what", "why", "when", "क्या", "कैसे", "क्यों", "कौन")
    private val APP_WORD = words("app", "ऐप", "एप")

    /**
     * The rule in [text], or null when it isn't one (an order for right now, or a question).
     * [findApp]: the app a phrase names, as package to label. [today]: day number, [nowMin]: minutes after midnight.
     */
    fun parse(text: String, today: Long, nowMin: Int, findApp: (String) -> Pair<String, String>? = { null }): Rule? {
        val s = tidy(text)
        if (QUESTION.containsMatchIn(s) && !REMIND.containsMatchIn(s)) return null
        val night = !REMIND.containsMatchIn(s) && !OPEN.containsMatchIn(s)
        val t = times(s, evening = night)
        fun days(default: Days) = when {
            WEEKEND.containsMatchIn(s) -> Days.WEEKENDS
            WEEKDAY.containsMatchIn(s) -> Days.WEEKDAYS
            DAILY.containsMatchIn(s) -> Days.ALL
            TODAY.containsMatchIn(s) || TOMORROW.containsMatchIn(s) -> Days.ONCE
            else -> default
        }
        // "Kal subah 6 baje tak" names tomorrow for its end: that night begins today.
        val endsTomorrow = t.size == 1 && t[0].after in setOf("tak", "तक", "till", "until")
        fun once(d: Days, from: Int, to: Int = from) =
            if (d != Days.ONCE) 0L else onceDay(from, to, today, nowMin, TOMORROW.containsMatchIn(s) && !(endsTomorrow && from > to))
        fun window(defaultTo: Int): Pair<Int, Int> = when {
            // "10 baje se 6 baje tak": the first six o'clock after ten.
            t.size >= 2 -> t[0].min to if (t[1].bare) (t[1].min % 720).let { a -> listOf(a, a + 720).minByOrNull { Math.floorMod(it - t[0].min - 1, 1440) }!! } else t[1].min
            t[0].after in setOf("tak", "तक", "till", "until") -> (if (night) 22 * 60 else 0) to t[0].min
            else -> t[0].min to defaultTo
        }

        if (REMIND.containsMatchIn(s)) {
            val at = t.firstOrNull() ?: return null
            // "9 बजे" with no part of day: the next 9 o'clock there is.
            val d = days(Days.ONCE)
            val min = if (at.bare && d == Days.ONCE && !TOMORROW.containsMatchIn(s)) nextClock(at.min, nowMin) else at.min
            val what = reminderText(text, s, at)
            return Rule(Kind.REMIND_AT, min, min, d, arg = what, day = once(d, min))
        }
        if (t.isNotEmpty() && VOLUME.containsMatchIn(s) && LESS.containsMatchIn(s) &&
            (KEEP.containsMatchIn(s) || DAILY.containsMatchIn(s) || t[0].after in setOf("ke", "के", "se", "से"))
        ) {
            val (from, to) = window(6 * 60)
            val outside = StringBuilder(s).also { b -> t.reversed().forEach { b.setRange(it.range.first, it.range.last + 1, " ") } }
            val pct = Regex("""(\d{1,3})\s*(?:%|percent|प्रतिशत|se|से|tak|तक|par|pe|पर|above|\s*$)""").find(outside)?.groupValues?.get(1)?.toInt()
            val d = days(Days.ALL)
            return Rule(Kind.VOLUME_MAX, from, to, d, value = (pct ?: 30).coerceIn(5, 95), day = once(d, from, to))
        }
        if (NOTICES.containsMatchIn(s) && DONT.containsMatchIn(s)) {
            if (t.isEmpty()) return days(Days.ALL).let { Rule(Kind.NO_NOTICES, 0, 1440, it, day = if (it == Days.ONCE) once(it, 0, 1440) else today) }
            val (from, to) = window(7 * 60)
            val d = days(Days.ALL)
            return Rule(Kind.NO_NOTICES, from, to, d, day = once(d, from, to))
        }
        if (NEVER.containsMatchIn(s) && DONT.containsMatchIn(s) && OFF.containsMatchIn(s) && t.isEmpty()) {
            val name = s.replace(NEVER, " ").replace(DONT, " ").replace(OFF, " ").replace(APP_WORD, " ")
                .replace(words("ko", "को", "karna", "करना", "karo", "करो", "close"), " ").trim()
            return findApp(name)?.let { Rule(Kind.KEEP_APP, 0, 1440, arg = it.first, label = it.second) }
        }
        if (t.isNotEmpty() && TV.containsMatchIn(s) && OFF.containsMatchIn(s) && !DONT.containsMatchIn(s)) {
            val d = days(Days.ONCE)
            return Rule(Kind.SLEEP_AT, t[0].min, t[0].min, d, day = once(d, t[0].min))
        }
        if (t.isNotEmpty() && OPEN.containsMatchIn(s) && !DONT.containsMatchIn(s)) {
            val name = s.removeRange(t[0].range.first, t[0].range.last + 1).replace(OPEN, " ").replace(DAILY, " ").replace(TODAY, " ").replace(TOMORROW, " ")
                .replace(APP_WORD, " ").replace(TV, " ").replace(words("dena", "देना", "do", "दो", "par", "पर", "pe", "ko", "को", "me", "में"), " ")
                .replace(Regex("\\s+"), " ").trim()
            val app = name.takeIf { it.length >= 2 }?.let(findApp) ?: return null
            val d = days(Days.ONCE)
            return Rule(Kind.OPEN_APP_AT, t[0].min, t[0].min, d, arg = app.first, label = app.second, day = once(d, t[0].min))
        }
        return null
    }

    /**
     * The day a one-time rule belongs to, by the day it begins: a window that holds right now began
     * today or, after midnight, yesterday; any other begins at its next start. [tomorrow]: the owner said so.
     */
    fun onceDay(from: Int, to: Int, today: Long, nowMin: Int, tomorrow: Boolean = false): Long = when {
        tomorrow -> today + 1
        to - from >= 1440 || nowMin < from && from <= to -> today
        from > to -> if (nowMin < to) today - 1 else today
        nowMin < to -> today
        else -> today + 1
    }

    /** The first time after [nowMin] that a clock shows this hour, morning or evening. */
    private fun nextClock(min: Int, nowMin: Int): Int {
        val a = min % 720
        return listOf(a, a + 720).firstOrNull { it > nowMin } ?: a
    }

    /** What to be reminded of: after "कि", or what is left without the time and the asking. */
    private fun reminderText(raw: String, tidied: String, at: Time): String {
        val after = Regex("(?:yaad dila(?:na|o|do| dena| do)?|remind me|याद दिला(?:ना|ओ| देना| दो)?)\\s+(?:ki|के|कि|to|that)\\s+(.+)$").find(tidied)?.groupValues?.get(1)
        val left = (after ?: tidied.removeRange(at.range.first, at.range.last + 1).replace(REMIND, " "))
            .replace(DAILY, " ").replace(TODAY, " ").replace(TOMORROW, " ")
            .replace(words("mujhe", "मुझे", "muje", "dena", "देना", "do", "दो", "ke liye", "के लिए", "ki", "कि", "par", "पर", "pe", "ko", "को", "please", "zara", "जरा"), " ")
            .replace(Regex("\\s+"), " ").trim().replace(Regex(" (?:की|का|ki|ka)$"), "")
        // The owner's own spelling where it is still one piece in what they said.
        val i = raw.lowercase().indexOf(left)
        val words = if (i >= 0 && left.isNotEmpty()) raw.substring(i, i + left.length) else left
        // "दवा लेने की याद" is about "दवा लेना".
        val plain = if (words.endsWith("ने")) words.dropLast(2) + "ना" else if (Regex("[a-z]ne$").containsMatchIn(words) && after == null) words.dropLast(1) + "a" else words
        return plain.ifBlank { "आपने याद दिलाने को कहा था" }.take(90)
    }

    private val CLOCK = Regex("""(\d{1,2}):(\d{2})""")

    /**
     * A rule Gemini understood where [parse] did not: `[RULE: VOLUME_MAX | from=22:00 | to=06:00 |
     * days=ALL | value=30]`. Anything outside the known kinds and bounds is dropped. [asked]: the owner's
     * own words, because the tag can't say "tomorrow".
     */
    fun parseTag(tag: String, today: Long, nowMin: Int, asked: String = "", findApp: (String) -> Pair<String, String>? = { null }): Rule? {
        val parts = tag.split('|').map { it.trim() }
        val kind = Kind.values().firstOrNull { it.name.equals(parts.firstOrNull(), true) } ?: return null
        val f = parts.drop(1).mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to it[1].trim() } }.toMap()
        fun clock(k: String): Int? = f[k]?.let { CLOCK.matchEntire(it) }?.let { m -> (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()).takeIf { it in 0..1440 } }
        val from = clock("from")
        val needsTime = kind != Kind.KEEP_APP && kind != Kind.NO_NOTICES
        if (needsTime && from == null) return null
        val d = Days.values().firstOrNull { it.name.equals(f["days"], true) } ?: Days.ALL
        val app = if (kind == Kind.KEEP_APP || kind == Kind.OPEN_APP_AT) f["app"]?.let(findApp) ?: return null else null
        val text = f["text"].orEmpty().take(90)
        if (kind == Kind.REMIND_AT && text.isBlank()) return null
        val start = from ?: 0
        val to = clock("to") ?: when (kind) { Kind.VOLUME_MAX -> 360; Kind.NO_NOTICES -> if (from == null) 1440 else 420; else -> start }
        return Rule(kind, start, to, d, (f["value"]?.filter { it.isDigit() }?.toIntOrNull() ?: 30).coerceIn(5, 95), app?.first ?: text, app?.second.orEmpty(),
            if (d == Days.ONCE) onceDay(start, to, today, nowMin, TOMORROW.containsMatchIn(tidy(asked))) else 0L)
    }

    // ---------- saying it back ----------

    fun timeText(min: Int): String {
        val m = Math.floorMod(min, 1440)
        val h = m / 60
        val part = when (h) { in 4..11 -> "सुबह"; in 12..15 -> "दोपहर"; in 16..19 -> "शाम"; else -> "रात" }
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$part $h12${if (m % 60 == 0) "" else ":%02d".format(m % 60)} बजे"
    }

    /** [today]: given, a one-time rule also says whether it is for today or tomorrow. */
    fun describe(r: Rule, today: Long? = null): String {
        val on = if (r.days == Days.ONCE && today != null && r.kind != Kind.KEEP_APP) (if (r.day > today) "कल " else "आज ") else when (r.days) { Days.ALL -> "रोज़ "; Days.WEEKDAYS -> "सोमवार से शुक्रवार "; Days.WEEKENDS -> "शनिवार-रविवार "; Days.ONCE -> "" }
        val window = if (r.toMin - r.fromMin >= 1440) "" else "${timeText(r.fromMin)} से ${timeText(r.toMin)} तक "
        return when (r.kind) {
            Kind.VOLUME_MAX -> "$on${window}आवाज़ ${r.value}% से ज़्यादा नहीं"
            Kind.SLEEP_AT -> "$on${timeText(r.fromMin)} TV बंद"
            Kind.REMIND_AT -> "$on${timeText(r.fromMin)} याद दिलाना: ${r.arg}"
            Kind.OPEN_APP_AT -> "$on${timeText(r.fromMin)} ${r.label} खोलना"
            Kind.KEEP_APP -> "${r.label} को कभी बंद नहीं करना"
            Kind.NO_NOTICES -> if (window.isBlank()) "कोई सूचना नहीं दिखाना" else "$on${window}कोई सूचना नहीं"
        }
    }

    // ---------- when ----------

    private fun dayFits(r: Rule, day: Long): Boolean = when (r.days) {
        Days.ALL -> true
        Days.ONCE -> day == r.day
        Days.WEEKENDS -> Habits.isWeekend(day * 24)
        Days.WEEKDAYS -> !Habits.isWeekend(day * 24)
    }

    /** The day a window that holds now began on, or null when now is outside it. A night belongs to its evening. */
    fun windowDay(r: Rule, day: Long, min: Int): Long? {
        val start = when {
            r.fromMin <= r.toMin -> if (min in r.fromMin until r.toMin) day else return null
            min >= r.fromMin -> day
            min < r.toMin -> day - 1
            else -> return null
        }
        return start.takeIf { dayFits(r, it) }
    }

    /** A timed rule is due from its minute on, for [graceMin] minutes, once that day. */
    fun isDue(r: Rule, day: Long, min: Int, graceMin: Int): Boolean =
        dayFits(r, day) && r.lastRunDay != day && min - r.fromMin in 0..graceMin

    fun isOver(r: Rule, day: Long, min: Int): Boolean = r.days == Days.ONCE && r.kind != Kind.KEEP_APP &&
        (r.lastRunDay >= 0 && r.kind !in setOf(Kind.VOLUME_MAX, Kind.NO_NOTICES) || day > r.day + 1 || (day == r.day + 1 && r.fromMin <= r.toMin) ||
            (day == r.day && r.fromMin <= r.toMin && min > r.toMin + 120))

    /** Minutes until some rule next has something to do, at most [cap]. */
    fun minutesToNext(rules: List<Rule>, min: Int, cap: Int): Int =
        rules.filter { it.kind != Kind.KEEP_APP }.map { Math.floorMod(it.fromMin - min, 1440) }.filter { it > 0 }.minOrNull()?.coerceAtMost(cap) ?: cap

    // ---------- talking about them ----------

    private val RULE_WORD = words("niyam", "niyamon", "rule", "rules", "नियम", "नियमों")
    private val OURS = words("mere", "mera", "meri", "hamare", "apne", "my", "our", "tv", "jarvis", "friday", "मेरे", "मेरा", "हमारे", "अपने", "टीवी", "जार्विस", "फ्राइडे")
    private val REMOVE = words("hata", "hatao", "hata do", "hatado", "delete", "remove", "cancel", "bhool jao", "bhul jao", "हटा", "हटाओ", "भूल जाओ", "कैंसल", "डिलीट")
    private val EVERY = words("saare", "sare", "sab", "sabhi", "all", "सारे", "सब", "सभी")
    private val LAST = words("aakhri", "akhri", "last", "pichla", "आखरी", "आखिरी", "पिछला")

    sealed class Talk {
        object ListThem : Talk()
        object RemoveAll : Talk()
        /** [found]: the rules meant; empty when it isn't clear which. */
        data class Remove(val found: List<Rule>) : Talk()
    }

    /** "Mere niyam batao", "10 baje wala niyam hatao", "saare niyam hatao"; null when [text] is about something else ("cricket ke niyam"). */
    fun talk(text: String, rules: List<Rule>): Talk? {
        val s = tidy(text)
        if (!RULE_WORD.containsMatchIn(s)) return null
        if (REMOVE.containsMatchIn(s)) {
            if (EVERY.containsMatchIn(s)) return Talk.RemoveAll
            if (rules.size == 1) return Talk.Remove(rules)
            if (LAST.containsMatchIn(s)) return Talk.Remove(rules.takeLast(1))
            val at = (times(s, true) + times(s, false)).map { it.min }.toSet()
            val kind = when {
                VOLUME.containsMatchIn(s) -> Kind.VOLUME_MAX
                REMIND.containsMatchIn(s) || words("yaad", "याद").containsMatchIn(s) -> Kind.REMIND_AT
                NOTICES.containsMatchIn(s) -> Kind.NO_NOTICES
                TV.containsMatchIn(s) && OFF.containsMatchIn(s) -> Kind.SLEEP_AT
                else -> null
            }
            val named = rules.filter { r -> tidy(r.label.ifBlank { r.arg }).let { it.length >= 3 && it in s } }
            val found = named.ifEmpty { rules.filter { r -> (kind != null || at.isNotEmpty()) && (kind == null || r.kind == kind) && (at.isEmpty() || r.fromMin in at) } }
            return Talk.Remove(found.takeIf { it.size == 1 } ?: emptyList())
        }
        return if (OURS.containsMatchIn(s) || s.split(' ').size <= 2) Talk.ListThem else null
    }

    /** Everything the owner says about rules, carried out and answered in one line; null when it isn't about them. */
    fun answer(context: Context, text: String, findApp: (String) -> Pair<String, String>?): String? {
        val rules = all(context)
        when (val t = talk(text, rules)) {
            is Talk.ListThem -> return if (rules.isEmpty()) "अभी कोई नियम नहीं है। आप कह सकते हैं: रात 10 बजे के बाद आवाज़ कम रखना।"
                else "आपके ${if (rules.size == 1) "1 नियम" else "${rules.size} नियम"} हैं। " + rules.joinToString(" ") { "${describe(it)}।" }
            is Talk.RemoveAll -> {
                rules.forEach { remove(context, it.id) }
                return if (rules.isEmpty()) "कोई नियम था ही नहीं।" else "सारे नियम हटा दिए।"
            }
            is Talk.Remove -> {
                if (rules.isEmpty()) return "कोई नियम था ही नहीं।"
                val r = t.found.firstOrNull() ?: return "कौन सा नियम हटाना है? " + rules.joinToString(" ") { "${describe(it)}।" }
                remove(context, r.id)
                return "नियम हटा दिया: ${describe(r)}।"
            }
            null -> Unit
        }
        val c = java.util.Calendar.getInstance()
        val rule = parse(text, TrustRecord.today(), c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE), findApp) ?: return null
        return "ठीक है, याद रहेगा। ${describe(add(context, rule), today = TrustRecord.today())}।"
    }

    /** Applies Gemini's [RULE: ...] tags and returns the text without them. */
    fun applyTags(context: Context, text: String, asked: String = "", findApp: (String) -> Pair<String, String>?): String {
        val c = java.util.Calendar.getInstance()
        val min = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        val tag = Regex("""\[RULE:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE)
        val tags = tag.findAll(text).map { it.groupValues[1] }.toList()
        val added = tags.mapNotNull { parseTag(it, TrustRecord.today(), min, asked, findApp) }.map { add(context, it) }
        val left = text.replace(tag, "").trim()
        // Said yes to, but not a rule the app can keep: do not let the promise stand.
        return if (tags.isNotEmpty() && added.isEmpty()) "$left यह नियम सेव नहीं हो पाया, समय के साथ दोबारा कहिए।".trim() else left
    }

    // ---------- keeping ----------

    private const val FILE_NAME = "owner_rules.json"
    private const val MAX_RULES = 20
    private val lock = Any()

    fun all(context: Context): List<Rule> = synchronized(lock) {
        val a = AgentStore.load(context.filesDir, FILE_NAME).optJSONArray("rules") ?: return emptyList()
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::fromJson) }
    }

    fun add(context: Context, rule: Rule): Rule = synchronized(lock) {
        val kept = rule.copy(id = "r_${System.nanoTime()}")
        store(context, all(context).filterNot { it.sameSlot(rule) }.takeLast(MAX_RULES - 1) + kept)
        com.liquidtv.launcher.RuleKeeper.refresh()
        kept
    }

    fun remove(context: Context, id: String) = synchronized(lock) { store(context, all(context).filterNot { it.id == id }) }

    fun update(context: Context, rule: Rule) = synchronized(lock) { store(context, all(context).map { if (it.id == rule.id) rule else it }) }

    fun keptApps(context: Context): Set<String> = all(context).filter { it.kind == Kind.KEEP_APP }.map { it.arg }.toSet()

    private fun store(context: Context, rules: List<Rule>) {
        AgentStore.save(context.filesDir, FILE_NAME, JSONObject().put("rules", JSONArray().also { a -> rules.forEach { a.put(it.toJson()) } }))
        AgentStore.flush()
    }
}
