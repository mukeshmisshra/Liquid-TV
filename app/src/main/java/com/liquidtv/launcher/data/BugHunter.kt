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

    data class Issue(val id: String, val text: String, val autoFix: String?)

    data class ScanResult(val issues: List<Issue>, val healthy: List<String>) {
        fun reportText(): String = buildString {
            if (issues.isEmpty()) append("- No bugs found this scan.\n")
            issues.forEach { append("- BUG ${it.id}: ${it.text}${it.autoFix?.let { f -> " (safe fix: $f)" } ?: " (needs a code change)"}\n") }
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
        val codes = p.getString("voice_codes", "").orEmpty().split(',').filter { it.isNotBlank() }.takeLast(19) + code.toString()
        p.edit().putInt("voice_errors", p.getInt("voice_errors", 0) + 1).putString("voice_codes", codes.joinToString(",")).apply()
    }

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
            // Switched off on purpose (by the user or the TV): not ours to turn back on.
            else -> issues.add(Issue("REMOTE_SERVICE_OFF", "remote-button service is switched off in accessibility settings", null))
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
        if (PictureTuning.isManaged(mode) && settled && !AutoPictureMode.popupOpen) {
            val drift = PictureTuning.drift(context, mode)
            if (drift.isEmpty()) ok.add("picture tuning") else
                issues.add(Issue("PICTURE_DRIFT", "picture mode $mode values changed by the TV: ${drift.take(4).joinToString(", ")}", "REAPPLY_PICTURE_TUNING"))
        }

        // 4. Mic permission and Gemini key.
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ok.add("mic permission")
        else issues.add(Issue("MIC_PERMISSION", "microphone permission is not granted, voice commands cannot work", null))
        if (prefs.getGeminiApiKey().isBlank()) issues.add(Issue("NO_GEMINI_KEY", "Gemini API key is missing, Gemini answers and agents run offline only", null))

        // 5. Real mic failures since the last scan.
        val sp = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val voiceErrors = sp.getInt("voice_errors", 0)
        if (voiceErrors >= 3) issues.add(Issue("VOICE_ERRORS", "$voiceErrors mic errors since last scan (codes ${sp.getString("voice_codes", "")}; 2=network 4=server 8=busy 9=permission 11=disconnected)", null))
        else ok.add("voice")
        sp.edit().putInt("voice_errors", 0).putString("voice_codes", "").apply()

        // 6. App crashes not yet reviewed.
        val crashes = unreviewedCrashes(context)
        if (crashes.isNotEmpty()) issues.add(Issue("APP_CRASH", "${crashes.size} app crash(es): ${crashes.takeLast(3).joinToString(" | ")}", "MARK_CRASHES_REVIEWED"))
        else ok.add("no crashes")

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
    suspend fun flipRemoteService(context: Context): Boolean = withContext(NonCancellable) {
        repairInterruptedFlip(context)
        val cr = context.contentResolver
        val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val p = context.getSharedPreferences(A11Y_PREFS, Context.MODE_PRIVATE)
        try {
            val current = Settings.Secure.getString(cr, key).orEmpty()
            if (!current.contains("${context.packageName}/")) return@withContext false
            p.edit().putString(KEY_A11Y_BEFORE_FLIP, current).commit()
            Settings.Secure.putString(cr, key, current.split(':').filterNot { it.startsWith("${context.packageName}/") }.joinToString(":"))
            delay(800)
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
                    if (!flipRemoteService(context)) return null
                    delay(3000)
                    if (RemoteButtonService.isBound()) "Remote service restarted" else "Remote service restart tried (still down)"
                }
                "REBIND_MEDIA_WATCH" -> {
                    if (MediaWatchService.connected) return null
                    MediaWatchService.ensureEnabled(context)
                    NotificationListenerService.requestRebind(ComponentName(context, MediaWatchService::class.java))
                    delay(4000)
                    // Android may keep it unbound until a reboot or an adb "cmd notification allow_listener".
                    if (MediaWatchService.connected) "Media listener rebound" else "Media listener re-enabled (still down)"
                }
                "REAPPLY_PICTURE_TUNING" -> {
                    val mode = PictureTuning.currentMode(context)
                    if (!PictureTuning.isManaged(mode) || AutoPictureMode.popupOpen || PictureTuning.drift(context, mode).isEmpty()) return null
                    PictureTuning.applyFor(context, mode)
                    "Picture tuning restored (mode $mode)"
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
