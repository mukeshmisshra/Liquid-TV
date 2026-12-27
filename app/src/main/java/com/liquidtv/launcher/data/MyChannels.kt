package com.liquidtv.launcher.data

/**
 * "★ My Channels" on the Live TV page: the channels the owner kept, then the ones played last.
 * Kept by the channel, not by its stream address, which the public lists change often.
 * No Android types: unit-tested.
 */
object MyChannels {
    const val MAX_RECENT = 10
    const val MAX_KEPT = 40

    fun key(c: LiveChannel): String = c.channelId.ifBlank { c.name }.trim().lowercase()

    /** [key] played now: first in the list, once. */
    fun played(recent: List<String>, key: String): List<String> = (listOf(key) + recent.filterNot { it == key }).take(MAX_RECENT)

    /** Kept if it was not, else let go. New ones go last, so the order stays as the owner knows it. */
    fun toggled(kept: List<String>, key: String): List<String> = if (key in kept) kept - key else (kept + key).takeLast(MAX_KEPT)

    /**
     * A filter's channels as cards: one for a channel and its HD twin, and the ones the owner keeps or
     * plays ([mine], in order) before the rest, which stay as they were. Of twins the owner's own is
     * shown, else the best picture; one that [isOff] only when there is no other.
     */
    fun shelf(list: List<LiveChannel>, mine: List<String>, isOff: (LiveChannel) -> Boolean = { false }): List<LiveChannel> {
        val place = HashMap<String, Int>()
        mine.forEachIndexed { i, k -> place.putIfAbsent(k, i) }
        fun rank(c: LiveChannel) = place[key(c)] ?: Int.MAX_VALUE
        val best = compareBy<LiveChannel>({ rank(it) }, { isOff(it) }).thenByDescending { it.quality.removeSuffix("p").toIntOrNull() ?: 0 }
        return list.groupBy { LiveTvRepository.sameChannelKey(it.name) + "|" + it.country }
            .map { (_, twins) -> twins.minWithOrNull(best)!! }
            .sortedBy { rank(it) }
    }

    /** The channels to show, best picture first where one channel has several streams. */
    fun pick(all: List<LiveChannel>, kept: List<String>, recent: List<String>): List<LiveChannel> {
        val wanted = (kept + recent).distinct()
        if (wanted.isEmpty()) return emptyList()
        val set = wanted.toHashSet()
        val found = all.filter { key(it) in set }.groupBy { key(it) }
        return wanted.mapNotNull { k -> found[k]?.maxByOrNull { it.quality.removeSuffix("p").toIntOrNull() ?: 0 } }
    }
}
