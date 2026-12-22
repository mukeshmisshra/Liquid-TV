package com.liquidtv.launcher.data

/**
 * One goal, several ways: try one, look at what came of it, and go on to the next in the same turn
 * until the goal is reached. The agents used to do one thing per check and never look back.
 * No Android types: unit-tested.
 */
object Ways {

    /** [run] returns a short line on what it did, or null when it had nothing to do. */
    class Way(val name: String, val run: suspend () -> String?)

    /** [solvedBy]: the way after which the goal was reached; null when none did it. */
    data class Outcome(val solvedBy: String?, val tried: List<String>, val did: List<String>)

    /** Gentle ways come first as given; one that failed its last 3 tries moves behind the others. */
    fun order(names: List<String>, failsInARow: (String) -> Int): List<String> =
        names.partition { failsInARow(it) < 3 }.let { (good, poor) -> good + poor }

    suspend fun climb(
        ways: List<Way>,
        failsInARow: (String) -> Int = { 0 },
        onResult: (String, Boolean) -> Unit = { _, _ -> },
        reached: suspend () -> Boolean
    ): Outcome {
        val tried = mutableListOf<String>()
        val did = mutableListOf<String>()
        if (reached()) return Outcome(null, tried, did)
        for (name in order(ways.map { it.name }, failsInARow)) {
            val way = ways.first { it.name == name }
            val line = way.run()
            tried += name
            line?.let { did += it }
            val ok = reached()
            onResult(name, ok)
            if (ok) return Outcome(name, tried, did)
        }
        return Outcome(null, tried, did)
    }
}
