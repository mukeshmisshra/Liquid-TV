package com.liquidtv.launcher.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * New versions of LiquidTV itself, from its page on GitHub. Looked for while the launcher is in front and installed
 * only when somebody chooses it in Status. A release is tagged v1.7.7 and carries the file LiquidTV-1.7.7.apk.
 *
 * Even somebody who got hold of that page could not bring their own file onto a TV: it has to be signed with the key
 * of the LiquidTV that is installed. That is checked here ([mayReplace]), and Android checks it again on its own.
 */
object AppUpdate {
    private const val RELEASES = "https://github.com/mukeshmisshra/Liquid-TV/releases"
    private const val EVERY_MS = 6 * 60 * 60_000L
    private const val MAX_BYTES = 60L shl 20

    /** The newer version that was found. */
    @Volatile
    var waiting: String? = null
        private set
    private var lastLookMs = 0L

    /** Asks GitHub, at most every few hours. True when it has a version that was not known here yet. */
    suspend fun look(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastLookMs != 0L && now - lastLookMs < EVERY_MS) return false
        lastLookMs = now
        return withContext(Dispatchers.IO) {
            try {
                val mine = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                val found = latest()?.takeIf { newer(it, mine) }
                if (found == null) folder(context).deleteRecursively() // the file of an update that is installed by now
                val news = found != null && found != waiting
                waiting = found
                news
            } catch (_: IOException) {
                lastLookMs = 0L // no internet yet: look again the next time the launcher is opened
                false
            }
        }
    }

    /** GitHub answers with the address of the newest release. Unlike its API, this has no limit per hour. */
    private fun latest(): String? = open("$RELEASES/latest") { http ->
        http.instanceFollowRedirects = false
        if (http.responseCode !in 300..399) throw IOException("HTTP ${http.responseCode}")
        versionIn(http.getHeaderField("Location"))
    }

    fun versionIn(address: String?): String? =
        address?.let { Regex("^" + Regex.escape(RELEASES) + """/tag/v?(\d+(?:\.\d+)*)$""").find(it)?.groupValues?.get(1) }

    fun newer(found: String, mine: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(found)
        val b = parts(mine)
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    private fun folder(context: Context) = File(context.cacheDir, "update")

    /** The new version's file, downloaded unless it is here already. Null when that failed or it is not a genuine update. */
    suspend fun fetch(context: Context): File? = withContext(Dispatchers.IO) {
        val version = waiting ?: return@withContext null
        val file = File(folder(context).apply { mkdirs() }, "LiquidTV-$version.apk")
        try {
            if (!genuine(context, file)) download("$RELEASES/download/v$version/${file.name}", file)
            file.takeIf { genuine(context, it) }
        } catch (_: IOException) {
            null
        }
    }

    private fun download(address: String, file: File) = open(address) { http ->
        if (http.responseCode != 200) throw IOException("HTTP ${http.responseCode}")
        val size = http.contentLengthLong
        if (size !in 1..MAX_BYTES) throw IOException("$size bytes")
        http.inputStream.use { from -> file.outputStream().use { to -> from.copyTo(to) } }
        if (file.length() != size) throw IOException("cut off")
    }

    private fun <T> open(address: String, use: (HttpURLConnection) -> T): T {
        val http = URL(address).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 15_000
            http.readTimeout = 30_000
            return use(http)
        } finally {
            http.disconnect()
        }
    }

    /** Android's own screen that asks before it installs [file]. */
    fun installer(context: Context, file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.update", file), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    class Build(val app: String, val code: Long, val keys: List<String>)

    /** Only the same app, signed with the same key, in a higher version may take the place of the installed one. */
    fun mayReplace(mine: Build, new: Build): Boolean =
        new.app == mine.app && mine.keys.isNotEmpty() && new.keys == mine.keys && new.code > mine.code

    @Suppress("DEPRECATION") // the newer way to read the key needs Android 9
    private fun genuine(context: Context, file: File): Boolean {
        fun build(p: PackageInfo) = Build(p.packageName, PackageInfoCompat.getLongVersionCode(p), p.signatures.orEmpty().map { it.toCharsString() })
        val packages = context.packageManager
        val new = (if (file.exists()) packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) else null) ?: return false
        return mayReplace(build(packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)), build(new))
    }
}
