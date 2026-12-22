package com.liquidtv.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/**
 * Closes one stuck app the way the owner would by hand: its page in the TV's Settings, "Force stop",
 * "OK". From Android 14 on this is the only way left to an app. Runs only after the owner said yes
 * ([com.liquidtv.launcher.data.AppDoctor]).
 */
object ForceStop {

    private const val TAG = "LiquidTV_ForceStop"
    private const val SETTINGS = "com.android.tv.settings"
    private const val GIVE_UP_MS = 12_000L
    private const val BETWEEN_PRESSES_MS = 1_500L
    private const val MAX_PRESSES = 2

    enum class Result { CLOSED, NOT_CLOSED, OWNER_TOOK_OVER }

    // ---------- rules (unit-tested) ----------

    /** The words on this TV's own Settings pages, in its language. */
    data class Words(val forceStop: String, val warning: String, val ok: String)

    enum class Press { FORCE_STOP, OK, NOTHING }

    /**
     * What to press on a Settings page showing [texts]. Only on the page of the right app, and "OK"
     * only beside the force-stop warning: "Uninstall" and "Clear data" ask with the same OK button.
     */
    fun next(texts: Collection<String>, appName: String, w: Words): Press {
        fun shows(s: String) = texts.any { it.trim().equals(s.trim(), ignoreCase = true) }
        return when {
            appName.isBlank() || !shows(appName) -> Press.NOTHING
            shows(w.warning) -> if (shows(w.ok)) Press.OK else Press.NOTHING
            shows(w.ok) -> Press.NOTHING
            shows(w.forceStop) -> Press.FORCE_STOP
            else -> Press.NOTHING
        }
    }

    // ---------- on the TV ----------

    /** Null when this TV's Settings has no such page or the remote-button service is off. */
    private fun words(context: Context): Words? = try {
        val res = context.packageManager.getResourcesForApplication(SETTINGS)
        fun text(name: String) = res.getIdentifier(name, "string", SETTINGS).takeIf { it != 0 }?.let { res.getString(it) }
        val stop = text("device_apps_app_management_force_stop")
        val warning = text("device_apps_app_management_force_stop_desc")
        if (stop.isNullOrBlank() || warning.isNullOrBlank()) null else Words(stop, warning, context.getString(android.R.string.ok))
    } catch (_: Exception) {
        null
    }

    fun isPossible(context: Context): Boolean = RemoteButtonService.service() != null && words(context) != null

    private fun isStopped(context: Context, pkg: String): Boolean = try {
        context.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
    } catch (_: Exception) {
        false
    }

    /** Call on the main thread. A key press of the owner ends it at once: they took over. */
    suspend fun run(context: Context, pkg: String): Result {
        val svc = RemoteButtonService.service() ?: return Result.NOT_CLOSED
        val w = words(context) ?: return Result.NOT_CLOSED
        if (pkg == context.packageName || pkg == SETTINGS) return Result.NOT_CLOSED
        val name = try {
            context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
        } catch (_: Exception) {
            return Result.NOT_CLOSED
        }
        // The press that answered the question is still ending.
        delay(700)
        val startMs = System.currentTimeMillis()
        try {
            // No history: the page is gone as soon as the app opens over it.
            svc.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)).setPackage(SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        } catch (e: Exception) {
            Log.w(TAG, "No app page for $pkg: ${e.message}")
            return Result.NOT_CLOSED
        }
        val presses = HashMap<Press, Int>()
        var lastPressMs = 0L
        while (System.currentTimeMillis() - startMs < GIVE_UP_MS) {
            delay(250)
            if (isStopped(context, pkg)) { Log.i(TAG, "Closed $pkg"); return Result.CLOSED }
            if (RemoteButtonService.lastKeyMs > startMs) { Log.i(TAG, "The owner took over"); return Result.OWNER_TOOK_OVER }
            if (System.currentTimeMillis() - lastPressMs < BETWEEN_PRESSES_MS) continue
            val nodes = svc.nodesOf(SETTINGS)
            val press = next(nodes.flatMap { textsOf(it) }, name, w)
            if (press == Press.NOTHING) continue
            if ((presses[press] ?: 0) >= MAX_PRESSES) break
            val label = if (press == Press.OK) w.ok else w.forceStop
            val button = nodes.filter { n -> textsOf(n).any { it.equals(label.trim(), ignoreCase = true) } }.firstNotNullOfOrNull { clickable(it) } ?: continue
            presses[press] = (presses[press] ?: 0) + 1
            lastPressMs = System.currentTimeMillis()
            Log.i(TAG, "Press $press for $pkg: ${button.performAction(AccessibilityNodeInfo.ACTION_CLICK)}")
        }
        Log.w(TAG, "Could not close $pkg, pressed $presses")
        return Result.NOT_CLOSED
    }

    /** A description can hold several lines of the page in one. */
    private fun textsOf(n: AccessibilityNodeInfo): List<String> =
        listOfNotNull(n.text?.toString()) .plus(n.contentDescription?.toString()?.split("\n").orEmpty()).map { it.trim() }.filter { it.isNotEmpty() }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = node
        repeat(6) {
            val cur = n ?: return null
            if (cur.isClickable && cur.isEnabled) return cur
            n = cur.parent
        }
        return null
    }
}
