package com.liquidtv.launcher.data

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import com.liquidtv.launcher.AutoPictureMode
import com.liquidtv.launcher.MediaWatchService
import com.liquidtv.launcher.PictureTuning
import com.liquidtv.launcher.RemoteButtonService
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Friday's bug-hunting toolkit: records the app's own crashes and voice errors, scans the TV for
 * known broken states, and holds the safe fixes Friday may choose from.
 * Fixes only change runtime state (services, settings this app owns); they never touch user data.
 */
object BugHunter {

    private const val CRASH_FILE = "bug_crashes.json"
    private const val PICTURE_REPEAT_WINDOW_MS = 6 * 3600_000L
    private const val PICTURE_MAX_REPEATS = 3
    const val LOW_STORAGE_MB = 700L
    private const val DAY_MS = 24 * 3600_000L
    private const val STATE_PREFS = "bug_hunter"
    private const val MAX_CRASHES = 10
    private val lock = Any()
    @Volatile private var crashRecorderInstalled = false

    /** Safe fixes Friday can pick, with what each one does (shown to Gemini). */
    val FIXES = linkedMapOf(
        "REVIVE_REMOTE_SERVICE" to "restart the remote-button accessibility service (mic key, picture popup, auto picture mode)",
        "REBIND_MEDIA_WATCH" to "re-enable and rebind the media listener that tells Auto picture mode what is playing",
        "REAPPLY_PICTURE_TUNING" to "rewrite the expert picture values for the current picture mode",
        "MARK_CRASHES_REVIEWED" to "mark the recorded crashes as seen after noting them for a code fix"
    )

    /** [partnerJob]: a Jarvis job (AgentTeam.JARVIS_JOBS) that deals with this bug. */
    data class Issue(val id: String, val text: String, val autoFix: String?, val partnerJob: String? = null)

    data class ScanResult(val issues: List<Issue>, val healthy: List<String>) {
        fun reportText(): String = buildString {
            if (issues.isEmpty()) append("- No bugs found this scan.\n")
            issues.forEach {
                val how = it.autoFix?.let { f -> " (safe fix: $f)" }
                    ?: it.partnerJob?.let { j -> " (Jarvis job: $j)" }
                    ?: " (needs a code change)"
                append("- BUG ${it.id}: ${it.text}$how\n")
            }
            if (healthy.isNotEmpty()) append("- Checked OK: ${healthy.joinToString(", ")}\n")
        }
    }

    // ---------- recorders ----------

    /** Keeps the last crashes of this app in a file Friday reads next cycle. Chains to the old handler. */
    fun installCrashRecorder(context: Context) {
        if (crashRecorderInstalled) return
        crashRecorderInstalled = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                synchronized(lock) {
                    val f = File(app.filesDir, CRASH_FILE)
                    val arr = try { JSONArray(f.readText()) } catch (_: Exception) { JSONArray() }
                    val where = e.stackTrace.firstOrNull { it.className.startsWith("com.liquidtv") } ?: e.stackTrace.firstOrNull()
                    arr.put(JSONObject().apply {
                        put("at", System.currentTimeMillis())
                        put("thread", thread.name)
                        put("error", "${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}")
                        put("where", where?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }.orEmpty())
                    })
                    while (arr.length() > MAX_CRASHES) arr.remove(0)
                    f.writeText(arr.toString())
                }
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Called by the Gemini overlay for real mic failures (not plain silence). */
    fun recordVoiceError(context: Context, code: Int) {
        if (code == 6 || code == 7) return // speech timeout / no match = user said nothing
        val p = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val log = p.getString("voice_log", "").orEmpty().split(',').filter { it.isNotBlank() }.takeLast(19) + "${System.currentTimeMillis()}:$code"
        p.edit().putString("voice_log", log.joinToString(",")).remove("voice_errors").remove("voice_codes").apply()
    }

