package com.liquidtv.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ArtworkLoader(context: Context) {
    private val appContext = context.applicationContext
    private val cacheDir = File(context.cacheDir, "posters_v2").apply { mkdirs() }
    private val memoryCache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun trimForBackground() {
        memoryCache.trimToSize(1024 * 1024)
    }

    /** Memory is getting low while the launcher is in front: halve the poster cache. */
    fun trimToHalf() {
        memoryCache.trimToSize(memoryCache.size() / 2)
    }

    suspend fun loadArtwork(item: MediaItem, widthPx: Int = 360, heightPx: Int = 220): Bitmap? =
        withContext(Dispatchers.IO) {
            // Version key includes year/season/posterUrl so updating a show to a newer season or sequel replaces stale posters.
            val ver = "m2_${item.year}_${item.runtimeOrSeasons}_${item.posterUrl.orEmpty()}".hashCode().toUInt().toString(16)
            val cacheKey = "${item.id}_${ver}_${widthPx}x${heightPx}"
            memoryCache.get(cacheKey)?.let { return@withContext it }

            val diskFile = File(cacheDir, "${item.id}_$ver.jpg")
            if (diskFile.exists() && diskFile.length() > 1024) {
                decodeSampledFile(diskFile.absolutePath, widthPx, heightPx)?.let { bmp ->
                    memoryCache.put(cacheKey, bmp)
                    return@withContext bmp
                }
            }

            val urlStr = item.posterUrl?.takeIf { it.isNotBlank() } ?: fetchArtworkUrl(item) ?: return@withContext null
            val bytes = downloadBytes(urlStr) ?: return@withContext null
            try {
                // Clean up older cached posters for this id (without touching _bg backdrop files).
                cacheDir.listFiles()?.forEach { f ->
                    if (isOldPosterOf(item.id, f.name) && f.name != diskFile.name) {
                        f.delete()
                    }
                }
                diskFile.writeBytes(bytes)
            } catch (_: Exception) {
            }

            decodeSampled(bytes, widthPx, heightPx)?.also { bmp ->
                memoryCache.put(cacheKey, bmp)
            }
        }

    /**
     * Wide (16:9) art for the hero: a show's TVMaze background, else the trailer's full-HD frame.
     * Null when neither exists (the hero then shows the poster). A miss is remembered for a week.
     */
    suspend fun loadBackdrop(item: MediaItem, widthPx: Int, heightPx: Int, savedOnly: Boolean = false): Bitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "bg_${item.id}_${widthPx}x$heightPx"
        memoryCache.get(cacheKey)?.let { return@withContext it }
        // The year is in the name: a movie updated to its sequel must not reuse the first film's frame.
        // bg3 for the JustWatch titles: bg2 could be another show of the same name.
        val tag = if (item.id.startsWith(JUSTWATCH_ID)) "bg3" else "bg2"
        val diskFile = File(cacheDir, "${item.id}_${item.year}_$tag.jpg")
        val missFile = File(cacheDir, "${item.id}_${item.year}_$tag.miss")
        if (diskFile.exists() && diskFile.length() > 1024) {
            decodeSampledFile(diskFile.absolutePath, widthPx, heightPx)?.let { memoryCache.put(cacheKey, it); return@withContext it }
        }
        if (savedOnly) return@withContext null
        if (missFile.exists() && System.currentTimeMillis() - missFile.lastModified() < 3L * 24 * 3600_000L) return@withContext null
        // "answered" = every source gave a real answer (an image or an HTTP error), so the miss can be
        // remembered. A source that could not be reached (no Wi-Fi yet, timeout) means try again next time.
        var answered = true
        val candidates = listOfNotNull(
            if (!item.isMovie) tvMazeBackgroundUrl(item).also { if (it == null) answered = false }?.takeIf { it.isNotBlank() } else null,
            item.trailerVideoId?.takeIf { it.isNotBlank() }?.let { "https://i.ytimg.com/vi/$it/maxresdefault.jpg" }
        )
        for (url in candidates) {
            val (status, bytes) = downloadWithStatus(url)
            if (status < 0) answered = false
            if (bytes == null) continue
            val bmp = decodeSampled(bytes, widthPx, heightPx) ?: continue
            if (bmp.width < bmp.height * 1.4f) continue // not wide art
            try { diskFile.writeBytes(bytes) } catch (_: Exception) { }
            memoryCache.put(cacheKey, bmp)
            android.util.Log.i("LiquidTV_Art", "Backdrop for ${item.title}: ${bmp.width}x${bmp.height}")
            return@withContext bmp
        }
        android.util.Log.i("LiquidTV_Art", "No backdrop for ${item.title} (lookup answered=$answered)")
        // Remembered only when the lookup really answered: a slow or dropped connection tries again next time.
        if (answered) try { missFile.writeText(""); missFile.setLastModified(System.currentTimeMillis()) } catch (_: Exception) { }
        null
    }

    private val cardArtTurn = Semaphore(1)

    /**
     * Wide art for a small card, so a tall poster isn't cut through the faces. A saved picture shows
     * at once; new ones are fetched one at a time, and not at all on a metered connection.
     */
    suspend fun loadCardBackdrop(item: MediaItem, widthPx: Int, heightPx: Int): Bitmap? {
        loadBackdrop(item, widthPx, heightPx, savedOnly = true)?.let { return it }
        if (DataSaver.isMetered(appContext)) return null
        delay(700) // cards that only scroll past never start a download
        return cardArtTurn.withPermit { loadBackdrop(item, widthPx, heightPx) }
    }

    /** The full story and main cast for the Details sheet; blank parts when nothing reliable was found. */
    data class Story(val text: String, val cast: String)

    private val stories = LruCache<String, Story>(24)

    suspend fun loadStory(item: MediaItem): Story = withContext(Dispatchers.IO) {
        val key = "${item.id}_${item.year}"
        stories.get(key)?.let { return@withContext it }
        val story = try { if (item.isMovie) movieStory(item) else showStory(item) } catch (_: Exception) { null }
        story?.also { stories.put(key, it) } ?: Story("", "")
    }

    private fun showStory(item: MediaItem): Story? {
        val show = tvMazeShow(item) ?: return null
        val cast = downloadText("https://api.tvmaze.com/shows/${show.optInt("id")}/cast")?.let { JSONArray(it) }
        val names = if (cast == null) emptyList() else (0 until cast.length()).mapNotNull {
            cast.optJSONObject(it)?.optJSONObject("person")?.optString("name")?.takeIf { n -> n.isNotBlank() }
        }
        return Story(plainText(show.optString("summary").takeIf { it != "null" }.orEmpty()), names.distinct().take(6).joinToString(", "))
    }

    /** Films: Wikipedia's summary, only when its page is a film of our year (names repeat a lot). */
    private fun movieStory(item: MediaItem): Story? {
        val base = item.artworkTerm.trim().replace(' ', '_')
        for (slug in listOf("${base}_(${item.year}_film)", "${base}_(film)", base)) {
            val enc = URLEncoder.encode(slug, "UTF-8")
            val o = JSONObject(downloadText("https://en.wikipedia.org/api/rest_v1/page/summary/$enc") ?: continue)
            val about = o.optString("description")
            if ("film" !in about.lowercase() || item.year.toString() !in about) continue
            return Story("", starringFrom(o.optString("extract")))
        }
        return null
    }

    /** The show's background image URL; "" when TVMaze answered without one; null when it could not be reached. */
    private fun tvMazeBackgroundUrl(item: MediaItem): String? = try {
        val show = tvMazeShow(item)
        val id = show?.optInt("id", 0) ?: 0
        if (id <= 0) null else {
            val imagesText = downloadText("https://api.tvmaze.com/shows/$id/images")
            val images = JSONArray(imagesText ?: throw java.io.IOException("TVMaze not reachable"))
            (0 until images.length()).map { images.getJSONObject(it) }
                .firstOrNull { it.optString("type") == "background" }
                ?.optJSONObject("resolutions")?.let { r ->
                    r.optJSONObject("medium")?.optString("url")?.takeIf { it.isNotBlank() }
                        ?: r.optJSONObject("original")?.optString("url")
                } ?: ""
        }
    } catch (_: Exception) {
        null
    }

    /**
     * The TVMaze show this item really is. A search by name alone took the best-known show of
     * that name: the 2001 BBC "Messiah" got the 2020 Netflix one's picture. A TVMaze title uses
     * its own id; otherwise the first match that had started by the item's year is taken (an item's
     * year can be its latest season's), and none rather than a show from later years.
     */
    private fun tvMazeShow(item: MediaItem): JSONObject? = try {
        val tvId = item.id.removePrefix("live_tv_").toIntOrNull()?.takeIf { item.id.startsWith("live_tv_") }
        if (tvId != null) {
            downloadText("https://api.tvmaze.com/shows/$tvId")?.let { JSONObject(it) }
        } else {
            val encoded = URLEncoder.encode(item.artworkTerm, "UTF-8")
            val arr = downloadText("https://api.tvmaze.com/search/shows?q=$encoded")?.let { JSONArray(it) }
            pickTvMazeMatch(arr, item.year, item.artworkTerm)
        }
    } catch (_: Exception) {
        null
    }

    private fun fetchArtworkUrl(item: MediaItem): String? {
        val encoded = URLEncoder.encode(item.artworkTerm, "UTF-8")
        // Use TVMaze for shows, iTunes Search for movies (no API key required)
        if (!item.isMovie) {
            try {
                val obj = tvMazeShow(item)
                if (obj != null) {
                    val img = obj.optJSONObject("image")
                    val url = img?.optString("medium")?.takeIf { it.isNotBlank() }
                        ?: img?.optString("original")?.takeIf { it.isNotBlank() }
                    if (url != null) return url
                }
            } catch (_: Exception) {
            }
        }

        for (country in listOf("IN", "US")) {
            try {
                val entity = if (item.isMovie) "movie" else "tvSeason"
                val json = downloadText(
                    "https://itunes.apple.com/search?term=$encoded&country=$country&entity=$entity&limit=3"
                )
                if (json != null) {
                    val results: JSONArray = JSONObject(json).optJSONArray("results") ?: continue
                    for (i in 0 until results.length()) {
                        val obj = results.getJSONObject(i)
                        val art = obj.optString("artworkUrl100")
                        if (art.isNotBlank()) {
                            return art.replace("100x100bb", "480x480bb")
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        // Prefer native 16:9 trailer frame when item has a known YouTube trailer and iTunes/TVMaze missed
        item.trailerVideoId?.takeIf { it.isNotBlank() }?.let { vid ->
            return "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
        }

        // Wikipedia REST summary poster fallback for remaining movies & shows
        val wikiSlugBase = item.artworkTerm.trim().replace(" ", "_")
        val wikiSlugs = if (item.isMovie) {
            listOf("${wikiSlugBase}_(film)", wikiSlugBase)
        } else {
            listOf("${wikiSlugBase}_(TV_series)", wikiSlugBase)
        }
        for (slug in wikiSlugs) {
            try {
                val encSlug = URLEncoder.encode(slug, "UTF-8").replace("+", "_")
                val json = downloadText("https://en.wikipedia.org/api/rest_v1/page/summary/$encSlug") ?: continue
                val obj = JSONObject(json)
                val thumb = obj.optJSONObject("thumbnail")?.optString("source")
                    ?: obj.optJSONObject("originalimage")?.optString("source")
                if (!thumb.isNullOrBlank()) return thumb
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun downloadText(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LiquidTV/1.0 (https://liquidtv.local)")
            }
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** HTTP status (-1 when the server could not be reached) and the body when it was 200. */
    private fun downloadWithStatus(urlStr: String): Pair<Int, ByteArray?> {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "LiquidTV/1.0 (https://liquidtv.local)")
            }
            val code = conn.responseCode
            code to (if (code == 200) conn.inputStream.use { it.readBytes() } else null)
        } catch (_: Exception) {
            -1 to null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBytes(urlStr: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LiquidTV/1.0 (https://liquidtv.local)")
            }
            if (conn.responseCode == 200) {
                conn.inputStream.use { it.readBytes() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * inSampleSize only halves, so a 1920x1080 backdrop asked for at 640x360 came out 960x540
     * (2.25x the pixels). Scales such an image down to just cover [reqW]x[reqH] (the views crop to
     * fill); images already close to that size are kept as they are.
     */
    private fun fitToCover(bmp: Bitmap, reqW: Int, reqH: Int): Bitmap {
        if (reqW <= 0 || reqH <= 0 || bmp.width <= 0 || bmp.height <= 0) return bmp
        val scale = maxOf(reqW.toFloat() / bmp.width, reqH.toFloat() / bmp.height)
        if (scale >= 0.8f) return bmp
        val w = (bmp.width * scale).toInt().coerceAtLeast(1)
        val h = (bmp.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun decodeSampledFile(path: String, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            var inSample = 1
            while (opts.outHeight / (inSample * 2) >= reqH && opts.outWidth / (inSample * 2) >= reqW) {
                inSample *= 2
            }
            val finalOpts = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(path, finalOpts)?.let { fitToCover(it, reqW, reqH) }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampled(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var inSample = 1
            while (opts.outHeight / (inSample * 2) >= reqH && opts.outWidth / (inSample * 2) >= reqW) {
                inSample *= 2
            }
            val finalOpts = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, finalOpts)?.let { fitToCover(it, reqW, reqH) }
        } catch (_: Exception) {
            null
        }
    }

    /** The show in a TVMaze search answer ([{score, show}]) that fits [year]; see [chooseTvMazeMatch]. */
    private fun pickTvMazeMatch(arr: JSONArray?, year: Int, name: String): JSONObject? {
        if (arr == null) return null
        val shows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("show") }
        val idx = chooseTvMazeMatch(
            shows.map { it.optString("premiered").take(4).toIntOrNull() }, year,
            shows.map { it.optString("name").equals(name.trim(), ignoreCase = true) }
        ) ?: return null
        return shows[idx]
    }

    companion object {
        /** Ids of titles from JustWatch, whose year is the show's own first year. */
        const val JUSTWATCH_ID = "live_jw_"

        /** TVMaze summaries are HTML. */
        fun plainText(html: String): String = html
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ").trim()

        /** The names in "... stars A, B and C ..." of a film's summary, or "". */
        fun starringFrom(extract: String): String {
            val m = Regex("""\b(?:starring|stars)\s+([^.;]+)""").find(extract) ?: return ""
            // Only the leading run of names: stop where the sentence goes on ("in lead roles", "as a...").
            val names = m.groupValues[1].replace(Regex("""^(?:an ensemble cast (?:of|including|that includes)\s+)"""), "")
                .split(Regex("""\s+(?:in|as|with|alongside|who|while|along)\s+""")).first()
                .split(Regex(""",\s*(?:and\s+)?|\s+and\s+""")).map { it.trim() }
                .takeWhile { it.isNotEmpty() && it.first().isUpperCase() && it.split(' ').size <= 4 }
            return names.take(6).joinToString(", ")
        }

        /** [text] cut at a sentence end so it fits the Details sheet without scrolling. */
        fun fitStory(text: String, max: Int = 620): String {
            if (text.length <= max) return text
            val cut = text.take(max)
            val end = cut.lastIndexOf(". ")
            return if (end > max / 2) cut.take(end + 1) else cut.substringBeforeLast(' ') + "…"
        }

        /**
         * Index of the first search result that had premiered by [year] + 1 (a show listed by its
         * latest season still matches), or null: a show that started years later is another show.
         * A result with no premiere date counts only if nothing dated fits.
         */
        fun chooseTvMazeMatch(premieredYears: List<Int?>, year: Int, sameName: List<Boolean> = emptyList()): Int? {
            // Two shows with this very name ("Akka": Japan 2014, India 2026): the one from our year.
            premieredYears.forEachIndexed { i, y -> if (y == year && sameName.getOrNull(i) == true) return i }
            premieredYears.forEachIndexed { i, y -> if (y != null && y <= year + 1) return i }
            return premieredYears.indexOfFirst { it == null }.takeIf { it >= 0 }
        }

        /** An older cached poster of [id] ("<id>_<version>.jpg"), not a backdrop and not another id's poster. */
        fun isOldPosterOf(id: String, fileName: String): Boolean {
            if (!fileName.startsWith("${id}_") || !fileName.endsWith(".jpg") || fileName.endsWith("_bg.jpg")) return false
            val ver = fileName.substring(id.length + 1, fileName.length - 4)
            return ver.isNotEmpty() && ver.all { it in '0'..'9' || it in 'a'..'f' }
        }
    }
}
