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
        if (fixed.isEmpty() && lessons.isEmpty() && needsOwner.isEmpty()) return "सब ठीक चल रहा है, आपकी कोई ज़रूरत नहीं।"
        return buildString {
            fun section(title: String, items: List<String>) {
                if (items.isEmpty()) return
                if (isNotEmpty()) append('\n')
                append(title)
                items.take(3).forEach { append("\n• ").append(it) }
            }
            section("कल क्या ठीक किया:", fixed)
            section("क्या सीखा:", lessons)
            section("आपकी ज़रूरत:", needsOwner)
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
        val since = System.currentTimeMillis() - 24 * 3600_000L
        val snap = AgentNotebook.readSnapshot(context)
        val fixed = snap.doneItems
            .filter { (it.id.removePrefix("d_").toLongOrNull() ?: 0L) > since }
            .map { it.text.replace(Regex("""^\[[^\]]*\]\s*"""), "") }
            .filterNot { it.startsWith("Bug scan:") || it.startsWith("Optimized TV") }
            .distinct().takeLast(3)
        val lessons = AgentBrain.lessons(context).take(3).map { it.text }
        val needs = (snap.todoItems.map { it.text }.filter { it.startsWith("Bug") } +
            listOfNotNull(SubscriptionTracker.expiringSoonAlert(prefs))).take(3)
        save(context, build(fixed, lessons, needs))
        return true
    }
}
