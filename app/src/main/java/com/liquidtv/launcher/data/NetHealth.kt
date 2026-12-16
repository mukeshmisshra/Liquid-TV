package com.liquidtv.launcher.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Jarvis's internet health check: real latency and throughput, learned per hour of day. */
object NetHealth {

    data class Sample(val latencyMs: Int, val kbps: Int)

    private const val LATENCY_URL = "https://www.google.com/generate_204"
    private const val SPEED_URL = "https://speed.cloudflare.com/__down?bytes=262144"

    /**
     * Hours whose median throughput is below [ratio] of the median of all samples, counting only
     * hours with at least [minSamples] samples, so one bad reading never makes a pattern.
     */
    fun slowHours(samplesByHour: Map<Int, List<Int>>, minSamples: Int = 5, ratio: Double = 0.5): List<Int> {
        val all = samplesByHour.values.flatten()
        if (all.isEmpty()) return emptyList()
        val overall = median(all)
        return samplesByHour.filter { (_, s) -> s.size >= minSamples && median(s) < overall * ratio }.keys.sorted()
    }

    private fun median(v: List<Int>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2].toDouble() else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }

    /** Latency to a 204 endpoint and a timed 256 KB download; [latencyOnly] on metered links. Null on failure. */
    suspend fun measure(latencyOnly: Boolean): Sample? = withContext(Dispatchers.IO) {
        try {
            val t0 = System.nanoTime()
            val ok = (URL(LATENCY_URL).openConnection() as HttpURLConnection).run {
                connectTimeout = 4000; readTimeout = 4000
                try { responseCode in 200..299 } finally { disconnect() }
            }
            if (!ok) return@withContext null
            val latency = ((System.nanoTime() - t0) / 1_000_000).toInt()
            if (latencyOnly) return@withContext Sample(latency, -1)
            val t1 = System.nanoTime()
            var bytes = 0L
            (URL(SPEED_URL).openConnection() as HttpURLConnection).run {
                connectTimeout = 4000; readTimeout = 8000
                try {
                    if (responseCode !in 200..299) return@withContext Sample(latency, -1)
                    inputStream.use { s -> val buf = ByteArray(16 * 1024); while (true) { val n = s.read(buf); if (n < 0) break; bytes += n } }
                } finally { disconnect() }
            }
            val secs = (System.nanoTime() - t1) / 1e9
            Sample(latency, if (secs > 0) (bytes * 8 / 1000 / secs).toInt() else -1)
        } catch (_: Exception) {
            null
        }
    }
}