    /**
     * The mic failures of the last 24 hours as one line with their likely cause, or null under 3.
     * They used to be counted per scan, so three in 15 minutes were needed to be noticed at all.
     */
    fun voiceTrouble(log: String, now: Long): String? {
        val codes = log.split(',').mapNotNull { e -> e.split(':').takeIf { it.size == 2 }?.let { (t, c) -> (t.toLongOrNull() ?: 0L) to (c.toIntOrNull() ?: 0) } }
            .filter { now - it.first in 0..DAY_MS }.map { it.second }
        if (codes.size < 3) return null
        fun kind(c: Int) = when (c) {
            1, 2 -> "the internet was slow or cut off"
            4, 11 -> "Google's speech service did not answer"
            8 -> "another app was using the mic"
            9 -> "mic permission is missing"
            3 -> "the mic gave no sound"
            else -> "the speech app failed"
        }
        val (why, n) = codes.groupingBy { kind(it) }.eachCount().maxByOrNull { it.value }!!.toPair()
        return "${codes.size} mic errors in 24h; $n of them because $why"
    }

    // ---------- what Android recorded about this app ----------

    /** One end of the app as Android saw it. [visible]: the owner was using it or it was serving them. */
    data class Exit(val atMs: Long, val kind: Kind, val visible: Boolean) { enum class Kind { FROZE, NATIVE_CRASH, LOW_RAM, OTHER } }

    /**
     * Freezes, native crashes and low-memory kills never reach the crash recorder above; Android keeps
     * them in the app's exit history. Closing it once to free RAM is normal on a 1 GB TV, three times
     * a day is not.
     */
    fun exitIssues(exits: List<Exit>, now: Long): List<Issue> {
        val day = exits.filter { now - it.atMs in 0..DAY_MS }
        val out = mutableListOf<Issue>()
        val froze = day.count { it.kind == Exit.Kind.FROZE }
        if (froze > 0) out += Issue("APP_FROZE", "LiquidTV stopped responding $froze time(s) in 24h and Android closed it", null)
        val native = day.count { it.kind == Exit.Kind.NATIVE_CRASH }
        if (native > 0) out += Issue("APP_CRASH", "$native native crash(es) of LiquidTV in 24h", null)
        val lowRam = day.count { it.kind == Exit.Kind.LOW_RAM && it.visible }
        if (lowRam >= 3) out += Issue("APP_KILLED_LOW_RAM", "Android closed LiquidTV $lowRam times in 24h to free RAM", null, "TRIM_RAM_SOFT")
        return out
    }

