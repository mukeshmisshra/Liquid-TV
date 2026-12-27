package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.liquidtv.launcher.Notices
import com.liquidtv.launcher.RemoteButtonService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * How the other apps behave: hanging, crashing, closing by themselves, loading without end, and how
 * much memory each leaves behind. Only from what the remote-button service and the media listener
 * already see (which app is in front, Android's own "isn't responding" box, playing or loading); no
 * polling, and nothing is read from inside the apps.
 */
object AppWatch {

    private const val TAG = "LiquidTV_AppWatch"
    private const val FILE_NAME = "agent_apps.json"
    private const val WEEK_MS = 7 * 24 * 3600_000L
    private const val MAX_EVENTS = 20
    private const val MAX_APPS = 30

    /** [NET]: loading without end while the internet was slow or gone, so not the app's fault. */
    enum class Trouble { HANG, CRASH, CLOSED, STALL, NET }

    data class AppCase(
        val pkg: String,
        val visits: Int = 0,
        /** Free memory a few seconds after leaving it for the home screen, newer visits counting more. */
        val freeAfterMb: Double = -1.0,
        val lowRamVisits: Int = 0,
        val events: List<Pair<Long, Trouble>> = emptyList(),
        val lastMs: Long = 0L
    ) {
        fun recent(now: Long, vararg kinds: Trouble) = events.count { now - it.first in 0..WEEK_MS && it.second in kinds }
        fun with(t: Trouble, now: Long) = copy(events = (events + (now to t)).takeLast(MAX_EVENTS), lastMs = now)
        fun left(freeMb: Long, low: Boolean) = copy(visits = visits + 1, lowRamVisits = lowRamVisits + if (low) 1 else 0,
            freeAfterMb = if (freeAfterMb < 0) freeMb.toDouble() else freeAfterMb * 0.7 + freeMb * 0.3)
    }

    // ---------- rules (unit-tested) ----------

    /**
     * App went to the home screen by itself: in front for a while, opened with the remote, and no
     * key was pressed, no screen was switched off and the agents did nothing just before.
     * [homeKeyKnown]: this TV lets the service see the Home button; without that, every press of it
     * would look like an app closing.
     */
    fun closedByItself(frontSinceMs: Long, now: Long, lastKeyMs: Long, screenChangedMs: Long, ownMoveMs: Long, homeKeyKnown: Boolean): Boolean =
        homeKeyKnown && now - frontSinceMs >= 20_000 && now - lastKeyMs > 4_000 && lastKeyMs > frontSinceMs - 120_000 &&
            now - screenChangedMs > 60_000 && now - ownMoveMs > 15_000

    private val HANG_WORDS = Regex("""isn.?t responding|not responding|(?:काम|प्रतिसाद|जवाब|रिस्पॉन्ड) नहीं (?:कर|दे) रह|प्रतिक्रिया नहीं दे""", RegexOption.IGNORE_CASE)
    private val CRASH_WORDS = Regex("""keeps stopping|has stopped|रुक गया|रुक गई|बार-बार रुक|बंद हो गया""", RegexOption.IGNORE_CASE)

    /** Android's own box about an app that hung or crashed; [pkg] is who shows it. */
    fun systemBox(pkg: String?, texts: List<CharSequence>): Trouble? {
        if (pkg != "android" && pkg != "com.android.systemui") return null
        val s = texts.joinToString(" ")
        return if (HANG_WORDS.containsMatchIn(s)) Trouble.HANG else if (CRASH_WORDS.containsMatchIn(s)) Trouble.CRASH else null
    }

    private fun weightOf(c: AppCase, now: Long, othersFreeMb: Double?): Int {
        val trouble = c.recent(now, Trouble.HANG) * 4 + c.recent(now, Trouble.CRASH, Trouble.CLOSED) * 3 + c.recent(now, Trouble.STALL)
        return trouble + if (memoryLeftBehind(c, othersFreeMb) > 0) memoryLeftBehind(c, othersFreeMb) / 20 else 0
    }

    /** MB less free after this app than after the others; 0 unless clear (3 visits, 40 MB). */
    private fun memoryLeftBehind(c: AppCase, othersFreeMb: Double?): Int =
        if (othersFreeMb == null || c.visits < 3 || c.freeAfterMb < 0) 0 else (othersFreeMb - c.freeAfterMb).toInt().takeIf { it >= 40 } ?: 0

    private fun othersFree(all: List<AppCase>, but: AppCase): Double? =
        all.filter { it.pkg != but.pkg && it.visits >= 3 && it.freeAfterMb >= 0 }.map { it.freeAfterMb }.takeIf { it.isNotEmpty() }?.average()

    /** The app that costs this TV most, with the reasons as counted, or null when none stands out. */
    fun slowest(all: List<AppCase>, now: Long): Pair<AppCase, String>? {
        val worst = all.map { it to weightOf(it, now, othersFree(all, it)) }.filter { it.second >= 3 }.maxByOrNull { it.second }?.first ?: return null
        return worst to reasons(worst, now, othersFree(all, worst))
    }

    private fun reasons(c: AppCase, now: Long, othersFreeMb: Double?): String {
        val parts = mutableListOf<String>()
        c.recent(now, Trouble.HANG).let { if (it > 0) parts += "$it बार अटका" }
        c.recent(now, Trouble.CRASH, Trouble.CLOSED).let { if (it > 0) parts += "$it बार अपने-आप बंद हुआ" }
        c.recent(now, Trouble.STALL).let { if (it > 0) parts += "$it बार लोड होने में रुका" }
        val counted = if (parts.isEmpty()) "" else "पिछले 7 दिन में ${parts.joinToString(", ")}"
        val mb = memoryLeftBehind(c, othersFreeMb)
        return listOf(counted, if (mb > 0) "इसे चलाने के बाद बाकी apps से करीब $mb MB कम memory बचती है" else "").filter { it.isNotBlank() }.joinToString("। ")
    }

    /** Apps in trouble often enough to be told about: twice in 7 days, whoever's fault but the internet's. */
    fun troubled(all: List<AppCase>, now: Long): List<AppCase> =
        all.filter { it.recent(now, Trouble.HANG, Trouble.CRASH, Trouble.CLOSED) >= 2 || it.recent(now, Trouble.STALL) >= 4 }

    private val SLOW = Regex("""slow|dheema|dheemi|dhima|dhimi|hang|atak|bhaari|bhari|heavy|धीमा|धीमी|स्लो|हैंग|अटक|भारी""")
    private val APP = Regex("""(?<![\p{L}\p{M}])(?:apps?|application|ऐप|ऐप्स|एप|एप्स)(?![\p{L}\p{M}])""")
    private val WHICH = Regex("""kaun|konsa|which|what|कौन|किस|kis """)

    /** "Kaun sa app TV ko slow kar raha hai?" */
    fun asksForSlowApp(q: String): Boolean = SLOW.containsMatchIn(q) && APP.containsMatchIn(q) && WHICH.containsMatchIn(q)

    fun fromJson(pkg: String, o: JSONObject): AppCase {
        val ev = o.optJSONArray("ev") ?: JSONArray()
        return AppCase(pkg, o.optInt("visits"), o.optDouble("free", -1.0), o.optInt("low"),
            (0 until ev.length()).mapNotNull { i -> ev.optJSONArray(i)?.let { e -> Trouble.values().firstOrNull { it.name == e.optString(1) }?.let { e.optLong(0) to it } } }, o.optLong("last"))
    }

    fun toJson(c: AppCase): JSONObject = JSONObject().put("visits", c.visits).put("free", Math.round(c.freeAfterMb * 10) / 10.0).put("low", c.lowRamVisits).put("last", c.lastMs)
        .put("ev", JSONArray().also { a -> c.events.forEach { (t, k) -> a.put(JSONArray().put(t).put(k.name)) } })

    // ---------- stored ----------

    private val lock = Any()

    fun all(context: Context): List<AppCase> = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        root.keys().asSequence().filter { isOwnersApp(context, it) }.mapNotNull { k -> root.optJSONObject(k)?.let { fromJson(k, it) } }.toList()
    }

    /**
     * An app the owner can open. The TV's own hidden parts (mtktvapi_agent, its tuner service) come and
     * go by themselves; as "an app that keeps closing" they could be neither found nor repaired.
     */
    private fun isOwnersApp(context: Context, pkg: String): Boolean = try {
        val pm = context.packageManager
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)) != null
    } catch (_: Exception) {
        false
    }

    private fun change(context: Context, pkg: String, f: (AppCase) -> AppCase) = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        val now = System.currentTimeMillis()
        root.put(pkg, toJson(f(root.optJSONObject(pkg)?.let { fromJson(pkg, it) } ?: AppCase(pkg)).copy(lastMs = now)))
        if (root.length() > MAX_APPS) root.keys().asSequence().toList().minByOrNull { root.optJSONObject(it)?.optLong("last") ?: 0L }?.let { root.remove(it) }
        AgentStore.save(context.filesDir, FILE_NAME, root)
    }

    private fun file(context: Context, pkg: String, t: Trouble) {
        Log.i(TAG, "$t: $pkg")
        change(context, pkg) { it.with(t, System.currentTimeMillis()) }
    }

    /** Hangs, crashes and sudden closings of any app since [sinceMs]. */
    fun troubleSince(context: Context, sinceMs: Long): Int = all(context).sumOf { c -> c.events.count { it.first > sinceMs && it.second in setOf(Trouble.HANG, Trouble.CRASH, Trouble.CLOSED) } }

    fun label(context: Context, pkg: String) = com.liquidtv.launcher.AutoPictureMode.appLabel(context, pkg)

    /** Spoken answer to "which app slows the TV?". */
    fun answer(context: Context): String {
        val all = all(context)
        slowest(all, System.currentTimeMillis())?.let { (c, why) -> return "सबसे ज़्यादा असर ${label(context, c.pkg)} का है। $why।" }
        return if (all.sumOf { it.visits } < 10) "अभी पक्का नहीं कह सकते। Jarvis और Friday देख रहे हैं कि कौन सा app TV पर कितना असर डालता है, दो-तीन दिन में बता पाएँगे।"
        else "अभी कोई एक app TV को धीमा करता नहीं दिख रहा। कोई app बार-बार अटका या अपने-आप बंद नहीं हुआ।"
    }

    /** One line for the agents' and the assistant's prompts; blank when nothing stands out. */
    fun promptLine(context: Context): String = slowest(all(context), System.currentTimeMillis())
        ?.let { (c, why) -> "App that costs this TV most, as counted: ${label(context, c.pkg)} ($why)" }.orEmpty()

    // ---------- watching ----------

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** App in front (not the launcher, not system boxes), since when. */
    @Volatile private var front: String? = null
    @Volatile private var frontSinceMs = 0L
    @Volatile private var screenChangedMs = 0L
    @Volatile private var lastBoxMs = 0L
    /** When the agents last moved between apps themselves. */
    @Volatile var ownMoveMs = 0L
    /** The app the owner used last, never closed to free memory. */
    @Volatile var lastUsedPkg: String? = null
        private set

    private var loadingPkg: String? = null
    private var loadingSinceMs = 0L

    private val NOT_APPS = setOf("com.android.systemui", "android", "com.google.android.inputmethod.latin", "com.google.android.tvrecommendations", "com.google.android.katniss",
        "com.android.tv.settings", "com.android.permissioncontroller", "com.google.android.permissioncontroller")

    @Volatile private var homeKeySeen = false
    private fun prefs(context: Context) = context.getSharedPreferences("agent_senses", Context.MODE_PRIVATE)
    private fun homeKeyKnown(context: Context) = homeKeySeen || prefs(context).getBoolean("homeKey", false).also { homeKeySeen = it }

    /** The Home button reached the remote-button service. */
    fun onHomeKey(context: Context) {
        if (homeKeyKnown(context)) return
        homeKeySeen = true
        prefs(context).edit().putBoolean("homeKey", true).apply()
    }

    fun onScreen(on: Boolean) {
        screenChangedMs = System.currentTimeMillis()
        if (!on) { front = null; stopLoading(null) }
    }

    /** Called by the remote-button service for every window that opens. */
    fun onWindow(context: Context, pkg: String?, className: String?, texts: List<CharSequence>) {
        val now = System.currentTimeMillis()
        systemBox(pkg, texts)?.let { box ->
            val app = front ?: return
            if (now - lastBoxMs < 15_000) return
            lastBoxMs = now
            file(context, app, box)
            // Android's own box is already on screen: nothing to add to it.
            return
        }
        if (pkg.isNullOrBlank() || pkg in NOT_APPS) return
        val home = pkg == context.packageName
        if (home && className?.contains("MainActivity") != true) return
        val was = front
        if (home) {
            front = null
            if (was == null) return
            val since = frontSinceMs
            stopLoading(null)
            if (now - lastBoxMs > 15_000 && isOwnersApp(context, was) && closedByItself(since, now, RemoteButtonService.lastKeyMs, screenChangedMs, ownMoveMs, homeKeyKnown(context))) {
                file(context, was, Trouble.CLOSED)
                Notices.tell(context, "closed:$was", "${label(context, was)} अपने-आप बंद हो गया।${if (isLow(context)) " TV की memory कम पड़ गई थी।" else ""}", Notices.Level.SOON)
            }
            if (now - since >= 60_000) handler.postDelayed({ if (front == null) noteMemoryAfter(context, was) }, 8_000L)
        } else if (pkg != was) {
            front = pkg
            frontSinceMs = now
            lastUsedPkg = pkg
            SelfRegret.onOpened(context, pkg, now)
        }
    }

    private fun memory(context: Context) = ActivityManager.MemoryInfo().also { (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(it) }
    private fun isLow(context: Context) = memory(context).lowMemory
    private fun noteMemoryAfter(context: Context, pkg: String) {
        val mi = memory(context)
        change(context, pkg) { it.left(mi.availMem / (1024 * 1024), mi.lowMemory) }
    }

    /** Called by the media listener whenever playing, loading or paused changes. */
    fun onPlayback(context: Context, pkg: String?, state: Int?) {
        val app = context.applicationContext
        handler.post {
            val loading = state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING
            if (!loading || pkg == null || pkg != front) { stopLoading(app); return@post }
            if (loadingPkg == pkg) return@post
            loadingPkg = pkg
            loadingSinceMs = System.currentTimeMillis()
            handler.postDelayed(longLoading.also { it.context = app }, STUCK_MS)
        }
    }

    private const val STUCK_MS = 45_000L
    private const val SLOW_LATENCY_MS = 900

    private class LongLoading : Runnable {
        var context: Context? = null
        override fun run() { context?.let { stuck(it) } }
    }
    private val longLoading = LongLoading()

    private fun stopLoading(context: Context?) {
        handler.removeCallbacks(longLoading)
        val pkg = loadingPkg
        loadingPkg = null
        // Loaded after all, but only after a long wait.
        if (context != null && pkg != null && System.currentTimeMillis() - loadingSinceMs in 20_000 until STUCK_MS) file(context, pkg, Trouble.STALL)
    }

    /** Still loading after 45 seconds: find out whether it is the internet or the app, and say so. */
    private fun stuck(context: Context) {
        val pkg = loadingPkg ?: return
        val name = label(context, pkg)
        scope.launch {
            val net = NetHealth.measure(latencyOnly = true)
            if (loadingPkg != pkg) return@launch
            when {
                net == null -> {
                    file(context, pkg, Trouble.NET)
                    Notices.tell(context, "net", "Internet नहीं आ रहा, इसलिए $name रुका हुआ है।", Notices.Level.NOW)
                }
                net.latencyMs > SLOW_LATENCY_MS -> {
                    file(context, pkg, Trouble.NET)
                    Notices.tell(context, "net", "Internet अभी बहुत धीमा है, इसलिए $name रुका हुआ है।", Notices.Level.NOW)
                }
                else -> {
                    file(context, pkg, Trouble.STALL)
                    AppDoctor.offerRestart(context, pkg, name) { loadingPkg == pkg }
                }
            }
        }
    }

    /** Whether [pkg] is in front and not stuck loading. */
    fun isFine(pkg: String): Boolean = front == pkg && loadingPkg != pkg
}

