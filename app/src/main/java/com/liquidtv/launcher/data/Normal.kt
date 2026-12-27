package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What is normal for this TV, learned from its own readings, so the agents also notice trouble no
 * one wrote a check for: a reading far off its usual range, twice in a row, is filed as an oddity
 * with what changed on the TV just before it. Then one safe experiment at a time is tried and
 * judged by whether the reading went back to normal.
 */
object Normal {

    /**
     * [higherIsBad]: which way trouble lies. [minGap]: smaller differences are never odd, however
     * steady the TV usually is. [ways]: safe experiments, gentlest first.
     */
    enum class Measure(val words: String, val unit: String, val higherIsBad: Boolean, val minGap: Double, val ways: List<String>) {
        FREE_RAM("free memory", "MB", false, 70.0, listOf("DROP_OWN_CACHES", "KILL_BACKGROUND_APPS")),
        LATENESS("how late the TV reacts", "ms", true, 40.0, listOf("DROP_OWN_CACHES", "KILL_BACKGROUND_APPS")),
        LATENCY("internet delay", "ms", true, 250.0, listOf("KEEP_WIFI_AWAKE", "RECHECK_INTERNET")),
        SPEED("internet speed", "kbps", false, 1500.0, listOf("KEEP_WIFI_AWAKE", "RECHECK_INTERNET")),
        STORAGE_USED("storage used since yesterday", "MB", true, 200.0, listOf("SWEEP_STALE_CACHE", "FREE_APP_CACHES")),
        APP_TROUBLE("times apps hung or closed in 24h", "", true, 3.0, listOf("DROP_OWN_CACHES", "KILL_BACKGROUND_APPS"));

        val bugId: String get() = "UNUSUAL_$name"
    }

    const val MIN_SAMPLES = 20
    private const val CONFIRM = 2
    /** After a week the "odd" value is simply how this TV is now. */
    private const val ADOPT_MS = 7 * 24 * 3600_000L

    data class Usual(val n: Int = 0, val mean: Double = 0.0, val variance: Double = 0.0) {
        val spread: Double get() = sqrt(variance)

        /** Newer readings weigh at least 5%, so slow changes (a fuller TV) are followed. */
        fun learn(x: Double): Usual {
            val w = maxOf(1.0 / (n + 1), 0.05)
            val d = x - mean
            return Usual(n + 1, mean + w * d, (1 - w) * (variance + w * d * d))
        }

        fun isOdd(m: Measure, x: Double): Boolean {
            if (n < MIN_SAMPLES) return false
            val worse = if (m.higherIsBad) x - mean else mean - x
            return worse > maxOf(4 * spread, m.minGap)
        }
    }

    data class Trial(val way: String, val atMs: Long, val helped: Boolean? = null)

    /** One unusual reading being looked into. [seen]: checks in a row; [back]: normal checks in a row. */
    data class Oddity(
        val measure: Measure, val sinceMs: Long, val value: Double, val usual: Double, val seen: Int = 1, val back: Int = 0,
        val suspects: List<String> = emptyList(), val trials: List<Trial> = emptyList(), val cause: String = ""
    ) {
        val confirmed: Boolean get() = seen >= CONFIRM

        /** The next safe experiment, or null when all were tried. */
        fun nextWay(canCloseApps: Boolean = TvSenses.canCloseApps): String? = TeamRules.possible(measure.ways, canCloseApps).firstOrNull { w -> trials.none { it.way == w } }

        fun describe(): String = buildString {
            append("${measure.words} is ${text(value)}, usually ${text(usual)} on this TV")
            if (suspects.isNotEmpty()) append("; just before it ${suspects.take(2).joinToString(" and ")}")
            if (cause.isNotBlank()) append("; thought to be: $cause")
            if (trials.isNotEmpty()) append("; tried ${trials.joinToString(", ") { "${it.way}${when (it.helped) { true -> " (helped)"; false -> " (did not help)"; null -> "" }}" }}")
        }

        private fun text(v: Double) = "${Math.round(v)}${measure.unit}"
    }

    /** [closed]: just went back to normal. */
    data class Step(val usual: Map<Measure, Usual>, val open: List<Oddity>, val closed: List<Oddity>)

    /** One round of [readings]. Odd ones are not learned from, or trouble would become the new normal. */
    fun step(usual: Map<Measure, Usual>, open: List<Oddity>, readings: Map<Measure, Double>, now: Long, suspects: () -> List<String>): Step {
        val u = usual.toMutableMap()
        val next = mutableListOf<Oddity>()
        val closed = mutableListOf<Oddity>()
        for (m in Measure.values()) {
            val x = readings[m]
            val was = open.firstOrNull { it.measure == m }
            if (x == null) { was?.let { next += it }; continue }
            val normal = u[m] ?: Usual()
            when {
                was != null && now - was.sinceMs > ADOPT_MS -> u[m] = Usual().learn(x)
                normal.isOdd(m, x) -> next += if (was == null) Oddity(m, now, x, normal.mean, suspects = suspects())
                    else was.copy(value = x, seen = was.seen + 1, back = 0, trials = was.trials.map { if (it.helped == null) it.copy(helped = false) else it })
                was != null && was.confirmed && was.back + 1 < CONFIRM -> next += was.copy(value = x, back = was.back + 1)
                else -> {
                    u[m] = normal.learn(x)
                    if (was != null && was.confirmed) closed += was.copy(trials = was.trials.map { if (it.helped == null) it.copy(helped = true) else it })
                }
            }
        }
        return Step(u, next, closed)
    }

