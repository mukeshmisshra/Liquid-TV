package com.liquidtv.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
    val worldSports: Boolean = false,
    /** From the worldwide documentary / education lists, not an Indian channel: shown under Knowledge only. */
    val worldKnowledge: Boolean = false,
    /** From the worldwide business list, an English channel from abroad (Bloomberg, CNBC World): shown under Business. */
    val worldBusiness: Boolean = false,
    /** Country code from the playlist's tvg-id ("us" for "History.us@East"), or "". */
    val country: String = "",
    /** The channel without its feed, from tvg-id ("BloombergTV.us" for "BloombergTV.us@Asia"), or "". */
    val channelId: String = ""
)

/** Which channels the Live TV filters look at; chosen with its own button beside the filters. */
enum class LiveScope(val label: String) {
    HINDI("Hindi"),
    INDIA("All India"),
    WORLD("India + World");

    fun next(): LiveScope = values()[(ordinal + 1) % values().size]

    fun includes(c: LiveChannel): Boolean {
        val world = c.worldSports || c.worldKnowledge || c.worldBusiness
        return when (this) {
            HINDI -> c.isHindi && !world
            INDIA -> !world
            WORLD -> true
        }
    }
}

/**
 * The Live TV tab's filters, by type only. The language / country choice is [LiveScope], so every
 * filter follows the same rule (Sports used to show the world's channels while News showed Hindi
 * ones only).
 */
enum class LiveFilter(val label: String) {
    /** The owner's own list ([MyChannels]), filled apart from the playlists' groups. */
    MINE("★ My Channels"),
    ALL("All"),
    NEWS("News"),
    BUSINESS("Business"),
    SPORTS("Sports"),
    ENTERTAINMENT("Entertainment"),
    MOVIES("Movies"),
    MUSIC("Music"),
    DEVOTIONAL("Devotional"),
    KNOWLEDGE("Knowledge"),
    MORE("Kids & More");

    fun matches(c: LiveChannel, scope: LiveScope): Boolean {
        if (!scope.includes(c)) return false
        val g = c.group.lowercase()
        return when (this) {
            MINE -> false
            ALL -> true
            NEWS -> "news" in g || "business" in g
            // Business news only, following the scope button like every filter: Hindi (CNBC
            // Awaaz, Zee Business, CNBC Bajar), All India (+ CNBC TV18, NDTV Profit, BT TV), India +
            // World (+ English ones from abroad: Bloomberg, CNBC World, Fox Business…).
            BUSINESS -> "business" in g && !c.worldSports && !c.worldKnowledge
            SPORTS -> "sports" in g
            ENTERTAINMENT -> "entertainment" in g || "general" in g || "comedy" in g
            MOVIES -> "movies" in g
            MUSIC -> "music" in g
            DEVOTIONAL -> "religious" in g || "culture" in g
            KNOWLEDGE -> isKnowledgeGroup(g)
            MORE -> listOf("kids", "animation", "lifestyle").any { it in g }
        }
    }

