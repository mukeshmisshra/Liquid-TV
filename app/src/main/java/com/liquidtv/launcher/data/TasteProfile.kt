package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max

/**
 * Learns what the user actually likes from what they do on the TV (play, trailer, watchlist,
 * Gemini plays) — no setup needed. Scores slowly fade so the profile follows changing taste.
 * Kept in memory (card binding calls this often) and saved to a small JSON file on change.
 */
object TasteProfile {

    enum class Signal(val weight: Double) {
        PLAY(3.0),
        GEMINI_PLAY(3.0),
        WATCHLIST_ADD(2.0),
        TRAILER(1.5),
        GEMINI_ASK(1.0),
        WATCHLIST_REMOVE(-1.5)
    }

    private const val TAG = "LiquidTV_Taste"
    private const val FILE_NAME = "taste_profile.json"
    private const val DECAY = 0.97
    private const val MAX_RECENT = 25

    private val lock = Any()
    private var loaded = false
    private val tags = HashMap<String, Double>()
    private val platforms = HashMap<String, Double>()
    private val buckets = HashMap<String, Double>()
    private var movieScore = 0.0
    private var seriesScore = 0.0
    private var events = 0
    private val recent = ArrayList<String>()
    private val playedIds = ArrayList<String>()
    private val watchedIds = LinkedHashSet<String>()
    private var appCtx: Context? = null

    fun init(context: Context) { synchronized(lock) {
        appCtx = context.applicationContext
        if (loaded) return
        loaded = true
        val f = File(context.filesDir, FILE_NAME)
        if (!f.exists()) return
        try {
            val o = JSONObject(f.readText())
            readMap(o.optJSONObject("tags"), tags)
            readMap(o.optJSONObject("platforms"), platforms)
            readMap(o.optJSONObject("buckets"), buckets)
            movieScore = o.optDouble("movie", 0.0)
            seriesScore = o.optDouble("series", 0.0)
            events = o.optInt("events")
            o.optJSONArray("recent")?.let { a -> for (i in 0 until a.length()) recent.add(a.optString(i)) }
            o.optJSONArray("played")?.let { a -> for (i in 0 until a.length()) playedIds.add(a.optString(i)) }
            o.optJSONArray("watched")?.let { a -> for (i in 0 until a.length()) watchedIds.add(a.optString(i)) }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read taste profile: ${e.message}")
        }
    } }

    fun record(item: MediaItem, signal: Signal) { synchronized(lock) {
        val ctx = appCtx ?: return
        // Gentle forgetting so recent taste matters more than old taste.
        decay(tags); decay(platforms); decay(buckets)
        movieScore *= DECAY; seriesScore *= DECAY
        val w = signal.weight
        item.tags.forEach { t -> tags[t] = (tags[t] ?: 0.0) + w }
        platforms[item.platform.name] = (platforms[item.platform.name] ?: 0.0) + w
        buckets[item.primaryBucket.name] = (buckets[item.primaryBucket.name] ?: 0.0) + w
        if (item.isMovie) movieScore += w else seriesScore += w
        if (w > 0) {
            events++
            recent.remove(item.title)
            recent.add(item.title)
            while (recent.size > MAX_RECENT) recent.removeAt(0)
        }
        if (signal == Signal.PLAY || signal == Signal.GEMINI_PLAY) {
            playedIds.remove(item.id)
            playedIds.add(item.id)
            while (playedIds.size > 12) playedIds.removeAt(0)
        }
        save(ctx)
        Log.i(TAG, "Learned ${signal.name} for '${item.title}' (events=$events)")
    } }

    /** True once there is enough behaviour to personalise (otherwise use rating-based defaults). */
    fun hasSignal(): Boolean = synchronized(lock) { events >= 3 }

    fun eventCount(): Int = synchronized(lock) { events }

    /** 0..1 — how well this item fits the learned taste. */
    fun affinity(item: MediaItem): Double = synchronized(lock) {
        if (events == 0) return 0.0
        val maxTag = max(1.0, tags.values.maxOrNull() ?: 1.0)
        val maxPlat = max(1.0, platforms.values.maxOrNull() ?: 1.0)
        val maxBucket = max(1.0, buckets.values.maxOrNull() ?: 1.0)
        val tagScore = item.tags.map { ((tags[it] ?: 0.0) / maxTag).coerceIn(-1.0, 1.0) }
            .sortedDescending().take(2).let { if (it.isEmpty()) 0.0 else it.average() }
        val platScore = ((platforms[item.platform.name] ?: 0.0) / maxPlat).coerceIn(-1.0, 1.0)
        val bucketScore = ((buckets[item.primaryBucket.name] ?: 0.0) / maxBucket).coerceIn(-1.0, 1.0)
        val total = movieScore + seriesScore
        val formatScore = if (total <= 0.0) 0.5 else (if (item.isMovie) movieScore else seriesScore) / total
        (tagScore * 0.45 + bucketScore * 0.25 + platScore * 0.15 + formatScore * 0.15).coerceIn(0.0, 1.0)
    }

