package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Long-term memory for the Gemini TV assistant. Gemini decides what is worth remembering about
 * the user ([REMEMBER: ...]) and what to drop ([FORGET: ...]), so it gets more personal on its own.
 * Recent conversation turns are also kept so follow-ups survive a launcher restart.
 */
object AssistantMemory {

    private const val TAG = "LiquidTV_Memory"
    private const val FILE_NAME = "assistant_memory.json"
    private const val MAX_FACTS = 30
    private const val MAX_TURNS = 8
    private val lock = Any()

    fun facts(context: Context): List<String> = synchronized(lock) {
        val arr = load(context).optJSONArray("facts") ?: return emptyList()
        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
    }

    fun recentTurns(context: Context): List<Pair<String, String>> = synchronized(lock) {
        val arr = load(context).optJSONArray("turns") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("u") to o.optString("a")
        }
    }

    fun saveTurns(context: Context, turns: List<Pair<String, String>>) = synchronized(lock) {
        val root = load(context)
        root.put("turns", JSONArray().apply {
            turns.takeLast(MAX_TURNS).forEach { (u, a) -> put(JSONObject().put("u", u.take(300)).put("a", a.take(500))) }
        })
        save(context, root)
    }

    /** Applies [REMEMBER: ...] / [FORGET: ...] tags and returns the text without them. */
    fun applyTags(context: Context, rawText: String): String = synchronized(lock) {
        val root = load(context)
        val facts = facts(context).toMutableList()
        var changed = false
        Regex("""\[FORGET:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
            val q = m.groupValues[1].trim()
            if (q.length >= 3 && facts.removeAll { it.contains(q, ignoreCase = true) }) changed = true
        }
        Regex("""\[REMEMBER:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
            val fact = m.groupValues[1].trim().take(200)
            if (fact.length < 4 || facts.any { it.equals(fact, ignoreCase = true) }) return@forEach
            facts.add(fact)
            changed = true
        }
        if (changed) {
            root.put("facts", JSONArray(facts.takeLast(MAX_FACTS)))
            save(context, root)
            Log.i(TAG, "Assistant memory now has ${facts.size} facts")
        }
        rawText.replace(Regex("""\[(REMEMBER|FORGET):\s*[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()
    }

    fun formatForPrompt(context: Context): String {
        val f = facts(context)
        return if (f.isEmpty()) "Nothing remembered about the user yet." else f.joinToString("\n") { "- $it" }
    }

    private fun load(context: Context): JSONObject {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return JSONObject()
        return try { JSONObject(file.readText()) } catch (_: Exception) { JSONObject() }
    }

    private fun save(context: Context, root: JSONObject) {
        try {
            File(context.filesDir, FILE_NAME).writeText(root.toString())
        } catch (e: Exception) {
            Log.w(TAG, "Could not save memory: ${e.message}")
        }
    }
}
