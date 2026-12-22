package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Self-learning memory shared by Jarvis (Agent 1) and Friday (Agent 2).
 *
 * The agents get smarter on their own, without anyone editing their prompts:
 *  1. Evidence: every action's real effect (free RAM before/after, files cleaned, success) is
 *     measured and accumulated per action, so the agents learn which actions actually help on
 *     THIS TV and which are useless.
 *  2. Lessons: after each cycle Gemini may write [LESSON: ...]. Lessons gain confidence when the
 *     agents confirm them again ([CONFIRM_LESSON: ...]), lose it when unconfirmed, and are
 *     dropped when wrong ([FORGET_LESSON: ...]) or stale. A daily reflection pass consolidates.
 *  3. Tuning: agents may adjust a few thresholds with [TUNE: key=value]; values are clamped to
 *     safe bounds so learning can never push the TV into a harmful setting.
 *  4. Habits: when the TV is usually on ([Habits]) and free RAM per hour of day, so the agents
 *     prepare the home screen before the owner comes and keep quiet while the TV is in use.
 *  5. Alert memory: the same alert (e.g. a subscription expiry) is spoken at most once a day.
 */
object AgentBrain {

    private const val TAG = "LiquidTV_Brain"
    private const val FILE_NAME = "agent_brain.json"
    private const val MAX_LESSONS = 20
    private const val MAX_OUTCOMES = 12
    private const val REFLECTION_INTERVAL_MS = 24 * 60 * 60_000L
    private const val ALERT_REPEAT_MS = 20 * 60 * 60_000L
    private const val LESSON_STALE_MS = 3 * 24 * 60 * 60_000L
    private const val NET_CHECK_MS = 55 * 60_000L
    private val lock = Any()

    /** Tunable thresholds with safe bounds. Agents can only move values inside [min, max]. */
    enum class Tunable(val key: String, val default: Int, val min: Int, val max: Int, val meaning: String) {
        RAM_TRIM_THRESHOLD_MB("ram_trim_threshold_mb", 260, 160, 400, "trim RAM when free RAM is below this many MB"),
        STALE_CACHE_DAYS("stale_cache_days", 7, 2, 21, "poster cache files older than this many days are deleted"),
        KILL_BG_MIN_GAIN_MB("kill_bg_min_gain_mb", 15, 5, 60, "keep killing background apps only if it frees at least this much RAM on average")
    }

    data class Lesson(
        val id: String,
        val text: String,
        val confidence: Int,
        val author: String,
        val createdMs: Long,
        val lastConfirmedMs: Long
    )

    // ---------------------------------------------------------------- policy

    fun policy(context: Context, t: Tunable): Int = synchronized(lock) {
        val v = load(context).optJSONObject("policy")?.optInt(t.key, t.default) ?: t.default
        v.coerceIn(t.min, t.max)
    }

    /** Puts a threshold back to an earlier value ([SelfCheck]). */
    fun setPolicy(context: Context, t: Tunable, value: Int) = synchronized(lock) {
        val root = load(context)
        setPolicy(root, t, value)
        save(context, root)
    }

    private fun setPolicy(root: JSONObject, t: Tunable, value: Int) {
        val p = root.optJSONObject("policy") ?: JSONObject().also { root.put("policy", it) }
        p.put(t.key, value.coerceIn(t.min, t.max))
    }

    // ---------------------------------------------------------------- evidence

    /** Records one action's measured effect. ramBefore/After may be -1 when not measured. */
    fun recordAction(context: Context, action: String, success: Boolean, ramBeforeMb: Long = -1, ramAfterMb: Long = -1) =
        synchronized(lock) {
            val root = load(context)
            val stats = root.optJSONObject("actions") ?: JSONObject().also { root.put("actions", it) }
            val s = stats.optJSONObject(action) ?: JSONObject()
            s.put("runs", s.optInt("runs") + 1)
            if (success) s.put("ok", s.optInt("ok") + 1)
            s.put("fails", if (success) 0 else s.optInt("fails") + 1)
            if (ramBeforeMb >= 0 && ramAfterMb >= 0) {
                val gain = ramAfterMb - ramBeforeMb
                s.put("recentGain", TeamRules.blendGain(recentGain(s), gain))
                s.put("gainSum", s.optLong("gainSum") + gain)
                s.put("measured", s.optInt("measured") + 1)
            }
            val now = System.currentTimeMillis()
            s.put("last", now)
            // Last few run times, so the agents can see a fix that keeps having to be repeated.
            val recent = s.optJSONArray("recent") ?: JSONArray()
            recent.put(now)
            while (recent.length() > 8) recent.remove(0)
            s.put("recent", recent)
            stats.put(action, s)
            save(context, root)
        }

