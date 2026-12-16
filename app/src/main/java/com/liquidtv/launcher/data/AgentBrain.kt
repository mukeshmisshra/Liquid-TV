package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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
 *  4. Habits: free RAM and TV-in-use are tracked per hour of day, so the agents learn when the
 *     TV is usually busy.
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
    private val lock = Any()

    /** Tunable thresholds with safe bounds. Agents can only move values inside [min, max]. */
    enum class Tunable(val key: String, val default: Int, val min: Int, val max: Int, val meaning: String) {
        RAM_TRIM_THRESHOLD_MB("ram_trim_threshold_mb", 260, 160, 400, "trim RAM when free RAM is below this many MB"),
        STALE_CACHE_DAYS("stale_cache_days", 7, 2, 21, "poster cache files older than this many days are deleted"),
        KILL_BG_MIN_GAIN_MB("kill_bg_min_gain_mb", 15, 5, 60, "keep killing background apps only if it frees at least this much RAM on average")
    }

    data class ActionStat(
        val runs: Int,
        val successes: Int,
        val ramGainSumMb: Long,
        val measuredRuns: Int,
        val lastRunMs: Long
    ) {
        val avgRamGainMb: Long get() = if (measuredRuns > 0) ramGainSumMb / measuredRuns else 0L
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
            if (ramBeforeMb >= 0 && ramAfterMb >= 0) {
                s.put("gainSum", s.optLong("gainSum") + (ramAfterMb - ramBeforeMb))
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

    /** How many times [action] ran in the last [withinMs]. */
    fun recentRuns(context: Context, action: String, withinMs: Long): Int = synchronized(lock) {
        val r = load(context).optJSONObject("actions")?.optJSONObject(action)?.optJSONArray("recent") ?: return 0
        val since = System.currentTimeMillis() - withinMs
        (0 until r.length()).count { r.optLong(it) > since }
    }

    fun actionStat(context: Context, action: String): ActionStat? = synchronized(lock) {
        val s = load(context).optJSONObject("actions")?.optJSONObject(action) ?: return null
        ActionStat(s.optInt("runs"), s.optInt("ok"), s.optLong("gainSum"), s.optInt("measured"), s.optLong("last"))
    }

    /**
     * Learned verdict: killing background apps forces cold starts of Netflix/YouTube, so stop doing
     * it once enough evidence shows it frees too little RAM to be worth it.
     */
    fun isKillBackgroundWorthIt(context: Context): Boolean {
        val stat = actionStat(context, "KILL_BACKGROUND_APPS") ?: return true
        if (stat.measuredRuns < 5) return true
        return stat.avgRamGainMb >= policy(context, Tunable.KILL_BG_MIN_GAIN_MB)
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

        // Hour-of-day habits: exponential moving average of free RAM, and how often the TV is in use.
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val ramArr = root.optJSONArray("hourRam") ?: JSONArray().also { a -> repeat(24) { a.put(-1) } }
        val prev = ramArr.optDouble(hour, -1.0)
        ramArr.put(hour, if (prev < 0) ramAfterMb.toDouble() else prev * 0.7 + ramAfterMb * 0.3)
        root.put("hourRam", ramArr)
        val useArr = root.optJSONArray("hourUse") ?: JSONArray().also { a -> repeat(24) { a.put(0) } }
        val seenArr = root.optJSONArray("hourSeen") ?: JSONArray().also { a -> repeat(24) { a.put(0) } }
        seenArr.put(hour, seenArr.optInt(hour) + 1)
        if (tvInUse) useArr.put(hour, useArr.optInt(hour) + 1)
        root.put("hourUse", useArr)
        root.put("hourSeen", seenArr)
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

    fun needsReflection(context: Context): Boolean = synchronized(lock) {
        val root = load(context)
        root.optInt("cycles") >= 3 &&
            System.currentTimeMillis() - root.optLong("lastReflection", 0L) > REFLECTION_INTERVAL_MS
    }

    /**
     * Applies learning directives from a Gemini reply and returns the text with them removed:
     * [LESSON: text], [CONFIRM_LESSON: fragment], [FORGET_LESSON: fragment], [TUNE: key=value].
     */
    fun applyAiLearning(context: Context, rawText: String, author: String, wasReflection: Boolean = false): String =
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
                setPolicy(root, t, next)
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
                    val gain = if (measured > 0) "${s.optLong("gainSum") / measured}MB avg RAM change" else "no RAM measurement"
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

    private fun formatHabits(root: JSONObject): String {
        val ram = root.optJSONArray("hourRam") ?: return ""
        val use = root.optJSONArray("hourUse")
        val seen = root.optJSONArray("hourSeen")
        val parts = mutableListOf<String>()
        for (h in 0 until 24) {
            val r = ram.optDouble(h, -1.0)
            val s = seen?.optInt(h) ?: 0
            if (r < 0 || s == 0) continue
            val usePct = ((use?.optInt(h) ?: 0) * 100) / s
            parts.add("${h}h:${r.toInt()}MB/${usePct}%use")
        }
        if (parts.isEmpty()) return ""
        return "Hour-of-day habits (avg free RAM / how often TV was in use): ${parts.joinToString(", ")}\n"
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

    private fun load(context: Context): JSONObject {
        val f = File(context.filesDir, FILE_NAME)
        if (!f.exists()) return JSONObject()
        return try { JSONObject(f.readText()) } catch (_: Exception) { JSONObject() }
    }

    private fun save(context: Context, root: JSONObject) {
        try {
            val f = File(context.filesDir, FILE_NAME)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) f.writeText(root.toString())
        } catch (e: Exception) {
            Log.w(TAG, "Could not save brain: ${e.message}")
        }
    }
}
