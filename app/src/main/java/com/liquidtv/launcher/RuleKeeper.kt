package com.liquidtv.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.liquidtv.launcher.data.AppDoctor
import com.liquidtv.launcher.data.AppWatch
import com.liquidtv.launcher.data.Consent
import com.liquidtv.launcher.data.OwnerRules
import com.liquidtv.launcher.data.OwnerRules.Kind
import com.liquidtv.launcher.data.TeamRules
import com.liquidtv.launcher.data.TrustRecord
import com.liquidtv.launcher.data.TvGuardianAgent
import com.liquidtv.launcher.data.YouTubeAdSkip
import java.util.Calendar

/**
 * Carries out the owner's standing rules at their time. Runs inside the remote-button service, wakes
 * only when a rule is next due (and when the screen comes on), and never fights the owner: turning
 * the volume back up after a rule lowered it holds for that night.
 */
object RuleKeeper {

    private const val TAG = "LiquidTV_Rules"
    private const val MAX_WAIT_MIN = 15
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var service: Context? = null
    private var overruled: String? = null
    private val tick = Runnable { run() }

    /** How late a rule may still be carried out, in minutes: a reminder is worth hearing hours later. */
    fun graceMin(kind: Kind): Int = when (kind) { Kind.REMIND_AT -> 180; Kind.OPEN_APP_AT -> 10; else -> 5 }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                // The clock may have moved past a night, evening or morning change while the TV slept.
                Intent.ACTION_SCREEN_ON -> { RemoteButtonService.service()?.checkTimeOfDay(); AppWatch.onScreen(true); c?.let { YouTubeAdSkip.onScreen(it); TvGuardianAgent.onScreen(it, true) }; handler.removeCallbacks(tick); handler.postDelayed(tick, 6_000L) }
                Intent.ACTION_SCREEN_OFF -> { Notices.dropCountdowns(); AppWatch.onScreen(false); c?.let { YouTubeAdSkip.onScreen(it); TvGuardianAgent.onScreen(it, false) } }
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> refresh()
                VOLUME_CHANGED -> onVolumeChanged()
            }
        }
    }

    fun start(context: Context) {
        if (service != null) return
        service = context
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_TIME_CHANGED); addAction(Intent.ACTION_TIMEZONE_CHANGED); addAction(VOLUME_CHANGED)
        }
        try { androidx.core.content.ContextCompat.registerReceiver(context, receiver, f, androidx.core.content.ContextCompat.RECEIVER_EXPORTED) } catch (_: Exception) { }
        refresh()
    }

    fun stop(context: Context) {
        if (service !== context) return
        handler.removeCallbacksAndMessages(null)
        try { context.unregisterReceiver(receiver) } catch (_: Exception) { }
        service = null
    }

    /** Rules were added, changed or removed: look again now. */
    fun refresh() { handler.removeCallbacks(tick); handler.post(tick) }

    private fun nowMin(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

    private fun run() {
        val c = service ?: return
        val rules = OwnerRules.all(c)
        if (rules.isEmpty()) return // refresh() starts it again
        val day = TrustRecord.today()
        val min = nowMin()
        val on = (c.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
        for (r in rules) {
            if (!on) continue
            if (OwnerRules.isOver(r, day, min)) {
                // The TV was off all through its time: say so once rather than lose it.
                if (r.kind == Kind.REMIND_AT && r.lastRunDay < 0) Notices.tell(c, "rule:${r.id}", "TV बंद था, इसलिए यह याद नहीं दिला पाए: ${r.arg}", Notices.Level.OWNERS, showMs = 25_000L)
                OwnerRules.remove(c, r.id)
                continue
            }
            try {
                when (r.kind) {
                    Kind.VOLUME_MAX -> OwnerRules.windowDay(r, day, min)?.let { if (r.lastRunDay != it) lowerVolume(c, r, it) }
                    Kind.REMIND_AT, Kind.SLEEP_AT, Kind.OPEN_APP_AT -> if (OwnerRules.isDue(r, day, min, graceMin(r.kind))) {
                        OwnerRules.update(c, r.copy(lastRunDay = day))
                        Log.i(TAG, "Due: ${OwnerRules.describe(r)}")
                        carryOut(c, r)
                    }
                    Kind.KEEP_APP, Kind.NO_NOTICES -> Unit
                }
            } catch (e: Exception) {
                Log.w(TAG, "Rule ${r.id} failed: ${e.message}")
            }
        }
        // On the minute, so "10 बजे" is 10:00 and not 10:00:40.
        val wait = OwnerRules.minutesToNext(OwnerRules.all(c), min, MAX_WAIT_MIN) * 60_000L - System.currentTimeMillis() % 60_000L
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, wait.coerceAtLeast(1_000L) + 300L)
    }

    private fun carryOut(c: Context, r: OwnerRules.Rule) {
        when (r.kind) {
            Kind.REMIND_AT -> Notices.tell(c, "rule:${r.id}", "याद दिलाना था: ${r.arg}", Notices.Level.OWNERS, showMs = 25_000L)
            Kind.SLEEP_AT -> Notices.countdown(c, "rule:${r.id}", "आपके नियम के हिसाब से TV एक मिनट में बंद होगा।", "चालू रहने दो", 60_000L) { cancelled ->
                if (!cancelled) RemoteButtonService.sleepTv()
            }
            Kind.OPEN_APP_AT -> {
                if (AutoPictureMode.screenApp == r.arg) return
                val watching = TeamRules.isWatching(MediaWatchService.playbackRank, true)
                // Something else is playing: the owner decides, a rule does not cut a show off.
                if (watching) Notices.ask(c, Consent.Topic.OPEN_APP_NOW, "${r.label} खोलने का समय हो गया। अभी खोलें?", Notices.Level.OWNERS, overShow = true) { AppDoctor.open(c, r.arg) }
                else AppDoctor.open(c, r.arg)
            }
            else -> Unit
        }
    }

    // ---------- volume ----------

    private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    /** Set while and shortly after a rule moves the volume itself. */
    private var ownVolumeUntil = 0L

    private fun audio(c: Context) = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    /** The volume step for [percent] of [max]; never silent. */
    fun stepFor(percent: Int, max: Int): Int = (percent * max / 100).coerceIn(1, max)

    private fun lowerVolume(c: Context, r: OwnerRules.Rule, windowDay: Long) {
        val am = audio(c) ?: return
        // Muted: nothing to turn down yet. The rule stays due, so it still holds once the sound is back.
        if (am.isStreamMute(AudioManager.STREAM_MUSIC)) return
        OwnerRules.update(c, r.copy(lastRunDay = windowDay))
        val target = stepFor(r.value, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val now = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (now <= target) return
        overruled = null
        // Down in small steps, so a show does not suddenly go quiet.
        val steps = (now - 1 downTo target).toList()
        ownVolumeUntil = System.currentTimeMillis() + steps.size * 150L + 3_000L
        steps.forEachIndexed { i, v -> handler.postDelayed({ audio(c)?.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }, i * 150L) }
        Notices.tell(c, "rule:${r.id}:$windowDay", "आपके नियम के हिसाब से आवाज़ ${r.value}% कर दी।", Notices.Level.OWNERS, showMs = 6_000L)
    }

    /** The owner turned it back up: that holds for tonight, and three nights running mean the rule no longer fits. */
    private fun onVolumeChanged() {
        val c = service ?: return
        if (System.currentTimeMillis() < ownVolumeUntil) return
        val day = TrustRecord.today()
        val min = nowMin()
        for (r in OwnerRules.all(c)) {
            if (r.kind != Kind.VOLUME_MAX) continue
            val w = OwnerRules.windowDay(r, day, min) ?: continue
            val am = audio(c) ?: return
            // The sound came back on inside the rule's hours: now is the time for it.
            if (r.lastRunDay != w && !am.isStreamMute(AudioManager.STREAM_MUSIC)) refresh()
            if (r.lastRunDay != w || am.getStreamVolume(AudioManager.STREAM_MUSIC) <= stepFor(r.value, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))) continue
            val mark = "${r.id}:$w"
            if (overruled == mark) continue
            overruled = mark
            val n = if (r.overruledDay == w - 1) r.overruled + 1 else if (r.overruledDay == w) r.overruled else 1
            OwnerRules.update(c, r.copy(overruled = n, overruledDay = w))
            Log.i(TAG, "Volume rule overruled by the owner, $n nights in a row")
            if (n >= 3 && Consent.next(c, Consent.Topic.DROP_RULE) != Consent.Next.LEAVE) {
                Notices.ask(c, Consent.Topic.DROP_RULE, "आप तीन रात से आवाज़ वापस बढ़ा रहे हैं। आवाज़ कम करने वाला नियम हटा दें?", Notices.Level.OWNERS) { OwnerRules.remove(c, r.id) }
            }
        }
    }
}
