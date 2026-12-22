package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.os.storage.StorageManager
import kotlinx.coroutines.delay
import java.io.File

/** Small measurements and safe system-wide clean-ups the agents share. */
object TvSenses {

    private const val MB = 1024L * 1024L

    /** From Android 14 on an app can no longer close other apps: the call is ignored without an error. */
    val canCloseApps: Boolean = TeamRules.canCloseApps(android.os.Build.VERSION.SDK_INT)

    /** How late short timers fire, in ms: a busy, struggling TV wakes them late. Takes about a quarter second. */
    suspend fun lateness(): Double {
        val late = LongArray(9)
        for (i in late.indices) {
            val t = System.nanoTime()
            delay(20)
            late[i] = (System.nanoTime() - t) / 1_000_000 - 20
        }
        late.sort()
        return late[late.size / 2 + 2].coerceAtLeast(0L).toDouble() // the slower ones, without the single worst
    }

    /**
     * What changed on the TV in the day before now, in words: apps installed or updated, a system
     * update, a restart. The usual suspects when something is suddenly different.
     */
    fun recentChanges(context: Context, now: Long = System.currentTimeMillis()): List<String> {
        val out = mutableListOf<String>()
        val p = context.getSharedPreferences("agent_senses", Context.MODE_PRIVATE)
        val was = p.getString("system", null)
        if (was != Build.FINGERPRINT) {
            p.edit().putString("system", Build.FINGERPRINT).putLong("systemAt", if (was == null) 0L else now).apply()
        }
        if (now - p.getLong("systemAt", 0L) < DAY) out += "the TV's system software was updated"
        try {
            context.packageManager.getInstalledPackages(0)
                .filter { now - it.lastUpdateTime in 0..DAY }
                .sortedByDescending { it.lastUpdateTime }.take(3)
                .forEach { i ->
                    val name = i.applicationInfo?.loadLabel(context.packageManager)?.toString() ?: i.packageName
                    out += "$name was ${if (i.firstInstallTime == i.lastUpdateTime) "installed" else "updated"}"
                }
        } catch (_: Exception) {
        }
        if (SystemClock.elapsedRealtime() < 2 * 3600_000L) out += "the TV was restarted"
        return out
    }

    private const val DAY = 24 * 3600_000L

    /** The largest apps the owner installed, by their app files (their data can't be seen from here). */
    fun biggestApps(context: Context, count: Int): List<Pair<String, Long>> = try {
        context.packageManager.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName }
            .map { a -> a to ((listOfNotNull(a.sourceDir) + a.splitSourceDirs.orEmpty()).sumOf { File(it).length() } / MB) }
            .sortedByDescending { it.second }.take(count).map { (a, mb) -> a.loadLabel(context.packageManager).toString() to mb }
    } catch (_: Exception) {
        emptyList()
    }

    fun freeStorageMb(context: Context): Long = try { android.os.StatFs(context.filesDir.absolutePath).availableBytes / MB } catch (_: Exception) { Long.MAX_VALUE / MB }

    fun freeMemoryMb(context: Context): Long =
        ActivityManager.MemoryInfo().also { (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(it) }.availMem / MB

    /**
     * Has Android delete other apps' cache files (which every app must be able to lose) until
     * [wantMb] are free. The same thing Android does by itself, only before the TV is full.
     */
    fun freeAppCaches(context: Context, wantMb: Long): Long {
        val before = freeStorageMb(context)
        if (before >= wantMb) return 0
        return try {
            val sm = context.getSystemService(StorageManager::class.java)
            val id = sm.getUuidForPath(context.filesDir)
            val can = sm.getAllocatableBytes(id)
            if (can / MB <= before + 5) return 0
            sm.allocateBytes(id, minOf(can, wantMb * MB))
            (freeStorageMb(context) - before).coerceAtLeast(0)
        } catch (_: Exception) {
            0
        }
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Has Android test the present network again; a wrong "no internet" verdict otherwise lasts for minutes. */
    suspend fun recheckInternet(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        try { cm.reportNetworkConnectivity(net, !isOnline(context)) } catch (_: Exception) { return false }
        delay(6_000)
        return isOnline(context)
    }
}
