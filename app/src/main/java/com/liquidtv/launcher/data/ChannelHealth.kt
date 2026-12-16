package com.liquidtv.launcher.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Friday's Live TV check: probes a few channel streams per idle cycle. A channel that fails
 * [DEAD_AFTER] checks in a row is sorted to the end of the lists (never removed); one success
 * clears it.
 */
object ChannelHealth {

    private const val DEAD_AFTER = 3
    private const val FILE = "health.json"
    private val lock = Any()

    fun next(fails: Map<String, Int>, url: String, ok: Boolean): Map<String, Int> =
        if (ok) fails - url else fails + (url to (fails[url] ?: 0) + 1)

    /**
     * Applies one batch of probe results. A batch where every probe failed says more about the
     * connection than the channels (it dropped mid-batch), so it is ignored.
     */
    fun applyBatch(fails: Map<String, Int>, results: List<Pair<String, Boolean>>): Map<String, Int> =
        if (results.isNotEmpty() && results.none { it.second }) fails
        else results.fold(fails) { acc, (url, ok) -> next(acc, url, ok) }

    fun isDead(fails: Map<String, Int>, url: String): Boolean = (fails[url] ?: 0) >= DEAD_AFTER

    /** Only on a working, unmetered connection with nothing playing: otherwise every probe would fail or cost data. */
    fun shouldProbe(validated: Boolean, metered: Boolean, watching: Boolean): Boolean = validated && !metered && !watching

    fun deadUrls(context: Context): Set<String> = synchronized(lock) {
        val (fails, _) = read(context)
        fails.filterValues { it >= DEAD_AFTER }.keys
    }

    /** Probes the next [batch] channels (continuing where the last run stopped). Returns how many were checked. */
    suspend fun probeBatch(context: Context, channels: List<LiveChannel>, batch: Int = 15): Int = withContext(Dispatchers.IO) {
        if (channels.isEmpty()) return@withContext 0
        val (fails0, cursor0) = synchronized(lock) { read(context) }
        var fails = fails0
        val start = if (cursor0 in channels.indices) cursor0 else 0
        val picked = (0 until minOf(batch, channels.size)).map { channels[(start + it) % channels.size] }
        fails = applyBatch(fails, picked.map { it.streamUrl to LiveTvRepository.isReachable(it.streamUrl) })
        // Forget channels no longer in the lists.
        val known = channels.map { it.streamUrl }.toHashSet()
        fails = fails.filterKeys { it in known }
        synchronized(lock) { write(context, fails, (start + picked.size) % channels.size) }
        picked.size
    }

    private fun file(context: Context) = File(File(context.filesDir, "livetv").apply { mkdirs() }, FILE)

    private fun read(context: Context): Pair<Map<String, Int>, Int> = try {
        val o = JSONObject(file(context).readText())
        val f = o.optJSONObject("fails") ?: JSONObject()
        f.keys().asSequence().associateWith { f.optInt(it) } to o.optInt("cursor")
    } catch (_: Exception) {
        emptyMap<String, Int>() to 0
    }

    private fun write(context: Context, fails: Map<String, Int>, cursor: Int) {
        try {
            file(context).writeText(JSONObject().put("fails", JSONObject(fails)).put("cursor", cursor).toString())
        } catch (_: Exception) {
        }
    }
}
