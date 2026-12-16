package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "Gemini की आज की पसंद": once a day (or when taste has clearly changed) Gemini picks 6-8 titles
 * from the catalog for this user, each with a short Hindi reason. Without an API key, or if the
 * call fails, picks come from the learned taste profile with a locally written reason.
 */
object DailyPicks {

    private const val TAG = "LiquidTV_Picks"
    private const val FILE_NAME = "daily_picks.json"
    private const val MIN_REFRESH_MS = 6 * 60 * 60_000L

    data class Pick(val item: MediaItem, val why: String)

    @Volatile
    private var reasons: Map<String, String> = emptyMap()

    @Volatile
    private var memCached: List<Pick>? = null

    /** Reason shown in the hero when a picked item is focused. */
    fun reasonFor(itemId: String): String? = reasons[itemId]

    fun invalidateCache() {
        memCached = null
    }

    fun cached(context: Context, catalog: CatalogRepository): List<Pick> {
        val list = memCached ?: run {
            val root = load(context) ?: return emptyList()
            parse(root, catalog).also { memCached = it }
        }
        return list.filterNot { TasteProfile.isWatched(it.item.id) }
            .map { Pick(LatestRelease.fresh(context, it.item), it.why) }
            .also { publish(it) }
    }

    suspend fun refreshIfNeeded(context: Context, catalog: CatalogRepository, prefs: PrefsManager, force: Boolean = false): List<Pick> {
        val root = load(context)
        val today = catalog.currentDayKey()
        val events = TasteProfile.eventCount()
        val existing = root?.let { parse(it, catalog) }.orEmpty().filterNot { TasteProfile.isWatched(it.item.id) }
        // Local fallback picks are retried with Gemini after 30 minutes.
        val retryAi = root != null && !root.optBoolean("ai", false) &&
            System.currentTimeMillis() - root.optLong("at") > 30 * 60_000L && prefs.getGeminiApiKey().isNotBlank()
        // Picks saved before reasons switched to English (no "en" flag) are refreshed once.
        val stale = root == null || retryAi || !root.has("ai") || !root.optBoolean("en", false) ||
            root.optString("day") != today ||
            (events - root.optInt("events") >= 3 && System.currentTimeMillis() - root.optLong("at") > MIN_REFRESH_MS)
        if (!force && !stale && existing.isNotEmpty()) {
            publish(existing)
            return existing
        }

        val candidates = catalog.allItems.filter { PlatformAccess.isWatchable(it.platform) && !TasteProfile.isWatched(it.id) }
            .ifEmpty { catalog.allItems.filterNot { TasteProfile.isWatched(it.id) } }
        val trendingIntel = catalog.liveTrendingSummary.ifBlank { AgentNotebook.readSnapshot(context).webIntel }
        val apiKey = prefs.getGeminiApiKey()
        val aiPicks = if (apiKey.isNotBlank()) askGemini(catalog, apiKey, candidates, trendingIntel) else emptyList()
        val picks = aiPicks.ifEmpty { localPicks(catalog, candidates) }
        if (picks.isNotEmpty()) {
            save(context, today, events, picks, ai = aiPicks.isNotEmpty())
            publish(picks)
        }
        return picks.ifEmpty { existing }
    }

