package com.liquidtv.launcher.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps suggested series and movie franchises up to date with their newest premiered season or
 * sequel (e.g. "Panchayat" saved as 2024 / 3 seasons shows as 2026 / 5 seasons + Season 5 poster
 * once season 5 is out; a movie gets its released sequel if newer). Looked up on TVMaze / iTunes
 * (no API key) and remembered for 3 days.
 */
object LatestRelease {
    private const val TAG = "LiquidTV_Latest"
    private const val FILE = "latest_release.json"
    private const val MAX_AGE_MS = 3L * 24 * 3600_000L
    private const val PER_RUN = 60

    data class Latest(
        val season: Int,
        val year: Int,
        val firstYear: Int,
        val title: String? = null,
        val posterUrl: String? = null,
        val synopsis: String? = null,
        val runtime: String? = null
    )

    private val refreshLock = Mutex()

    private val cache = ConcurrentHashMap<String, Pair<Latest?, Long>>()
    @Volatile private var loaded = false

    private val SEASON_IN_TITLE = Regex("""(?i)\b(season|सीज़न|सीजन)\s*(\d+)""")
    private val SEQUEL_IN_TITLE = Regex("""(?i)(?:\s*:\s*(?:part|chapter)\s+\w+|\s+(?:part|chapter)\s+\w+|\s+(?:\d+|ii|iii|iv))$""")
    private val SEQUEL_SUFFIX = Regex("""(?i)^(?:\s*[:\-–]?\s*(?:part|chapter|vol\.?|volume)\s*(?:\d+|one|two|three|four|i|ii|iii|iv)\b.*|\s+(?:[2-9]|ii|iii|iv)(?:\s*[:\-–].*)?)$""")

    /** The newest season that has premiered by [today] (yyyy-MM-dd), including its season poster if present. */
    fun parse(json: String, today: String): Latest? = try {
        val o = JSONObject(json)
        val firstYear = o.optString("premiered").take(4).toIntOrNull() ?: 0
        val showPoster = o.optJSONObject("image")?.let { img ->
            img.optString("medium").takeIf { it.isNotBlank() } ?: img.optString("original").takeIf { it.isNotBlank() }
        }
        val seasons = o.optJSONObject("_embedded")?.optJSONArray("seasons")
        var best: Latest? = null
        if (seasons != null) for (i in 0 until seasons.length()) {
            val s = seasons.getJSONObject(i)
            val date = s.optString("premiereDate").takeIf { it.length >= 10 && it != "null" } ?: continue
            if (date > today) continue
            val n = s.optInt("number", 0)
            if (n > (best?.season ?: 0)) {
                val seasonPoster = s.optJSONObject("image")?.let { img ->
                    img.optString("medium").takeIf { it.isNotBlank() }
                        ?: img.optString("original").takeIf { it.isNotBlank() }
                } ?: showPoster
                best = Latest(n, date.take(4).toInt(), firstYear, posterUrl = seasonPoster)
            }
        }
        best
    } catch (_: Exception) {
        null
    }