    private fun recentExits(context: Context): List<Exit> {
        if (android.os.Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.getHistoricalProcessExitReasons(context.packageName, 0, 16).map {
                val kind = when (it.reason) {
                    android.app.ApplicationExitInfo.REASON_ANR -> Exit.Kind.FROZE
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> Exit.Kind.NATIVE_CRASH
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> Exit.Kind.LOW_RAM
                    else -> Exit.Kind.OTHER
                }
                Exit(it.timestamp, kind, it.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** What was measurably going on just now, for the case file. */
    fun currentCause(context: Context): BugLedger.Cause {
        val updated = try { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime } catch (_: Exception) { 0L }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        return BugLedger.causeOf(System.currentTimeMillis() - updated, android.os.SystemClock.elapsedRealtime(), mi.lowMemory)
    }

    /**
     * Whether an open note about a bug that this scan no longer sees is really finished. A crash is
     * only marked as seen, not fixed, so its note stays until an update of the app came after it (or
     * for a week); it used to vanish 15 minutes later as if it were solved.
     */
    fun isNoteFinished(id: String, notedAt: Long, appUpdatedAt: Long, now: Long): Boolean =
        if (id != "APP_CRASH" && id != "APP_FROZE") true
        else notedAt == 0L || appUpdatedAt > notedAt || now - notedAt > 7 * DAY_MS

    // ---------- scan ----------

    fun scan(context: Context, prefs: PrefsManager): ScanResult {
        val issues = mutableListOf<Issue>()
        val ok = mutableListOf<String>()
        val cr = context.contentResolver

        // 1. Remote-button service (mic key, picture popup, Auto mode all depend on it).
        val a11yListed = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .contains("${context.packageName}/")
        when {
            RemoteButtonService.isBound() -> ok.add("remote service")
            a11yListed -> issues.add(Issue("REMOTE_SERVICE_DEAD", "remote-button service is enabled but not running (crashed or killed)", "REVIVE_REMOTE_SERVICE"))
            else -> issues.add(Issue("REMOTE_SERVICE_OFF", "remote-button service is switched off in accessibility settings", "REVIVE_REMOTE_SERVICE"))
        }

        // 2. Media listener for Auto picture mode.
        val me = ComponentName(context, MediaWatchService::class.java).flattenToString()
        val listenerOn = Settings.Secure.getString(cr, "enabled_notification_listeners").orEmpty().split(':').contains(me)
        when {
            listenerOn && MediaWatchService.connected -> ok.add("media listener")
            listenerOn -> issues.add(Issue("MEDIA_WATCH_UNBOUND", "media listener is enabled but not connected, Auto picture mode cannot see titles", "REBIND_MEDIA_WATCH"))
            else -> issues.add(Issue("MEDIA_WATCH_OFF", "media listener is not enabled, Auto picture mode cannot see titles", "REBIND_MEDIA_WATCH"))
        }

        // 3. Picture values drifted from the chosen tuning (skip while the mode is changing or the popup is open).
        val mode = PictureTuning.currentMode(context)
        val settled = System.currentTimeMillis() - PictureTuning.lastModeChangeMs > 15_000L
        // Not while the TV sleeps: the evening steps stand still then and are caught up on switching on,
        // which looked like a fault here and was counted as a repair.
        val screenOn = (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false
        if (screenOn && PictureTuning.isManaged(mode) && settled && !AutoPictureMode.popupOpen) {
            val drift = PictureTuning.drift(context, mode)
            val repeats = AgentBrain.recentRuns(context, "FRIDAY_REAPPLY_PICTURE_TUNING", PICTURE_REPEAT_WINDOW_MS)
            if (drift.isEmpty()) PictureTuning.lastCleanScanMs = System.currentTimeMillis()
            val visited = drift.isNotEmpty() &&
                PictureTuning.ownerChanged(RemoteButtonService.lastSettingsKeyMs, PictureTuning.lastApplyMs, PictureTuning.lastCleanScanMs)
            val adopted = if (visited) PictureTuning.adoptOwnerValues(context, mode) else emptyList()
            // A settings visit that changed nothing of ours (only night values were left over) is a plain drift.
            val owner = adopted.isNotEmpty()
            adopted.forEach { AgentNotebook.recordDone(context, "Kept owner's picture choice (mode $mode): $it", author = "Friday") }
            when {
                drift.isEmpty() -> ok.add("picture tuning")
                // Changed by the owner in the TV's settings: theirs to keep, not a bug.
                owner -> ok.add("picture tuning (owner's choice kept)")
                // Put back 3 times in 6 hours and changed again: something (the user or the TV's own
                // picture engine) keeps changing it. Stop fighting it every cycle; try again later.
                repeats >= PICTURE_MAX_REPEATS -> issues.add(Issue("PICTURE_DRIFT_REPEATING",
                    "picture mode $mode values keep changing (${drift.take(3).joinToString(", ")}); restored $repeats times in 6h, paused re-applying so the owner's own changes are not overridden", null))
                else -> issues.add(Issue("PICTURE_DRIFT", "picture mode $mode values changed by the TV: ${drift.take(4).joinToString(", ")}", "REAPPLY_PICTURE_TUNING"))
            }
        }

        // 3b. Storage and memory pressure: Jarvis's area, so Friday hands the job to him.
        try {
            val st = android.os.StatFs(context.filesDir.absolutePath)
            val freeMb = st.availableBytes / (1024L * 1024L)
            if (freeMb < LOW_STORAGE_MB) issues.add(Issue("LOW_STORAGE", "only ${freeMb}MB storage free; apps and updates can fail", null, "SWEEP_STALE_CACHE"))
            else {
                ok.add("storage")
                // Seen coming, from one reading a day.
                AgentBrain.storageDaysLeft(context, LOW_STORAGE_MB)?.let { days ->
                    issues.add(Issue("STORAGE_FILLING", "at the present rate storage runs low in $days days (${freeMb}MB free now)", null, "SWEEP_STALE_CACHE"))
                }
            }
        } catch (_: Exception) {
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        if (mi.lowMemory) issues.add(Issue("LOW_RAM", "Android reports low memory (${mi.availMem / (1024L * 1024L)}MB free); apps may restart", null, "TRIM_RAM_SOFT"))

        // 3c. Wi-Fi up but no working internet: ask Jarvis to re-apply the Wi-Fi keep-alive.
        //     (DNS settings are the owner's and are never changed.)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) issues.add(Issue("WIFI_NO_INTERNET", "Wi-Fi is connected but the internet check fails", null, "KEEP_WIFI_AWAKE"))
        else if (caps != null) ok.add("internet")

        // 4. Mic permission and Gemini key.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ok.add("mic permission")
        else issues.add(Issue("MIC_PERMISSION", "microphone permission is not granted, voice commands cannot work", null))
        if (prefs.getGeminiApiKey().isBlank()) issues.add(Issue("NO_GEMINI_KEY", "Gemini API key is missing, Gemini answers and agents run offline only", null))

        // 5. Real mic failures in the last 24 hours.
        val sp = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val voice = voiceTrouble(sp.getString("voice_log", "").orEmpty(), System.currentTimeMillis())
        if (voice != null) issues.add(Issue("VOICE_ERRORS", voice, null)) else ok.add("voice")

        // 6. App crashes not yet reviewed.
        val crashes = unreviewedCrashes(context)
        if (crashes.isNotEmpty()) issues.add(Issue("APP_CRASH", "${crashes.size} app crash(es): ${crashes.takeLast(3).joinToString(" | ")}", "MARK_CRASHES_REVIEWED"))
        else ok.add("no crashes")

        // 7. Freezes, native crashes and low-memory kills, from Android's own record.
        val exits = exitIssues(recentExits(context), System.currentTimeMillis()).filter { e -> issues.none { it.id == e.id } }
        if (exits.isEmpty()) ok.add("no freezes") else issues.addAll(exits)

        // 8. Other apps that keep hanging or closing by themselves.
        val now = System.currentTimeMillis()
        val troubled = AppWatch.troubled(AppWatch.all(context), now)
        if (troubled.isEmpty()) ok.add("other apps")
        else issues.add(Issue("APP_TROUBLE", troubled.take(2).joinToString("; ") { c ->
            "[${AppWatch.label(context, c.pkg)}] hung ${c.recent(now, AppWatch.Trouble.HANG)}x, closed by itself ${c.recent(now, AppWatch.Trouble.CLOSED, AppWatch.Trouble.CRASH)}x, stuck loading ${c.recent(now, AppWatch.Trouble.STALL)}x in 7 days"
        }, null))

        // 9. Readings far from what is normal for this TV, whatever the reason: one safe experiment
        //    at a time, the next only once the last one was seen not to help.
        val odd = Normal.open(context)
        if (odd.isEmpty()) ok.add("nothing unusual")
        odd.forEach { o ->
            val waiting = o.trials.any { it.helped == null }
            issues.add(Issue(o.measure.bugId, o.describe(), null, if (waiting) null else o.nextWay()))
        }

        return ScanResult(issues, ok)
    }

    private fun unreviewedCrashes(context: Context): List<String> = synchronized(lock) {
        val since = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).getLong("crashes_seen_at", 0L)
        val arr = try { JSONArray(File(context.filesDir, CRASH_FILE).readText()) } catch (_: Exception) { return emptyList() }
        val fmt = SimpleDateFormat("dd MMM hh:mm a", Locale.ENGLISH)
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { it.optLong("at") > since }
            .map { "${fmt.format(Date(it.optLong("at")))} ${it.optString("error")} at ${it.optString("where")}" }
    }

    // ---------- fixes ----------

    private const val A11Y_PREFS = "liquidtv_a11y"
    private const val KEY_A11Y_BEFORE_FLIP = "enabled_services_before_flip"

    /**
     * Turns LiquidTV's accessibility service off and on again: after an update Android can leave it
     * "crashed" and unbound. Only LiquidTV's own entry is removed (other apps' services stay on), and
     * the flip always finishes: cut off half-way (the launcher closing during the pause), it left the
     * remote service off for good. The list is saved first, so a flip cut off by the process dying is
     * put right by [repairInterruptedFlip] on the next try. False when the service isn't enabled.
     */
    suspend fun flipRemoteService(context: Context, pauseMs: Long = 800): Boolean = withContext(NonCancellable) {
        repairInterruptedFlip(context)
        val cr = context.contentResolver
        val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val p = context.getSharedPreferences(A11Y_PREFS, Context.MODE_PRIVATE)
        try {
            val current = Settings.Secure.getString(cr, key).orEmpty()
            if (!current.contains("${context.packageName}/")) return@withContext false
            p.edit().putString(KEY_A11Y_BEFORE_FLIP, current).commit()
            Settings.Secure.putString(cr, key, current.split(':').filterNot { it.startsWith("${context.packageName}/") }.joinToString(":"))
            delay(pauseMs)
            Settings.Secure.putString(cr, key, current)
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            p.edit().remove(KEY_A11Y_BEFORE_FLIP).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** A flip cut off by the process dying (LiquidTV's entry still missing): put the saved entries back. */
    fun repairInterruptedFlip(context: Context) {
        val p = context.getSharedPreferences(A11Y_PREFS, Context.MODE_PRIVATE)
        val saved = p.getString(KEY_A11Y_BEFORE_FLIP, null) ?: return
        try {
            val cr = context.contentResolver
            val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            val current = Settings.Secure.getString(cr, key).orEmpty()
            if (!current.contains("${context.packageName}/")) {
                val merged = (current.split(':') + saved.split(':')).filter { it.isNotBlank() }.distinct().joinToString(":")
                Settings.Secure.putString(cr, key, merged)
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
        } catch (_: Exception) {
        }
        p.edit().remove(KEY_A11Y_BEFORE_FLIP).apply()
    }

    /** Runs one safe fix; returns a short line for the notebook, or null if it does not apply. */
    suspend fun applyFix(context: Context, fix: String): String? {
        val cr = context.contentResolver
        return try {
            when (fix) {
                "REVIVE_REMOTE_SERVICE" -> {
                    if (RemoteButtonService.isBound()) return null
                    if (!flipRemoteService(context) && !RemoteButtonService.ensureEnabled(context)) return null
                    RemoteButtonService.ensureEnabled(context)
                    delay(3000)
                    if (!RemoteButtonService.isBound()) {
                        // Second way: a longer pause between off and on; a busy TV can miss the short one.
                        flipRemoteService(context, pauseMs = 3_000)
                        delay(4000)
                    }
                    if (RemoteButtonService.isBound()) "Remote service restarted" else "Remote service restart tried (still down)"
                }
                "REBIND_MEDIA_WATCH" -> {
                    if (MediaWatchService.connected) return null
                    MediaWatchService.ensureEnabled(context)
                    val me = ComponentName(context, MediaWatchService::class.java)
                    NotificationListenerService.requestRebind(me)
                    delay(4000)
                    if (!MediaWatchService.connected) {
                        // Once more: a busy TV can miss the first ask. Never by switching the component off
                        // and on: Android may then drop its notification access, which only adb can give back.
                        NotificationListenerService.requestRebind(me)
                        delay(4000)
                    }
                    // Android may keep it unbound until a reboot or an adb "cmd notification allow_listener".
                    if (MediaWatchService.connected) "Media listener rebound" else "Media listener re-enabled (still down)"
                }
                "REAPPLY_PICTURE_TUNING" -> {
                    val mode = PictureTuning.currentMode(context)
                    if (!PictureTuning.isManaged(mode) || AutoPictureMode.popupOpen || PictureTuning.drift(context, mode).isEmpty()) return null
                    PictureTuning.applyFor(context, mode)
                    // The TV's picture engine may overwrite the values a moment later: look again.
                    delay(1500)
                    if (PictureTuning.drift(context, mode).isNotEmpty()) {
                        // Second way: once more, after the picture engine has had time to finish.
                        delay(3000)
                        PictureTuning.applyFor(context, mode)
                        delay(1500)
                    }
                    val left = PictureTuning.drift(context, mode)
                    if (left.isEmpty()) "Picture tuning restored (mode $mode)"
                    else "Picture tuning written (still down: ${left.take(2).joinToString(", ")})"
                }
                "MARK_CRASHES_REVIEWED" -> {
                    context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).edit()
                        .putLong("crashes_seen_at", System.currentTimeMillis()).apply()
                    "Crashes noted for a code fix"
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}