    /** The recent gain of an action; for one measured before this was kept, its lifetime average. */
    private fun recentGain(s: JSONObject): Double? = when {
        s.has("recentGain") -> s.optDouble("recentGain")
        s.optInt("measured") > 0 -> s.optLong("gainSum").toDouble() / s.optInt("measured")
        else -> null
    }

    /** How many times in a row [action] did not do what it was for; forgotten after a week. */
    fun failsInARow(context: Context, action: String): Int = synchronized(lock) {
        val s = load(context).optJSONObject("actions")?.optJSONObject(action) ?: return 0
        if (System.currentTimeMillis() - s.optLong("last") > 7 * 24 * 3600_000L) 0 else s.optInt("fails")
    }

    /** How many times [action] ran in the last [withinMs]. */
    fun recentRuns(context: Context, action: String, withinMs: Long): Int = synchronized(lock) {
        val r = load(context).optJSONObject("actions")?.optJSONObject(action)?.optJSONArray("recent") ?: return 0
        val since = System.currentTimeMillis() - withinMs
        (0 until r.length()).count { r.optLong(it) > since }
    }

    /**
     * Learned verdict on a memory action, from what it lately freed on this TV: closing background
     * apps makes Netflix/YouTube start cold, and emptying the poster cache makes posters reload, so
     * neither is done while it frees too little. See [TeamRules.isWorthIt].
     */
    fun isWorthIt(context: Context, action: String, minGainMb: Int): Boolean = synchronized(lock) {
        val s = load(context).optJSONObject("actions")?.optJSONObject(action) ?: return true
        TeamRules.isWorthIt(s.optInt("measured"), recentGain(s) ?: 0.0, minGainMb, System.currentTimeMillis() - s.optLong("last"))
    }

    /** Records one full cycle and updates hour-of-day habits. */
    fun recordCycle(
        context: Context,
        author: String,
        ramBeforeMb: Long,
        ramAfterMb: Long,
        executed: List<String>,
        tvInUse: Boolean
    ) = synchronized(lock) {
        val root = load(context)
        val outcomes = root.optJSONArray("outcomes") ?: JSONArray()
        val list = mutableListOf<JSONObject>()
        for (i in 0 until outcomes.length()) outcomes.optJSONObject(i)?.let { list.add(it) }
        list.add(JSONObject().apply {
            put("t", stamp())
            put("by", author)
            put("before", ramBeforeMb)
            put("after", ramAfterMb)
            put("did", executed.take(5).joinToString(", "))
        })
        root.put("outcomes", JSONArray(list.takeLast(MAX_OUTCOMES)))

        // Hour-of-day habits: moving average of free RAM, and whether the TV was on.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val ramArr = root.optJSONArray("hourRam") ?: JSONArray().also { a -> repeat(24) { a.put(-1) } }
        val prev = ramArr.optDouble(hour, -1.0)
        ramArr.put(hour, if (prev < 0) ramAfterMb.toDouble() else prev * 0.7 + ramAfterMb * 0.3)
        root.put("hourRam", ramArr)
        root.put("habits", Habits.fromJson(root.optJSONObject("habits"))
            .observe(Habits.hourNumber(System.currentTimeMillis()), tvInUse).toJson())
        root.remove("hourUse") // counted every check, not every hour; replaced by [Habits]
        root.remove("hourSeen")
        root.put("cycles", root.optInt("cycles") + 1)
        save(context, root)
    }

    /** Keeps the last 10 throughput samples (kbps) per hour of day. */
    fun recordNetSample(context: Context, hour: Int, kbps: Int) = synchronized(lock) {
        if (kbps <= 0 || hour !in 0..23) return
        val root = load(context)
        val net = root.optJSONObject("net") ?: JSONObject().also { root.put("net", it) }
        val arr = net.optJSONArray(hour.toString()) ?: JSONArray()
        arr.put(kbps)
        while (arr.length() > 10) arr.remove(0)
        net.put(hour.toString(), arr)
        save(context, root)
    }

