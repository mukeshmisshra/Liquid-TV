package com.liquidtv.launcher.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Play opens the title itself, not just the app's home screen. Each title's Android TV link
 * ("play this in Netflix / Prime / JioHotstar / SonyLIV") comes from JustWatch India, is checked
 * against the TV's installed apps, and is remembered for a week.
 */
object PlayLinks {
    private const val TAG = "LiquidTV_Play"
    private const val FILE = "play_links.json"
    private const val KEEP_MS = 7L * 24 * 3600_000L
    private const val MISS_MS = 24L * 3600_000L

    /** JustWatch package codes of the apps this launcher knows. */
    private val PLATFORM_BY_CODE = mapOf(
        "nfx" to Platform.NETFLIX,
        "prv" to Platform.PRIME, "pva" to Platform.PRIME,
        "jhs" to Platform.HOTSTAR, "hsr" to Platform.HOTSTAR, "dnp" to Platform.HOTSTAR,
        "snl" to Platform.SONYLIV
    )
    private val ALLOWED_PACKAGES = Platform.values().map { it.packageName }.toSet()
    private val WATCHABLE = setOf("FLATRATE", "FREE", "ADS")

    private val cache = ConcurrentHashMap<String, Pair<String?, Long>>()
    @Volatile private var loaded = false

    /**
     * The app link for one JustWatch offer, always naming the app's package. Netflix needs its
     * "/watch" path and source=30 to start playing; without them it only opens its home screen.
     */
    fun normalize(deeplink: String?, webUrl: String?, platform: Platform): String? {
        val pkg = platform.packageName
        if (!deeplink.isNullOrBlank() && deeplink.startsWith("intent:") && deeplink.endsWith(";end")) {
            return if (deeplink.contains(";package=")) deeplink else deeplink.removeSuffix("end") + "package=$pkg;end"
        }
        val web = webUrl?.trim().orEmpty()
        return when (platform) {
            Platform.NETFLIX -> Regex("""netflix\.com/(?:[a-z\-]+/)?(?:title|watch)/(\d+)""").find(web)?.groupValues?.get(1)
                ?.let { "intent://www.netflix.com/watch/$it#Intent;scheme=https;package=$pkg;S.source=30;end" }
            Platform.PRIME -> Regex("""[?&]gti=([A-Za-z0-9.\-]+)""").find(web)?.groupValues?.get(1)
                ?.let { "intent://app.primevideo.com/watch?gti=$it&time=0&territory=IN#Intent;scheme=https;package=$pkg;end" }
            Platform.HOTSTAR -> Regex("""hotstar\.com/.*?/(\d{6,})(?:[/?#]|$)""").find(web)?.groupValues?.get(1)
                ?.let { "intent://content/$it#Intent;scheme=hotstar;package=$pkg;end" }
            else -> null
        }
    }

    /** A catalog item's own link made playable (old Netflix "/title" links only opened the title page). */
    fun fromDirectUri(directUri: String?, platform: Platform): String? {
        if (directUri.isNullOrBlank()) return null
        return normalize(null, directUri, platform) ?: directUri
    }

