package com.liquidtv.launcher.data

import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * The agents' own changes, kept with the value from before, and looked at again later: taken back
 * when the TV got worse after them, and never repeated when the owner undid them.
 */
object SelfCheck {

    private const val TAG = "LiquidTV_SelfCheck"
    private const val FILE_NAME = "agent_changes.json"
    private const val DAY = 24 * 3600_000L
    private const val BLOCK_MS = 30 * DAY
    private const val SETTLED_MS = 3 * DAY
    private val lock = Any()

    enum class Table { GLOBAL, SYSTEM, POLICY }

    /** [before], [after]: setting name to value. [troubleBefore]: app hangs, closings and crashes per day in the week before. */
    data class Change(val name: String, val table: Table, val before: Map<String, String>, val after: Map<String, String>, val atMs: Long, val troubleBefore: Double)

    enum class Verdict { WAIT, FINE, OWNER_UNDID, TAKE_BACK }

    /**
     * [now values]: what the settings hold at this moment. [byOwner]: the owner was in the TV's
     * settings since the change. [troubleSince]: hangs, closings and crashes counted since.
     */
    fun judge(c: Change, values: Map<String, String?>, byOwner: Boolean, troubleSince: Int, now: Long): Verdict {
        val age = now - c.atMs
        val changed = c.after.any { (k, v) -> !same(values[k], v) }
        val daily = troubleSince / maxOf(1.0, age.toDouble() / DAY)
        return when {
            changed && byOwner -> Verdict.OWNER_UNDID
            changed -> Verdict.FINE // someone else moved on from it; nothing of ours is left to take back
            troubleSince >= 3 && daily >= 3 * maxOf(c.troubleBefore, 0.5) -> Verdict.TAKE_BACK
            age > SETTLED_MS -> Verdict.FINE
            else -> Verdict.WAIT
        }
    }

    /** "0.5" and "0.50" are the same setting. */
    fun same(a: String?, b: String?): Boolean = a == b || (a?.toDoubleOrNull()?.let { x -> b?.toDoubleOrNull()?.let { y -> kotlin.math.abs(x - y) < 1e-6 } } ?: false)

    fun toJson(c: Change): JSONObject = JSONObject().put("name", c.name).put("table", c.table.name).put("before", JSONObject(c.before as Map<*, *>))
        .put("after", JSONObject(c.after as Map<*, *>)).put("at", c.atMs).put("trouble", c.troubleBefore)

    fun fromJson(o: JSONObject): Change? {
        fun map(k: String) = o.optJSONObject(k)?.let { j -> j.keys().asSequence().associateWith { j.optString(it) } } ?: emptyMap()
        val t = Table.values().firstOrNull { it.name == o.optString("table") } ?: return null
        return Change(o.optString("name"), t, map("before"), map("after"), o.optLong("at"), o.optDouble("trouble", 0.0))
    }

    // ---------- stored ----------

    private fun load(context: Context) = AgentStore.load(context.filesDir, FILE_NAME)
    private fun changes(root: JSONObject): List<Change> = root.optJSONArray("changes")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let(::fromJson) } } ?: emptyList()

    /** This change was undone by the owner or taken back lately: leave it alone. */
    fun isBlocked(context: Context, name: String, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(lock) { (load(context).optJSONObject("blocked")?.optLong(name) ?: 0L) > now }

    fun block(context: Context, name: String, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val root = load(context)
        val b = root.optJSONObject("blocked") ?: JSONObject().also { root.put("blocked", it) }
        b.put(name, now + BLOCK_MS)
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    /** Writes [values] to the TV's settings and remembers what was there. False when nothing changed or it was refused. */
    fun put(context: Context, name: String, table: Table, values: Map<String, String>): Boolean {
        if (isBlocked(context, name)) return false
        val before = values.keys.associateWith { read(context, table, it) }
        if (values.all { (k, v) -> same(before[k], v) }) return false
        if (!values.all { (k, v) -> write(context, table, k, v) }) {
            before.forEach { (k, v) -> v?.let { write(context, table, k, it) } }
            return false
        }
        remember(context, name, table, before.filterValues { it != null }.mapValues { it.value!! }, values)
        return true
    }

    fun remember(context: Context, name: String, table: Table, before: Map<String, String>, after: Map<String, String>) {
        val now = System.currentTimeMillis()
        val trouble = AppWatch.troubleSince(context, now - 7 * DAY) / 7.0
        synchronized(lock) {
            val root = load(context)
            val old = changes(root).firstOrNull { it.name == name }
            // Several steps in a row (a threshold moved bit by bit): the first value is what to go back to.
            val c = Change(name, table, old?.before?.plus(before.filterKeys { it !in old.before }) ?: before, after, now, old?.troubleBefore ?: trouble)
            root.put("changes", JSONArray().also { a -> (changes(root).filterNot { it.name == name } + c).takeLast(12).forEach { a.put(toJson(it)) } })
            AgentStore.save(context.filesDir, FILE_NAME, root)
        }
    }

    /** Looks at every open change again; returns one line per change taken back or undone by the owner. */
    fun review(context: Context, now: Long = System.currentTimeMillis()): List<String> {
        val list = synchronized(lock) { changes(load(context)) }
        if (list.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        val done = mutableSetOf<String>()
        for (c in list) {
            val values = c.after.keys.associateWith { read(context, c.table, it) }
            val byOwner = com.liquidtv.launcher.RemoteButtonService.lastSettingsKeyMs > c.atMs
            when (judge(c, values, byOwner, AppWatch.troubleSince(context, c.atMs), now)) {
                Verdict.WAIT -> continue
                Verdict.FINE -> Unit
                Verdict.OWNER_UNDID -> {
                    block(context, c.name, now)
                    TrustRecord.add(context, TrustRecord.What.WRONG)
                    lines += "Owner undid ${c.name}: left as the owner set it"
                }
                Verdict.TAKE_BACK -> {
                    c.before.forEach { (k, v) -> write(context, c.table, k, v) }
                    block(context, c.name, now)
                    TrustRecord.add(context, TrustRecord.What.WRONG)
                    lines += "Took back ${c.name}: apps had more trouble after it"
                }
            }
            done += c.name
        }
        if (done.isNotEmpty()) synchronized(lock) {
            val root = load(context)
            root.put("changes", JSONArray().also { a -> changes(root).filterNot { it.name in done && list.any { l -> l.name == it.name && l.atMs == it.atMs } }.forEach { a.put(toJson(it)) } })
            AgentStore.save(context.filesDir, FILE_NAME, root)
        }
        lines.forEach { Log.i(TAG, it) }
        return lines
    }

    private fun read(context: Context, table: Table, key: String): String? = try {
        when (table) {
            Table.GLOBAL -> Settings.Global.getString(context.contentResolver, key)
            Table.SYSTEM -> Settings.System.getString(context.contentResolver, key)
            Table.POLICY -> AgentBrain.Tunable.values().firstOrNull { it.key == key }?.let { AgentBrain.policy(context, it).toString() }
        }
    } catch (_: Exception) {
        null
    }

    private fun write(context: Context, table: Table, key: String, value: String): Boolean = try {
        when (table) {
            Table.GLOBAL -> Settings.Global.putString(context.contentResolver, key, value)
            Table.SYSTEM -> Settings.System.putString(context.contentResolver, key, value)
            Table.POLICY -> { AgentBrain.Tunable.values().firstOrNull { it.key == key }?.let { t -> value.toIntOrNull()?.let { AgentBrain.setPolicy(context, t, it) } }; true }
        }
    } catch (_: Exception) {
        false
    }
}
