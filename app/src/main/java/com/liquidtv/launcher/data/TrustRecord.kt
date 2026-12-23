package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONObject

/**
 * The agents' own record, day by day: how long they have run, what they repaired, what they got
 * wrong and how often they bothered the owner. Reliability is something only weeks of running can
 * show, so nothing here can be set by hand and [Record.isProven] stays false until the days are there.
 */
object TrustRecord {

    enum class What(val key: String) {
        /** A repair or clean-up that measurably took. */ FIXED("fixed"),
        /** The owner undid it, or the agents took their own change back. */ WRONG("wrong"),
        /** Something was shown to the owner unasked. */ TOLD("told"),
        /** A question was put to the owner. */ ASKED("asked")
    }

    data class Day(val day: Long, val counts: Map<What, Int> = emptyMap()) {
        fun of(w: What) = counts[w] ?: 0
    }

    const val DAYS_TO_PROVE = 45
    private const val CLEAN_DAYS_TO_PROVE = 30
    private const val MAX_BOTHERS = 15
    private const val KEEP_DAYS = 90L

    data class Record(val daysRun: Int, val cleanDays: Int, val fixed: Int, val wrong: Int, val bothers30: Int) {
        /** Six weeks of running, the last month without a mistake and with hardly a word to the owner. */
        val isProven: Boolean get() = daysRun >= DAYS_TO_PROVE && cleanDays >= CLEAN_DAYS_TO_PROVE && bothers30 <= MAX_BOTHERS
    }

    fun of(days: List<Day>, today: Long): Record {
        val run = days.filter { it.day <= today }
        val lastWrong = run.filter { it.of(What.WRONG) > 0 }.maxOfOrNull { it.day }
        return Record(
            daysRun = run.size,
            // Days without a mistake count only when the agents ran on them.
            cleanDays = run.count { lastWrong == null || it.day > lastWrong },
            fixed = run.sumOf { it.of(What.FIXED) },
            wrong = run.sumOf { it.of(What.WRONG) },
            bothers30 = run.filter { today - it.day < 30 }.sumOf { it.of(What.TOLD) + it.of(What.ASKED) }
        )
    }

    /** Two mistakes in a week: ask first, whatever was allowed before. */
    fun isCareful(days: List<Day>, today: Long): Boolean = days.filter { today - it.day in 0..6 }.sumOf { it.of(What.WRONG) } >= 2

    /** One small line for the notes sheet. */
    fun short(r: Record): String = "रिकॉर्ड: ${r.daysRun} दिन  ·  ${r.fixed} बार ठीक किया  ·  ${r.wrong} गलती"

    fun describe(r: Record): String = buildString {
        if (r.daysRun == 0) return "Jarvis और Friday का रिकॉर्ड आज से शुरू हो रहा है।"
        append("Jarvis और Friday ${r.daysRun} दिन से काम कर रहे हैं। ")
        append(if (r.fixed == 0) "अभी कुछ ठीक करने की ज़रूरत नहीं पड़ी, " else "${r.fixed} बार कुछ ठीक किया, ")
        append(if (r.wrong == 0) "और कोई गलती नहीं हुई। " else "और ${r.wrong} बार गलती हुई। ")
        append(
            when {
                r.isProven -> "इन पर पूरा भरोसा किया जा सकता है।"
                r.daysRun < DAYS_TO_PROVE -> "पूरे भरोसे के लिए $DAYS_TO_PROVE दिन का रिकॉर्ड चाहिए, अभी ${DAYS_TO_PROVE - r.daysRun} दिन बाकी हैं।"
                r.cleanDays < CLEAN_DAYS_TO_PROVE -> "पूरे भरोसे के लिए $CLEAN_DAYS_TO_PROVE दिन बिना गलती के चाहिए, अभी ${r.cleanDays} हुए हैं।"
                else -> "पूरे भरोसे के लिए इन्हें आपको कम परेशान करना होगा: 30 दिन में ${r.bothers30} बार टोका।"
            }
        )
    }

    // ---------- stored ----------

    private const val FILE_NAME = "agent_trust.json"
    private val lock = Any()

    fun today(now: Long = System.currentTimeMillis()): Long = Math.floorDiv(Habits.hourNumber(now), 24L)

    fun fromJson(root: JSONObject): List<Day> = root.keys().asSequence().mapNotNull { k ->
        val o = root.optJSONObject(k) ?: return@mapNotNull null
        k.toLongOrNull()?.let { d -> Day(d, What.values().mapNotNull { w -> o.optInt(w.key).takeIf { it > 0 }?.let { w to it } }.toMap()) }
    }.sortedBy { it.day }.toList()

    fun days(context: Context): List<Day> = synchronized(lock) { fromJson(AgentStore.load(context.filesDir, FILE_NAME)) }

    /** Marks today as a day the agents ran, and adds [what] to it. */
    fun add(context: Context, what: What? = null, count: Int = 1) = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        val today = today()
        val known = root.has(today.toString())
        if (known && (what == null || count <= 0)) return
        val o = root.optJSONObject(today.toString()) ?: JSONObject().also { root.put(today.toString(), it) }
        if (what != null) o.put(what.key, o.optInt(what.key) + count)
        root.keys().asSequence().toList().filter { k -> k.toLongOrNull()?.let { it < today - KEEP_DAYS } == true }.forEach { root.remove(it) }
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    private val NOT_A_REPAIR = Regex("""Wi-Fi auto-reconnect & always-on active|Cleaned \d+ old cache files \(0MB\)""")

    /** Per day, how many "repairs" in the finished [notes] (when, text) had changed nothing. */
    fun overcounted(notes: List<Pair<Long, String>>): Map<Long, Int> = notes
        .filter { it.first > 0L && "optimized tv" in it.second.lowercase() }
        .groupBy({ today(it.first) }, { NOT_A_REPAIR.findAll(it.second).count() })
        .mapValues { it.value.sum() }.filterValues { it > 0 }

    /** Once, after the update that stopped counting them: takes those back out of the record. */
    fun recountOnce(context: Context) = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        if (root.has("recounted")) return
        val notes = AgentNotebook.readSnapshot(context).doneItems.map { AgentNotebook.writtenAt(it) to it.text }
        for ((day, n) in overcounted(notes)) root.optJSONObject(day.toString())?.let { o ->
            o.put(What.FIXED.key, (o.optInt(What.FIXED.key) - n).coerceAtLeast(0))
        }
        root.put("recounted", true)
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    fun current(context: Context): Record = of(days(context), today())
    fun isCareful(context: Context): Boolean = isCareful(days(context), today())
}