    fun topTags(n: Int = 4): List<String> = synchronized(lock) {
        tags.entries.filter { it.value > 0.5 }.sortedByDescending { it.value }.take(n).map { it.key }
    }

    /** "Already watched": never recommend this title again. Also a positive taste signal. */
    fun markWatched(item: MediaItem) {
        synchronized(lock) {
            watchedIds.add(item.id)
            playedIds.remove(item.id)
        }
        record(item, Signal.WATCHLIST_ADD)
    }

    fun isWatched(id: String): Boolean = synchronized(lock) { id in watchedIds }

    fun watchedTitlesForPrompt(catalogTitle: (String) -> String?): String = synchronized(lock) {
        watchedIds.toList().takeLast(30).mapNotNull(catalogTitle).joinToString(", ")
    }

    /** Most recently played first. */
    fun recentlyPlayedIds(): List<String> = synchronized(lock) { playedIds.reversed().filterNot { it in watchedIds } }

    fun isRecentlyPlayed(title: String): Boolean = synchronized(lock) { recent.takeLast(8).contains(title) }

    /** Short English summary for Gemini prompts. */
    fun summaryForPrompt(): String = synchronized(lock) {
        if (events == 0) return "No viewing history learned yet."
        val t = tags.entries.sortedByDescending { it.value }.take(6).joinToString(", ") { "${it.key}(${"%.1f".format(it.value)})" }
        val p = platforms.entries.sortedByDescending { it.value }.take(4).joinToString(", ") { it.key }
        val fmt = if (movieScore >= seriesScore) "prefers movies" else "prefers series"
        "Learned from $events actions. Favourite genres: $t. Platforms used most: $p. User $fmt. Recently watched/saved: ${recent.takeLast(6).joinToString(", ")}."
    }

    private fun decay(m: HashMap<String, Double>) {
        val it = m.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.setValue(e.value * DECAY)
            if (kotlin.math.abs(e.value) < 0.05) it.remove()
        }
    }

    private fun readMap(o: JSONObject?, into: HashMap<String, Double>) {
        if (o == null) return
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            into[k] = o.optDouble(k, 0.0)
        }
    }

    private fun save(context: Context) {
        try {
            val o = JSONObject().apply {
                put("tags", JSONObject(tags as Map<*, *>))
                put("platforms", JSONObject(platforms as Map<*, *>))
                put("buckets", JSONObject(buckets as Map<*, *>))
                put("movie", movieScore)
                put("series", seriesScore)
                put("events", events)
                put("recent", JSONArray(recent))
                put("played", JSONArray(playedIds))
                put("watched", JSONArray(watchedIds.toList()))
            }
            File(context.filesDir, FILE_NAME).writeText(o.toString())
        } catch (e: Exception) {
            Log.w(TAG, "Could not save taste profile: ${e.message}")
        }
    }
}

/**
 * Which streaming platforms the user can actually watch right now: installed, and not marked
 * expired in the subscription tracker. Used to rank available platforms first.
 */
object PlatformAccess {

    @Volatile
    private var expired: Set<Platform> = emptySet()

    @Volatile
    private var installedPkgs: Set<String> = emptySet()

    fun update(prefs: PrefsManager, installedApps: List<AppEntry>) {
        if (installedApps.isNotEmpty()) installedPkgs = installedApps.map { it.packageName }.toSet()
        expired = Platform.values().filter { p ->
            val svc = SubscriptionTracker.serviceForPackage(p.packageName) ?: return@filter false
            val days = SubscriptionTracker.getStatus(prefs, svc).daysRemaining
            days != null && days <= 0
        }.toSet()
    }

    fun isExpired(p: Platform): Boolean = p in expired

    fun isInstalled(p: Platform): Boolean =
        installedPkgs.isEmpty() || p == Platform.YOUTUBE || p.packageName in installedPkgs

    fun isWatchable(p: Platform): Boolean = isInstalled(p) && !isExpired(p)

    /** Ranking adjustment: push expired / missing platforms well down the rows. */
    fun rankAdjust(p: Platform): Int = when {
        !isInstalled(p) -> -40
        isExpired(p) -> -30
        else -> 0
    }

    fun summaryForPrompt(): String {
        val ok = Platform.values().filter { isWatchable(it) }.joinToString(", ") { it.displayName }
        val bad = Platform.values().filter { !isWatchable(it) }
            .joinToString(", ") { "${it.displayName}${if (isExpired(it)) " (subscription expired)" else " (not installed)"}" }
        return "Watchable platforms: $ok." + if (bad.isNotBlank()) " Not available: $bad." else ""
    }
}