    /** One speed test an hour is plenty to learn slow hours; marks it as taken when due. */
    fun netCheckDue(context: Context): Boolean = synchronized(lock) {
        val root = load(context)
        val now = System.currentTimeMillis()
        if (now - root.optLong("lastNetCheck") in 0 until NET_CHECK_MS) return false
        root.put("lastNetCheck", now)
        save(context, root)
        true
    }

    fun habits(context: Context): Habits = synchronized(lock) { Habits.fromJson(load(context).optJSONObject("habits")) }

    // ---------------------------------------------------------------- storage trend

    /** One free-storage reading per day, for the last two weeks. Returns the MB used since yesterday, on the day's first reading only. */
    fun recordStorage(context: Context, freeMb: Long): Long? = synchronized(lock) {
        val root = load(context)
        val days = root.optJSONObject("storageDays") ?: JSONObject().also { root.put("storageDays", it) }
        val today = Math.floorDiv(Habits.hourNumber(System.currentTimeMillis()), 24L)
        if (days.has(today.toString())) return null
        val yesterday = if (days.has((today - 1).toString())) days.optLong((today - 1).toString()) else null
        days.put(today.toString(), freeMb)
        days.keys().asSequence().toList().filter { (it.toLongOrNull() ?: 0L) !in today - 14..today }.forEach { days.remove(it) }
        save(context, root)
        yesterday?.let { (it - freeMb).coerceAtLeast(0L) }
    }

