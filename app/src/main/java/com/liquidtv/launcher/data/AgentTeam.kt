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

    /** What Friday may ask Jarvis to run (safe, reversible system upkeep). */
    val JARVIS_JOBS = linkedMapOf(
        "SWEEP_STALE_CACHE" to "delete old poster cache files (frees storage)",
        "TRIM_RAM_SOFT" to "free RAM by trimming caches",
        "KEEP_WIFI_AWAKE" to "re-apply Wi-Fi auto-reconnect / always-on",
        "ENABLE_ADBLOCK" to "re-apply the ad-block profile",
        "SYNC_LOCATION_WEATHER" to "refresh city, weather and the live catalog"
    )

    /**
     * Queues a job for the partner. Jarvis's asks run in Friday's turn of the same cycle; Friday's
     * asks run straight after her turn. Unknown jobs are dropped, so a request can never trigger
     * anything outside the partner's safe list.
     */
    fun requestJob(context: Context, from: String, to: String, job: String, reason: String) = synchronized(lock) {
        val allowed = if (to == "Jarvis") JARVIS_JOBS.keys else BugHunter.FIXES.keys
        val j = job.trim().uppercase()
        if (from == to || j !in allowed) return
        val root = load(context)
        val q = root.optJSONArray("jobs_$to") ?: JSONArray()
        for (i in 0 until q.length()) if (q.optJSONObject(i)?.optString("job") == j) return
        q.put(JSONObject().put("job", j).put("from", from).put("why", reason.take(140)).put("at", System.currentTimeMillis()))
        root.put("jobs_$to", q)
        save(context, root)
    }

    data class Job(val job: String, val from: String, val why: String)

    /** Takes (and clears) the jobs waiting for this agent; jobs older than 2 hours are dropped. */
    fun takeJobs(context: Context, agent: String): List<Job> = synchronized(lock) {
        val root = load(context)
        val q = root.optJSONArray("jobs_$agent") ?: return emptyList()
        val now = System.currentTimeMillis()
        val out = (0 until q.length()).mapNotNull { q.optJSONObject(it) }
            .filter { now - it.optLong("at") < 2 * 3600_000L }
            .map { Job(it.optString("job"), it.optString("from"), it.optString("why")) }
        root.remove("jobs_$agent")
        save(context, root)
        out
    }

    /** Reads [ASK_FRIDAY: FIX | reason] / [ASK_JARVIS: JOB | reason], queues them, returns the text without them. */
    fun applyJobRequests(context: Context, rawText: String, author: String): String {
        Regex("""\[ASK_(JARVIS|FRIDAY):\s*([A-Z_]+)\s*(?:\|\s*([^\]]*))?\]""", RegexOption.IGNORE_CASE).findAll(rawText).forEach { m ->
            val to = m.groupValues[1].lowercase().replaceFirstChar { it.uppercase() }
            requestJob(context, author, to, m.groupValues[2], m.groupValues[3].trim())
        }
        return rawText.replace(Regex("""\[ASK_(JARVIS|FRIDAY):[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()
    }

    /**
     * The spoken line is for the TV's owner: drops a greeting aimed at the partner
     * ("नमस्ते फ्राइडे, ...") that Gemini sometimes opens with.
     */
    fun speakToUser(text: String): String =
        text.replace(Regex("""^\s*(?:(?:नमस्ते|हाय|हेलो|हैलो|प्रिय|अरे|Hi|Hello|Hey|Dear)\s+)?(?:फ्राइडे|फ़्राइडे|जार्विस|Friday|Jarvis)\s*(?:जी)?\s*[,!।:-]\s*""", RegexOption.IGNORE_CASE), "")
            .trim()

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
        sb.append("- To tell $partner something for their next turn, add [TELL_${partner.uppercase()}: short message].\n")
        // Real delegation: the partner's safe jobs, which the app runs for them in this cycle.
        if (agent == "Jarvis") {
            sb.append("- HAND OFF A JOB: if the telemetry shows something in Friday's area (remote service, media listener, picture values, crashes), ask her with [ASK_FRIDAY: FIX | short reason]. FIX is one of: ${BugHunter.FIXES.keys.joinToString(", ")}. She runs it in her turn right after yours.\n")
        } else {
            sb.append("- HAND OFF A JOB: if a bug needs system upkeep (low storage, low RAM, Wi-Fi dropping, ad-block off), ask Jarvis with [ASK_JARVIS: JOB | short reason]. JOB is one of: ${JARVIS_JOBS.entries.joinToString(", ") { "${it.key} (${it.value})" }}. It runs right after your turn.\n")
        }
        sb.append("- HONESTY: your Hindi sentence is spoken to the TV's owner, never addressed to $partner. Say you worked with $partner only if $partner's listed turn or a handed-off job shows it. Give a cause only when the telemetry or scan shows it; otherwise say the cause is not known yet. What $partner did in their turn is $partner's work: never say 'मैंने' (I did) for it.\n")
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
