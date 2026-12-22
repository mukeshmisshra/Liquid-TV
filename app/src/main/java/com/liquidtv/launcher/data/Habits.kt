package com.liquidtv.launcher.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * When this TV is usually on, learned per hour, weekdays and weekends apart. Each hour counts once
 * however many checks ran in it, and newer days weigh more, so a changed routine is picked up in
 * about a week. No Android types: unit-tested.
 */
class Habits private constructor(
    private val chance: DoubleArray,
    private val days: IntArray,
    private val hour: Long,
    private val used: Boolean
) {

    /**
     * The check at local hour number [hourNow] (hours since 1970, local time) saw the TV [inUse].
     * An hour is settled once the next one starts; hours with no check at all were spent asleep.
     */
    fun observe(hourNow: Long, inUse: Boolean): Habits {
        if (hour < 0 || hourNow < hour) return Habits(chance, days, hourNow, inUse)
        if (hourNow == hour) return if (inUse && !used) Habits(chance, days, hour, true) else this
        val c = chance.copyOf()
        val d = days.copyOf()
        fun settle(h: Long, wasUsed: Boolean) {
            val s = slot(h)
            val x = if (wasUsed) 1.0 else 0.0
            c[s] = if (d[s] == 0) x else c[s] * (1 - WEIGHT) + x * WEIGHT
            d[s] = (d[s] + 1).coerceAtMost(1000)
        }
        settle(hour, used)
        // After a long break (moved house, TV unplugged) two days of "asleep" say enough.
        for (h in maxOf(hour + 1, hourNow - MAX_GAP_HOURS) until hourNow) settle(h, false)
        return Habits(c, d, hourNow, inUse)
    }

    /** True or false once at least [MIN_DAYS] days were seen for that hour, null before that. */
    fun usuallyOn(h: Long): Boolean? = slot(h).let { if (days[it] < MIN_DAYS) null else chance[it] >= 0.5 }

    /** This is the quiet hour right before the TV is usually switched on. */
    fun isBeforeUsualStart(hourNow: Long): Boolean = usuallyOn(hourNow) == false && usuallyOn(hourNow + 1) == true

    /** "weekdays 19-23h, weekends 10-13h, 18-23h" for the agents' prompt; blank until learned. */
    fun describe(): String = listOf("weekdays" to 0, "weekends" to 24).mapNotNull { (name, base) ->
        val on = (0 until 24).filter { days[base + it] >= MIN_DAYS && chance[base + it] >= 0.5 }
        if (on.isEmpty()) return@mapNotNull null
        val runs = mutableListOf<IntRange>()
        on.forEach { h -> if (runs.isNotEmpty() && runs.last().last == h - 1) runs[runs.lastIndex] = runs.last().first..h else runs.add(h..h) }
        "$name ${runs.joinToString(", ") { if (it.first == it.last) "${it.first}h" else "${it.first}-${it.last}h" }}"
    }.joinToString("; ")

    fun toJson(): JSONObject = JSONObject().apply {
        put("chance", JSONArray().also { a -> chance.forEach { a.put(Math.round(it * 1000) / 1000.0) } })
        put("days", JSONArray().also { a -> days.forEach { a.put(it) } })
        put("hour", hour)
        put("used", used)
    }

    companion object {
        private const val WEIGHT = 0.2
        private const val MAX_GAP_HOURS = 48L
        const val MIN_DAYS = 3

        fun fromJson(o: JSONObject?): Habits {
            val c = DoubleArray(48)
            val d = IntArray(48)
            o?.optJSONArray("chance")?.let { a -> for (i in 0 until minOf(48, a.length())) c[i] = a.optDouble(i, 0.0) }
            o?.optJSONArray("days")?.let { a -> for (i in 0 until minOf(48, a.length())) d[i] = a.optInt(i) }
            return Habits(c, d, o?.optLong("hour", -1L) ?: -1L, o?.optBoolean("used") ?: false)
        }

        /** Hours since 1970 in local time. */
        fun hourNumber(nowMs: Long, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Long =
            Math.floorDiv(nowMs + tz.getOffset(nowMs), 3_600_000L)

        fun isWeekend(h: Long): Boolean = Math.floorMod(Math.floorDiv(h, 24L) + 4, 7L).let { it == 0L || it == 6L } // 1 Jan 1970 was a Thursday

        private fun slot(h: Long): Int = Math.floorMod(h, 24L).toInt() + if (isWeekend(h)) 24 else 0
    }
}
