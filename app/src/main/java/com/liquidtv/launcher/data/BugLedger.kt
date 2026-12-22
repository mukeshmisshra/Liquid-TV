package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Friday's case file: how often each bug came back, what it tends to follow, whether her fix held,
 * and which ones the owner told her to stop listing. Without it every scan met every bug for the
 * first time: the same failing fix was tried every 15 minutes for ever, and "keeps coming back"
 * could not be known.
 */
object BugLedger {

    private const val FILE_NAME = "agent_bugs.json"
    private const val WEEK_MS = 7 * 24 * 3600_000L
    private const val MUTE_MS = WEEK_MS
    private const val MAX_EPISODES = 12
    const val REPEATS = 3
    private val lock = Any()

    /** What was going on when a bug appeared; only what was measured, never a guess. */
    enum class Cause(val words: String) {
        AFTER_UPDATE("right after an app update"),
        AFTER_RESTART("right after the TV restarted"),
        LOW_RAM("while free RAM was low"),
        UNKNOWN("")
    }

    fun causeOf(msSinceUpdate: Long, msSinceBoot: Long, lowRam: Boolean): Cause = when {
        msSinceUpdate in 0..1_800_000L -> Cause.AFTER_UPDATE
        msSinceBoot in 0..1_800_000L -> Cause.AFTER_RESTART
        lowRam -> Cause.LOW_RAM
        else -> Cause.UNKNOWN
    }

    data class Case(
        val id: String,
        /** When it (re)appeared, newest last, with the cause seen then. */
        val episodes: List<Pair<Long, Cause>> = emptyList(),
        val open: Boolean = false,
        val failedFixes: Int = 0,
        val nextTryMs: Long = 0L,
        val mutedUntilMs: Long = 0L
    ) {
        fun recent(now: Long) = episodes.filter { now - it.first in 0..WEEK_MS }

        fun seen(now: Long, cause: Cause): Case =
            if (open) this else copy(open = true, episodes = (episodes + (now to cause)).takeLast(MAX_EPISODES))

        fun gone(): Case = if (open || failedFixes > 0) copy(open = false, failedFixes = 0, nextTryMs = 0L) else this

        fun tried(now: Long, worked: Boolean): Case =
            if (worked) copy(failedFixes = 0, nextTryMs = 0L)
            else (failedFixes + 1).let { copy(failedFixes = it, nextTryMs = now + retryDelayMs(it)) }

        /** The measured cause behind most of the recent episodes, if there is one. */
        fun mainCause(now: Long): Cause = recent(now).groupingBy { it.second }.eachCount()
            .filter { (c, n) -> c != Cause.UNKNOWN && n * 2 > recent(now).size }.keys.firstOrNull() ?: Cause.UNKNOWN

        /** "came back 4 times in 7 days, mostly right after an app update; last 2 fixes failed" or blank. */
        fun describe(now: Long): String {
            val n = recent(now).size
            val parts = mutableListOf<String>()
            if (n >= 2) parts += "appeared $n times in 7 days" + mainCause(now).words.let { if (it.isBlank()) "" else ", mostly $it" }
            if (failedFixes > 0) parts += "last $failedFixes fix${if (failedFixes > 1) "es" else ""} failed"
            return parts.joinToString("; ")
        }

        /** A lesson from counting, not from Gemini; null until the bug is a repeat offender. */
        fun lesson(now: Long, fix: String?): String? {
            val n = recent(now).size
            if (n < REPEATS) return null
            val cause = mainCause(now)
            val at = if (cause == Cause.UNKNOWN) "" else " ${cause.words}"
            val then = if (fix != null) "run $fix at once" else "note it for a code fix"
            return "When $id shows up$at, $then because it came back $n times in 7 days as measured"
        }

        fun toJson(): JSONObject = JSONObject().put("open", open).put("fails", failedFixes).put("next", nextTryMs)
            .put("muted", mutedUntilMs).put("eps", JSONArray().also { a -> episodes.forEach { (t, c) -> a.put(JSONArray().put(t).put(c.name)) } })
    }

    /** A fix that did not take is retried later and later: 30 min, 2 h, 6 h, then once a day. */
    fun retryDelayMs(failures: Int): Long = when {
        failures <= 0 -> 0L
        failures == 1 -> 30 * 60_000L
        failures == 2 -> 2 * 3600_000L
        failures == 3 -> 6 * 3600_000L
        else -> 24 * 3600_000L
    }

    fun caseFromJson(id: String, o: JSONObject): Case {
        val eps = o.optJSONArray("eps") ?: JSONArray()
        return Case(
            id,
            (0 until eps.length()).mapNotNull { i -> eps.optJSONArray(i)?.let { e -> e.optLong(0) to (Cause.values().firstOrNull { it.name == e.optString(1) } ?: Cause.UNKNOWN) } },
            o.optBoolean("open"), o.optInt("fails"), o.optLong("next"), o.optLong("muted")
        )
    }

    /** Notes about a bug start with "Bug <ID>:" or "Bug not fixed by Friday <ID>:". */
    fun idIn(note: String): String? = Regex("""\bBug(?: not fixed by Friday)? ([A-Z][A-Z_]{3,}):""").find(note)?.groupValues?.get(1)

    // ---------- stored cases ----------

    fun case(context: Context, id: String): Case = synchronized(lock) { read(load(context), id) }

    /** Files this scan's bugs; returns the ids that were not open at the last scan. */
    fun observe(context: Context, openIds: Set<String>, cause: Cause, now: Long = System.currentTimeMillis()): Set<String> = synchronized(lock) {
        val root = load(context)
        // The very first scan meets old bugs too: when they began is not known.
        val since = if (root.length() == 0) Cause.UNKNOWN else cause
        val fresh = openIds.filterNot { read(root, it).open }.toSet()
        val known = root.keys().asSequence().toSet()
        var changed = false
        (known + openIds).forEach { id ->
            val before = read(root, id)
            val after = if (id in openIds) before.seen(now, since) else before.gone()
            if (after != before) { root.put(id, after.toJson()); changed = true }
        }
        if (changed) save(context, root)
        fresh
    }

    fun recordFix(context: Context, id: String, worked: Boolean, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val root = load(context)
        root.put(id, read(root, id).tried(now, worked).toJson())
        save(context, root)
    }

    fun mayTry(context: Context, id: String, now: Long = System.currentTimeMillis()): Boolean = case(context, id).nextTryMs <= now

    /** The owner took these notes off the list: the bugs stay off it for a week (fixes still run). */
    fun ownerDismissed(context: Context, notes: List<String>, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val ids = notes.mapNotNull { idIn(it) }.toSet()
        if (ids.isEmpty()) return@synchronized
        val root = load(context)
        ids.forEach { root.put(it, read(root, it).copy(mutedUntilMs = now + MUTE_MS).toJson()) }
        save(context, root)
    }

    fun isMuted(context: Context, id: String, now: Long = System.currentTimeMillis()): Boolean = case(context, id).mutedUntilMs > now

    private fun read(root: JSONObject, id: String): Case = root.optJSONObject(id)?.let { caseFromJson(id, it) } ?: Case(id)
    private fun load(context: Context): JSONObject = AgentStore.load(context.filesDir, FILE_NAME)
    private fun save(context: Context, root: JSONObject) = AgentStore.save(context.filesDir, FILE_NAME, root)
}
