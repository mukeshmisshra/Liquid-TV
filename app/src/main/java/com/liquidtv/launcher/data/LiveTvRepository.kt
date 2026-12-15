package com.liquidtv.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** One free live channel from the iptv-org playlists (https://github.com/iptv-org/iptv). */
data class LiveChannel(
    val name: String,
    val logoUrl: String,
    val group: String,
    val streamUrl: String,
    val isHindi: Boolean,
    /** e.g. "720p", or "" when the playlist doesn't say. */
    val quality: String,
    /** The playlist marks it "[Not 24/7]": it may be off air at times. */
    val notAlwaysOn: Boolean,
    /** From the worldwide sports list, not an Indian channel: shown under Sports only. */
    val worldSports: Boolean = false
)

/**
 * The Live TV tab's filters. Sports shows sports channels from every country; All India every
 * Indian channel; the rest Hindi channels only.
 */
enum class LiveFilter(val label: String) {
    HINDI("Hindi"),
    NEWS("News"),
    SPORTS("Sports"),
    ENTERTAINMENT("Entertainment"),
    MOVIES("Movies"),
    MUSIC("Music"),
    DEVOTIONAL("Devotional"),
    MORE("Kids & More"),
    ALL_INDIA("All India");

    fun matches(c: LiveChannel): Boolean {
        val g = c.group.lowercase()
        if (this == SPORTS) return "sports" in g
        if (c.worldSports) return false
        if (this == ALL_INDIA) return true
        if (!c.isHindi) return false
        return when (this) {
            HINDI -> true
            NEWS -> "news" in g || "business" in g
            SPORTS -> "sports" in g
            ENTERTAINMENT -> "entertainment" in g || "general" in g || "comedy" in g
            MOVIES -> "movies" in g
            MUSIC -> "music" in g
            DEVOTIONAL -> "religious" in g || "culture" in g
            MORE -> listOf("kids", "animation", "education", "documentary", "lifestyle", "travel").any { it in g }
            ALL_INDIA -> true
        }
    }
}

/**
 * Loads India + Hindi channel lists from iptv-org, keeps a copy on disk (refreshed once a day,
 * used as-is when offline), and loads small channel logos.
 */
object LiveTvRepository {
    private const val TAG = "LiquidTV_Live"
    private const val INDIA_URL = "https://iptv-org.github.io/iptv/countries/in.m3u"
    private const val HINDI_URL = "https://iptv-org.github.io/iptv/languages/hin.m3u"
    private const val SPORTS_URL = "https://iptv-org.github.io/iptv/categories/sports.m3u"
    private const val REFRESH_MS = 24 * 60 * 60 * 1000L

    @Volatile var channels: List<LiveChannel> = emptyList()
        private set

    private val logoCache = object : LruCache<String, Bitmap>(3 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** Loads the channel list (disk first, network when stale). Never throws; empty when nothing is available. */
    suspend fun load(context: Context, forceRefresh: Boolean = false): List<LiveChannel> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "livetv").apply { mkdirs() }
        val indiaFile = File(dir, "in.m3u")
        val hindiFile = File(dir, "hin.m3u")
        val sportsFile = File(dir, "sports.m3u")
        val stale = forceRefresh || !indiaFile.exists() || !hindiFile.exists() || !sportsFile.exists() ||
            System.currentTimeMillis() - indiaFile.lastModified() > REFRESH_MS
        if (stale) coroutineScope {
            val a = async { download(INDIA_URL)?.let { indiaFile.writeText(it) } }
            val b = async { download(HINDI_URL)?.let { hindiFile.writeText(it) } }
            val c = async { download(SPORTS_URL)?.let { sportsFile.writeText(it) } }
            a.await(); b.await(); c.await()
        }
        val india = indiaFile.takeIf { it.exists() }?.readText()?.let { parse(it) }.orEmpty()
        val hindi = hindiFile.takeIf { it.exists() }?.readText()?.let { parse(it) }.orEmpty()
        val sports = sportsFile.takeIf { it.exists() }?.readText()?.let { parse(it) }.orEmpty()
        val hindiUrls = hindi.map { it.streamUrl }.toHashSet()
        val indiaUrls = india.map { it.streamUrl }.toHashSet()
        val knownUrls = indiaUrls + hindiUrls
        // India's list, with Hindi ones flagged, plus Hindi channels from elsewhere, then the
        // world's sports channels (Indian ones first, as they come first in the list).
        val merged = india.map { it.copy(isHindi = it.streamUrl in hindiUrls) } +
            hindi.filter { it.streamUrl !in indiaUrls }.map { it.copy(isHindi = true) } +
            sports.filter { it.streamUrl !in knownUrls }.map { it.copy(worldSports = true, group = "Sports;" + it.group) }
        Log.i(TAG, "Loaded ${merged.size} channels (${merged.count { it.isHindi }} Hindi, ${merged.count { it.worldSports }} world sports), refreshed=$stale")
        channels = merged
        merged
    }

    /**
     * Finds a channel in a spoken command, e.g. "aaj tak lagao" or "आज तक चलाओ" → Aaj Tak.
     * Needs a play word ("lagao", "chalao", "play"…) or the word "channel", so ordinary questions
     * don't start a channel. Prefers Hindi and higher quality when several streams share a name.
     */
    fun findInCommand(spoken: String): LiveChannel? {
        var q = " " + spoken.lowercase() + " "
        for ((hi, en) in DEVANAGARI_WORDS) q = q.replace(hi, " $en ")
        q = " " + normalize(q) + " "
        if (PLAY_WORDS.none { q.contains(" $it ") } && !q.contains(" channel ")) return null
        for (w in PLAY_WORDS + FILLER_WORDS) q = q.replace(" $w ", " ")
        val wanted = q.replace(Regex("\\s+"), " ").trim()
        if (wanted.length < 2) return null
        val list = channels
        // Filler words ("tv", "live"…) are taken out of the command, so take them out of channel
        // names too: "India TV lagao" → "india", and India TV's key is also "india".
        fun key(c: LiveChannel): String {
            val n = normalize(c.name).removeSuffix(" hd").removeSuffix(" sd").trim()
            val core = (" $n ").let { var t = it; for (w in FILLER_WORDS) t = t.replace(" $w ", " "); t }.trim()
            return core.ifBlank { n }
        }
        val exact = list.filter { key(it) == wanted || normalize(it.name) == wanted }
        val pool = exact.ifEmpty {
            // "aaj tak news hd" still finds Aaj Tak, but only when every other word is a generic
            // one, so "rang de basanti play karo" doesn't start the channel called Rang.
            val inside = list.filter {
                val k = key(it)
                k.length >= 4 && " $wanted ".contains(" $k ") &&
                    " $wanted ".replace(" $k ", " ").trim().split(' ').filter { w -> w.isNotBlank() }.all { w -> w in GENERIC_WORDS }
            }
            val longest = inside.maxOfOrNull { key(it).length } ?: return null
            inside.filter { key(it).length == longest }
        }
        return pool.sortedWith(compareByDescending<LiveChannel> { it.isHindi }.thenByDescending { qualityRank(it.quality) }).firstOrNull()
    }

    /** True when the command asks for the Live TV tab itself ("live channels", "free channels"). */
    fun isOpenLiveTabCommand(spoken: String): Boolean {
        val q = spoken.lowercase()
        return listOf("live channel", "free channel", "iptv", "news channels", "live tv tab", "live tv section", "लाइव चैनल").any { it in q }
    }

    private val PLAY_WORDS = listOf(
        "lagao", "laga", "lagado", "chalao", "chala", "chalado", "dikhao", "dikha", "play", "start", "open",
        "kholo", "khol", "on", "karo", "kar", "do", "dijiye", "please", "lga", "lgao"
    )
    private val GENERIC_WORDS = setOf("news", "hindi", "hd", "live", "india", "bharat", "ka", "ki", "ke", "wala", "wali", "abhi", "now")
    private val FILLER_WORDS = listOf("channel", "tv", "live", "par", "pe", "wala", "wali", "ko", "zara", "jara", "the")
    private val DEVANAGARI_WORDS = listOf(
        "आज तक" to "aaj tak", "एबीपी" to "abp", "ज़ी" to "zee", "जी" to "zee", "इंडिया टीवी" to "india tv",
        "एनडीटीवी" to "ndtv", "रिपब्लिक" to "republic", "डीडी" to "dd", "न्यूज़" to "news", "न्यूज" to "news",
        "संस्कार" to "sanskar", "आस्था" to "aastha", "भारत" to "bharat", "चैनल" to "channel",
        "लगाओ" to "lagao", "लगा दो" to "lagao", "चलाओ" to "chalao", "चला दो" to "chalao", "दिखाओ" to "dikhao", "खोलो" to "kholo"
    )

    suspend fun loadLogo(url: String, maxW: Int, maxH: Int, context: Context): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        logoCache.get(url)?.let { return@withContext it }
        val file = File(File(context.cacheDir, "live_logos").apply { mkdirs() }, url.hashCode().toUInt().toString(16) + ".img")
        val bytes = if (file.exists() && file.length() > 64) file.readBytes()
        else downloadBytes(url)?.also { try { file.writeBytes(it) } catch (_: Exception) { } }
        bytes ?: return@withContext null
        decode(bytes, maxW, maxH)?.also { logoCache.put(url, it) }
    }

    fun trimMemory() = logoCache.evictAll()

    /** Streams found dead this session (the Live TV grid marks them "Offline"). */
    val deadUrls: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /**
     * The channel itself, else another stream of the same channel (e.g. its HD feed), whichever
     * answers first; null when every stream is gone. Only a missing page or no connection counts
     * as dead: a "forbidden" answer can still play in VLC, so those are tried anyway.
     */
    suspend fun firstWorkingStream(ch: LiveChannel): LiveChannel? = withContext(Dispatchers.IO) {
        val key = sameChannelKey(ch.name)
        val others = channels.filter { it !== ch && it.streamUrl != ch.streamUrl && sameChannelKey(it.name) == key }
            .sortedByDescending { qualityRank(it.quality) }
        for (c in listOf(ch) + others) {
            if (c.streamUrl in deadUrls) continue
            if (isReachable(c.streamUrl)) return@withContext c
            deadUrls.add(c.streamUrl)
            Log.i(TAG, "Offline: ${c.name} ${c.streamUrl}")
        }
        null
    }

    private fun sameChannelKey(name: String) = normalize(name).removeSuffix(" hd").removeSuffix(" sd").trim()

    private fun isReachable(url: String): Boolean {
        // The launcher doesn't allow plain-http traffic (usesCleartextTraffic=false), so an http
        // stream can't be fetched here; VLC can still play it. Check that its server answers.
        if (url.startsWith("http://", ignoreCase = true)) return serverAnswers(url)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "VLC/3.0 LibVLC/3.0")
            }
            conn.responseCode !in DEAD_CODES
        } catch (e: Exception) {
            // Only "no such server" or "nothing answers" means dead. Other errors (a certificate
            // or protocol problem) may still play in VLC, which has its own network code.
            !isNoServer(e)
        } finally {
            conn?.disconnect()
        }
    }

    /** True when something accepts a connection on the URL's host and port. */
    private fun serverAnswers(url: String): Boolean = try {
        val u = URL(url)
        val port = if (u.port > 0) u.port else u.defaultPort
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(u.host, port), PROBE_TIMEOUT_MS) }
        true
    } catch (e: Exception) {
        !isNoServer(e)
    }

    private fun isNoServer(e: Exception) =
        e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketTimeoutException

    private const val PROBE_TIMEOUT_MS = 4000

    private val DEAD_CODES = setOf(404, 410, 500, 502, 503)

    internal fun parse(m3u: String): List<LiveChannel> {
        val out = ArrayList<LiveChannel>()
        var pending: String? = null
        for (raw in m3u.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF") -> pending = line
                line.isEmpty() || line.startsWith("#") -> Unit
                pending != null -> {
                    channelFrom(pending, line)?.let { out.add(it) }
                    pending = null
                }
            }
        }
        return out
    }

    private fun channelFrom(info: String, url: String): LiveChannel? {
        if (!url.startsWith("http")) return null
        val title = info.substringAfterLast("\",", "").ifBlank { info.substringAfterLast(",") }.trim()
        if (title.contains("[Geo-blocked]", ignoreCase = true)) return null
        val quality = Regex("""\((\d{3,4}p)\)""").find(title)?.groupValues?.get(1).orEmpty()
        val name = title.replace(Regex("""\(\d{3,4}p\)"""), "")
            .replace(Regex("""\[[^\]]*\]"""), "")
            .replace(Regex("\\s+"), " ").trim()
        if (name.isBlank()) return null
        fun attr(key: String) = Regex("""$key="([^"]*)"""").find(info)?.groupValues?.get(1).orEmpty()
        return LiveChannel(
            name = name,
            logoUrl = attr("tvg-logo"),
            group = attr("group-title").ifBlank { "Undefined" },
            streamUrl = url,
            isHindi = false,
            quality = quality,
            notAlwaysOn = title.contains("Not 24/7", ignoreCase = true)
        )
    }

    private fun normalize(s: String) = s.lowercase().replace(Regex("[^a-z0-9\\u0900-\\u097F ]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun qualityRank(q: String) = q.removeSuffix("p").toIntOrNull() ?: 0

    private fun download(url: String): String? = downloadBytes(url, timeoutMs = 15000)?.toString(Charsets.UTF_8)
        ?.takeIf { it.startsWith("#EXTM3U") }
        .also { if (it == null) Log.w(TAG, "Could not download $url") }

    private fun downloadBytes(url: String, timeoutMs: Int = 6000): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "LiquidTV/1.1 (Android TV launcher)")
            }
            if (conn.responseCode == 200) conn.inputStream.use { it.readBytes() } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decode(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) sample *= 2
        // ARGB so transparent logos stay transparent on the glass cards.
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (_: Exception) {
        null
    }
}