/**
 * Apps closed to free memory and opened again soon after: closing them only made them slow to
 * start. After three such times in a row the app is left alone.
 */
object SelfRegret {
    private const val FILE_NAME = "agent_regrets.json"
    private const val SOON_MS = 10 * 60_000L
    private const val ENOUGH = 3
    private val lock = Any()
    @Volatile private var closedAtMs = 0L
    @Volatile private var closed: Set<String> = emptySet()

    /** Counts in a row: back within 10 minutes adds one, back later starts over. */
    fun next(count: Int, sinceClosedMs: Long): Int = if (sinceClosedMs in 0..SOON_MS) count + 1 else 0

    fun onClosed(pkgs: Set<String>, now: Long = System.currentTimeMillis()) { closed = pkgs; closedAtMs = now }

    fun onOpened(context: Context, pkg: String, now: Long) {
        if (pkg !in closed) return
        closed = closed - pkg
        synchronized(lock) {
            val root = AgentStore.load(context.filesDir, FILE_NAME)
            root.put(pkg, next(root.optInt(pkg), now - closedAtMs))
            AgentStore.save(context.filesDir, FILE_NAME, root)
        }
    }

    fun leaveAlone(context: Context): Set<String> = synchronized(lock) {
        val root = AgentStore.load(context.filesDir, FILE_NAME)
        root.keys().asSequence().filter { root.optInt(it) >= ENOUGH }.toSet()
    }
}
