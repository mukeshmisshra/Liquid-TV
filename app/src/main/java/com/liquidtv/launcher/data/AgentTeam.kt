package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Shared team state so Jarvis and Friday work in sync like best friends:
 * each knows exactly what the other did last (and when), what each is good at,
 * direct messages left for each other ([TELL_FRIDAY: ...] / [TELL_JARVIS: ...]),
 * and they never repeat the same job back-to-back.
 */
object AgentTeam {

    private const val FILE_NAME = "agent_team.json"
    private const val MAX_TURNS = 6
    private val lock = Any()

    private val ROLES = mapOf(
        "Jarvis" to "system guardian: RAM, Wi-Fi, ad-block, caches, TV settings",
        "Friday" to "bug hunter: finds what is broken on this TV (services, picture tuning, mic, crashes) and fixes it safely"
    )

    private fun partnerOf(agent: String) = if (agent == "Jarvis") "Friday" else "Jarvis"

    /** Remember what this agent just did, for its partner's next turn. */
    fun recordTurn(context: Context, agent: String, executed: List<String>, summary: String) = synchronized(lock) {
        val root = load(context)
        val turns = root.optJSONArray("turns") ?: JSONArray()
        turns.put(JSONObject().apply {
            put("agent", agent)
            put("at", System.currentTimeMillis())
            put("did", JSONArray(executed.take(6)))
            put("summary", summary.take(240))
        })
        while (turns.length() > MAX_TURNS) turns.remove(0)
        root.put("turns", turns)
        save(context, root)
    }

    /** Applies [TELL_FRIDAY: ...] / [TELL_JARVIS: ...] and returns the text without them. */
    fun applyMessages(context: Context, rawText: String, author: String): String = synchronized(lock) {
        val root = load(context)
        var changed = false
        Regex("""\[TELL_(JARVIS|FRIDAY):\s*([^\]]+)\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
            val to = m.groupValues[1].lowercase().replaceFirstChar { it.uppercase() }
            if (to == author) return@forEach
            root.put("inbox_$to", JSONObject().put("from", author).put("text", m.groupValues[2].trim().take(200)).put("at", System.currentTimeMillis()))
            changed = true
        }
        if (changed) save(context, root)
        rawText.replace(Regex("""\[TELL_(JARVIS|FRIDAY):[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()
    }

    /** Did the partner do a matching job (label contains [keyword]) within [withinMs]? */
    fun partnerDidRecently(context: Context, agent: String, keyword: String, withinMs: Long): Boolean = synchronized(lock) {
        val turns = load(context).optJSONArray("turns") ?: return false
        val partner = partnerOf(agent)
        val now = System.currentTimeMillis()
        for (i in turns.length() - 1 downTo 0) {
            val t = turns.optJSONObject(i) ?: continue
            if (t.optString("agent") != partner || now - t.optLong("at") > withinMs) continue
            val did = t.optJSONArray("did") ?: continue
            for (j in 0 until did.length()) if (did.optString(j).contains(keyword, ignoreCase = true)) return true
        }
        false
    }

    /** Team context for this agent's Gemini prompt; reading it also empties its inbox. */
    fun promptFor(context: Context, agent: String): String = synchronized(lock) {
        val root = load(context)
        val partner = partnerOf(agent)
        val now = System.currentTimeMillis()
        val sb = StringBuilder("TEAM SYNC (you and $partner are best friends and one team):\n")
        sb.append("- You ($agent) = ${ROLES[agent]}. $partner = ${ROLES[partner]}. Do your part; trust $partner with theirs; never redo what $partner just did.\n")
        val turns = root.optJSONArray("turns")
        var lastPartner: JSONObject? = null
        if (turns != null) for (i in turns.length() - 1 downTo 0) {
            val t = turns.optJSONObject(i) ?: continue
            if (t.optString("agent") == partner) { lastPartner = t; break }
        }
        if (lastPartner != null) {
            val mins = (now - lastPartner.optLong("at")) / 60_000L
            val did = lastPartner.optJSONArray("did")?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } }.orEmpty()
            sb.append("- $partner's last turn ($mins min ago): did [$did]. Said: ${lastPartner.optString("summary")}\n")
        } else {
            sb.append("- $partner has not run yet.\n")
        }
        root.optJSONObject("inbox_$agent")?.let { msg ->
            sb.append("- Message from ${msg.optString("from")} to you: \"${msg.optString("text")}\" — act on it if it makes sense and reply.\n")
            root.remove("inbox_$agent")
            save(context, root)
        }
        sb.append("- To ask/tell $partner something for their next turn, add [TELL_${partner.uppercase()}: short message]. Mention $partner naturally in your Hindi sentence only when you actually worked together.\n")
        sb.toString()
    }

    private fun load(context: Context): JSONObject {
        val f = File(context.filesDir, FILE_NAME)
        if (!f.exists()) return JSONObject()
        return try { JSONObject(f.readText()) } catch (_: Exception) { JSONObject() }
    }

    private fun save(context: Context, root: JSONObject) {
        try {
            File(context.filesDir, FILE_NAME).writeText(root.toString())
        } catch (_: Exception) {
        }
    }
}
