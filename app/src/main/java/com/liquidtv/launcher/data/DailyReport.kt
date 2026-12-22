package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/** Once a day, one short Hindi report from Jarvis and Friday together (shown, not spoken). */
object DailyReport {

    private const val FILE = "daily_report.json"
    private const val HOUR = 9

    /** From 9 AM, once per calendar day. */
    fun isDue(lastAtMs: Long, now: Calendar): Boolean {
        if (now.get(Calendar.HOUR_OF_DAY) < HOUR) return false
        if (lastAtMs <= 0L) return true
        val last = (now.clone() as Calendar).apply { timeInMillis = lastAtMs }
        return last.get(Calendar.YEAR) != now.get(Calendar.YEAR) || last.get(Calendar.DAY_OF_YEAR) != now.get(Calendar.DAY_OF_YEAR)
    }

    fun build(fixed: List<String>, lessons: List<String>, needsOwner: List<String>): String {
        if (fixed.isEmpty() && lessons.isEmpty() && needsOwner.isEmpty()) return "सब ठीक चल रहा है। आपको कुछ नहीं करना है।"
        return buildString {
            fun section(title: String, items: List<String>) {
                if (items.isEmpty()) return
                if (isNotEmpty()) append('\n')
                append(title)
                items.take(3).forEach { append("\n• ").append(it) }
            }
            section("क्या ठीक किया:", fixed)
            section("क्या सीखा:", lessons)
            section("क्या बाकी है:", needsOwner)
        }
    }

    fun read(context: Context): Pair<String, Long> = try {
        val o = JSONObject(File(context.filesDir, FILE).readText())
        o.optString("text") to o.optLong("at")
    } catch (_: Exception) {
        "" to 0L
    }

    fun save(context: Context, text: String) {
        try {
            File(context.filesDir, FILE).writeText(JSONObject().put("text", text).put("at", System.currentTimeMillis()).toString())
        } catch (_: Exception) {
        }
    }

    /** Builds and saves today's report from the notebook, lessons and subscriptions. */
    fun makeIfDue(context: Context, prefs: PrefsManager): Boolean {
        if (!isDue(read(context).second, Calendar.getInstance())) return false
        save(context, current(context, prefs))
        return true
    }

    /** Open notes, without the problems the owner took off the list: those stay off for a week, even when the next scan meets them again. */
    fun openNotes(context: Context): List<AgentNoteItem> =
        AgentNotebook.readSnapshot(context).todoItems.filterNot { t -> BugLedger.idIn(t.text)?.let { BugLedger.isMuted(context, it) } ?: false }

    /** The report as one spoken answer to "Jarvis ne kya kiya?". */
    fun spoken(report: String): String = report.lines().joinToString(" ") { line ->
        val l = line.removePrefix("• ").trim()
        if (l.endsWith(":") || l.endsWith("।")) l else "$l।"
    }

    /** The report as of now: what was fixed in the last 24 hours, and what is still open. */
    fun current(context: Context, prefs: PrefsManager): String {
        val since = System.currentTimeMillis() - 24 * 3600_000L
        val snap = AgentNotebook.readSnapshot(context)
        val fixed = snap.doneItems
            .filter { AgentNotebook.writtenAt(it) > since }
            .mapNotNull { OwnerReport.done(it.text) }
            .distinct().takeLast(2)
        // What the agents learned is for them, not for the owner.
        val lessons = emptyList<String>()
        val needs = (openNotes(context).mapNotNull { OwnerReport.pending(it.text) }.distinct() +
            listOfNotNull(SubscriptionTracker.expiringSoonAlert(prefs)?.let { "Subscription देख लें: $it" })).take(3)
        return build(fixed, lessons, needs)
    }
}