    /** Finds a released newer sequel for a movie from an iTunes Search JSON payload, or null. */
    fun parseMovieSequel(json: String, currentTitle: String, currentYear: Int, todayYear: Int): Latest? {
        return try {
            val base = movieBaseTitle(currentTitle)
            if (base.length < 4) return null
            val results = JSONObject(json).optJSONArray("results") ?: return null
            var best: Latest? = null
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                val trackName = r.optString("trackName").trim()
                val relYear = r.optString("releaseDate").take(4).toIntOrNull() ?: 0
                if (trackName.isBlank() || relYear <= currentYear || relYear > todayYear) continue
                if (!trackName.startsWith(base, ignoreCase = true)) continue
                val tail = trackName.substring(base.length)
                if (!SEQUEL_SUFFIX.matches(tail)) continue
                val art = r.optString("artworkUrl100")
                    .replace("100x100bb", "600x900bb")
                    .takeIf { it.isNotBlank() }
                if (best == null || relYear > best.year) {
                    val story = r.optString("longDescription").ifBlank { r.optString("shortDescription") }
                        .trim().takeIf { it.isNotBlank() }
                    val mins = (r.optLong("trackTimeMillis", 0L) / 60_000L).toInt()
                    val runtime = if (mins > 0) "${mins / 60}h ${"%02d".format(mins % 60)}m" else null
                    best = Latest(season = 0, year = relYear, firstYear = currentYear, title = trackName,
                        posterUrl = art, synopsis = story, runtime = runtime)
                }
            }
            best
        } catch (_: Exception) {
            null
        }
    }

    /**
     * [item] with the newest season/sequel number, year, and poster. Unchanged when the show found
     * started after the year we have (a different show of the same name), or when ours is as new.
     */
    fun apply(item: MediaItem, latest: Latest?): MediaItem {
        if (latest == null) return item
        if (item.isMovie) {
            val newTitle = latest.title?.takeIf { it.isNotBlank() } ?: return item
            if (latest.year <= item.year) return item
            // A different film: nothing of the first one's story, trailer or play link carries over.
            return item.copy(
                title = newTitle,
                year = latest.year,
                artworkTerm = newTitle,
                posterUrl = latest.posterUrl ?: item.posterUrl,
                synopsis = latest.synopsis ?: "The newer film in the ${movieBaseTitle(item.title)} story.",
                runtimeOrSeasons = latest.runtime ?: "",
                trailerVideoId = null,
                directUri = null
            )
        }
        if (latest.firstYear > 0 && latest.firstYear > item.year) return item
        // JustWatch gives a show's own first year: an older show is another one of the same name
        // (India's 2026 "Akka" got the Japanese 2014 one's poster and seasons).
        if (item.id.startsWith(ArtworkLoader.JUSTWATCH_ID) && latest.firstYear > 0 && latest.firstYear < item.year - 1) return item
        val ourSeasons = Regex("""(\d+)\s*Season""").find(item.runtimeOrSeasons)?.groupValues?.get(1)?.toIntOrNull()
            ?: SEASON_IN_TITLE.find(item.title)?.groupValues?.get(2)?.toIntOrNull() ?: 0
        if (latest.season <= ourSeasons && latest.year <= item.year) return item
        if (latest.season < ourSeasons) return item
        return item.copy(
            title = item.title.replace(SEASON_IN_TITLE) { m -> "${m.groupValues[1]} ${latest.season}" },
            year = maxOf(item.year, latest.year),
            runtimeOrSeasons = if (latest.season == 1) "1 Season" else "${latest.season} Seasons",
            posterUrl = latest.posterUrl ?: item.posterUrl
        )
    }

    /** The up-to-date version of [item] from what is already known (no network). */
    fun fresh(context: Context, item: MediaItem): MediaItem {
        ensureLoaded(context)
        return apply(item, cache[key(item)]?.first)
    }

    fun fresh(context: Context, items: List<MediaItem>): List<MediaItem> = items.map { fresh(context, it) }

    /**
     * Looks up series and movies not checked in the last 3 days (a few per run). Returns how many
     * changed. [items] must be the catalog's own items, not ones [fresh] already updated: an
     * updated sequel would be checked for a film newer than itself and lose its update.
     * One run at a time: two at once would look the same titles up twice and write the file together.
     */
    suspend fun refresh(context: Context, items: List<MediaItem>): Int = refreshLock.withLock { refreshNow(context, items) }

    private suspend fun refreshNow(context: Context, items: List<MediaItem>): Int = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val todayYear = today.take(4).toIntOrNull() ?: 2026
        var changed = 0
        items.distinctBy { key(it) }
            .filter { now - (cache[key(it)]?.second ?: 0L) > MAX_AGE_MS }
            // Check TV series first so ongoing shows across Trending / Hero / Picks update immediately.
            .sortedBy { if (it.isMovie) 1 else 0 }
            .take(PER_RUN)
            .forEach { item ->
                val latest = if (!item.isMovie) {
                    val json = download("https://api.tvmaze.com/singlesearch/shows?q=" +
                        URLEncoder.encode(searchTerm(item), "UTF-8") + "&embed=seasons") ?: return@forEach
                    parse(json, today)
                } else {
                    val base = movieBaseTitle(item.title)
                    val json = download("https://itunes.apple.com/search?term=" +
                        URLEncoder.encode(base, "UTF-8") + "&country=IN&entity=movie&limit=8") ?: return@forEach
                    parseMovieSequel(json, item.title, item.year, todayYear)
                }
                val before = apply(item, cache[key(item)]?.first)
                cache[key(item)] = latest to now
                if (apply(item, latest) != before) changed++
            }
        save(context)
        if (changed > 0) Log.i(TAG, "$changed titles updated to their newest season/sequel")
        changed
    }

    private fun movieBaseTitle(title: String): String =
        title.replace(SEQUEL_IN_TITLE, "").replace(Regex("""\s+"""), " ").trim()

    private fun key(item: MediaItem) =
        if (item.isMovie) "m:${movieBaseTitle(item.title).lowercase()}" else "s:${searchTerm(item).lowercase()}"

    private fun searchTerm(item: MediaItem): String =
        item.artworkTerm.replace(SEASON_IN_TITLE, "").replace(Regex("""\s+"""), " ").trim().ifBlank { item.title }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                val f = File(context.filesDir, FILE)
                if (f.exists()) {
                    val o = JSONObject(f.readText())
                    for (k in o.keys()) {
                        val e = o.getJSONObject(k)
                        val l = if (e.has("s") || e.has("t")) {
                            Latest(
                                season = e.optInt("s", 0),
                                year = e.optInt("y", 0),
                                firstYear = e.optInt("f", 0),
                                title = e.optString("t").takeIf { it.isNotBlank() },
                                posterUrl = e.optString("p").takeIf { it.isNotBlank() },
                                synopsis = e.optString("d").takeIf { it.isNotBlank() },
                                runtime = e.optString("r").takeIf { it.isNotBlank() }
                            )
                        } else null
                        cache[k] = l to e.optLong("at")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read $FILE: ${e.message}")
            }
            loaded = true
        }
    }

    private fun save(context: Context) {
        try {
            val o = JSONObject()
            cache.forEach { (k, v) ->
                val e = JSONObject().put("at", v.second)
                v.first?.let {
                    if (it.season > 0) e.put("s", it.season)
                    e.put("y", it.year).put("f", it.firstYear)
                    it.title?.let { t -> e.put("t", t) }
                    it.posterUrl?.let { p -> e.put("p", p) }
                    it.synopsis?.let { d -> e.put("d", d) }
                    it.runtime?.let { r -> e.put("r", r) }
                }
                o.put(k, e)
            }
            // Written aside and moved into place, so the file is never left half-written.
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(context.filesDir, FILE))) tmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Could not save $FILE: ${e.message}")
        }
    }

    private fun download(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "LiquidTV/1.0")
            }
            when (conn.responseCode) {
                200 -> conn.inputStream.use { it.readAtMost()?.toString(Charsets.UTF_8) }
                404 -> "{}" // not on TVMaze: remembered as "nothing newer"
                else -> null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