    private suspend fun askGemini(
        catalog: CatalogRepository,
        apiKey: String,
        candidates: List<MediaItem>,
        trendingIntel: String = ""
    ): List<Pick> {
        val list = candidates.take(70).joinToString("\n") { "${it.id} | ${it.title} (${it.year}) | ${it.platform.displayName} | ${if (it.isMovie) "Movie" else "Series"} | ${it.tags.joinToString("/")} | ★${it.rating}" }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val dow = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK)
        val weekend = dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY
        val system = "You are the personal recommendation brain of an Indian user's Android TV. " +
            "Pick the 7 best titles for this user today ONLY from the given list (use exact ids). " +
            "Use the learned taste profile AND the live Google/Web trending shows & movies discovered by Jarvis & Friday; prioritize currently trending shows/series/movies that match the user; avoid titles they just watched; " +
            "consider time of day (late night: gripping thrillers/sci-fi; weekend: bingeable series). " +
            "Reply ONLY with a JSON array like [{\"id\":\"...\",\"why\":\"...\"}], where why is one short natural English phrase (max 10 words) explaining why it suits them or is trending now."
        val trendBlock = if (trendingIntel.isNotBlank()) "\nLive Web Trending Intel (Jarvis & Friday): $trendingIntel" else ""
        val user = "Taste profile: ${TasteProfile.summaryForPrompt()}\n${PlatformAccess.summaryForPrompt()}$trendBlock\n" +
            "Now: hour=$hour, weekend=$weekend\n\nCatalog:\n$list"
        val raw = catalog.askGeminiOnce(apiKey, system, user, temperature = 0.7, maxOutputTokens = 1500) ?: return emptyList()
        return try {
            // Read each {"id":..,"why":..} on its own so a cut-off reply still gives usable picks.
            val byId = candidates.associateBy { it.id }
            val out = mutableListOf<Pick>()
            Regex(""""id"\s*:\s*"([^"]+)"\s*,\s*"why"\s*:\s*"([^"]*)"""").findAll(raw).forEach { m ->
                val item = byId[m.groupValues[1].trim()] ?: return@forEach
                val why = m.groupValues[2].trim().take(90)
                if (out.none { it.item.id == item.id }) out.add(Pick(item, why.ifBlank { localReason(catalog, item) }))
            }
            Log.i(TAG, "Gemini picked ${out.size} titles")
            out.take(8)
        } catch (e: Exception) {
            Log.w(TAG, "Could not parse Gemini picks: ${e.message}")
            emptyList()
        }
    }

    private fun localPicks(catalog: CatalogRepository, candidates: List<MediaItem>): List<Pick> {
        if (candidates.isEmpty()) return emptyList()
        return candidates
            .filterNot { TasteProfile.isRecentlyPlayed(it.title) }
            .sortedByDescending {
                val trendBoost = if (catalog.isWebTrendingMatch(it)) 18.0 else 0.0
                TasteProfile.affinity(it) * 10 + trendBoost + (it.rating.toDoubleOrNull() ?: 7.0)
            }
            .take(7)
            .map { Pick(it, localReason(catalog, it)) }
    }

    private fun localReason(catalog: CatalogRepository, item: MediaItem): String {
        val liked = TasteProfile.topTags(4)
        val match = item.tags.firstOrNull { it in liked }
        return when {
            catalog.isWebTrendingMatch(item) -> "Trending online and on OTT right now"
            match != null -> "Because you like $match"
            (item.rating.toDoubleOrNull() ?: 0.0) >= 8.5 -> "Very highly rated (★${item.rating})"
            else -> "Something new to try today"
        }
    }

    private fun publish(picks: List<Pick>) {
        memCached = picks
        reasons = picks.associate { it.item.id to it.why }
    }

    private fun parse(root: JSONObject, catalog: CatalogRepository): List<Pick> {
        val arr = root.optJSONArray("picks") ?: return emptyList()
        val byId = catalog.allItems.associateBy { it.id }
        val out = mutableListOf<Pick>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val item = byId[o.optString("id")] ?: continue
            out.add(Pick(item, o.optString("why")))
        }
        return out
    }

    private fun load(context: Context): JSONObject? {
        val f = File(context.filesDir, FILE_NAME)
        if (!f.exists()) return null
        return try { JSONObject(f.readText()) } catch (_: Exception) { null }
    }

    private fun save(context: Context, day: String, events: Int, picks: List<Pick>, ai: Boolean) {
        try {
            val o = JSONObject().apply {
                put("day", day)
                put("events", events)
                put("at", System.currentTimeMillis())
                put("ai", ai)
                put("en", true)
                put("picks", JSONArray().apply {
                    picks.forEach { p -> put(JSONObject().put("id", p.item.id).put("why", p.why)) }
                })
            }
            File(context.filesDir, FILE_NAME).writeText(o.toString())
        } catch (e: Exception) {
            Log.w(TAG, "Could not save picks: ${e.message}")
        }
    }
}