    private fun words(s: String): List<String> =
        s.lowercase().replace(Regex("""(?i)\b(season|सीज़न|सीजन)\s*\d+"""), " ")
            .split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotBlank() && it != "the" && it != "a" }

    /** Same title: every word of the shorter one is in the longer ("Kantara: Chapter 1" ~ "Kantara - A Legend: Chapter 1"). */
    fun sameTitle(ours: String, theirs: String): Boolean {
        val a = words(ours)
        val b = words(theirs)
        if (a.isEmpty() || b.isEmpty()) return false
        val (short, long) = if (a.size <= b.size) a to b else b to a
        return long.containsAll(short) && short.size * 2 >= long.size
    }

    /**
     * The best link in a JustWatch search answer for this title: the item's own app first, then
     * any other installed app that streams it (never rent or buy offers). Null when none fits.
     */
    fun pick(json: String, title: String, year: Int, isMovie: Boolean, preferred: Platform, installed: Set<String>): String? = try {
        val edges = JSONObject(json).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges") ?: JSONArray()
        // A series whose saved year is off (an old year, or a wrong guess) still gets its link from
        // a second pass that needs the exact same name instead of a matching year.
        pickPass(edges, title, year, isMovie, preferred, installed, strict = true)
            ?: if (isMovie) null else pickPass(edges, title, year, isMovie, preferred, installed, strict = false)
    } catch (_: Exception) {
        null
    }

    /** Is this search result the title we mean? Not [strict]: the exact same name will do, whatever the year. */
    private fun isTheTitle(node: JSONObject, title: String, year: Int, isMovie: Boolean, strict: Boolean): Boolean {
        if (node.optString("objectType").equals("MOVIE", true) != isMovie) return false
        val content = node.optJSONObject("content") ?: return false
        val theirs = content.optString("title")
        if (!sameTitle(title, theirs)) return false
        if (!strict) return words(title) == words(theirs)
        val theirYear = content.optInt("originalReleaseYear", 0)
        // A series' year here is its first season; ours may be its newest season's.
        return theirYear == 0 || if (isMovie) kotlin.math.abs(theirYear - year) <= 1 else theirYear <= year + 1
    }

    /** The first app this launcher knows that streams this title, installed or not, or null. */
    fun pickPlatform(json: String, title: String, year: Int, isMovie: Boolean): Platform? = try {
        val edges = JSONObject(json).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges") ?: JSONArray()
        (0 until edges.length()).mapNotNull { edges.optJSONObject(it)?.optJSONObject("node") }
            .filter { isTheTitle(it, title, year, isMovie, strict = true) }
            .firstNotNullOfOrNull { node ->
                val offers = node.optJSONArray("offers") ?: JSONArray()
                (0 until offers.length()).mapNotNull { offers.optJSONObject(it) }
                    .filter { it.optString("monetizationType") in WATCHABLE }
                    .firstNotNullOfOrNull { PLATFORM_BY_CODE[it.optJSONObject("package")?.optString("shortName")] }
            }
    } catch (_: Exception) {
        null
    }

    /** [pickPlatform] from JustWatch now; null also when it could not be reached. */
    fun whereToWatch(title: String, year: Int, isMovie: Boolean): Platform? =
        ask(title.replace(Regex("""(?i)\s*\bseason\s*\d+"""), "").trim(), OFFERS)?.let { pickPlatform(it, title, year, isMovie) }

    /** The first wide picture of this title in a JustWatch answer: scenes and faces, with no title written on them. */
    fun pickPicture(json: String, title: String, year: Int, isMovie: Boolean): String? = try {
        val edges = JSONObject(json).optJSONObject("data")?.optJSONObject("popularTitles")?.optJSONArray("edges") ?: JSONArray()
        val nodes = (0 until edges.length()).mapNotNull { edges.optJSONObject(it)?.optJSONObject("node") }
        val node = nodes.firstOrNull { isTheTitle(it, title, year, isMovie, strict = true) }
            ?: if (isMovie) null else nodes.firstOrNull { isTheTitle(it, title, year, isMovie, strict = false) }
        node?.optJSONObject("content")?.optJSONArray("backdrops")?.optJSONObject(0)?.optString("backdropUrl")
            ?.takeIf { it.startsWith("/backdrop/") }?.let { "https://images.justwatch.com$it" }
    } catch (_: Exception) {
        null
    }

    /** [pickPicture] for [item]: "" when JustWatch has none, null when it could not be reached. */
    fun pictureUrl(item: MediaItem): String? {
        val json = ask(plainTitle(item), PICTURES) ?: return null
        return pickPicture(json, item.title, item.year, item.isMovie).orEmpty()
    }

    private fun plainTitle(item: MediaItem) = item.title.replace(Regex("""(?i)\s*\bseason\s*\d+"""), "").trim()

    private fun pickPass(edges: JSONArray, title: String, year: Int, isMovie: Boolean, preferred: Platform,
                         installed: Set<String>, strict: Boolean): String? {
        var result: String? = null
        for (i in 0 until edges.length()) {
            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            if (!isTheTitle(node, title, year, isMovie, strict)) continue
            val offers = node.optJSONArray("offers") ?: continue
            val links = (0 until offers.length()).mapNotNull { offers.optJSONObject(it) }
                .filter { it.optString("monetizationType") in WATCHABLE }
                .mapNotNull { o ->
                    val platform = PLATFORM_BY_CODE[o.optJSONObject("package")?.optString("shortName")] ?: return@mapNotNull null
                    if (platform.packageName !in installed) return@mapNotNull null
                    val link = normalize(o.optString("deeplinkURL").takeIf { it != "null" }, o.optString("standardWebURL"), platform)
                        ?: return@mapNotNull null
                    platform to link
                }
            result = (links.firstOrNull { it.first == preferred } ?: links.firstOrNull())?.second
            if (result != null) break
        }
        return result
    }

    /**
     * An Intent for [link], only when it opens one of the known streaming apps: a link from the
     * internet must never be able to start anything else on the TV.
     */
    fun toIntent(link: String, fallbackPackage: String): Intent? = try {
        val intent = if (link.startsWith("intent:")) Intent.parseUri(link, Intent.URI_INTENT_SCHEME)
        else Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply { `package` = fallbackPackage }
        if (intent.`package` !in ALLOWED_PACKAGES || intent.component != null || intent.selector != null) null
        else intent.apply {
            action = Intent.ACTION_VIEW
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } catch (_: Exception) {
        null
    }

    private fun key(item: MediaItem) = "${if (item.isMovie) "m" else "s"}:${words(item.title).joinToString(" ")}:${item.year}"

    /** The remembered link for [item], if one was found earlier (no network). */
    fun cached(context: Context, item: MediaItem): String? {
        ensureLoaded(context)
        return cache[key(item)]?.first
    }

    /** Finds [item]'s play link, looking it up on JustWatch when it is not remembered. */
    suspend fun resolve(context: Context, item: MediaItem): String? = withContext(Dispatchers.IO) {
        ensureLoaded(context)
        val k = key(item)
        val now = System.currentTimeMillis()
        cache[k]?.let { (link, at) ->
            if (now - at < (if (link != null) KEEP_MS else MISS_MS)) return@withContext link
        }
        val json = ask(plainTitle(item), OFFERS) ?: return@withContext cache[k]?.first
        val installed = ALLOWED_PACKAGES.filter { isInstalled(context, it) }.toSet()
        val link = pick(json, item.title, item.year, item.isMovie, item.platform, installed)
        cache[k] = link to now
        save(context)
        Log.i(TAG, "${item.title} (${item.year}, ${if (item.isMovie) "movie" else "series"}): ${link ?: "no app link"}")
        link
    }

    private fun isInstalled(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: Exception) {
        false
    }

    private val OFFERS = """
            query Q(${'$'}country: Country!, ${'$'}filter: TitleFilter, ${'$'}first: Int!) {
              popularTitles(country: ${'$'}country, filter: ${'$'}filter, first: ${'$'}first) {
                edges { node { objectType
                  content(country: ${'$'}country, language: "en") { title originalReleaseYear }
                  offers(country: ${'$'}country, platform: WEB) {
                    monetizationType standardWebURL deeplinkURL(platform: ANDROID_TV) package { shortName }
                  } } }
              }
            }
        """.trimIndent()

    private val PICTURES = """
            query P(${'$'}country: Country!, ${'$'}filter: TitleFilter, ${'$'}first: Int!) {
              popularTitles(country: ${'$'}country, filter: ${'$'}filter, first: ${'$'}first) {
                edges { node { objectType
                  content(country: ${'$'}country, language: "en") { title originalReleaseYear backdrops(profile: S640, format: JPG) { backdropUrl } }
                } }
              }
            }
        """.trimIndent()

    /** JustWatch's answer to a search for [query], or null when it could not be reached. */
    private fun ask(query: String, gql: String): String? {
        val body = JSONObject().put("query", gql).put("variables", JSONObject()
            .put("country", "IN").put("first", 6).put("filter", JSONObject().put("searchQuery", query)))
            .toString().toByteArray(Charsets.UTF_8)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://apis.justwatch.com/graphql").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode == 200) conn.inputStream.use { it.readAtMost()?.toString(Charsets.UTF_8) } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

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
                        cache[k] = e.optString("l").takeIf { it.isNotBlank() } to e.optLong("at")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not read $FILE: ${e.message}")
            }
            loaded = true
        }
    }

    @Synchronized
    private fun save(context: Context) {
        try {
            val o = JSONObject()
            cache.forEach { (k, v) -> o.put(k, JSONObject().put("at", v.second).apply { v.first?.let { put("l", it) } }) }
            val tmp = File(context.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(context.filesDir, FILE))) tmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Could not save $FILE: ${e.message}")
        }
    }
}
