package com.liquidtv.launcher.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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
        "Friday" to "bug hunter: finds what is broken on this TV (services, picture tuning, mic, freezes, crashes), fixes it safely, and keeps shows and wallpaper fresh"
    )

    private fun partnerOf(agent: String) = if (agent == "Jarvis") "Friday" else "Jarvis"

    /** What Friday may ask Jarvis to run (safe, reversible system upkeep). */
    val JARVIS_JOBS = linkedMapOf(
        "SWEEP_STALE_CACHE" to "delete old poster cache files (frees storage)",
        "TRIM_RAM_SOFT" to "free RAM by trimming caches",
        "KEEP_WIFI_AWAKE" to "re-apply Wi-Fi auto-reconnect / always-on",
        "ENABLE_ADBLOCK" to "re-apply the ad-block profile",
        "SYNC_LOCATION_WEATHER" to "refresh city and weather",
        "KILL_BACKGROUND_APPS" to "close background apps to free RAM (never the owner's kept ones)",
        "DROP_OWN_CACHES" to "drop LiquidTV's own pictures from RAM (they load again)",
        "FREE_APP_CACHES" to "have Android delete other apps' cache files when storage is short",
        "RECHECK_INTERNET" to "have Android test the internet connection again"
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

    /** One name per problem/job, in English for tags and Hindi for speech. */
    val GLOSSARY = linkedMapOf(
        "PICTURE_DRIFT" to "पिक्चर मोड की ट्यूनिंग बदल गई (पिक्चर वैल्यू, और उसी मोड की Dolby Atmos जैसी sound वैल्यू भी)",
        "PICTURE_DRIFT_REPEATING" to "पिक्चर मोड की ट्यूनिंग बार-बार बदल रही है",
        "REMOTE_SERVICE_DEAD" to "रिमोट का mic और picture बटन वाली सर्विस बंद पड़ी है",
        "REMOTE_SERVICE_OFF" to "रिमोट वाली सर्विस settings में बंद है",
        "MEDIA_WATCH_UNBOUND" to "क्या चल रहा है ये देखने वाली सर्विस जुड़ी नहीं है",
        "MEDIA_WATCH_OFF" to "क्या चल रहा है ये देखने वाली सर्विस बंद है",
        "LOW_STORAGE" to "स्टोरेज कम है",
        "LOW_RAM" to "RAM कम है",
        "WIFI_NO_INTERNET" to "Wi-Fi जुड़ा है पर इंटरनेट नहीं चल रहा",
        "APP_CRASH" to "LiquidTV ऐप crash हुआ",
        "APP_FROZE" to "LiquidTV ऐप अटक गया था",
        "APP_KILLED_LOW_RAM" to "RAM कम होने से TV ने LiquidTV को बंद किया",
        "STORAGE_FILLING" to "स्टोरेज कुछ दिनों में भरने वाली है",
        "MIC_PERMISSION" to "mic की permission बंद है",
        "NO_GEMINI_KEY" to "Gemini की key नहीं डाली गई है",
        "VOICE_ERRORS" to "mic से आवाज़ पहचानने में गड़बड़ी",
        "APP_TROUBLE" to "कोई app बार-बार अटक या बंद हो रहा है",
        "UNUSUAL_FREE_RAM" to "RAM सामान्य से कम है",
        "UNUSUAL_LATENESS" to "TV सामान्य से धीमा चल रहा है",
        "UNUSUAL_LATENCY" to "internet सामान्य से धीमा जवाब दे रहा है",
        "UNUSUAL_SPEED" to "internet की speed सामान्य से कम है",
        "UNUSUAL_STORAGE_USED" to "एक दिन में storage सामान्य से बहुत ज़्यादा भरी",
        "UNUSUAL_APP_TROUBLE" to "apps सामान्य से ज़्यादा अटक या बंद हो रहे हैं",
        "SWEEP_STALE_CACHE" to "पुरानी cache फ़ाइलें साफ़ करना",
        "TRIM_RAM_SOFT" to "RAM खाली करना",
        "KEEP_WIFI_AWAKE" to "Wi-Fi को चालू और जुड़ा रखना",
        "REAPPLY_PICTURE_TUNING" to "पिक्चर मोड की ट्यूनिंग वापस लगाना",
        "REVIVE_REMOTE_SERVICE" to "रिमोट वाली सर्विस दोबारा चालू करना",
        "REBIND_MEDIA_WATCH" to "देखने वाली सर्विस दोबारा जोड़ना"
    )

    /** Tells [requester] what came of a job it handed over (kept: last 5). */
    fun recordJobResult(context: Context, requester: String, job: String, result: String) = synchronized(lock) {
        val root = load(context)
        val arr = root.optJSONArray("results_$requester") ?: JSONArray()
        arr.put(JSONObject().put("job", job).put("result", result.take(140)).put("at", System.currentTimeMillis()))
        while (arr.length() > 5) arr.remove(0)
        root.put("results_$requester", arr)
        save(context, root)
    }

    /** Jarvis's risky actions waiting for Friday's review. */
    fun propose(context: Context, actions: Set<String>, why: String) = synchronized(lock) {
        if (actions.isEmpty()) return
        val root = load(context)
        root.put("proposals", JSONObject().put("actions", JSONArray(actions.toList())).put("why", why.take(160)).put("at", System.currentTimeMillis()))
        root.remove("reviews")
        save(context, root)
    }

    /** The waiting proposal (actions, why), without taking it; null when none or older than 1 hour. */
    fun pendingProposal(context: Context): Pair<Set<String>, String>? = synchronized(lock) {
        val p = load(context).optJSONObject("proposals") ?: return null
        if (System.currentTimeMillis() - p.optLong("at") > 3600_000L) return null
        val a = p.optJSONArray("actions") ?: return null
        (0 until a.length()).map { a.optString(it) }.toSet() to p.optString("why")
    }

    fun recordReviews(context: Context, reviews: Map<String, Boolean>) = synchronized(lock) {
        if (reviews.isEmpty()) return
        val root = load(context)
        root.put("reviews", JSONObject(reviews as Map<*, *>))
        save(context, root)
    }

    /** Takes the proposal and Friday's reviews of it (both cleared). */
    fun takeProposalAndReviews(context: Context): Pair<Set<String>, Map<String, Boolean>> = synchronized(lock) {
        val proposal = pendingProposal(context)?.first ?: emptySet()
        val root = load(context)
        val r = root.optJSONObject("reviews")
        val reviews = r?.keys()?.asSequence()?.associateWith { r.optBoolean(it) } ?: emptyMap()
        root.remove("proposals")
        root.remove("reviews")
        save(context, root)
        proposal to reviews
    }

    /** Called once the agent's Gemini reply arrived: its messages were read, so the inbox is emptied. */
    fun markInboxRead(context: Context, agent: String) = synchronized(lock) {
        val root = load(context)
        if (root.has("inbox_$agent") || root.has("results_$agent")) {
            root.remove("inbox_$agent")
            root.remove("results_$agent")
            save(context, root)
        }
    }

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
        text.replace(Regex("""\s*\[[A-Z_]{3,}:[^\]]*$"""), "") // a tag cut off when Gemini's reply ran out
            .replace(Regex("""^\s*(?:(?:नमस्ते|हाय|हेलो|हैलो|प्रिय|अरे|Hi|Hello|Hey|Dear)\s+)?(?:फ्राइडे|फ़्राइडे|जार्विस|Friday|Jarvis)\s*(?:जी)?\s*[,!।:-]\s*""", RegexOption.IGNORE_CASE), "")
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
            val box = root.optJSONArray("inbox_$to") ?: JSONArray()
            box.put(JSONObject().put("from", author).put("text", m.groupValues[2].trim().take(200)).put("at", System.currentTimeMillis()))
            while (box.length() > 4) box.remove(0)
            root.put("inbox_$to", box)
            changed = true
        }
        if (changed) save(context, root)
        rawText.replace(Regex("""\[TELL_(JARVIS|FRIDAY):[^\]]*\]""", RegexOption.IGNORE_CASE), "").trim()
    }

    /** A message or a job result from the partner is waiting to be read. */
    fun hasMail(context: Context, agent: String): Boolean = synchronized(lock) {
        val root = load(context)
        listOf("inbox_$agent", "results_$agent").any { (root.optJSONArray(it)?.length() ?: 0) > 0 }
    }

    /** Team context for this agent's Gemini prompt. The inbox stays until [markInboxRead]. */
    fun promptFor(context: Context, agent: String): String = synchronized(lock) {
        val root = load(context)
        val partner = partnerOf(agent)
        val now = System.currentTimeMillis()
        val sb = StringBuilder("TEAM SYNC (you and $partner are best friends and one team):\n")
        sb.append("- You ($agent) = ${ROLES[agent]}. $partner = ${ROLES[partner]}. Do your part; trust $partner with theirs; never redo what $partner just did.\n")
        OwnerRules.all(context).takeIf { it.isNotEmpty() }?.let { r ->
            sb.append("- THE OWNER'S STANDING RULES (the app carries them out; never suggest or do anything against them): ${r.joinToString("; ") { OwnerRules.describe(it) }}\n")
        }
        Consent.describe(context).takeIf { it.isNotBlank() }?.let { sb.append("- What the owner answered so far: $it\n") }
        AppWatch.promptLine(context).takeIf { it.isNotBlank() }?.let { sb.append("- $it\n") }
        if (!TvSenses.canCloseApps) sb.append("- This TV's Android lets no app close other apps. Never plan it, and never say that apps were closed. Only a stuck app is restarted, by LiquidTV itself after the owner's yes.\n")
        if (TrustRecord.isCareful(context)) sb.append("- You two got things wrong twice this week: change only what is clearly needed.\n")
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
        val box = root.optJSONArray("inbox_$agent")
        if (box != null) for (i in 0 until box.length()) {
            val msg = box.optJSONObject(i) ?: continue
            val mins = (now - msg.optLong("at")) / 60_000L
            sb.append("- Message from ${msg.optString("from")} ($mins min ago): \"${msg.optString("text")}\" — act on it if it makes sense, and answer with [TELL_${partner.uppercase()}: ...] saying what you did or why not.\n")
        }
        // Results of the jobs this agent handed over, so it knows whether its ask worked.
        val results = root.optJSONArray("results_$agent")
        if (results != null && results.length() > 0) {
            sb.append("- Results of jobs you asked $partner for:\n")
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                sb.append("  - ${r.optString("job")}: ${r.optString("result")} (${(now - r.optLong("at")) / 60_000L} min ago)\n")
            }
        }
        // Shared words, so both say the same thing for the same problem.
        sb.append("- SHARED WORDS (use these exact Hindi names when speaking; never call one thing by another's name): ")
        sb.append(GLOSSARY.entries.joinToString("; ") { "${it.key} = ${it.value}" }).append(".\n")
        sb.append("- To tell $partner something for their next turn, add [TELL_${partner.uppercase()}: short message].\n")
        // Real delegation: the partner's safe jobs, which the app runs for them in this cycle.
        if (agent == "Jarvis") {
            sb.append("- HAND OFF A JOB: if the telemetry shows something in Friday's area (remote service, media listener, picture values, crashes), ask her with [ASK_FRIDAY: FIX | short reason]. FIX is one of: ${BugHunter.FIXES.keys.joinToString(", ")}. She runs it in her turn right after yours.\n")
        } else {
            sb.append("- HAND OFF A JOB: if a bug needs system upkeep (low storage, low RAM, Wi-Fi dropping, ad-block off), ask Jarvis with [ASK_JARVIS: JOB | short reason]. JOB is one of: ${JARVIS_JOBS.entries.filter { it.key in TeamRules.possible(JARVIS_JOBS.keys.toList(), TvSenses.canCloseApps) }.joinToString(", ") { "${it.key} (${it.value})" }}. It runs right after your turn.\n")
        }
        sb.append("- HONESTY: your Hindi sentence is spoken to the TV's owner, never addressed to $partner. Say you worked with $partner only if $partner's listed turn or a handed-off job shows it. Give a cause only when the telemetry or scan shows it; otherwise say the cause is not known yet. What $partner did in their turn is $partner's work: never say 'मैंने' (I did) for it.\n")
        sb.toString()
    }

    private fun load(context: Context): JSONObject = AgentStore.load(context.filesDir, FILE_NAME)

    private fun save(context: Context, root: JSONObject) = AgentStore.save(context.filesDir, FILE_NAME, root)
}
