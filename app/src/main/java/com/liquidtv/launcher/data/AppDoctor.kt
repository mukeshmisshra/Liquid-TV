package com.liquidtv.launcher.data

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.liquidtv.launcher.ForceStop
import com.liquidtv.launcher.Notices
import com.liquidtv.launcher.RemoteButtonService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Closes a stuck app and opens it again, the way the owner would by hand; asks first until trusted. */
object AppDoctor {

    private const val TAG = "LiquidTV_AppDoctor"
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    /** When each app was last restarted: one app's restart says nothing about another. */
    private val restartedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** [stillStuck] is asked again when the answer comes: by then the app may have caught up. */
    fun offerRestart(context: Context, pkg: String, name: String, stillStuck: () -> Boolean) {
        // Restarted a moment ago and stuck again: doing it over will not help.
        if (System.currentTimeMillis() - (restartedAt[pkg] ?: 0L) < 15 * 60_000L) {
            Notices.tell(context, "stuck:$pkg", "$name दोबारा खोलने पर भी अटका हुआ है। Internet ठीक है, गड़बड़ी app की तरफ़ से लगती है।", Notices.Level.NOW)
            return
        }
        // Going Home and back would only show the same stuck app again, so don't offer it.
        if (!TvSenses.canCloseApps && !ForceStop.isPossible(context)) {
            Notices.tell(context, "stuck:$pkg", "$name अटका हुआ है, जबकि internet ठीक है। Back दबाकर बाहर आएँ और दोबारा खोलें।", Notices.Level.NOW)
            return
        }
        when (Consent.next(context, Consent.Topic.RESTART_APP)) {
            Consent.Next.LEAVE -> Notices.tell(context, "stuck:$pkg", "$name अटका हुआ है, जबकि internet ठीक है।", Notices.Level.NOW)
            Consent.Next.DO_IT -> {
                Notices.tell(context, "restart:$pkg:${System.currentTimeMillis()}", "$name अटक गया था, दोबारा खोल रहे हैं।", Notices.Level.NOW)
                restart(context, pkg)
            }
            Consent.Next.ASK -> Notices.ask(context, Consent.Topic.RESTART_APP, "$name अटक गया है। बंद करके दोबारा खोलें?", overShow = true, stillTrue = stillStuck) { restart(context, pkg) }
        }
    }

    fun restart(context: Context, pkg: String) {
        restartedAt[pkg] = System.currentTimeMillis()
        scope.launch {
            AppWatch.ownMoveMs = System.currentTimeMillis()
            if (TvSenses.canCloseApps) {
                if (!RemoteButtonService.goHome()) return@launch
                // Android closes an app only once it is no longer in front.
                delay(1_500)
                (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.killBackgroundProcesses(pkg)
                delay(700)
            } else when (ForceStop.run(context, pkg)) {
                ForceStop.Result.CLOSED -> delay(500)
                ForceStop.Result.OWNER_TOOK_OVER -> return@launch
                ForceStop.Result.NOT_CLOSED -> {
                    open(context, pkg)
                    AgentBrain.recordAction(context, "RESTART_APP", false)
                    Notices.tell(context, "notclosed:$pkg", "${AppWatch.label(context, pkg)} बंद नहीं हो पाया। Back दबाकर बाहर आएँ और दोबारा खोलें।", Notices.Level.NOW)
                    return@launch
                }
            }
            AppWatch.ownMoveMs = System.currentTimeMillis()
            open(context, pkg)
            // Three minutes later: did it help?
            delay(3 * 60_000L)
            val ok = AppWatch.isFine(pkg)
            AgentBrain.recordAction(context, "RESTART_APP", ok)
            if (ok) {
                TrustRecord.add(context, TrustRecord.What.FIXED)
                AgentNotebook.recordDone(context, "Restarted stuck app: ${AppWatch.label(context, pkg)}", author = "Friday")
            }
            Log.i(TAG, "Restarted $pkg, fine after 3 min: $ok")
        }
    }

    fun open(context: Context, pkg: String): Boolean {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return false
        return try {
            AppWatch.ownMoveMs = System.currentTimeMillis()
            // From the service: Android lets an accessibility service open apps from the background.
            (RemoteButtonService.context() ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }
}