    /** What the agents learned from an oddity that ended right after one experiment, or null. */
    fun lesson(o: Oddity): String? {
        val t = o.trials.lastOrNull { it.helped == true } ?: return null
        val at = if (o.suspects.isEmpty()) "" else " after ${o.suspects.first()}"
        return "When ${o.measure.bugId} shows up$at, run ${t.way} because ${o.measure.words} then returned from ${Math.round(o.value)} to about ${Math.round(o.usual)}${o.measure.unit}".take(218)
    }

    private val CAUSE = Regex("""\[CAUSE:\s*(UNUSUAL_[A-Z_]+)\s*\|\s*([^\]|]+?)\s*(?:\|[^\]]*)?\]""", RegexOption.IGNORE_CASE)

    /** Friday's reasoning from Gemini: [CAUSE: UNUSUAL_X | short cause]. */
    fun parseCauses(text: String): Map<Measure, String> = CAUSE.findAll(text).mapNotNull { m ->
        Measure.values().firstOrNull { it.bugId.equals(m.groupValues[1], true) }?.let { it to m.groupValues[2].take(140) }
    }.toMap()

    fun stripCauses(text: String): String = text.replace(Regex("""\[CAUSE:[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()

    // ---------- stored ----------

    private const val FILE_NAME = "agent_normal.json"
    private val lock = Any()

    private fun usualOf(root: JSONObject): Map<Measure, Usual> = Measure.values().mapNotNull { m ->
        root.optJSONObject("usual")?.optJSONArray(m.name)?.let { m to Usual(it.optInt(0), it.optDouble(1, 0.0), it.optDouble(2, 0.0)) }
    }.toMap()

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }

    fun oddityFromJson(o: JSONObject): Oddity? {
        val m = Measure.values().firstOrNull { it.name == o.optString("m") } ?: return null
        val t = o.optJSONArray("trials") ?: JSONArray()
        return Oddity(m, o.optLong("since"), o.optDouble("value", 0.0), o.optDouble("usual", 0.0), o.optInt("seen", 1), o.optInt("back"), strings(o.optJSONArray("suspects")),
            (0 until t.length()).mapNotNull { i -> t.optJSONObject(i)?.let { Trial(it.optString("way"), it.optLong("at"), if (it.has("ok")) it.optBoolean("ok") else null) } },
            o.optString("cause"))
    }

    fun toJson(o: Oddity): JSONObject = JSONObject().put("m", o.measure.name).put("since", o.sinceMs).put("value", o.value).put("usual", o.usual)
        .put("seen", o.seen).put("back", o.back).put("suspects", JSONArray(o.suspects)).put("cause", o.cause)
        .put("trials", JSONArray().also { a -> o.trials.forEach { t -> a.put(JSONObject().put("way", t.way).put("at", t.atMs).also { j -> t.helped?.let { j.put("ok", it) } }) } })

    private fun openOf(root: JSONObject): List<Oddity> = root.optJSONArray("open")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::oddityFromJson) } } ?: emptyList()

    private fun store(context: Context, usual: Map<Measure, Usual>, open: List<Oddity>) {
        val root = JSONObject()
        root.put("usual", JSONObject().also { u -> usual.forEach { (m, s) -> u.put(m.name, JSONArray().put(s.n).put(round(s.mean)).put(round(s.variance))) } })
        root.put("open", JSONArray().also { a -> open.forEach { a.put(toJson(it)) } })
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    private fun round(v: Double) = if (abs(v) < 1e12) Math.round(v * 100) / 100.0 else 0.0

    /** Files this check's readings; returns the step, with lessons left to the caller. */
    fun observe(context: Context, readings: Map<Measure, Double>, now: Long = System.currentTimeMillis(), suspects: () -> List<String>): Step = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        step(usualOf(root), openOf(root), readings, now, suspects).also { store(context, it.usual, it.open) }
    }

    /** Unusual readings seen at least twice in a row. */
    fun open(context: Context): List<Oddity> = synchronized(lock) { openOf(AgentStore.load(context.filesDir, FILE_NAME)).filter { it.confirmed } }

    private fun change(context: Context, m: Measure, f: (Oddity) -> Oddity) = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        store(context, usualOf(root), openOf(root).map { if (it.measure == m) f(it) else it })
    }

    /**
     * [way] was run for [m]. One that found nothing to change can't be the cure, but it is done: left
     * out, the same way came up again in every cycle and the next one was never tried.
     */
    fun tried(context: Context, m: Measure, way: String, changed: Boolean = true, now: Long = System.currentTimeMillis()) =
        change(context, m) { it.withTrial(way, changed, now) }

    fun Oddity.withTrial(way: String, changed: Boolean, now: Long): Oddity =
        if (trials.any { it.way == way }) this else copy(trials = trials + Trial(way, now, if (changed) null else false))

    fun think(context: Context, causes: Map<Measure, String>) = causes.forEach { (m, c) -> change(context, m) { it.copy(cause = c) } }
}
