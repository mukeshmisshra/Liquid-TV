package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONObject

/**
 * What the owner said yes or no to, and what follows from it: three yeses in a row and the agents do
 * that thing by themselves; a no, and they stop asking for a week, then a month, then three.
 */
object Consent {

    /** Questions the agents may ask; the name is stored with the answers. */
    /** [alwaysAsk]: never done without a yes, however often the owner said it before. */
    enum class Topic(val words: String, val alwaysAsk: Boolean = false) {
        RESTART_APP("अटके हुए app को दोबारा खोलना", alwaysAsk = true),
        LOWER_VOLUME("बहुत तेज़ आवाज़ कम करना"),
        LONGER_SCREEN_TIME("screen को ज़्यादा देर चालू रखना"),
        DROP_RULE("काम न आने वाला नियम हटाना"),
        OPEN_APP_NOW("देखते समय दूसरा app खोलना")
    }

    enum class Answer { YES, NO, NONE }
    enum class Next { ASK, DO_IT, LEAVE }

    /** [yes], [no], [silent]: answers in a row of that kind. */
    data class History(val yes: Int = 0, val no: Int = 0, val silent: Int = 0, val askedMs: Long = 0L) {
        fun with(a: Answer, now: Long): History = when (a) {
            Answer.YES -> History(yes + 1, 0, 0, now)
            Answer.NO -> History(0, no + 1, 0, now)
            // Not answering says nothing about yes or no, only that asking was of little use.
            Answer.NONE -> copy(silent = silent + 1, askedMs = now)
        }
    }

    const val YES_TO_TRUST = 3
    private const val HOUR = 3600_000L
    private const val DAY = 24 * HOUR

    /** How long to leave the owner alone about it. */
    fun pauseMs(h: History): Long = when {
        h.askedMs == 0L -> 0L
        h.no >= 3 -> 90 * DAY
        h.no == 2 -> 30 * DAY
        h.no == 1 -> 7 * DAY
        h.silent >= 3 -> 14 * DAY
        h.silent > 0 -> DAY
        else -> HOUR / 2
    }

    /** [careful]: the agents got things wrong lately, so they ask even where they were trusted. */
    fun next(h: History, now: Long, careful: Boolean = false): Next = when {
        h.yes >= YES_TO_TRUST && h.no == 0 && !careful -> Next.DO_IT
        now - h.askedMs in 0 until pauseMs(h) -> Next.LEAVE
        else -> Next.ASK
    }

    // ---------- stored ----------

    private const val FILE_NAME = "agent_consent.json"
    private val lock = Any()

    private fun read(root: JSONObject, id: String): History =
        root.optJSONObject(id)?.let { History(it.optInt("yes"), it.optInt("no"), it.optInt("silent"), it.optLong("at")) } ?: History()

    fun history(context: Context, topic: Topic): History = synchronized(lock) { read(AgentStore.load(context.filesDir, FILE_NAME), topic.name) }

    fun next(context: Context, topic: Topic, now: Long = System.currentTimeMillis()): Next =
        next(history(context, topic), now, topic.alwaysAsk || TrustRecord.isCareful(context))

    fun record(context: Context, topic: Topic, answer: Answer, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        val h = read(root, topic.name).with(answer, now)
        root.put(topic.name, JSONObject().put("yes", h.yes).put("no", h.no).put("silent", h.silent).put("at", h.askedMs))
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    /** For the agents' prompt: what the owner lets them do and what not. */
    fun describe(context: Context): String = Topic.values().mapNotNull { t ->
        val h = history(context, t)
        when {
            h.yes >= YES_TO_TRUST -> "${t.name}: owner always says yes"
            h.no > 0 -> "${t.name}: owner said no, do not suggest it"
            else -> null
        }
    }.joinToString("; ")
}