    /** In how many days storage will run low at the present rate, or null. */
    fun storageDaysLeft(context: Context, floorMb: Long): Int? = synchronized(lock) {
        val days = load(context).optJSONObject("storageDays") ?: return null
        TeamRules.daysUntilFull(days.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to days.optLong(k) } }.toList(), floorMb)
    }

    // ---------------------------------------------------------------- when to ask Gemini

    /** See [TeamRules.shouldAskGemini]; [state] names what is notable right now, blank = all well. */
    fun shouldAskGemini(context: Context, agent: String, state: String, ownerAsked: Boolean, reflectionDue: Boolean, metered: Boolean): Boolean =
        synchronized(lock) {
            val g = load(context).optJSONObject("gemini") ?: JSONObject()
            TeamRules.shouldAskGemini(
                System.currentTimeMillis(), g.optLong("last_$agent"), g.optJSONObject("states_$agent")?.optLong("s:$state") ?: 0L,
                g.optLong("blockedUntil"), ownerAsked, reflectionDue, metered
            )
        }

    /** Records an agent's Gemini call: what state it was about, and whether an answer came. */
    fun recordGeminiCall(context: Context, agent: String, state: String, answered: Boolean) = synchronized(lock) {
        val root = load(context)
        val g = root.optJSONObject("gemini") ?: JSONObject().also { root.put("gemini", it) }
        val now = System.currentTimeMillis()
        if (answered) {
            g.put("last_$agent", now)
            val states = g.optJSONObject("states_$agent") ?: JSONObject()
            states.put("s:$state", now)
            states.keys().asSequence().toList().filter { now - states.optLong(it) > 24 * 3600_000L }.forEach { states.remove(it) }
            g.put("states_$agent", states)
            g.put("fails", 0)
            g.put("blockedUntil", 0L)
        } else {
            val fails = g.optInt("fails") + 1
            g.put("fails", fails)
            g.put("blockedUntil", now + TeamRules.geminiPauseMs(fails))
        }
        val today = Math.floorDiv(Habits.hourNumber(now), 24L)
        if (g.optLong("day") != today) { g.put("day", today); g.put("callsToday", 0) }
        g.put("callsToday", g.optInt("callsToday") + 1)
        save(context, root)
        Log.i(TAG, "[$agent] Gemini call #${g.optInt("callsToday")} today, state=[$state], answered=$answered")
    }

    fun netSamples(context: Context): Map<Int, List<Int>> = synchronized(lock) {
        val net = load(context).optJSONObject("net") ?: return emptyMap()
        (0..23).mapNotNull { h -> net.optJSONArray(h.toString())?.let { a -> h to (0 until a.length()).map { a.optInt(it) } } }.toMap()
    }

    // ---------------------------------------------------------------- alerts

    /** True if this alert should be spoken now (not spoken in the last ~20h). Marks it as spoken. */
    fun shouldMentionAlert(context: Context, alertKey: String): Boolean = synchronized(lock) {
        if (alertKey.isBlank()) return false
        val root = load(context)
        val alerts = root.optJSONObject("alerts") ?: JSONObject().also { root.put("alerts", it) }
        val last = alerts.optLong(alertKey, 0L)
        val now = System.currentTimeMillis()
        if (now - last < ALERT_REPEAT_MS) return false
        alerts.put(alertKey, now)
        save(context, root)
        true
    }

    // ---------------------------------------------------------------- lessons

    fun lessons(context: Context): List<Lesson> = synchronized(lock) { parseLessons(load(context)) }

    /** A lesson the app worked out by counting; the same one again only gains confidence. */
    fun learn(context: Context, text: String, author: String) {
        if (isConcrete(text)) applyAiLearning(context, "[LESSON: $text]", author)
    }

    fun needsReflection(context: Context): Boolean = synchronized(lock) {
        val root = load(context)
        root.optInt("cycles") >= 3 &&
            System.currentTimeMillis() - root.optLong("lastReflection", 0L) > REFLECTION_INTERVAL_MS
    }

    /**
     * Applies learning directives from a Gemini reply and returns the text with them removed:
     * [LESSON: text], [CONFIRM_LESSON: fragment], [FORGET_LESSON: fragment], [TUNE: key=value].
     */
    fun applyAiLearning(context: Context, rawText: String, author: String, wasReflection: Boolean = false): String {
        val tuned = mutableListOf<Triple<Tunable, Int, Int>>()
        val left = learnFrom(context, rawText, author, wasReflection, tuned)
        // Kept with the old value, so a tuning that made things worse is taken back.
        tuned.forEach { (t, old, new) -> SelfCheck.remember(context, "TUNE_${t.name}", SelfCheck.Table.POLICY, mapOf(t.key to "$old"), mapOf(t.key to "$new")) }
        return left
    }

    private fun learnFrom(context: Context, rawText: String, author: String, wasReflection: Boolean, tuned: MutableList<Triple<Tunable, Int, Int>>): String =
        synchronized(lock) {
            val root = load(context)
            val now = System.currentTimeMillis()
            val lessons = parseLessons(root).toMutableList()

            Regex("""\[FORGET_LESSON:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
                val q = m.groupValues[1].trim()
                if (q.length >= 4) lessons.removeAll { it.text.contains(q, ignoreCase = true) }
            }
            Regex("""\[CONFIRM_LESSON:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
                val q = m.groupValues[1].trim()
                val idx = lessons.indexOfFirst { q.length >= 4 && it.text.contains(q, ignoreCase = true) }
                if (idx >= 0) {
                    val l = lessons[idx]
                    lessons[idx] = l.copy(confidence = (l.confidence + 1).coerceAtMost(10), lastConfirmedMs = now)
                }
            }
            Regex("""\[LESSON:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
                val text = m.groupValues[1].trim().take(220)
                if (!isConcrete(text)) {
                    Log.i(TAG, "[$author] vague lesson dropped: $text")
                    return@forEach
                }
                val dup = lessons.indexOfFirst { similar(it.text, text) }
                if (dup >= 0) {
                    val l = lessons[dup]
                    lessons[dup] = l.copy(confidence = (l.confidence + 1).coerceAtMost(10), lastConfirmedMs = now)
                } else {
                    lessons.add(Lesson("l_${now}_${lessons.size}", text, 3, author, now, now))
                }
            }
            Regex("""\[TUNE:\s*([a-z_]+)\s*=\s*(-?\d+)\s*\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
                val t = Tunable.values().firstOrNull { it.key.equals(m.groupValues[1], ignoreCase = true) } ?: return@forEach
                val v = m.groupValues[2].toIntOrNull() ?: return@forEach
                val old = root.optJSONObject("policy")?.optInt(t.key, t.default) ?: t.default
                // Move at most 25% of the allowed range per step so tuning is gradual.
                val maxStep = ((t.max - t.min) / 4).coerceAtLeast(1)
                val next = v.coerceIn(old - maxStep, old + maxStep).coerceIn(t.min, t.max)
                if (next == old || SelfCheck.isBlocked(context, "TUNE_${t.name}")) return@forEach
                setPolicy(root, t, next)
                tuned += Triple(t, old, next)
                Log.i(TAG, "[$author] tuned ${t.key}: $old -> $next")
            }

            if (wasReflection) {
                // Unconfirmed lessons slowly fade; wrong or stale ones disappear.
                for (i in lessons.indices.reversed()) {
                    val l = lessons[i]
                    if (now - l.lastConfirmedMs > LESSON_STALE_MS) {
                        val c = l.confidence - 1
                        if (c <= 0) lessons.removeAt(i) else lessons[i] = l.copy(confidence = c)
                    }
                }
                root.put("lastReflection", now)
            }

            // Lessons from before the concrete format ("keeping Wi-Fi awake ensures stable
            // streaming") gave the agents nothing to act on: drop them once.
            if (root.optInt("lessonFormat") < 3) {
                lessons.removeAll { !isConcrete(it.text) }
                root.put("lessonFormat", 3)
            }
            val kept = lessons.sortedWith(compareByDescending<Lesson> { it.confidence }.thenByDescending { it.lastConfirmedMs })
                .take(MAX_LESSONS)
            root.put("lessons", JSONArray().apply {
                kept.forEach { l ->
                    put(JSONObject().apply {
                        put("id", l.id); put("text", l.text); put("conf", l.confidence)
                        put("by", l.author); put("created", l.createdMs); put("confirmed", l.lastConfirmedMs)
                    })
                }
            })
            save(context, root)
            Log.i(TAG, "[$author] brain updated: lessons=${kept.size}")
            rawText.replace(Regex("""\[(LESSON|CONFIRM_LESSON|FORGET_LESSON|TUNE):\s*[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()
        }

    // ---------------------------------------------------------------- prompt

    /** Instructions shared by both agents on how to learn. */
    fun learningInstructions(reflection: Boolean): String = buildString {
        append("SELF-LEARNING: You have a persistent Brain (below) with measured evidence of what each action really achieved on this TV, your own lessons, learned thresholds and the user's hour-of-day habits. ")
        append("Base decisions on that evidence, not on generic advice: avoid actions whose measured gain is near zero, prefer ones that worked. ")
        append("When the evidence shows something new about THIS TV or its user, add [LESSON: ...] in this exact shape: WHEN <condition with a number, time or ACTION_NAME> THEN <what to do or avoid> BECAUSE <what was measured>. ")
        append("Example: [LESSON: When free RAM is below 250MB after 9 PM, run TRIM_RAM_SOFT before KILL_BACKGROUND_APPS because the trim alone freed ~40MB over 5 runs]. ")
        append("Lessons without a condition and a measured number or action name are thrown away, so never write general advice like 'keeping Wi-Fi awake ensures stable streaming'. One good lesson beats several vague ones; write none if nothing new was measured. ")
        append("If an existing lesson proved true again, add [CONFIRM_LESSON: a few words of it]; if evidence shows it is wrong, add [FORGET_LESSON: a few words of it]. ")
        append("You may adjust thresholds with [TUNE: key=value] only when evidence supports it (values are clamped to safe bounds). ")
        if (reflection) {
            append("REFLECTION MODE (daily): carefully review all lessons and the recent outcomes; forget wrong or duplicate lessons, confirm proven ones, and tune thresholds if the evidence is clear. ")
        }
        append("Be specific in the Hindi sentence: use real numbers from telemetry (e.g. RAM 230MB) and never vague phrases like 'आवश्यक उपाय'. If nothing needed changing, say so briefly. ")
    }

    fun formatForAiPrompt(context: Context): String = synchronized(lock) {
        val root = load(context)
        buildString {
            append("Agent Brain (learned on this TV, ${root.optInt("cycles")} cycles so far):\n")

            val stats = root.optJSONObject("actions")
            if (stats != null && stats.length() > 0) {
                append("Measured action results:\n")
                val keys = stats.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val s = stats.optJSONObject(k) ?: continue
                    val measured = s.optInt("measured")
                    val gain = if (measured > 0) "${Math.round(recentGain(s) ?: 0.0)}MB RAM change lately" else "no RAM measurement"
                    append("- $k: ran ${s.optInt("runs")}x, ok ${s.optInt("ok")}x, $gain\n")
                }
            }

            append("Learned thresholds (key=value [min-max]):\n")
            Tunable.values().forEach { t ->
                val v = (root.optJSONObject("policy")?.optInt(t.key, t.default) ?: t.default).coerceIn(t.min, t.max)
                append("- ${t.key}=$v [${t.min}-${t.max}] (${t.meaning})\n")
            }

            val lessons = parseLessons(root)
            if (lessons.isNotEmpty()) {
                append("Your lessons (confidence 1-10):\n")
                lessons.forEach { append("- (${it.confidence}) ${it.text}\n") }
            } else {
                append("Your lessons: none yet — start learning.\n")
            }

            val outcomes = root.optJSONArray("outcomes")
            if (outcomes != null && outcomes.length() > 0) {
                append("Recent cycles (free RAM before->after):\n")
                for (i in maxOf(0, outcomes.length() - 6) until outcomes.length()) {
                    val o = outcomes.optJSONObject(i) ?: continue
                    append("- ${o.optString("t")} ${o.optString("by")}: ${o.optLong("before")}->${o.optLong("after")}MB; ${o.optString("did")}\n")
                }
            }

            val habits = formatHabits(root)
            if (habits.isNotBlank()) append(habits)
        }.trim()
    }

    private fun formatHabits(root: JSONObject): String = buildString {
        Habits.fromJson(root.optJSONObject("habits")).describe().takeIf { it.isNotBlank() }?.let { append("TV is usually on: $it\n") }
        val ram = root.optJSONArray("hourRam") ?: return@buildString
        val low = (0 until 24).mapNotNull { h -> ram.optDouble(h, -1.0).takeIf { it >= 0 }?.let { h to it.toInt() } }
            .sortedBy { it.second }.take(4).sortedBy { it.first }
        if (low.isNotEmpty()) append("Hours with the least free RAM: ${low.joinToString(", ") { "${it.first}h ${it.second}MB" }}\n")
    }

    // ---------------------------------------------------------------- storage

    private fun parseLessons(root: JSONObject): List<Lesson> {
        val arr = root.optJSONArray("lessons") ?: return emptyList()
        val out = mutableListOf<Lesson>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text").trim()
            if (text.isBlank()) continue
            out.add(Lesson(o.optString("id"), text, o.optInt("conf", 3), o.optString("by"), o.optLong("created"), o.optLong("confirmed")))
        }
        return out
    }

    private val CONDITION = Regex("""\b(when|whenever|if|after|before|below|above|under|over|between|at)\b|जब|अगर|के बाद|से कम|से ज़्यादा|से ज्यादा|बजे""", RegexOption.IGNORE_CASE)
    private val MEASURE = Regex("""\d|\b[A-Z][A-Z0-9]*_[A-Z0-9_]+\b""")
    private val FILLER = Regex("""\b(ensures?|optimal|seamless|smooth(ly)?|stable|stability|uninterrupted|best experience|overall|maintains?|performance|efficient(ly)?)\b""", RegexOption.IGNORE_CASE)
    private val EVIDENCE = Regex("""\b(because|since|as measured|measured|freed|took|failed|came back|returned)\b|क्योंकि|नापा|मापा""", RegexOption.IGNORE_CASE)

    /**
     * A usable lesson names a condition and something measured or an exact action:
     * "When free RAM is below 250MB after 9 PM, TRIM_RAM_SOFT frees only ~12MB, so skip it".
     * Platitudes ("keeping Wi-Fi awake ensures stable streaming") are rejected.
     */
    fun isConcrete(text: String): Boolean =
        text.length in 25..220 && CONDITION.containsMatchIn(text) && MEASURE.containsMatchIn(text) &&
            EVIDENCE.containsMatchIn(text) && !FILLER.containsMatchIn(text)

    private fun similar(a: String, b: String): Boolean {
        val wa = a.lowercase().split(Regex("\\W+")).filter { it.length > 3 }.toSet()
        val wb = b.lowercase().split(Regex("\\W+")).filter { it.length > 3 }.toSet()
        if (wa.isEmpty() || wb.isEmpty()) return a.equals(b, ignoreCase = true)
        val overlap = wa.intersect(wb).size.toDouble() / minOf(wa.size, wb.size)
        return overlap >= 0.7
    }

    private fun stamp(): String = SimpleDateFormat("dd MMM hh:mm a", Locale.ENGLISH).format(Date())

    private fun load(context: Context): JSONObject = AgentStore.load(context.filesDir, FILE_NAME)

    private fun save(context: Context, root: JSONObject) = AgentStore.save(context.filesDir, FILE_NAME, root)
}
