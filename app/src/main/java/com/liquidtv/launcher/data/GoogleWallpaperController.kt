package com.liquidtv.launcher.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Connects LiquidTV directly to Google's official TV Backdrop feed
 * (clients3.google.com/cast/chromecast/home & gstatic.com/cast/images/home)
 * plus Android TV's native com.google.android.backdrop Ambient screensaver.
 */
object GoogleWallpaperController {

    private const val TAG = "LiquidTV_Wallpaper"
    private const val BACKDROP_HOME_URL = "https://clients3.google.com/cast/chromecast/home"
    private const val CACHE_FILE = "google_tv_backdrop_cur.jpg"

    private val FALLBACK_URLS = listOf(
        "https://www.gstatic.com/cast/images/home/background1.jpg",
        "https://www.gstatic.com/cast/images/home/background2.jpg",
        "https://www.gstatic.com/cast/images/home/background3.jpg",
        "https://www.gstatic.com/cast/images/home/background4.jpg"
    )

    @Volatile
    private var cachedUrls: List<String> = emptyList()

    @Volatile
    private var cachedUrlsAtMs: Long = 0L

    @Volatile
    private var currentIndex: Int = 0

    /**
     * Makes Google's Backdrop the TV's screensaver. The automatic callers (launcher start, Jarvis and
     * Friday's cycles) only set it up on a TV whose screensaver was never chosen, and only once: it
     * used to be written again every cycle, so turning the screensaver off or picking another one was
     * undone within about 15 minutes. [force] is for the user's own "start Ambient" action.
     */
    fun ensureSystemBackdropActive(context: Context, force: Boolean = false): Boolean {
        return try {
            val cr = context.contentResolver
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!force) {
                if (prefs.getBoolean(KEY_SET_UP, false)) return true
                if (!Settings.Secure.getString(cr, "screensaver_components").isNullOrBlank()) {
                    // Already chosen (by the user, or by LiquidTV before): leave it as it is.
                    prefs.edit().putBoolean(KEY_SET_UP, true).apply()
                    return true
                }
            }
            Settings.Secure.putInt(cr, "screensaver_enabled", 1)
            Settings.Secure.putInt(cr, "screensaver_activate_on_sleep", 1)
            Settings.Secure.putString(cr, "screensaver_components", "com.google.android.backdrop/.Backdrop")
            prefs.edit().putBoolean(KEY_SET_UP, true).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    private const val PREFS = "liquidtv_wallpaper"
    private const val KEY_SET_UP = "backdrop_screensaver_set_up"

    fun launchGoogleAmbient(context: Context): Boolean {
        // The user asked for Google's Ambient mode right now: make it the screensaver that starts.
        ensureSystemBackdropActive(context, force = true)
        val candidates = listOf(
            Intent("android.intent.action.MAIN").apply {
                setClassName("com.android.systemui", "com.android.systemui.Somnambulator")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("com.google.android.pano.action.SLEEP").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("com.google.android.tv.settings.ambient").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_DREAM_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun openGoogleAmbientSettings(context: Context): Boolean {
        ensureSystemBackdropActive(context)
        val candidates = listOf(
            Intent("com.google.android.tv.settings.ambient").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName("com.android.tv.settings", "com.google.android.tv.settings.AmbientActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_DREAM_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    fun loadCachedDiskWallpaper(context: Context): Bitmap? {
        val file = File(context.cacheDir, CACHE_FILE)
        if (!file.exists() || file.length() < 1024L) return null
        return try {
            decodeScaledRgb565(file.readBytes(), maxW = 960, maxH = 540)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchGoogleWallpaper(context: Context, advanceNext: Boolean = false): Bitmap? = withContext(Dispatchers.IO) {
        val urls = fetchCuratedUrls().ifEmpty { FALLBACK_URLS }
        if (advanceNext && urls.isNotEmpty()) {
            currentIndex = (currentIndex + 1) % urls.size
        }
        val startIdx = currentIndex.coerceIn(0, urls.lastIndex)
        for (offset in 0 until urls.size.coerceAtMost(5)) {
            val idx = (startIdx + offset) % urls.size
            val bytes = downloadBytes(urls[idx]) ?: continue
            val bmp = decodeScaledRgb565(bytes, maxW = 960, maxH = 540)
            if (bmp != null) {
                currentIndex = idx
                try {
                    FileOutputStream(File(context.cacheDir, CACHE_FILE)).use { it.write(bytes) }
                } catch (_: Exception) {
                }
                Log.i(TAG, "Loaded Google TV Backdrop #${idx + 1}/${urls.size} (${bmp.width}x${bmp.height})")
                return@withContext bmp
            }
        }
        loadCachedDiskWallpaper(context)
    }

    /**
     * Keeps the saved wallpaper (shown first, and when offline) from getting old. While the launcher is
     * used it renews the file itself every few minutes, so this seldom has anything to do; the agents
     * used to download and decode a full picture every 15 minutes only to throw it away.
     */
    suspend fun renewSavedWallpaper(context: Context, maxAgeMs: Long) {
        val saved = File(context.cacheDir, CACHE_FILE)
        if (saved.exists() && System.currentTimeMillis() - saved.lastModified() < maxAgeMs) return
        fetchGoogleWallpaper(context, advanceNext = false)?.recycle()
    }

    private fun fetchCuratedUrls(): List<String> {
        val now = System.currentTimeMillis()
        if (cachedUrls.isNotEmpty() && now - cachedUrlsAtMs < 30 * 60_000L) {
            return cachedUrls
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(BACKDROP_HOME_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 7000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode == 200) {
                val html = conn.inputStream.use { it.readAtMost()?.toString(Charsets.UTF_8) }.orEmpty()
                val decoded = html
                    .replace("\\\\", "\\")
                    .replace("\\x22", "\"")
                    .replace("\\x5b", "[")
                    .replace("\\x5d", "]")
                    .replace("\\/", "/")
                    .replace("\\u002f", "/")
                    .replace("\\x2f", "/")
                    .replace("\\=", "=")
                    .replace("\\u003d", "=")
                    .replace("\\x3d", "=")
                val found = Regex("""https://ccp-lh\.googleusercontent\.com/[^"\s<>\\]+""")
                    .findAll(decoded)
                    .map { it.value }
                    .filter { it.contains("=w") }
                    .distinct()
                    .toList()
                if (found.isNotEmpty()) {
                    cachedUrls = found
                    cachedUrlsAtMs = now
                    Log.i(TAG, "Synced ${found.size} live Google TV Backdrop URLs")
                    return found
                }
            }
            FALLBACK_URLS
        } catch (e: Exception) {
            Log.w(TAG, "Backdrop feed fetch fallback: ${e.message}")
            cachedUrls.ifEmpty { FALLBACK_URLS }
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadBytes(urlStr: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode == 200) {
                conn.inputStream.use { it.readAtMost() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun decodeScaledRgb565(bytes: ByteArray, maxW: Int, maxH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}
