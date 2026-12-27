package com.liquidtv.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.liquidtv.launcher.data.Consent
import com.liquidtv.launcher.data.OwnerRules
import com.liquidtv.launcher.data.TeamRules
import com.liquidtv.launcher.data.TrustRecord
import java.util.Calendar

/**
 * What Jarvis and Friday show the owner without being asked, and the few questions they put to them.
 * Shown as a small card in the corner ([NoticePopup]); [Gate] decides when that is welcome.
 */
object Notices {

    private const val TAG = "LiquidTV_Notices"

    enum class Level {
        /** Explains something the owner is looking at right now (a show that won't load). */ NOW,
        /** Can wait until nothing is playing. */ SOON,
        /** The owner asked for it (a reminder, a rule of theirs). */ OWNERS
    }

    private class Item(
        val key: String, val text: String, val level: Level, val atMs: Long, val topic: Consent.Topic? = null, val overShow: Boolean = false,
        val stillTrue: () -> Boolean = { true }, val yesLabel: String = "हाँ", val noLabel: String = "नहीं", val showMs: Long = 9_000L,
        val countdown: Boolean = false, val onAnswer: ((Consent.Answer) -> Unit)? = null
    ) {
        /** The TV was switched off meanwhile: whatever the card was counting down to is off. */
        var calledOff = false
    }

    enum class Verdict { SHOW, WAIT, DROP }

    /** Rules of good manners (unit-tested). */
    object Gate {
        const val PER_DAY = 4
        private const val KEEP_MS = 30 * 60_000L
        private const val IDLE_MS = 5_000L

        /**
         * [question]: takes the remote's keys for a moment, so never while the owner is pressing them.
         * [shownToday]: unasked cards so far today. [ageMs]: how long it has been waiting.
         */
        fun decide(level: Level, question: Boolean, overShow: Boolean, screenOn: Boolean, watching: Boolean, quiet: Boolean, sinceKeyMs: Long, shownToday: Int, ageMs: Long): Verdict = when {
            !screenOn -> if (ageMs > KEEP_MS && level != Level.OWNERS) Verdict.DROP else Verdict.WAIT
            level == Level.OWNERS -> if (question && sinceKeyMs < IDLE_MS / 2) Verdict.WAIT else Verdict.SHOW
            quiet -> Verdict.DROP
            ageMs > KEEP_MS -> Verdict.DROP
            shownToday >= PER_DAY -> Verdict.DROP
            watching && !(level == Level.NOW || overShow) -> Verdict.WAIT
            question && sinceKeyMs < IDLE_MS -> Verdict.WAIT
            else -> Verdict.SHOW
        }
    }

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val waiting = ArrayDeque<Item>()
    private var current: Item? = null
    private const val PREFS = "agent_notices"
    private const val SAME_MS = 20 * 3600_000L
    private const val COUNTDOWN_KEEP_MS = 5 * 60_000L
    private const val KEEP_TRYING_MS = 3 * 3600_000L

    /** Shown at most once in 20 hours per [key]. */
    fun tell(context: Context, key: String, text: String, level: Level, showMs: Long = 9_000L) =
        add(context, Item(key, text, level, System.currentTimeMillis(), showMs = showMs))

    /**
     * Asks a yes/no question and runs [onYes] on a yes; the answer is remembered ([Consent]).
     * [overShow]: allowed while something plays (it is about what is on screen). [stillTrue]: asked
     * again before showing it and before acting.
     */
    fun ask(context: Context, topic: Consent.Topic, text: String, level: Level = Level.SOON, overShow: Boolean = false, stillTrue: () -> Boolean = { true }, onYes: () -> Unit) {
        val app = context.applicationContext
        add(context, Item("ask:${topic.name}", text, level, System.currentTimeMillis(), topic, overShow, stillTrue, showMs = 14_000L) { a ->
            Consent.record(app, topic, a)
            if (a == Consent.Answer.YES && stillTrue()) onYes()
            if (a == Consent.Answer.YES && !topic.alwaysAsk && Consent.history(app, topic).yes == Consent.YES_TO_TRUST) {
                tell(app, "trusted:${topic.name}", "ठीक है, आगे से बिना पूछे कर देंगे: ${topic.words}।", Level.OWNERS)
            }
        })
    }