    companion object {
        /** Discovery, Nat Geo, History, Animal Planet style channels: documentary, education, science, travel. */
        fun isKnowledgeGroup(g: String) = listOf("documentary", "education", "science", "travel").any { it in g }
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
    private const val DOCUMENTARY_URL = "https://iptv-org.github.io/iptv/categories/documentary.m3u"
    private const val EDUCATION_URL = "https://iptv-org.github.io/iptv/categories/education.m3u"
    private const val BUSINESS_URL = "https://iptv-org.github.io/iptv/categories/business.m3u"
    /** Knowledge channels from these countries come first: they are mostly in English. */
    private val ENGLISH_COUNTRIES = listOf("in", "us", "uk", "au", "ca", "sg", "ie", "nz")
    /** Feeds of English-country brands in another language ("Animal Planet Latin America"). */
    private val OTHER_LANGUAGE_FEEDS = listOf("latin", "brazil", "brasil", "spain", "españa", "mexico", "argentina", "france", "deutsch", "turk", "arab", "polska", "poland", "russia", "portugal", "italia")
    /** The well-known knowledge brands come first within those. */
    private val KNOWLEDGE_BRANDS = listOf("discovery", "national geographic", "nat geo", "animal planet", "history", "bbc earth", "science", "nasa", "smithsonian")
    private const val REFRESH_MS = 24 * 60 * 60 * 1000L

    @Volatile var channels: List<LiveChannel> = emptyList()
        private set

    /** Logos are kept at the size they are shown (~50 KB each), so this holds about eight rows of them. */
    private val logoCache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** Loads the channel list (disk first, network when stale). Never throws; empty when nothing is available. */
    suspend fun load(context: Context, forceRefresh: Boolean = false): List<LiveChannel> = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "livetv").apply { mkdirs() }
        val indiaFile = File(dir, "in.m3u")
        val hindiFile = File(dir, "hin.m3u")
        val sportsFile = File(dir, "sports.m3u")
        val docFile = File(dir, "documentary.m3u")
        val eduFile = File(dir, "education.m3u")
        val bizFile = File(dir, "business.m3u")
        val stale = forceRefresh || !indiaFile.exists() || !hindiFile.exists() || !sportsFile.exists() ||
            !docFile.exists() || !eduFile.exists() || !bizFile.exists() ||
            System.currentTimeMillis() - indiaFile.lastModified() > REFRESH_MS
        if (stale) coroutineScope {
            val a = async { refreshFile(INDIA_URL, indiaFile) }
            val b = async { refreshFile(HINDI_URL, hindiFile) }
            val c = async { refreshFile(SPORTS_URL, sportsFile) }
            val d = async { refreshFile(DOCUMENTARY_URL, docFile) }
            val e = async { refreshFile(EDUCATION_URL, eduFile) }
            val f = async { refreshFile(BUSINESS_URL, bizFile) }
            a.await(); b.await(); c.await(); d.await(); e.await(); f.await()
        }
        // Nothing new came in: the list that is loaded is the same one, no need to read it all again.
        if (!stale && channels.isNotEmpty()) return@withContext channels
        readAll(dir, stale)
    }

    /**
     * The list saved on the TV, without waiting for the network (an old list shows at once; the
     * daily refresh replaces it). Empty when nothing was saved yet.
     */
    suspend fun loadCached(context: Context): List<LiveChannel> = withContext(Dispatchers.IO) {
        if (channels.isNotEmpty()) return@withContext channels
        val dir = File(context.filesDir, "livetv")
        if (!File(dir, "in.m3u").exists()) emptyList() else readAll(dir, stale = false)
    }

    private fun readAll(dir: File, stale: Boolean): List<LiveChannel> {
        val started = System.currentTimeMillis()
        val indiaFile = File(dir, "in.m3u")
        val hindiFile = File(dir, "hin.m3u")
        val sportsFile = File(dir, "sports.m3u")
        val docFile = File(dir, "documentary.m3u")
        val eduFile = File(dir, "education.m3u")
        val bizFile = File(dir, "business.m3u")
        val india = readList(indiaFile)
        val hindi = readList(hindiFile)
        val sports = readList(sportsFile)
        val knowledge = (readList(docFile) + readList(eduFile)).distinctBy { it.streamUrl }
        val hindiUrls = hindi.map { it.streamUrl }.toHashSet()
        val indiaUrls = india.map { it.streamUrl }.toHashSet()
        val knownUrls = indiaUrls + hindiUrls
        // India's list, with Hindi ones flagged, plus Hindi channels from elsewhere, then the
        // world's sports channels (Indian ones first, as they come first in the list).
        val merged = india.map { it.copy(isHindi = it.streamUrl in hindiUrls) } +
            hindi.filter { it.streamUrl !in indiaUrls }.map { it.copy(isHindi = true) } +
            sports.filter { it.streamUrl !in knownUrls }.map { it.copy(worldSports = true, group = "Sports;" + it.group) }
        val mergedUrls = merged.map { it.streamUrl }.toHashSet()
        // The world's documentary and education channels, English-speaking countries and the
        // well-known brands (Discovery, Nat Geo, History, Animal Planet) first.
        val worldKnowledge = knowledge.filter { it.streamUrl !in mergedUrls }
            .map { it.copy(worldKnowledge = true) }
            .sortedWith(compareBy<LiveChannel>(
                { ch ->
                    val i = ENGLISH_COUNTRIES.indexOf(ch.country)
                    if (i < 0 || OTHER_LANGUAGE_FEEDS.any { it in ch.name.lowercase() }) ENGLISH_COUNTRIES.size else i
                },
                { ch -> if (KNOWLEDGE_BRANDS.any { it in ch.name.lowercase() }) 0 else 1 }
            ))
        // The world's business channels in English (English-speaking countries, no other-language
        // feeds); India's own business channels are already in the India list.
        val knownSoFar = mergedUrls + worldKnowledge.map { it.streamUrl }
        val worldBusiness = readList(bizFile)
            .filter { it.streamUrl !in knownSoFar && it.country in ENGLISH_COUNTRIES && it.country != "in" }
            .filter { ch -> OTHER_LANGUAGE_FEEDS.none { it in ch.name.lowercase() } }
            .let { oneFeedPerChannel(it) }
            .map { it.copy(worldBusiness = true, group = if ("business" in it.group.lowercase()) it.group else "Business;" + it.group) }
        val all = merged + worldKnowledge + worldBusiness
        Log.i(TAG, "Loaded ${all.size} channels (${all.count { it.isHindi }} Hindi, ${all.count { it.worldSports }} world sports, ${worldKnowledge.size} world knowledge, ${worldBusiness.size} world business), refreshed=$stale in ${System.currentTimeMillis() - started}ms")
        channels = all
        return all
    }

    /**
     * Downloads [url] into [file] through a temp file: a full disk or a cut-off write used to throw
     * out of [load] (crashing the launcher) or leave half a list behind. On failure the old file stays.
     */
    private fun refreshFile(url: String, file: File) {
        val text = download(url) ?: return
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            Log.w(TAG, "Could not save ${file.name}: ${e.message}")
        }
    }

    private fun readList(file: File): List<LiveChannel> =
        try {
            if (file.exists()) parse(file.readText()) else emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Could not read ${file.name}: ${e.message}")
            emptyList()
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
        val wanted = q.replace(SPACES, " ").trim()
        if (wanted.length < 2) return null
        // Filler words ("tv", "live"…) are taken out of the command, so take them out of channel
        // names too: "India TV lagao" → "india", and India TV's key is also "india".
        fun key(c: LiveChannel): String {
            val n = normalize(c.name).removeSuffix(" hd").removeSuffix(" sd").trim()
            val core = (" $n ").let { var t = it; for (w in FILLER_WORDS) t = t.replace(" $w ", " "); t }.trim()
            return core.ifBlank { n }
        }
        // Once per channel: this runs on the main thread, and each name used to be worked out up to four times.
        val list = channels.map { it to key(it) }
        val exact = list.filter { (c, k) -> k == wanted || normalize(c.name) == wanted }
        val pool = exact.ifEmpty {
            // "aaj tak news hd" still finds Aaj Tak, but only when every other word is a generic
            // one, so "rang de basanti play karo" doesn't start the channel called Rang.
            val inside = list.filter { (_, k) ->
                k.length >= 4 && " $wanted ".contains(" $k ") &&
                    " $wanted ".replace(" $k ", " ").trim().split(' ').filter { w -> w.isNotBlank() }.all { w -> w in GENERIC_WORDS }
            }
            val longest = inside.maxOfOrNull { it.second.length } ?: return null
            inside.filter { it.second.length == longest }
        }
        return pool.map { it.first }.sortedWith(compareByDescending<LiveChannel> { it.isHindi }.thenByDescending { qualityRank(it.quality) }).firstOrNull()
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

    /** A few logos at a time: a fast scroll asked for hundreds at once, and one dead server held every thread. */
    private val logoTurns = Semaphore(4)

    /** The logo, no bigger than [maxW] x [maxH]. A card that scrolled away cancels its wait. */
    suspend fun loadLogo(url: String, maxW: Int, maxH: Int, context: Context): Bitmap? {
        if (url.isBlank()) return null
        return logoCache.get(url) ?: logoTurns.withPermit { logoCache.get(url) ?: readLogo(url, maxW, maxH, context) }
    }

    private suspend fun readLogo(url: String, maxW: Int, maxH: Int, context: Context): Bitmap? = withContext(Dispatchers.IO) {
        val file = File(File(context.cacheDir, "live_logos").apply { mkdirs() }, url.hashCode().toUInt().toString(16) + ".img")
        if (file.exists() && file.length() > 64) {
            decode(file.readBytes(), maxW, maxH)?.let { logoCache.put(url, it); return@withContext it }
            // Saved, but not a picture (half a file, or a web page sent in its place): asked for once more.
            file.delete()
        }
        val bytes = downloadBytes(url) ?: return@withContext null
        decode(bytes, maxW, maxH)?.also { logoCache.put(url, it); WholeFile.save(file, bytes) }
    }

    fun trimMemory() = logoCache.evictAll()

    /**
     * Streams found dead recently, with when (the Live TV grid marks them "Offline"). Forgotten after
     * [DEAD_TTL_MS]: a stream that was down for a minute, or every stream while Wi-Fi dropped, used to
     * stay "Offline" and be skipped until the launcher restarted.
     */
    private val deadSince = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val DEAD_TTL_MS = 15 * 60_000L

    fun isMarkedDead(url: String): Boolean {
        val since = deadSince[url] ?: return false
        if (System.currentTimeMillis() - since < DEAD_TTL_MS) return true
        deadSince.remove(url, since)
        return false
    }

    /**
     * The channel itself, else another stream of the same channel (e.g. its HD feed), whichever
     * answers first; null when every stream is gone. Only a missing page or no connection counts
     * as dead: a "forbidden" answer can still play in VLC, so those are tried anyway. Not [online]:
     * nothing answers then, which says nothing about a channel, so none is marked "Offline".
     */
    suspend fun firstWorkingStream(ch: LiveChannel, online: Boolean = true): LiveChannel? = withContext(Dispatchers.IO) {
        val key = sameChannelKey(ch.name)
        val others = channels.filter { it !== ch && it.streamUrl != ch.streamUrl && sameChannelKey(it.name) == key }
            .sortedByDescending { qualityRank(it.quality) }
        for (c in listOf(ch) + others) {
            // The channel the user picked is always checked again; known-dead alternatives are skipped.
            if (c !== ch && isMarkedDead(c.streamUrl)) continue
            if (isReachable(c.streamUrl)) {
                deadSince.remove(c.streamUrl)
                return@withContext c
            }
            if (online) deadSince[c.streamUrl] = System.currentTimeMillis()
            Log.i(TAG, "Offline: ${c.name} ${c.streamUrl}")
        }
        null
    }

    internal fun sameChannelKey(name: String) = normalize(name).removeSuffix(" hd").removeSuffix(" sd").trim()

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

    /**
     * One card per channel: Bloomberg alone came as ten near-identical feeds (Asia, Europe, "Live
     * Event"...). The plain feed (shortest name) is kept, and event-only feeds are dropped.
     */
    internal fun oneFeedPerChannel(list: List<LiveChannel>): List<LiveChannel> {
        val usable = list.filterNot { "live event" in it.name.lowercase() }
        val best = usable.groupBy { it.channelId.ifBlank { it.name.lowercase() } }
            .values.map { feeds -> feeds.minByOrNull { it.name.length }!!.streamUrl }.toHashSet()
        return usable.filter { it.streamUrl in best }.distinctBy { it.streamUrl }
    }

    // Made once: a new pattern for every line of the lists meant tens of thousands at each start.
    private val QUALITY = Regex("""\((\d{3,4}p)\)""")
    private val BRACKETS = Regex("""\[[^\]]*\]""")
    private val SPACES = Regex("\\s+")

    private fun channelFrom(info: String, url: String): LiveChannel? {
        if (!url.startsWith("http")) return null
        val title = info.substringAfterLast("\",", "").ifBlank { info.substringAfterLast(",") }.trim()
        if (title.contains("[Geo-blocked]", ignoreCase = true)) return null
        val quality = QUALITY.find(title)?.groupValues?.get(1).orEmpty()
        val name = title.replace(QUALITY, "").replace(BRACKETS, "").replace(SPACES, " ").trim()
        if (name.isBlank()) return null
        fun attr(key: String): String {
            val from = info.indexOf("$key=\"").takeIf { it >= 0 }?.plus(key.length + 2) ?: return ""
            val to = info.indexOf('"', from)
            return if (to < 0) "" else info.substring(from, to)
        }
        return LiveChannel(
            name = name,
            logoUrl = attr("tvg-logo"),
            group = attr("group-title").ifBlank { "Undefined" },
            streamUrl = url,
            isHindi = false,
            quality = quality,
            notAlwaysOn = title.contains("Not 24/7", ignoreCase = true),
            country = attr("tvg-id").substringBefore("@").substringAfterLast(".", "").lowercase(),
            channelId = attr("tvg-id").substringBefore("@")
        )
    }

    /**
     * Channels whose name matches [query] ("discovery", "nat geo", "aaj tak"), from every list:
     * names that start with it first, then Indian channels before the world's.
     */
    fun search(query: String): List<LiveChannel> {
        val typed = normalize(query)
        if (typed.isBlank()) return emptyList()
        // "nat geo" also finds "National Geographic", and still finds names that say "Nat Geo".
        val expanded = typed.replace(Regex("\\bnat ?geo\\b"), "national geographic")
        val queries = listOf(typed, expanded).distinct()
        fun matches(n: String, q: String): Boolean {
            val words = q.split(" ")
            return n.contains(q) || n.replace(" ", "").contains(q.replace(" ", "")) ||
                words.all { w -> n.split(" ").any { it.startsWith(w) } }
        }
        return channels.filter { c ->
            val n = normalize(c.name)
            queries.any { matches(n, it) }
        }.sortedBy { c ->
            val n = normalize(c.name)
            when {
                queries.any { n.startsWith(it) } -> 0
                queries.any { n.contains(it) } -> 1
                else -> 2
            }
        }
    }

    /** Lower case, letters and digits only, single spaces. By hand: it runs for every channel, on the main thread too. */
    internal fun normalize(s: String): String {
        val out = StringBuilder(s.length)
        for (ch in s.lowercase()) {
            val c = if (ch in 'a'..'z' || ch in '0'..'9' || ch in '\u0900'..'\u097F') ch else ' '
            if (c != ' ' || (out.isNotEmpty() && out.last() != ' ')) out.append(c)
        }
        return out.trimEnd().toString()
    }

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
            if (conn.responseCode == 200) conn.inputStream.use { it.readAtMost() } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** The size of a [w] x [h] picture once it fits inside [maxW] x [maxH]; never enlarged. */
    internal fun fitInside(w: Int, h: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 1 to 1
        val scale = minOf(1f, maxW.toFloat() / w, maxH.toFloat() / h)
        return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
    }

    private fun decode(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val (w, h) = fitInside(bounds.outWidth, bounds.outHeight, reqW, reqH)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
        // ARGB so transparent logos stay transparent on the glass cards.
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp == null || (bmp.width <= w && bmp.height <= h)) bmp
        else Bitmap.createScaledBitmap(bmp, w, h, true).also { if (it !== bmp) bmp.recycle() }
    } catch (_: Exception) {
        null
    }
}
