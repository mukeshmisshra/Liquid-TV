package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context

/**
 * What Jarvis and Friday have measured on this TV, in one line for the voice assistant, so "TV slow
 * kyon hai?" or "net kaisa chal raha hai?" is answered from facts instead of general advice.
 */
object TvHealth {

    fun line(context: Context): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val freeGb = try { android.os.StatFs(context.filesDir.absolutePath).availableBytes / (1024.0 * 1024 * 1024) } catch (_: Exception) { -1.0 }
        val net = AgentBrain.netSamples(context)
        val problems = DailyReport.openNotes(context).mapNotNull { OwnerReport.pending(it.text) }.distinct()
        val rules = OwnerRules.all(context)
        val extra = listOf(
            AppWatch.promptLine(context),
            if (rules.isEmpty()) "" else "Owner's standing rules: ${rules.joinToString("; ") { OwnerRules.describe(it) }}"
        ).filter { it.isNotBlank() }.joinToString(". ")
        return format(
            mi.availMem / (1024 * 1024), mi.totalMem / (1024 * 1024), mi.lowMemory, freeGb,
            net.values.flatten().sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }, NetHealth.slowHours(net), problems
        ) + if (extra.isBlank()) "" else " $extra."
    }

    fun format(availMb: Long, totalMb: Long, lowMemory: Boolean, freeGb: Double, usualKbps: Int, slowHours: List<Int>, problems: List<String>): String = buildString {
        append("This TV as measured by Jarvis and Friday (use only if asked about the TV, its speed, internet or problems): ")
        append("memory ${availMb}MB free of ${totalMb}MB${if (lowMemory) " (low)" else ""}")
        if (freeGb >= 0) append(", storage ${String.format(java.util.Locale.US, "%.1f", freeGb)}GB free")
        if (usualKbps > 0) append(", internet usually ${String.format(java.util.Locale.US, "%.1f", usualKbps / 1000.0)} Mbps")
        if (slowHours.isNotEmpty()) append(", often slow at ${slowHours.joinToString(", ") { "$it:00" }}")
        append(if (problems.isEmpty()) ", no open problems." else ", open problems: ${problems.joinToString("; ")}.")
    }
}