    /** A card with one button that calls something off; [onTime] runs when it isn't pressed. */
    fun countdown(context: Context, key: String, text: String, cancelLabel: String, showMs: Long, onTime: (cancelled: Boolean) -> Unit) {
        // Clocks that stand still while the TV sleeps cannot tell how old this is.
        val asked = SystemClock.elapsedRealtime()
        add(context, Item(key, text, Level.OWNERS, System.currentTimeMillis(), stillTrue = { SystemClock.elapsedRealtime() - asked < COUNTDOWN_KEEP_MS },
            yesLabel = cancelLabel, noLabel = "", showMs = showMs, countdown = true) { a -> onTime(a == Consent.Answer.YES) })
    }

    /**
     * The TV went to sleep: nothing is left to count down to. The minute used to stand still with the
     * TV and run out after the next switch-on, which put it straight back to sleep.
     */
    fun dropCountdowns() {
        handler.post {
            waiting.removeAll { it.countdown }
            current?.takeIf { it.countdown }?.let { it.calledOff = true; RemoteButtonService.closeNotice() }
        }
    }

    private fun add(context: Context, item: Item) {
        val app = context.applicationContext
        handler.post {
            if (item.key == current?.key || waiting.any { it.key == item.key }) return@post
            if (item.level != Level.OWNERS && item.topic == null &&
                System.currentTimeMillis() - prefs(app).getLong("k:${item.key}", 0L) in 0 until SAME_MS) return@post
            waiting.addLast(item)
            next(app)
        }
    }

    private val retry = Runnable { RemoteButtonService.context()?.let { next(it) } }

    /** Shows the next card that may be shown now; the others wait or are dropped. */
    fun next(context: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) { handler.post { next(context) }; return }
        handler.removeCallbacks(retry)
        if (current != null || waiting.isEmpty()) return
        val now = System.currentTimeMillis()
        val screenOn = (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
        val watching = TeamRules.isWatching(MediaWatchService.playbackRank, screenOn)
        val quiet = isQuiet(context)
        for (item in waiting.toList()) {
            val v = if (!item.stillTrue()) Verdict.DROP
                else Gate.decide(item.level, item.onAnswer != null, item.overShow, screenOn, watching, quiet, now - RemoteButtonService.lastKeyMs, shownToday(context), now - item.atMs)
            if (v == Verdict.WAIT) continue
            // Could not be shown just now (the picture popup is open): it keeps its place for the next try.
            if (v == Verdict.SHOW && !show(context, item)) {
                if (now - item.atMs > KEEP_TRYING_MS) waiting.remove(item)
                continue
            }
            waiting.remove(item)
            Log.i(TAG, "$v ${item.key}: ${item.text}")
            if (v == Verdict.SHOW) return
        }
        if (waiting.isNotEmpty()) handler.postDelayed(retry, 5_000L)
    }

    private fun show(context: Context, item: Item): Boolean {
        val answered = item.onAnswer
        val since = SystemClock.elapsedRealtime()
        val shown = RemoteButtonService.showNotice(item.text, if (answered == null) emptyList() else listOf(item.yesLabel, item.noLabel).filter { it.isNotBlank() }, item.showMs) { index ->
            current = null
            val tooLate = item.countdown && (item.calledOff || SystemClock.elapsedRealtime() - since > item.showMs + 20_000L)
            if (!tooLate) answered?.invoke(when (index) { 0 -> Consent.Answer.YES; 1 -> Consent.Answer.NO; else -> Consent.Answer.NONE })
            handler.postDelayed(retry, 1_500L)
        }
        if (!shown) return false
        current = item
        prefs(context).edit().putLong("k:${item.key}", System.currentTimeMillis()).apply()
        if (item.level != Level.OWNERS) {
            TrustRecord.add(context, if (answered == null) TrustRecord.What.TOLD else TrustRecord.What.ASKED)
        }
        return true
    }

    private fun shownToday(context: Context): Int = TrustRecord.days(context).lastOrNull { it.day == TrustRecord.today() }?.let { it.of(TrustRecord.What.TOLD) + it.of(TrustRecord.What.ASKED) } ?: 0

    private fun isQuiet(context: Context): Boolean {
        val c = Calendar.getInstance()
        val min = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return OwnerRules.all(context).any { it.kind == OwnerRules.Kind.NO_NOTICES && OwnerRules.windowDay(it, TrustRecord.today(), min) != null }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
