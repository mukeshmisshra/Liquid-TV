package com.liquidtv.launcher.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import android.util.Log
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.liquidtv.launcher.data.AdBlockController
import com.liquidtv.launcher.data.AgentNotebook
import com.liquidtv.launcher.data.AssistantMemory
import com.liquidtv.launcher.data.PlatformAccess
import com.liquidtv.launcher.data.TasteProfile
import com.liquidtv.launcher.data.SubscriptionTracker
import com.liquidtv.launcher.data.AdBlockProfile
import com.liquidtv.launcher.data.AppEntry
import com.liquidtv.launcher.data.CatalogRepository
import com.liquidtv.launcher.data.DefaultAppRole
import com.liquidtv.launcher.data.MediaItem
import com.liquidtv.launcher.data.Platform
import com.liquidtv.launcher.data.PrefsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 60fps 4-point Gemini Sparkle Star + Iridescent Aurora Orb.
 * Animates only while active or focused so idle launcher draws 0 frames/sec.
 */
class GeminiSparkleView(context: Context) : View(context), Choreographer.FrameCallback {

    enum class State { STANDBY, LISTENING, THINKING, LAUNCHING }

    private var state = State.STANDBY
    private var targetAudio = 0.08f
    private var smoothAudio = 0.08f
    private var phase = 0f
    private var running = false
    private var lastFrameNs = 0L

    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val starPath = Path()
    private var lastW = 0
    private var lastH = 0

    fun setOrbState(newState: State) {
        state = newState
        targetAudio = when (newState) {
            State.STANDBY -> 0.08f
            State.THINKING -> 0.50f
            else -> targetAudio
        }
        invalidate()
    }

    fun setAudioRms(rmsdB: Float) {
        targetAudio = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1.0f)
    }

    fun startAnimation() {
        if (!running) {
            running = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun stopAnimation() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastFrameNs == 0L) 0.016f else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceAtMost(0.05f)
        lastFrameNs = frameTimeNanos
        val speed = when (state) {
            State.STANDBY -> 1.1f
            State.LISTENING -> 2.4f
            State.THINKING -> 4.0f
            State.LAUNCHING -> 5.0f
        }
        phase += dt * speed
        smoothAudio += (targetAudio - smoothAudio) * (dt * 12f).coerceAtMost(1f)
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val baseR = (minOf(width, height) * 0.33f).coerceAtLeast(8f)

        if (width != lastW || height != lastH) {
            lastW = width
            lastH = height
            auraPaint.shader = RadialGradient(
                cx, cy, baseR * 1.44f,
                intArrayOf(0x584796E3, 0x349177C7, 0x10CA6673, 0x00000000),
                floatArrayOf(0f, 0.42f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            starPaint.shader = LinearGradient(
                cx - baseR, cy - baseR, cx + baseR, cy + baseR,
                intArrayOf(GeminiColors.SPARK_BLUE, GeminiColors.SPARK_PURPLE, GeminiColors.SPARK_PINK),
                null,
                Shader.TileMode.CLAMP
            )
        }

        // Outer Gemini aura (kept strictly inside view bounds to eliminate square edge clipping)
        val pulse = 1f + smoothAudio * 0.10f + 0.03f * sin(phase * 2.5f)
        val auraR = (baseR * 1.28f * pulse).coerceAtMost(minOf(width, height) * 0.485f)
        canvas.drawCircle(cx, cy, auraR, auraPaint)

        // Subtle audio-reactive orbit bars (shown cleanly when larger than mini icon)
        if (baseR > 24f) {
            ringPaint.color = 0x889177C7.toInt()
            ringPaint.strokeWidth = baseR * 0.025f
            canvas.drawCircle(cx, cy, baseR * 0.94f, ringPaint)

            wavePaint.strokeWidth = baseR * 0.028f
            val rIn = baseR * 0.62f
            for (i in 0 until 28) {
                val ang = (i * (360f / 28f)) * (PI.toFloat() / 180f)
                val ripple = 0.45f + 0.55f * sin(phase * 4.5f + i * 0.6f)
                val amp = if (state == State.LISTENING) baseR * (0.06f + smoothAudio * 0.24f * ripple) else baseR * (0.04f + 0.05f * ripple)
                wavePaint.color = if (i % 2 == 0) GeminiColors.SPARK_BLUE else GeminiColors.SPARK_PURPLE
                wavePaint.alpha = (150 + (ripple * 105).toInt()).coerceAtMost(255)
                canvas.drawLine(
                    cx + cos(ang) * rIn, cy + sin(ang) * rIn,
                    cx + cos(ang) * (rIn + amp), cy + sin(ang) * (rIn + amp),
                    wavePaint
                )
            }
        }

        // 4-Point Concave Gemini Sparkle Star
        val outerR = baseR * (0.50f + smoothAudio * 0.08f)
        val innerR = outerR * 0.24f
        starPath.reset()
        starPath.moveTo(cx, cy - outerR)
        starPath.quadTo(cx + innerR * 0.2f, cy - innerR * 0.2f, cx + outerR, cy)
        starPath.quadTo(cx + innerR * 0.2f, cy + innerR * 0.2f, cx, cy + outerR)
        starPath.quadTo(cx - innerR * 0.2f, cy + innerR * 0.2f, cx - outerR, cy)
        starPath.quadTo(cx - innerR * 0.2f, cy - innerR * 0.2f, cx, cy - outerR)
        starPath.close()

        canvas.save()
        canvas.rotate(sin(phase) * 7f, cx, cy)
        canvas.drawPath(starPath, starPaint)
        canvas.restore()
    }
}

/** Gemini's own look: dark surfaces, light-blue accent, blue-purple-pink sparkle gradient. */
object GeminiColors {
    const val SPARK_BLUE = 0xFF4796E3.toInt()
    const val SPARK_PURPLE = 0xFF9177C7.toInt()
    const val SPARK_PINK = 0xFFCA6673.toInt()
    const val SURFACE = 0xFF131314.toInt()
    const val SURFACE_HIGH = 0xFF1E1F20.toInt()
    const val CHIP = 0xFF282A2C.toInt()
    const val OUTLINE = 0xFF444746.toInt()
    const val ON_SURFACE = 0xFFE3E3E3.toInt()
    const val ON_SURFACE_VARIANT = 0xFFC4C7C5.toInt()
    const val HINT = 0xFF8E918F.toInt()
    const val ACCENT = 0xFFA8C7FA.toInt()
    const val ON_ACCENT = 0xFF062E6F.toInt()

    fun rounded(c: android.content.Context, fill: Int, radiusDp: Float, stroke: Int, strokeDp: Float) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            cornerRadius = LiquidTheme.dp(c, radiusDp).toFloat()
            if (strokeDp > 0f) setStroke(LiquidTheme.dp(c, strokeDp).coerceAtLeast(1), stroke)
        }

    fun gradientPill(c: android.content.Context, focused: Boolean) =
        android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            if (focused) intArrayOf(0xFF669DF6.toInt(), 0xFFB28CDB.toInt()) else intArrayOf(SPARK_BLUE, SPARK_PURPLE)
        ).apply {
            cornerRadius = LiquidTheme.dp(c, 24f).toFloat()
            if (focused) setStroke(LiquidTheme.dp(c, 2f), Color.WHITE)
        }
}

data class GeminiVoiceOption(
    val id: String,
    val label: String,
    val voiceName: String?,
    val locale: Locale,
    val previewText: String
)

/**
 * Gemini TV Voice & AI Assistant Overlay:
 * Listens via TV Remote Mic, plays trailers on YouTube, launches content across Netflix/Hotstar/Prime,
 * or opens full Gemini web assistant in browser.
 */
/** How long the TTS engine may sit unused before it is released (RAM saver on 1GB TVs). */
private const val TTS_IDLE_SHUTDOWN_MS = 90_000L

class GeminiOverlay(
    context: Context,
    private val catalog: CatalogRepository,
    private val prefs: PrefsManager,
    private val installedAppsProvider: () -> List<AppEntry>,
    private val onLaunchApp: (AppEntry) -> Unit,
    private val onAppAction: (action: String, app: AppEntry) -> Unit,
    private val onSystemStateQuery: () -> String,
    private val onPlayMedia: (MediaItem) -> Unit,
    private val onPlayTrailer: (MediaItem) -> Unit,
    private val onNavigateAction: (action: String) -> Unit,
    private val onRequestMicPermission: () -> Unit,
    private val onRunTvAgent: (suspend () -> String)? = null,
    private val onDismiss: () -> Unit
) : FrameLayout(context) {

    private val orbView = GeminiSparkleView(context)
    private val statusLabel = TextView(context)
    private val transcriptLabel = TextView(context)
    private val answerLabel = TextView(context)
    private lateinit var answerScroll: android.widget.ScrollView
    /** A recipe or other long answer is showing: the orb hides and the answer area grows. */
    private var longAnswer = false
    private val queryInput = EditText(context)
    private val askButton = TextView(context)
    private val actionsRow = LinearLayout(context)
    private val resultButton = TextView(context)
    private val trailerButton = TextView(context)
    private val picksRow = LinearLayout(context)
    private var apiKeyMode = false
    private var firstChip: TextView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var matchedItem: MediaItem? = null
    private var lastQueryText: String = ""
    private var lastWeatherCity: String? = null
    // Restored from disk so follow-up questions survive a launcher restart.
    private val chatHistory = AssistantMemory.recentTurns(context).toMutableList()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null
    private var allowFollowUpMic = false
    private var isListeningActive = false
    private var micRetryCount = 0
    private var followUpSilenceRetries = 0
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    // Speech requested while the engine was still starting; spoken once it is ready.
    private var pendingSpeech: Pair<String, Boolean>? = null
    // Separate handler so mainHandler.removeCallbacksAndMessages(null) never cancels the idle shutdown.
    private val ttsHandler = Handler(Looper.getMainLooper())
    private val ttsIdleShutdown = Runnable { shutdownTtsIfIdle() }
    /**
     * Safety net in case TTS never reports onDone. It used to open the follow-up mic after at
     * most ~18 s even while a long answer (a recipe) was still being read: the mic stopped the
     * speech and then heard the TV's own voice as a new question. Now it waits for speech to end.
     */
    private val followUpWatchdog: Runnable = object : Runnable {
        override fun run() {
            if (visibility != View.VISIBLE || !allowFollowUpMic || apiKeyMode || isListeningActive) return
            if (isTtsBusy()) mainHandler.postDelayed(this, TTS_BUSY_RECHECK_MS) else triggerFollowUpMic()
        }
    }

    /** Gemini is still speaking, or about to (engine starting with a queued answer). */
    private fun isTtsBusy(): Boolean =
        pendingSpeech != null || (try { tts?.isSpeaking == true } catch (_: Exception) { false })
    private val toneGen: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 42)
    } catch (_: Exception) {
        null
    }

    private fun recordConversationTurn(userText: String, replyText: String) {
        if (userText.isBlank() || replyText.isBlank()) return
        chatHistory.add(userText to replyText)
        if (chatHistory.size > 10) chatHistory.removeAt(0)
        AssistantMemory.saveTurns(context, chatHistory)
    }

    private fun triggerFollowUpMic() {
        mainHandler.removeCallbacks(followUpWatchdog)
        // Already listening (the user pressed the mic again): restarting would throw away what they say.
        if (isListeningActive) return
        val micOk = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val userActivelyTyping = queryInput.hasFocus() && queryInput.text?.isNotBlank() == true
        // Never open the follow-up mic over the answer: starting the mic stops the speech.
        if (visibility == View.VISIBLE && allowFollowUpMic && isTtsBusy()) {
            mainHandler.postDelayed(followUpWatchdog, TTS_BUSY_RECHECK_MS)
            return
        }
        if (visibility == View.VISIBLE && allowFollowUpMic && !apiKeyMode && !userActivelyTyping && micOk) {
            if (queryInput.hasFocus()) firstChip?.requestFocus()
            startListening(hasMicPermission = true, keepAnswerVisible = true)
        }
    }

    /**
     * Starts the TTS engine only when it is needed. Keeping Google TTS bound all the time
     * pinned ~115MB of RAM on this 1GB TV, so the engine is shut down again after it has
     * been idle for TTS_IDLE_SHUTDOWN_MS (see shutdownTtsIfIdle).
     */
    private fun ensureTts() {
        ttsHandler.removeCallbacks(ttsIdleShutdown)
        if (tts != null) return
        var created: TextToSpeech? = null
        created = TextToSpeech(context.applicationContext) { status ->
            if (tts !== created) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                logAvailableIndianVoices()
                applySavedVoice()
                created?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        ttsHandler.post { ttsHandler.removeCallbacks(ttsIdleShutdown) }
                    }

                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        ttsHandler.post { scheduleTtsIdleShutdown() }
                        if (utteranceId?.startsWith("gem_followup_") == true) {
                            mainHandler.postDelayed({ triggerFollowUpMic() }, 300L)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        ttsHandler.post { scheduleTtsIdleShutdown() }
                        if (utteranceId?.startsWith("gem_followup_") == true) {
                            mainHandler.postDelayed({ triggerFollowUpMic() }, 350L)
                        }
                    }
                })
                ttsReady = true
                pendingSpeech?.let { (msg, followUp) ->
                    pendingSpeech = null
                    speakOut(msg, followUp)
                }
                scheduleTtsIdleShutdown()
            } else {
                Log.w("LiquidTV_TTS", "TTS init failed (status=$status)")
                val needFollowUp = pendingSpeech?.second == true || allowFollowUpMic
                pendingSpeech = null
                shutdownTtsNow()
                if (needFollowUp) {
                    mainHandler.postDelayed({ triggerFollowUpMic() }, 450L)
                }
            }
        }
        tts = created
    }

    /** Lets the voice picker start the engine early so real voice names are available. */
    fun warmUpTts() = ensureTts()

    private fun scheduleTtsIdleShutdown() {
        ttsHandler.removeCallbacks(ttsIdleShutdown)
        ttsHandler.postDelayed(ttsIdleShutdown, TTS_IDLE_SHUTDOWN_MS)
    }

    private fun shutdownTtsIfIdle() {
        val engine = tts ?: return
        val speaking = try { engine.isSpeaking } catch (_: Exception) { false }
        // Keep the voice ready while the assistant panel is open (mid-conversation).
        if (speaking || pendingSpeech != null || visibility == View.VISIBLE) {
            scheduleTtsIdleShutdown()
            return
        }
        Log.i("LiquidTV_TTS", "TTS idle — releasing engine to free RAM")
        shutdownTtsNow()
    }

    private fun shutdownTtsNow() {
        ttsHandler.removeCallbacks(ttsIdleShutdown)
        val engine = tts
        tts = null
        ttsReady = false
        try {
            engine?.stop()
            engine?.shutdown()
        } catch (_: Exception) {
        }
    }

    init {
        val dark = LiquidTheme.isJetBlack
        setBackgroundColor(0xD9000000.toInt())
        isClickable = true
        isFocusable = true

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            background = GeminiColors.rounded(context, GeminiColors.SURFACE, 30f, GeminiColors.OUTLINE, 1.5f)
            val pad = LiquidTheme.dp(context, 24f)
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(context).apply {
            text = "✦  GEMINI  TV ASSISTANT"
            textSize = LiquidTheme.Type.BODY
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            setTextColor(GeminiColors.SPARK_BLUE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val tv = v as TextView
                val w = tv.paint.measureText(tv.text.toString())
                val x0 = (tv.width - w) / 2f
                tv.paint.shader = LinearGradient(x0, 0f, x0 + w, 0f,
                    intArrayOf(GeminiColors.SPARK_BLUE, GeminiColors.SPARK_PURPLE, GeminiColors.SPARK_PINK), null, Shader.TileMode.CLAMP)
            }
        }
        panel.addView(title, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val orbSize = LiquidTheme.dp(context, 136f)
        panel.addView(orbView, LinearLayout.LayoutParams(orbSize, orbSize).apply {
            topMargin = LiquidTheme.dp(context, 8f)
        })

        statusLabel.apply {
            text = "GEMINI READY"
            textSize = LiquidTheme.Type.LABEL
            letterSpacing = 0.14f
            setTextColor(GeminiColors.ACCENT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        panel.addView(statusLabel, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 6f)
        })

        transcriptLabel.apply {
            text = "Speak via remote mic or type any movie, series, trailer, or command below"
            textSize = LiquidTheme.Type.BODY_LARGE
            setTextColor(GeminiColors.ON_SURFACE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 2
        }
        panel.addView(transcriptLabel, LinearLayout.LayoutParams(LiquidTheme.dp(context, 640f), LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 8f)
        })

        answerLabel.apply {
            visibility = View.GONE
            textSize = LiquidTheme.Type.LABEL
            setTextColor(GeminiColors.ON_SURFACE_VARIANT)
            gravity = Gravity.CENTER
            // No small line cap: the box below scrolls, and recipes/how-tos run past 24 lines
            // (their last steps were cut off and could not be scrolled to).
            maxLines = 400
            setLineSpacing(2f, 1.15f)
        }
        answerScroll = object : android.widget.ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val cappedSpec = MeasureSpec.makeMeasureSpec(LiquidTheme.dp(context, if (longAnswer) LONG_ANSWER_DP else SHORT_ANSWER_DP), MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, cappedSpec)
                // Focusable only when there is more to read, so the D-pad can scroll it.
                val overflows = (getChildAt(0)?.measuredHeight ?: 0) > measuredHeight
                if (isFocusable != overflows) post { isFocusable = overflows }
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            isFocusable = false
            // The panel draws children outside their bounds (clipChildren off, for glows), so clip
            // the answer to its own box or long text runs under the input and chips.
            clipChildren = true
            clipToPadding = true
            outlineProvider = android.view.ViewOutlineProvider.BOUNDS
            clipToOutline = true
            setOnFocusChangeListener { v, f ->
                v.background = if (f) GeminiColors.rounded(context, 0x14FFFFFF, 12f, GeminiColors.SPARK_BLUE, 1.5f) else null
            }
            addView(answerLabel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        panel.addView(answerScroll, LinearLayout.LayoutParams(LiquidTheme.dp(context, 640f), LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 6f)
        })

        // D-pad & keyboard friendly query input bar
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        queryInput.apply {
            hint = "Ask Gemini: e.g. \"Play Dark\", \"Squid Game trailer\", \"Inception\"..."
            setHintTextColor(GeminiColors.HINT)
            setTextColor(GeminiColors.ON_SURFACE)
            textSize = LiquidTheme.Type.BODY
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 16f), LiquidTheme.dp(context, 10f))
            background = GeminiColors.rounded(context, GeminiColors.SURFACE_HIGH, 24f, GeminiColors.OUTLINE, 1f)
            setOnFocusChangeListener { v, f ->
                v.background = GeminiColors.rounded(context, GeminiColors.SURFACE_HIGH, 24f, if (f) GeminiColors.ACCENT else GeminiColors.OUTLINE, if (f) 2f else 1f)
                LiquidTheme.applyFocusSpring(v, f, 1.03f, 0f, pulse = false)
            }
            setOnClickListener {
                allowFollowUpMic = false
                mainHandler.removeCallbacks(followUpWatchdog)
            }
            setOnEditorActionListener { _, _, _ ->
                submitTypedQuery()
                true
            }
        }
        askButton.apply {
            text = "✦ Ask"
            textSize = LiquidTheme.Type.LABEL
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            setPadding(LiquidTheme.dp(context, 18f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 18f), LiquidTheme.dp(context, 10f))
            background = GeminiColors.gradientPill(context, false)
            setOnFocusChangeListener { v, f ->
                v.background = if (f) LiquidTheme.buttonFocusPill(context, 20f) else GeminiColors.gradientPill(context, false)
                (v as TextView).setTextColor(if (f) LiquidTheme.BUTTON_FOCUS_INK else Color.WHITE)
                LiquidTheme.applyFocusSpring(v, f, 1.14f, 2f)
            }
            setOnClickListener { submitTypedQuery() }
        }
        inputRow.addView(queryInput, LinearLayout.LayoutParams(LiquidTheme.dp(context, 520f), LayoutParams.WRAP_CONTENT).apply {
            marginEnd = LiquidTheme.dp(context, 10f)
        })
        inputRow.addView(askButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        panel.addView(inputRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 12f)
        })

        // Matched item action buttons: Play Now + YouTube Trailer
        actionsRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }
        resultButton.apply {
            textSize = LiquidTheme.Type.BODY
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            setPadding(LiquidTheme.dp(context, 20f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 20f), LiquidTheme.dp(context, 10f))
            background = LiquidTheme.solidPill(context, LiquidTheme.ACCENT_GREEN, 16f, false)
            setOnFocusChangeListener { v, f ->
                v.background = if (f) LiquidTheme.buttonFocusPill(context, 16f) else LiquidTheme.solidPill(context, LiquidTheme.ACCENT_GREEN, 16f, false)
                (v as TextView).setTextColor(if (f) LiquidTheme.BUTTON_FOCUS_INK else Color.WHITE)
                LiquidTheme.applyFocusSpring(v, f, 1.10f, 2f)
            }
            setOnClickListener {
                matchedItem?.let {
                    dismiss()
                    onPlayMedia(it)
                }
            }
        }
        trailerButton.apply {
            text = "▶  YouTube Trailer"
            textSize = LiquidTheme.Type.BODY
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            setPadding(LiquidTheme.dp(context, 20f), LiquidTheme.dp(context, 10f), LiquidTheme.dp(context, 20f), LiquidTheme.dp(context, 10f))
            background = LiquidTheme.solidPill(context, 0xFFE11D48.toInt(), 16f, false)
            setOnFocusChangeListener { v, f ->
                v.background = if (f) LiquidTheme.buttonFocusPill(context, 16f) else LiquidTheme.solidPill(context, 0xFFE11D48.toInt(), 16f, false)
                (v as TextView).setTextColor(if (f) LiquidTheme.BUTTON_FOCUS_INK else Color.WHITE)
                LiquidTheme.applyFocusSpring(v, f, 1.10f, 2f)
            }
            setOnClickListener {
                matchedItem?.let {
                    dismiss()
                    onPlayTrailer(it)
                }
            }
        }
        actionsRow.addView(resultButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = LiquidTheme.dp(context, 12f)
        })
        actionsRow.addView(trailerButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        panel.addView(actionsRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 12f)
        })

        picksRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }
        panel.addView(picksRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 8f)
        })

        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        val samples = listOf(
            "✦ Listen Again" to { listenAgainFromUser() },
            "🔥 Picks" to { handleCommand("best sci-fi thriller") },
            "🎙 Voice" to {
                dismiss(stopTts = false)
                onNavigateAction("VOICE_PICKER")
            },
            "🔑 Key" to { toggleApiKeyMode() },
            "🌐 Web" to { openGeminiWeb(lastQueryText) },
            "Close" to { dismiss() }
        )
        for ((i, pair) in samples.withIndex()) {
            val (label, action) = pair
            val chip = makeMiniChip(label) { action() }
            if (firstChip == null) firstChip = chip
            // Space between chips only (none after the last), so the row is truly centred.
            chipsRow.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = if (i < samples.lastIndex) LiquidTheme.dp(context, 8f) else 0
            })
        }
        panel.addView(chipsRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(context, 14f)
        })

        addView(panel, LayoutParams(LiquidTheme.dp(context, 820f), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        visibility = View.GONE
    }

    private fun makeMiniChip(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            textSize = LiquidTheme.Type.LABEL
            setTextColor(GeminiColors.ON_SURFACE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isFocusable = true
            isClickable = true
            setPadding(LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 8f), LiquidTheme.dp(context, 12f), LiquidTheme.dp(context, 8f))
            background = GeminiColors.rounded(context, GeminiColors.CHIP, 18f, GeminiColors.OUTLINE, 1f)
            setOnFocusChangeListener { v, f ->
                v.background = if (f) LiquidTheme.buttonFocusPill(context, 18f)
                    else GeminiColors.rounded(context, GeminiColors.CHIP, 18f, GeminiColors.OUTLINE, 1f)
                (v as TextView).setTextColor(if (f) LiquidTheme.BUTTON_FOCUS_INK else GeminiColors.ON_SURFACE)
                LiquidTheme.applyFocusSpring(v, f, 1.14f, 2f)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun toggleApiKeyMode() {
        apiKeyMode = !apiKeyMode
        if (apiKeyMode) {
            statusLabel.text = "OPTIONAL GEMINI API KEY SETUP"
            val hasKey = prefs.getGeminiApiKey().isNotBlank()
            transcriptLabel.text = if (hasKey) "API Key saved. Paste a new key or submit 'clear' to remove:" else "Paste your Gemini AI Studio API key and click ✦ Ask (optional):"
            queryInput.hint = "AIza... or AQ..."
            askButton.text = "Save Key"
            queryInput.setText("")
            queryInput.requestFocus()
        } else {
            queryInput.hint = "Ask Gemini: e.g. \"Play Dark\", \"best hindi thriller\", \"Inception\"..."
            askButton.text = "✦ Ask"
            statusLabel.text = "GEMINI READY"
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(queryInput.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun submitTypedQuery() {
        hideKeyboard()
        val text = queryInput.text?.toString()?.trim().orEmpty()
        if (apiKeyMode) {
            if (text.equals("clear", ignoreCase = true)) {
                prefs.setGeminiApiKey("")
                statusLabel.text = "GEMINI API KEY CLEARED"
            } else if (text.length > 12) {
                prefs.setGeminiApiKey(text)
                statusLabel.text = "GEMINI AI KEY SAVED — LIVE CONVERSATIONAL MODE ON"
            }
            apiKeyMode = false
            queryInput.hint = "Ask Gemini: e.g. \"Play Dark\", \"Sleep 30 min\", \"Midnight Ocean\"..."
            askButton.text = "✦ Ask"
            queryInput.setText("")
            firstChip?.requestFocus()
            return
        }
        if (text.isNotEmpty()) {
            queryInput.setText("")
            firstChip?.requestFocus()
            handleCommand(text)
        } else {
            firstChip?.requestFocus()
            listenAgainFromUser()
        }
    }

    /**
     * The user wants to talk again (Listen Again, an empty Ask, the mic key): drop the answer that is
     * still being worked on, or it is spoken into the open mic and heard as the next question.
     */
    private fun listenAgainFromUser(hasMicPermission: Boolean = true) {
        activeJob?.cancel()
        startListening(hasMicPermission)
    }

    fun openAndListen(hasMicPermission: Boolean) {
        apiKeyMode = false
        queryInput.hint = "Ask Gemini: e.g. \"Play Dark\", \"Sleep 30 min\", \"Midnight Ocean\"..."
        askButton.text = "✦ Ask"
        queryInput.setText("")
        visibility = View.VISIBLE
        matchedItem = null
        lastQueryText = ""
        setLongAnswerMode(false)
        answerLabel.visibility = View.GONE
        actionsRow.visibility = View.GONE
        picksRow.visibility = View.GONE
        ensureTts()
        orbView.startAnimation()
        firstChip?.requestFocus()
        firstChip?.post { if (visibility == View.VISIBLE && queryInput.text.isNullOrBlank()) firstChip?.requestFocus() }
        scope.launch { catalog.prewarmNetworkAndLocation(context) }
        micRetryCount = 0
        followUpSilenceRetries = 0
        listenAgainFromUser(hasMicPermission)
    }

    fun openWithQuery(query: String) {
        apiKeyMode = false
        visibility = View.VISIBLE
        matchedItem = null
        answerLabel.visibility = View.GONE
        actionsRow.visibility = View.GONE
        picksRow.visibility = View.GONE
        ensureTts()
        queryInput.setText(query)
        orbView.startAnimation()
        firstChip?.requestFocus()
        handleCommand(query)
    }

    fun startListening(
        hasMicPermission: Boolean,
        keepAnswerVisible: Boolean = false,
        playChimeOnReady: Boolean = true,
        isRetry: Boolean = false
    ) {
        mainHandler.removeCallbacksAndMessages(null)
        stopSpeaking()
        if (!isRetry) {
            micRetryCount = 0
            if (!keepAnswerVisible) followUpSilenceRetries = 0
        }
        if (!hasMicPermission) {
            isListeningActive = false
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "MICROPHONE PERMISSION NEEDED"
            transcriptLabel.text = "Grant mic access on TV to speak with Gemini, or choose a quick option below."
            onRequestMicPermission()
            return
        }

        // Reuse one recognizer for retries and "Listen again": every new one opens a new system
        // connection to Google's speech service (see releaseRecognizer for why that matters).
        val hadPrev = speechRecognizer != null && srActive
        if (hadPrev) {
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {
            }
        }
        srActive = false

        val launchRecognizer = Runnable {
            if (visibility != View.VISIBLE) return@Runnable
            try {
                val sr = speechRecognizer ?: if (SpeechRecognizer.isRecognitionAvailable(context)) {
                    SpeechRecognizer.createSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(
                        context,
                        android.content.ComponentName(
                            "com.google.android.tts",
                            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService"
                        )
                    )
                }
                speechRecognizer = sr.apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            isListeningActive = true
                            micRetryCount = 0
                            orbView.setOrbState(GeminiSparkleView.State.LISTENING)
                            statusLabel.text = if (keepAnswerVisible) "🎙 LISTENING FOR FOLLOW-UP..." else "🎙 GEMINI LISTENING VIA REMOTE MIC..."
                            if (!keepAnswerVisible) {
                                transcriptLabel.text = "Speak now — e.g. \"Kya haal chaal hai\", \"Weather\", \"Play Dark\""
                            }
                            if (playChimeOnReady) playChime(ToneGenerator.TONE_PROP_BEEP)
                        }

                        override fun onBeginningOfSpeech() {
                            isListeningActive = true
                            statusLabel.text = "HEARING VOICE..."
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            orbView.setAudioRms(rmsdB)
                        }

                        override fun onBufferReceived(buffer: ByteArray?) {}

                        override fun onEndOfSpeech() {
                            isListeningActive = false
                            orbView.setOrbState(GeminiSparkleView.State.THINKING)
                            statusLabel.text = "GEMINI THINKING..."
                        }

                        override fun onError(error: Int) {
                            srActive = false
                            isListeningActive = false
                            Log.w("LiquidTV_Voice", "SpeechRecognizer error=$error followUp=$keepAnswerVisible retry=$micRetryCount")
                            com.liquidtv.launcher.data.BugHunter.recordVoiceError(context, error)
                            val transient = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                error == SpeechRecognizer.ERROR_CLIENT ||
                                error == SpeechRecognizer.ERROR_AUDIO ||
                                error == SpeechRecognizer.ERROR_SERVER ||
                                error >= 10
                            if (transient && micRetryCount < 2 && visibility == View.VISIBLE) {
                                micRetryCount++
                                mainHandler.postDelayed({
                                    if (visibility == View.VISIBLE) {
                                        startListening(true, keepAnswerVisible = keepAnswerVisible, playChimeOnReady = false, isRetry = true)
                                    }
                                }, 420L)
                                return
                            }
                            val heardPartial = lastPartialSpeech
                            lastPartialSpeech = ""
                            if (error == SpeechRecognizer.ERROR_NO_MATCH && heardPartial.isNotBlank() && visibility == View.VISIBLE) {
                                logVoice("No final match; using partial '$heardPartial'", "No final match; using the partial (${heardPartial.length} chars)")
                                handleCommand(heardPartial)
                                return
                            }
                            val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                            if (noSpeech && followUpSilenceRetries < 1 && visibility == View.VISIBLE &&
                                !(queryInput.hasFocus() && queryInput.text?.isNotBlank() == true)
                            ) {
                                followUpSilenceRetries++
                                mainHandler.postDelayed({
                                    if (visibility == View.VISIBLE) {
                                        startListening(true, keepAnswerVisible = keepAnswerVisible, playChimeOnReady = false, isRetry = true)
                                    }
                                }, 320L)
                                return
                            }
                            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                            statusLabel.text = if (noSpeech) {
                                "NO SPEECH DETECTED — TAP '✦ LISTEN AGAIN'"
                            } else {
                                "READY (TAP '✦ LISTEN AGAIN' OR PICK BELOW)"
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            srActive = false
                            isListeningActive = false
                            followUpSilenceRetries = 0
                            val finalText = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                            // Google's on-device recognizer sometimes ends with an empty final result
                            // even though partial results already held the words: use those.
                            val spoken = finalText?.takeIf { it.isNotBlank() } ?: lastPartialSpeech
                            logVoice(
                                "Result final='${finalText.orEmpty()}' partial='$lastPartialSpeech'",
                                "Result final=${finalText?.length ?: 0} chars, partial=${lastPartialSpeech.length} chars"
                            )
                            lastPartialSpeech = ""
                            if (!spoken.isNullOrBlank()) {
                                handleCommand(spoken)
                            } else {
                                orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                                statusLabel.text = "DIDN'T CATCH THAT"
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                            if (!partial.isNullOrBlank()) {
                                lastPartialSpeech = partial
                                transcriptLabel.text = "\"$partial\""
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                    putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("hi-IN", "en-US"))
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    // Must be Int: Google's recognizer reads them with getInt(), so Long values were
                    // ignored and it stopped after its 5 s default.
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3500)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3500)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 6000)
                }
                orbView.setOrbState(GeminiSparkleView.State.LISTENING)
                statusLabel.text = if (keepAnswerVisible) "🎙 STARTING FOLLOW-UP MIC..." else "🎙 ACTIVATING MIC..."
                lastPartialSpeech = ""
                speechRecognizer?.startListening(intent)
                srActive = true
            } catch (_: Exception) {
                isListeningActive = false
                orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                statusLabel.text = "MIC INIT FAILED — USE QUICK COMMANDS"
            }
        }

        // Wait briefly if tearing down a prior recognizer so GoogleTTSRecognitionService rebinds cleanly
        if (hadPrev) {
            mainHandler.postDelayed(launchRecognizer, 180L)
        } else {
            launchRecognizer.run()
        }
    }

    /** True from startListening until the recognizer reports a result or an error. */
    private var srActive = false
    /** Latest partial transcript of the current listen, used if the final result comes back empty. */
    private var lastPartialSpeech = ""
    private val recognizerReleaseHandler = Handler(Looper.getMainLooper())

    /**
     * Android 14 only unbinds Google's speech service when a recognizer is destroyed while it is
     * still listening. Destroying one that already ended (after silence or a result) left the
     * system bound for good, which kept com.google.android.tts (~130 MB) pinned in RAM and grew
     * with every Gemini use. So an idle recognizer is briefly restarted, then destroyed mid-listen.
     */
    private fun releaseRecognizer() {
        val sr = speechRecognizer ?: return
        speechRecognizer = null
        val wasActive = srActive
        srActive = false
        // A cancelled recognizer sends no more callbacks; without this the follow-up mic would think
        // it is still listening and never open again.
        isListeningActive = false
        try {
            if (wasActive) {
                sr.cancel()
                sr.destroy()
                return
            }
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) {}
                override fun onResults(results: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
            recognizerReleaseHandler.postDelayed({
                try {
                    sr.cancel()
                    sr.destroy()
                } catch (_: Exception) {
                }
            }, 400L)
        } catch (_: Exception) {
            try { sr.destroy() } catch (_: Exception) { }
        }
    }

    /**
     * What the user said stays out of the log (anyone with adb or a bug report could read it). For
     * debugging, `adb shell setprop log.tag.LiquidTV_Voice DEBUG` logs the words again.
     */
    private fun logVoice(withWords: String, withoutWords: String) {
        if (Log.isLoggable("LiquidTV_Voice", Log.DEBUG)) Log.d("LiquidTV_Voice", withWords)
        else Log.i("LiquidTV_Voice", withoutWords)
    }

    private val wordRegexCache = HashMap<String, Regex>()

    private fun wordRegex(w: String): Regex = wordRegexCache.getOrPut(w) {
        Regex("(?<![\\p{L}\\p{M}\\p{N}])${Regex.escape(w)}(?![\\p{L}\\p{M}\\p{N}])")
    }

    /** True if one of [words] is in [q] as a whole word or phrase: "ram" is not in "drama", "on" is not in "song". */
    private fun hasWord(q: String, vararg words: String): Boolean = words.any { wordRegex(it).containsMatchIn(q) }

    private fun lastWordIndex(s: String, w: String): Int = wordRegex(w).findAll(s).lastOrNull()?.range?.first ?: -1

    private val volComplaintDown = listOf(
        "too loud", "very loud", "bahut tez", "zyada tez", "jyada tez", "zyada hai", "jyada hai", "tez hai", "loud hai",
        "ज़्यादा है", "ज्यादा है", "तेज़ है", "तेज है"
    )
    private val volComplaintUp = listOf(
        "too low", "too quiet", "too soft", "kam hai", "dhimi hai", "dhima hai", "dheemi hai", "कम है", "धीमी है"
    )
    private val volUpWords = listOf(
        "up", "badha", "badhao", "badhaa", "badhado", "zyada", "jyada", "tez", "increase", "high", "higher", "loud",
        "louder", "raise", "बढ़ा", "बढ़ाओ", "ज़्यादा", "ज्यादा", "तेज़", "तेज"
    )
    private val volDownWords = listOf(
        "down", "kam", "slow", "dhima", "dhimi", "dheema", "dheemi", "decrease", "low", "lower", "reduce", "quieter",
        "softer", "ghatao", "ghata", "कम", "धीमा", "धीमी", "घटाओ", "घटा"
    )

    /**
     * +1 volume up, -1 down, 0 no direction. The last direction mentioned wins, and a complaint counts as its
     * fix: "awaaz zyada hai, kam karo" and "volume too loud, lower it" are down, "volume kam hai, badha do" is up.
     */
    private fun volumeDirection(q: String): Int {
        var s = " $q "
        for (p in volComplaintDown) s = s.replace(p, " ↓ ")
        for (p in volComplaintUp) s = s.replace(p, " ↑ ")
        var bestAt = -1
        var dir = 0
        fun consider(at: Int, d: Int) {
            if (at > bestAt) {
                bestAt = at
                dir = d
            }
        }
        consider(s.lastIndexOf('↓'), -1)
        consider(s.lastIndexOf('↑'), 1)
        for (w in volUpWords) consider(lastWordIndex(s, w), 1)
        for (w in volDownWords) consider(lastWordIndex(s, w), -1)
        return dir
    }

    fun handleCommand(rawText: String) {
        releaseRecognizer()
        val q = rawText.lowercase().trim()
        mainHandler.removeCallbacksAndMessages(null)
        allowFollowUpMic = false
        lastQueryText = rawText.trim()
        transcriptLabel.text = "\"$rawText\""
        answerLabel.visibility = View.GONE
        actionsRow.visibility = View.GONE
        picksRow.visibility = View.GONE
        activeJob?.cancel()
        orbView.setOrbState(GeminiSparkleView.State.THINKING)

        // 0. The owner's standing rules ("raat 10 baje ke baad awaaz kam rakhna", "mere niyam batao"):
        // first, or the volume block below would only turn it down now.
        val aboutAgents = com.liquidtv.launcher.data.OwnerRules.answer(context, rawText) { findAppForRule(it) }
            ?: if (com.liquidtv.launcher.data.AppWatch.asksForSlowApp(q)) com.liquidtv.launcher.data.AppWatch.answer(context)
            else if (com.liquidtv.launcher.data.TeamRules.asksForRecord(q)) com.liquidtv.launcher.data.TrustRecord.describe(com.liquidtv.launcher.data.TrustRecord.current(context))
            else null
        if (aboutAgents != null) {
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "✦ JARVIS & FRIDAY"
            answerLabel.text = aboutAgents
            answerLabel.visibility = View.VISIBLE
            recordConversationTurn(rawText, aboutAgents)
            speakOut(aboutAgents, listenForFollowUp = true)
            return
        }

        // 1. Hardware Volume / Mute / Unmute. Whole words only ("on" is not "song", "sound" is not
        // "soundtrack"), and the last direction word wins: "awaaz zyada hai, kam karo" turns it down.
        val volumeTalk = hasWord(q, "volume", "awaaz", "awaz", "aawaz", "sound", "audio", "आवाज़", "आवाज") &&
            !hasWord(q, "how", "what", "which", "why", "kaise", "kaunsa", "kaunsi", "best")
        val muteWord = hasWord(q, "mute", "म्यूट")
        val unmuteWord = hasWord(q, "unmute", "अनम्यूट")
        val volumeDir = if (volumeTalk && !muteWord && !unmuteWord) volumeDirection(q) else 0
        when {
            volumeDir > 0 -> {
                speakOut("Turning volume up")
                dismiss(stopTts = false)
                onNavigateAction("VOL_UP")
                return
            }
            volumeDir < 0 -> {
                speakOut("Turning volume down")
                dismiss(stopTts = false)
                onNavigateAction("VOL_DOWN")
                return
            }
            unmuteWord || (volumeTalk && !muteWord && hasWord(q, "chalu", "on", "wapas", "चालू", "वापस")) -> {
                dismiss(stopTts = false)
                onNavigateAction("UNMUTE")
                speakOut("Audio unmuted")
                return
            }
            // "mute the sound on TV" is mute (it used to unmute); "how to mute a chat" is a question.
            (muteWord && (volumeTalk || hasWord(q, "tv", "टीवी") || q.split(Regex("\\s+")).size <= 3) &&
                !hasWord(q, "how", "what", "why", "kaise", "someone", "chat", "group", "instagram", "whatsapp")) ||
                (volumeTalk && hasWord(q, "band", "off", "quiet", "chup", "बंद")) -> {
                dismiss(stopTts = true)
                onNavigateAction("MUTE")
                return
            }
        }

        // 2. Live Time & Date spoken answer (not "StandBy clock")
        val wantsClockOverlay = q.contains("standby") || q.contains("ambient clock") || q.contains("screen saver clock") || q == "clock" || q == "ghadi"
        if (!wantsClockOverlay && (q.contains("what time") || q.contains("time kya") || q.contains("kitne baje") || q.contains("kya time") ||
                q.contains("what date") || q.contains("tarikh") || q.contains("today's date") || q.contains("aaj kya din") || q.contains("what day"))) {
            val now = Date()
            val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(now)
            val dateStr = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now)
            val isHindiTime = q.contains("kya") || q.contains("kitne") || q.contains("tarikh") || q.contains("din")
            val reply = if (isHindiTime) "अभी $timeStr बज रहे हैं, और आज $dateStr है।" else "It is $timeStr on $dateStr."
            recordConversationTurn(rawText, reply)
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "✦ TIME & DATE"
            answerLabel.text = reply
            answerLabel.visibility = View.VISIBLE
            speakOut(reply, listenForFollowUp = true)
            return
        }

        // 3. Live TV Storage / RAM status query
        val asksTvSpace = q.contains("space") &&
            (q.contains("kitna") || q.contains("kitni") || q.contains("khali") ||
                q.contains("left") || q.contains("available") || q.contains("tv") ||
                q.contains("internal") || q.contains("disk") || q.contains("baki") ||
                q.contains("bacha") || q.contains("free")) &&
            !q.contains("fact") && !q.contains("planet") && !q.contains("baare") &&
            !q.contains("universe") && !q.contains("star") && !q.contains("galaxy")
        // RAM only as a word asked about ("ram kitni free hai"), never "drama", "Ramayan" or "Ram Setu
        // chalao". Doing something ("free RAM karo", "storage kholo") goes on to boost / Settings.
        val asksRam = hasWord(q, "ram", "रैम") && (q == "ram" || hasWord(q, "kitni", "kitna", "free", "khali",
            "bachi", "bacha", "available", "left", "status", "usage", "used", "tv", "gb", "mb", "check", "how much"))
        val wantsRamOrStorageAction = q.contains("boost") || q.contains("clean") || q.contains("setting") ||
            q.contains("free ram") || q.contains("ram free") || q.contains("clear ram") || q.contains("ram khali kar") ||
            hasWord(q, "kholo", "khol", "open", "show", "dikhao")
        if ((hasWord(q, "storage", "memory", "स्टोरेज", "मेमोरी") || asksRam || asksTvSpace) && !wantsRamOrStorageAction) {
            val statusReply = onSystemStateQuery()
            recordConversationTurn(rawText, statusReply)
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "✦ TV SYSTEM STATUS"
            answerLabel.text = statusReply
            answerLabel.visibility = View.VISIBLE
            speakOut(statusReply, listenForFollowUp = true)
            return
        }

        // 3.5 OTT Subscription Tracker & Expiry Queries / Voice Set
        SubscriptionTracker.handleVoiceCommand(prefs, rawText)?.let { (subReply, openSheet) ->
            recordConversationTurn(rawText, subReply)
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "🎟 TV SUBSCRIPTION TRACKER"
            answerLabel.text = subReply
            answerLabel.visibility = View.VISIBLE
            onNavigateAction("SUBSCRIPTIONS_REFRESH")
            if (openSheet) {
                speakOut(subReply, listenForFollowUp = false)
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        onNavigateAction("SUBSCRIPTIONS_SHEET")
                    }
                }, 800L)
            } else {
                speakOut(subReply, listenForFollowUp = true)
            }
            return
        }

        // 4. Live Weather query ("aaj mausam kaisa hai", "weather in Delhi", "weather kya hai", etc.)
        if (q.contains("mausam") || q.contains("mosam") || q.contains("weather") || q.contains("temperature") ||
            q.contains("barish") || q.contains("forecast") || q.contains("thandi") || q.contains("garmi") || q.contains("sardi")) {
            statusLabel.text = "CHECKING LIVE WEATHER..."
            activeJob = scope.launch {
                // Same cleaning as the weather lookup: "mausam kaisa rahega" or "what's the weather"
                // name no place, so they get the TV's own location.
                val explicitCity = catalog.weatherPlaceIn(q)
                val weatherQuery = if (explicitCity.length >= 2) {
                    lastWeatherCity = explicitCity
                    rawText
                } else if (!lastWeatherCity.isNullOrBlank() && (q.contains("kal") || q.contains("wahan") || q.contains("tomorrow") || q.contains("aur"))) {
                    "$rawText in $lastWeatherCity"
                } else {
                    rawText
                }
                val weatherReply = catalog.fetchLiveWeather(context, weatherQuery)
                    ?: "अभी मौसम की जानकारी नहीं मिल पा रही है। कृपया Wi-Fi चेक करके फिर से पूछें।"
                if (visibility != View.VISIBLE) return@launch
                recordConversationTurn(rawText, weatherReply)
                playChime(ToneGenerator.TONE_PROP_ACK)
                orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                statusLabel.text = "☀ LIVE WEATHER"
                answerLabel.text = weatherReply
                answerLabel.visibility = View.VISIBLE
                speakOut(weatherReply, listenForFollowUp = true)
            }
            return
        }

        // 4.4 "Jarvis ne kya kiya?", "TV ki report batao": the agents' own report, not a guess by Gemini.
        if (com.liquidtv.launcher.data.TeamRules.asksForReport(q)) {
            val report = com.liquidtv.launcher.data.DailyReport.current(context, prefs)
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "✦ JARVIS & FRIDAY"
            answerLabel.text = report
            answerLabel.visibility = View.VISIBLE
            recordConversationTurn(rawText, report)
            speakOut(com.liquidtv.launcher.data.DailyReport.spoken(report), listenForFollowUp = true)
            return
        }

        // 4.5 Autonomous Jarvis & Friday AI Agents ("TV agent run karo", "jarvis chalao", "friday chalao", "dono agent chalao")
        val mentionsFridayAgent = Regex(""".*\bfriday\b.*""").matches(q) &&
            !q.contains("night") && !q.contains("release") && !q.contains("sale") && !q.contains("deal") && !q.contains("movie")
        // Only a command runs the agents ("jarvis chalao", "dono agent chalao", "tv optimize karo");
        // a question that mentions them ("iron man me jarvis kaun hai", "optimize my diet") goes to Gemini.
        val agentName = q.contains("tv agent") || q.contains("agent") || q.contains("jarvis") || mentionsFridayAgent ||
            q.contains("जार्विस") || q.contains("जर्विस") || q.contains("फ्राइडे")
        val runVerb = Regex("""\b(chalao|chala do|chalu karo|run|start|karo|kar do)\b""").containsMatchIn(q) ||
            q.contains("चलाओ") || q.contains("चला दो") || q.contains("करो")
        val asksAbout = Regex("""\b(kaun|kya|kaise|who|what|how|why|kyun)\b""").containsMatchIn(q)
        val tvTune = (q.contains("tv") || q.contains("टीवी")) &&
            (q.contains("optimize") || q.contains("refine") || q.contains("smooth") || q.contains("better karo"))
        if (((agentName && runVerb && !asksAbout) || tvTune) &&
            !q.contains("note") && !q.contains("diary") && !Regex("""\blogs?\b""").containsMatchIn(q) && !q.contains("नोट")) {
            val runner = onRunTvAgent
            if (runner != null) {
                statusLabel.text = "✦ JARVIS & FRIDAY COLLABORATING..."
                activeJob = scope.launch {
                    val report = runner.invoke()
                    // Cancelled by a newer question: the agent swallowed the cancellation and returned
                    // normally, so don't announce a run that was aborted over the new answer.
                    if (!isActive || visibility != View.VISIBLE) return@launch
                    playChime(ToneGenerator.TONE_PROP_ACK)
                    orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                    statusLabel.text = "✦ JARVIS & FRIDAY COMPLETE"
                    answerLabel.text = report
                    answerLabel.visibility = View.VISIBLE
                    speakOut(report, listenForFollowUp = true)
                }
                return
            }
        }

        val looksWebOrQuestion = q.contains("?") || q.contains("internet") || q.contains("google") ||
            q.contains("news") || q.contains("khabar") || q.contains("खबर") || q.contains("ख़बर") ||
            q.contains("kya") || q.contains("kaun") || q.contains("कौन") || q.contains("क्या") ||
            q.contains("kab") || q.contains("कब") || q.contains("kahan") || q.contains("कहाँ") ||
            q.contains("kisse") || q.contains("किससे") || q.contains("kisne") || q.contains("किसने") ||
            q.contains("release") || q.contains("रिलीज़") || q.contains("रिलीज") ||
            q.contains("match") || q.contains("मैच") || q.contains("score") || q.contains("स्कोर") ||
            q.contains("chal raha") || q.contains("चल रहा") || q.contains("नई") || q.contains("नयी") ||
            q.contains("ताज़ा") || q.contains("लेटेस्ट") || q.contains("latest") || q.contains("batao") || q.contains("बताओ")

        // Titles, songs and questions are not launcher commands: "Game of Thrones theme song",
        // "sleep music", "Ocean's Eleven chalao", "what is a theme park?".
        // Spoken questions never end in "?", so English question words count too ("what language do
        // they speak in Brazil" opened Language settings).
        val mediaOrQuestion = looksWebOrQuestion || hasWord(q, "song", "songs", "music", "gaana", "gana", "bhajan",
            "movie", "film", "series", "episode", "trailer", "play", "chalao", "bajao", "about", "baare",
            "what", "whats", "how", "which", "who", "whose", "when", "where", "why")
        val sleepIsMedia = hasWord(q, "music", "song", "songs", "sounds", "story", "stories", "meditation", "podcast",
            "video", "gaana", "gana", "bhajan", "lori", "movie", "film", "play", "bajao", "chalao")

        // 5. Theme, Sleep Timer, Clock, Launcher Tabs
        when {
            q.contains("next wallpaper") || q.contains("change wallpaper") || q.contains("wallpaper change") ||
                q.contains("वॉलपेपर बदलो") || q.contains("अगला वॉलपेपर") -> {
                speakOut("Loading next Google TV wallpaper")
                dismiss(stopTts = false)
                onNavigateAction("NEXT_WALLPAPER")
                return
            }
            !mediaOrQuestion && (q.contains("google ambient") || q.contains("google backdrop") || q.contains("ambient mode") ||
                q.contains("screensaver") || q.contains("स्क्रीनसेवर")) -> {
                speakOut("Starting Google TV Ambient Wallpaper")
                dismiss(stopTts = false)
                onNavigateAction("GOOGLE_AMBIENT")
                return
            }
            !mediaOrQuestion && (q.contains("wallpaper") || q.contains("वॉलपेपर")) -> {
                speakOut("Applying Google TV Wallpapers on your screen")
                dismiss(stopTts = false)
                onNavigateAction("THEME_GOOGLE")
                return
            }
            // Only with "theme": "play Ocean's Eleven", "Midnight Mass" or "how deep is the ocean?"
            // used to switch the theme and restart the launcher.
            q.contains("midnight ocean") || ((hasWord(q, "midnight", "ocean")) && (q.contains("theme") || q.contains("थीम"))) -> {
                speakOut("Switching to Midnight Ocean theme")
                dismiss(stopTts = false)
                onNavigateAction("THEME_OCEAN")
                return
            }
            q.contains("warm cinema") || q.contains("cinema glow") || q.contains("cinema theme") -> {
                speakOut("Switching to Warm Cinema theme")
                dismiss(stopTts = false)
                onNavigateAction("THEME_CINEMA")
                return
            }
            q.contains("jet black") || q.contains("dark theme") || q.contains("black theme") -> {
                speakOut("Switching to Jet Black theme")
                dismiss(stopTts = false)
                onNavigateAction("THEME_JET_BLACK")
                return
            }
            q.contains("light theme") || q.contains("light mode") -> {
                speakOut("Switching to Light theme")
                dismiss(stopTts = false)
                onNavigateAction("THEME_LIGHT")
                return
            }
            q.contains("theme") && !mediaOrQuestion -> {
                speakOut("Opening Theme options")
                dismiss(stopTts = false)
                onNavigateAction("THEME_CHOOSER")
                return
            }
            q.contains("cancel sleep") || q.contains("stop timer") || q.contains("cancel timer") || q.contains("timer band") -> {
                speakOut("Sleep timer cancelled")
                dismiss(stopTts = false)
                onNavigateAction("SLEEP_CANCEL")
                return
            }
            !sleepIsMedia && (q.contains("sleep") || q.contains("timer")) && q.contains("15") -> {
                speakOut("Sleep timer set for 15 minutes")
                dismiss(stopTts = false)
                onNavigateAction("SLEEP_15")
                return
            }
            !sleepIsMedia && (q.contains("sleep") || q.contains("timer")) && q.contains("30") -> {
                speakOut("Sleep timer set for 30 minutes")
                dismiss(stopTts = false)
                onNavigateAction("SLEEP_30")
                return
            }
            !sleepIsMedia && (q.contains("sleep") || q.contains("timer")) && q.contains("60") -> {
                speakOut("Sleep timer set for 60 minutes")
                dismiss(stopTts = false)
                onNavigateAction("SLEEP_60")
                return
            }
            !sleepIsMedia && (q.contains("sleep") || q.contains("timer")) -> {
                speakOut("Opening Clock and Sleep Timer")
                dismiss(stopTts = false)
                onNavigateAction("SLEEP_SHEET")
                return
            }
            wantsClockOverlay -> {
                speakOut("Opening StandBy Clock")
                dismiss(stopTts = false)
                onNavigateAction("STANDBY_CLOCK")
                return
            }
            q == "uninstall apps" || q == "uninstall section" || q.contains("uninstall apps") || q.contains("delete apps") -> {
                speakOut("Opening Uninstall Apps")
                dismiss(stopTts = false)
                onNavigateAction("UNINSTALL_APPS")
                return
            }
            (q.startsWith("add ") || q.startsWith("save ")) && q.contains("watchlist") -> {
                val target = catalog.findBestMatchForVoice(q.removePrefix("add ").removePrefix("save ").replace("to watchlist", "").replace("watchlist", ""))
                if (target != null) {
                    speakOut("Saving ${target.title} to your Watchlist")
                    dismiss(stopTts = false)
                    onNavigateAction("WATCHLIST_ADD:${target.id}")
                    return
                }
            }
            q == "watchlist" || ((q.contains("open ") || q.contains("show ") || q.contains("go to ")) && (q.contains("watchlist") || q.contains("saved"))) -> {
                speakOut("Opening My Watchlist")
                dismiss(stopTts = false)
                onNavigateAction("WATCHLIST")
                return
            }
            q == "indian picks" || ((q.contains("open ") || q.contains("show ")) && (q.contains("indian") || q.contains("hindi"))) -> {
                speakOut("Showing Indian Picks")
                dismiss(stopTts = false)
                onNavigateAction("TRENDING_INDIAN")
                return
            }
            !looksWebOrQuestion && (q.contains("trending") || q.contains("popular")) -> {
                speakOut("Opening Trending")
                dismiss(stopTts = false)
                onNavigateAction("TRENDING")
                return
            }
            q.contains("for you") || q == "home" || q == "go home" || q.contains("home screen") -> {
                speakOut("Going Home")
                dismiss(stopTts = false)
                onNavigateAction("FOR_YOU")
                return
            }
            // "picture mode" opens the Picture Mode popup below; it used to land here and rewrite
            // the TV's motion/noise/sharpness values instead.
            q.contains("24p") || q.contains("cinema mode") || q.contains("smooth motion") -> {
                speakOut("Switching TV motion mode")
                dismiss(stopTts = false)
                onNavigateAction("CINEMA")
                return
            }
            q.contains("wifi") && (q.contains("reconnect") || q.contains("connect") || q.contains("auto") ||
                q.contains("jodo") || q.contains("check") || q.contains("कनेक्ट")) -> {
                speakOut("Checking and reconnecting saved Wi-Fi")
                dismiss(stopTts = false)
                onNavigateAction("WIFI_RECONNECT")
                return
            }
            ((q.contains("agent") || q.contains("jarvis") || q.contains("friday") || q.contains("जार्विस") || q.contains("जर्विस") || q.contains("फ्राइडे")) &&
                (q.contains("note") || q.contains("diary") || q.contains("log") || q.contains("kya kar") || q.contains("नोट"))) ||
                q.contains("agent notes") || q.contains("नोट्स") -> {
                speakOut("Opening Jarvis and Friday Notebook")
                dismiss(stopTts = false)
                onNavigateAction("AGENT_NOTES_SHEET")
                return
            }
            !looksWebOrQuestion && (q.contains("refresh") || q.contains("update")) && (q.contains("movie") || q.contains("genre") || q.contains("catalog") || q.contains("मूवी")) -> {
                speakOut("Updating today's movies across all genres")
                dismiss(stopTts = false)
                onNavigateAction("REFRESH_CATALOG")
                return
            }
            q.contains("free ram") || q.contains("boost") || q.contains("clean ram") || q.contains("clean memory") -> {
                speakOut("Boosting TV memory")
                dismiss(stopTts = false)
                onNavigateAction("BOOST_RAM")
                return
            }
            q.contains("voice picker") || q.contains("change voice") || q.contains("voice change") ||
                q.contains("gemini voice") || q.contains("hindi voice") || q.contains("indian voice") ||
                q.contains("female voice") ||
                (hasWord(q, "awaz", "aawaz", "awaaz", "आवाज़", "आवाज") && hasWord(q, "badlo", "badal", "change", "dusri", "doosri")) -> {
                speakOut("Opening Gemini Voice Picker")
                dismiss(stopTts = false)
                onNavigateAction("VOICE_PICKER")
                return
            }
            q.contains("picture mode") || q.contains("picture setting") || q.contains("पिक्चर मोड") ||
                q.contains("tasveer mode") || q.contains("movie mode") || q.contains("sport mode") || q.contains("vivid") -> {
                speakOut("Opening Picture Mode")
                dismiss(stopTts = false)
                postDelayed({
                    if (!com.liquidtv.launcher.RemoteButtonService.showPictureModePopup()) onNavigateAction("SETTINGS_DISPLAY")
                }, 350L)
                return
            }
            (q.contains("restart") || q.contains("reboot") || q.contains("रीबूट") || q.contains("रिबूट") ||
                q.contains("रेबूट") || q.contains("रीस्टार्ट") || q.contains("रिस्टार्ट") ||
                q.contains("band karke chalu") || q.contains("band kar ke chalu") || q.contains("off karke on") ||
                q.contains("बंद करके चालू") || q.contains("बंद कर के चालू") || q.contains("ऑफ करके ऑन")) &&
                !q.contains("app") && !mentionsNonTvTarget(q) -> {
                speakOut("Restarting your TV")
                dismiss(stopTts = false)
                onNavigateAction("TV_RESTART")
                return
            }
            (q.contains("tv off") || q.contains("tv ko off") || q.contains("turn off tv") || q.contains("power off") ||
                q.contains("switch off") || q.contains("shut down") || q.contains("shutdown") ||
                q.contains("tv band") || q.contains("band karo tv") || q.contains("tv ko band") ||
                q.contains("टीवी बंद") || q.contains("टीवी ऑफ") || q.contains("पावर ऑफ") ||
                q.contains("screen off")) &&
                !Regex(".*\\bon\\b.*").matches(q) && !q.contains("chalu") && !q.contains("चालू") &&
                !mentionsNonTvTarget(q) -> {
                speakOut("Turning off TV")
                dismiss(stopTts = false)
                onNavigateAction("TV_POWER_OFF")
                return
            }
            q.contains("adblock") || q.contains("ad block") || q.contains("ad blocker") ||
                q.contains("add block") || q.contains("add blocker") || q.contains("ads block") ||
                q.contains("private dns") || q.contains("hagezi") || q.contains("adguard") ||
                (Regex(".*\\b(ad|ads|add)\\b.*").matches(q) &&
                    (q.contains("band") || q.contains("hat") || q.contains("block") || q.contains("rok"))) -> {
                val (action, reply) = when {
                    q.contains("ultimate") || q.contains("strict") || q.contains("max") ->
                        "ADBLOCK_MAX" to "Switching AdBlock Shield to HaGeZi Ultimate strict mode"
                    q.contains("adguard") ->
                        "ADBLOCK_ADGUARD" to "Switching AdBlock Shield to AdGuard DNS"
                    q.contains("off") || q.contains("pause") || q.contains("disable") ->
                        "ADBLOCK_OFF" to "Pausing network AdBlock Shield"
                    q.contains("on") || q.contains("chalu") || q.contains("enable") || q.contains("start") || q.contains("lagao") ->
                        "ADBLOCK_ON" to "Enabling HaGeZi Pro Plus AdBlock Shield across your TV"
                    else -> {
                        val active = AdBlockController.currentProfile(context)
                        val speech = if (active == AdBlockProfile.OFF) {
                            "AdBlock Shield is currently paused. Opening AdBlock settings."
                        } else {
                            "AdBlock Shield is active with ${AdBlockController.currentLabel(context)}. Verifying ad servers now."
                        }
                        "ADBLOCK_CHECK" to speech
                    }
                }
                speakOut(reply)
                dismiss(stopTts = false)
                onNavigateAction(action)
                return
            }
        }

        // 6. Deep Android TV System Settings Integration (Display, Sound, Wi-Fi, Bluetooth, Storage, Apps, Developer, About, etc.)
        // Titles and questions only open Settings when they ask for it: "play The Social Network" or
        // "what language do they speak in Brazil?" are not settings requests.
        val wantsSettingsScreen = q.contains("setting") || hasWord(q, "kholo", "khol", "open", "options")
        if (!mediaOrQuestion || wantsSettingsScreen) resolveSettingsAction(q)?.let { (actionKey, spokenName) ->
            speakOut("Opening $spokenName")
            dismiss(stopTts = false)
            onNavigateAction(actionKey)
            return
        }

        // 7. HDMI / Live TV Inputs
        if (!looksWebOrQuestion && !com.liquidtv.launcher.data.LiveTvRepository.isOpenLiveTabCommand(rawText) &&
            (q.contains("hdmi") || q.contains("input") || q.contains("live tv") || q == "tv" || q.contains("set top"))
        ) {
            speakOut("Opening TV Inputs")
            dismiss(stopTts = false)
            onNavigateAction("INPUTS")
            return
        }

        // 8. Pin / Unpin / Uninstall specific App by voice
        val installedApps = installedAppsProvider()
        if (q.contains("pin ") || q.contains("unpin ")) {
            val targetApp = matchAppFromQuery(q, installedApps, stripPinWords = true)
            if (targetApp != null) {
                val msg = if (targetApp.isFavorite) "Unpinning ${targetApp.label}" else "Pinning ${targetApp.label} to Home"
                speakOut(msg)
                dismiss(stopTts = false)
                onAppAction("PIN", targetApp)
                return
            }
        }
        if (q.contains("uninstall ") || q.contains("delete ") || q.contains("remove ") || q.contains("uninstall") || q.contains("hatao")) {
            val targetApp = matchAppFromQuery(q, installedApps, stripPinWords = true)
            if (targetApp != null) {
                speakOut("Opening uninstall confirmation for ${targetApp.label}")
                dismiss(stopTts = false)
                onAppAction("UNINSTALL", targetApp)
                return
            }
        }

        // 8.5 Voice-Controlled Default App Assignment ("Set SmartTube as default music app", "Default playback app VLC save karo", etc.)
        if (handleDefaultAppCommand(rawText, q, installedApps)) {
            return
        }

        // 8.7 Live TV channels from the Live TV tab ("Aaj Tak lagao", "live channels kholo")
        if (com.liquidtv.launcher.data.LiveTvRepository.isOpenLiveTabCommand(rawText)) {
            speakOut("Opening Live TV")
            dismiss(stopTts = false)
            onNavigateAction("LIVE_TV")
            return
        }
        if (installedApps.none { q.contains(it.label.lowercase()) }) {
            com.liquidtv.launcher.data.LiveTvRepository.findInCommand(rawText)?.let { ch ->
                playChime(ToneGenerator.TONE_PROP_ACK)
                orbView.setOrbState(GeminiSparkleView.State.LAUNCHING)
                statusLabel.text = "PLAYING ${ch.name.uppercase()}..."
                speakOut("Playing ${ch.name}")
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        onNavigateAction("LIVE_PLAY:${ch.name}")
                    }
                }, 260L)
                return
            }
        }

        // 9. Universal App Launch ("Hotstar open karo", "Netflix kholo", "Open VLC", "Play Store chalu karo", etc.)
        if (q == "apps" || q == "all apps" || q == "open apps" || q == "apps open karo") {
            speakOut("Opening Apps")
            dismiss(stopTts = false)
            onNavigateAction("APPS")
            return
        }
        if (!looksWebOrQuestion) {
            matchAppLaunch(q, installedApps)?.let { app ->
                playChime(ToneGenerator.TONE_PROP_ACK)
                orbView.setOrbState(GeminiSparkleView.State.LAUNCHING)
                statusLabel.text = "OPENING ${app.label.uppercase()}..."
                speakOut("Opening ${app.label}")
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        onLaunchApp(app)
                    }
                }, 260L)
                return
            }
        }

        statusLabel.text = "GEMINI THINKING..."
        setLongAnswerMode(false)
        answerLabel.gravity = Gravity.CENTER
        prefs.addRecentGeminiQuery(rawText)
        val wantsTrailer = q.contains("trailer")
        val wantsMusicOrVideo = isYouTubeDirectPlayRequest(q)
        val isContextualPronoun = chatHistory.isNotEmpty() && Regex(
            """.*\b(it|that|this|first|second|third|pehla|dusra|teesra|wo|ye|same|more|details?|iska|uska|uske|iske)\b.*"""
        ).matches(q)
        val isChatQuestion = looksWebOrQuestion || isContextualPronoun ||
            q.contains("kaise") || q.contains("kyon") || q.contains("kyun") ||
            q.contains("suggest") || q.contains("recommend") || q.contains("haal") || q.contains("chahiye") ||
            q.contains("when") || q.contains("who") || q.contains("what") || q.contains("where") || q.contains("which")
        val autoLaunch = wantsTrailer || wantsMusicOrVideo || (!isChatQuestion && (
            q.startsWith("play ") || q.startsWith("watch ") || q.startsWith("open ") ||
                q.contains("chalao") || q.contains("lagao") || q.contains("chalu") || q.contains("kholo")
            ))
        val isHowTo = catalog.isHowToQuery(rawText)
        val isRecommendPrompt = !wantsMusicOrVideo && !isHowTo && (q.contains("best") || q.contains("recommend") || q.contains("suggest") ||
            q.contains("batao") || q.contains("jaisi") || q.contains("aaj raat") ||
            q.contains("pick") || q.contains("like ") || (q.contains("hindi") && (q.contains("movie") || q.contains("series") || q.contains("thriller"))))
        val looksGeneralQuestion = !wantsTrailer && !wantsMusicOrVideo && !q.startsWith("play ") && !q.startsWith("watch ") && !isRecommendPrompt &&
            (q.startsWith("who ") || q.startsWith("what ") || q.startsWith("where ") || q.startsWith("when ") ||
                q.startsWith("why ") || q.startsWith("how ") || q.startsWith("tell me") || q.startsWith("explain") ||
                q.contains("kya hai") || q.contains("kaun hai") || q.contains("kaise") || q.contains("kahan") ||
                q.contains("capital of") || q.endsWith("?"))

        activeJob = scope.launch {
            // 0. Direct Music / Song / Video Playback (honors saved Default Music/Playback app unless explicit "on <app>" is given)
            if (wantsMusicOrVideo) {
                val ytQuery = extractYouTubeQuery(rawText)
                if (ytQuery.isNotBlank()) {
                    val targetPkg = resolveMusicOrVideoPackage(q, installedApps)
                    val targetName = installedApps.firstOrNull { it.packageName == targetPkg }?.label ?: "YouTube"
                    playChime(ToneGenerator.TONE_PROP_ACK)
                    orbView.setOrbState(GeminiSparkleView.State.LAUNCHING)
                    statusLabel.text = "PLAYING \"$ytQuery\" ON ${targetName.uppercase()}"
                    speakOut("Playing $ytQuery on $targetName")
                    val launched = catalog.playDirectlyOnYouTube(context, ytQuery, targetPkg)
                    if (visibility == View.VISIBLE) {
                        if (launched) {
                            dismiss(stopTts = false)
                        } else {
                            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                            statusLabel.text = "COULD NOT LAUNCH ${targetName.uppercase()}"
                        }
                    }
                    return@launch
                }
            }
            // A. Optional live Gemini REST AI when API key is configured
            val apiKey = prefs.getGeminiApiKey()
            if (apiKey.isNotBlank() && !autoLaunch) {
                val aiResp = catalog.askGeminiRest(
                    apiKey, rawText, chatHistory, catalog.getCachedCityName(),
                    memoryText = AssistantMemory.formatForPrompt(context),
                    tvContext = buildTvContextForAi(installedApps)
                )
                if (visibility == View.VISIBLE && aiResp != null) {
                    val (taggedAiText, picks) = aiResp
                    // Gemini decides what to remember about the user; strip those tags from speech.
                    val rawAiText = com.liquidtv.launcher.data.OwnerRules.applyTags(context, AssistantMemory.applyTags(context, taggedAiText)) { findAppForRule(it) }
                    val actionMatch = Regex("\\[ACTION:([A-Z0-9_]+)\\]").find(rawAiText)
                    val extraMatch = Regex("\\[(PLAY|SEARCH|OPEN_APP|WATCHLIST_ADD):([^\\]]+)\\]").find(rawAiText)
                    val actionTag = actionMatch?.groupValues?.getOrNull(1)
                    val replyText = rawAiText
                        .replace(Regex("\\[ACTION:[A-Z0-9_]+\\]"), "")
                        .replace(Regex("\\[(PLAY|SEARCH|OPEN_APP|WATCHLIST_ADD):[^\\]]*\\]"), "")
                        .trim()
                    chatHistory.add(rawText to replyText)
                    if (chatHistory.size > 10) chatHistory.removeAt(0)
                    AssistantMemory.saveTurns(context, chatHistory)
                    if (actionTag == null && extraMatch != null) {
                        val kind = extraMatch.groupValues[1]
                        val arg = extraMatch.groupValues[2].trim()
                        if (runAiExtraAction(kind, arg, replyText, installedApps)) return@launch
                    }
                    val top = picks.firstOrNull()
                    playChime(ToneGenerator.TONE_PROP_ACK)
                    orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                    val searchNote = catalog.lastSearchStatus.let {
                        when {
                            it == "SEARCHED" -> " • 🌐 LIVE GOOGLE SEARCH"
                            it == "LIVE_WEB" -> " • 🌐 LIVE GOOGLE & WEB"
                            it.startsWith("ERR") -> " • SEARCH FAILED ($it)"
                            else -> ""
                        }
                    }
                    statusLabel.text = if (actionTag != null) "✦ GEMINI TV CONTROL" else "✦ GEMINI AI$searchNote"
                    showAnswerText(replyText)
                    if (actionTag != null) {
                        speakOut(replyText, listenForFollowUp = false)
                        postDelayed({
                            if (visibility == View.VISIBLE) {
                                dismiss(stopTts = false)
                                onNavigateAction(actionTag)
                            }
                        }, 650L)
                    } else {
                        speakOut(replyText, listenForFollowUp = true)
                    }
                    if (top != null && actionTag == null) {
                        matchedItem = top
                        resultButton.text = "▶  Play ${top.title}"
                        resultButton.background = LiquidTheme.solidPill(context, if (resultButton.hasFocus()) 0xFF047857.toInt() else LiquidTheme.ACCENT_GREEN, 16f, focused = resultButton.hasFocus())
                        trailerButton.background = LiquidTheme.solidPill(context, if (trailerButton.hasFocus()) 0xFFBE123C.toInt() else 0xFFE11D48.toInt(), 16f, focused = trailerButton.hasFocus())
                        actionsRow.visibility = View.VISIBLE
                        showAlternatePicks(picks)
                    }
                    return@launch
                }
            }

            // B. General Knowledge & Factual Q&A (works without API key via DuckDuckGo / Wikipedia)
            if (looksGeneralQuestion || isHowTo) {
                val fact = if (isHowTo) null else catalog.fetchGeneralAnswer(rawText)
                if (visibility == View.VISIBLE && !fact.isNullOrBlank()) {
                    recordConversationTurn(rawText, fact)
                    playChime(ToneGenerator.TONE_PROP_ACK)
                    orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                    statusLabel.text = "✦ GEMINI ANSWER"
                    answerLabel.text = fact
                    answerLabel.visibility = View.VISIBLE
                    speakOut(fact, listenForFollowUp = true)
                    return@launch
                }
            }

            // C. Multi-pick smart recommendation mode (Hindi/Hinglish/English intents)
            if (isRecommendPrompt && !autoLaunch) {
                val picks = catalog.findMultiMatchesForGemini(rawText, 3)
                if (visibility == View.VISIBLE && picks.isNotEmpty()) {
                    val top = picks.first()
                    matchedItem = top
                    playChime(ToneGenerator.TONE_PROP_ACK)
                    orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                    val pct = catalog.computeMatchPercent(top)
                    statusLabel.text = "GEMINI TOP PICKS FOR YOU"
                    answerLabel.text = "Top Pick: ${top.title} (${top.year}) • ★ ${top.rating} • $pct% Match on ${top.platform.displayName}\n${top.synopsis}"
                    answerLabel.visibility = View.VISIBLE
                    val spokenRec = "Top pick is ${top.title} on ${top.platform.displayName}, rated ${top.rating}."
                    recordConversationTurn(rawText, spokenRec)
                    speakOut(spokenRec, listenForFollowUp = true)
                    resultButton.text = "▶  Play on ${top.platform.displayName}"
                    resultButton.background = LiquidTheme.solidPill(context, if (resultButton.hasFocus()) 0xFF047857.toInt() else LiquidTheme.ACCENT_GREEN, 16f, focused = resultButton.hasFocus())
                    trailerButton.background = LiquidTheme.solidPill(context, if (trailerButton.hasFocus()) 0xFFBE123C.toInt() else 0xFFE11D48.toInt(), 16f, focused = trailerButton.hasFocus())
                    actionsRow.visibility = View.VISIBLE
                    showAlternatePicks(picks)
                    resultButton.requestFocus()
                    return@launch
                }
            }

            // D. Direct streaming catalog & live web title lookup
            val match = if (isHowTo) null else catalog.searchLiveForGemini(rawText)
            if (visibility != View.VISIBLE) return@launch

            if (match != null) {
                matchedItem = match
                playChime(ToneGenerator.TONE_PROP_ACK)
                orbView.setOrbState(if (autoLaunch) GeminiSparkleView.State.LAUNCHING else GeminiSparkleView.State.STANDBY)
                val pct = catalog.computeMatchPercent(match)
                answerLabel.text = "${match.title} (${match.year}) • ★ ${match.rating} • ${match.runtimeOrSeasons} • $pct% Match\n${match.synopsis}"
                answerLabel.visibility = View.VISIBLE

                resultButton.text = "▶  Play on ${match.platform.displayName}"
                resultButton.background = LiquidTheme.solidPill(context, if (resultButton.hasFocus()) 0xFF047857.toInt() else LiquidTheme.ACCENT_GREEN, 16f, focused = resultButton.hasFocus())
                trailerButton.background = LiquidTheme.solidPill(context, if (trailerButton.hasFocus()) 0xFFBE123C.toInt() else 0xFFE11D48.toInt(), 16f, focused = trailerButton.hasFocus())
                actionsRow.visibility = View.VISIBLE
                resultButton.requestFocus()

                if (wantsTrailer) {
                    statusLabel.text = "OPENING ${match.title.uppercase()} TRAILER ON YOUTUBE"
                    speakOut("Opening ${match.title} trailer on YouTube")
                    postDelayed({
                        if (visibility == View.VISIBLE) {
                            dismiss(stopTts = false)
                            onPlayTrailer(match)
                        }
                    }, 650L)
                } else {
                    statusLabel.text = "GEMINI ANSWER • ${match.platform.displayName.uppercase()}"
                    if (autoLaunch) {
                        speakOut("Playing ${match.title} on ${match.platform.displayName}")
                        postDelayed({
                            if (visibility == View.VISIBLE) {
                                dismiss(stopTts = false)
                                onPlayMedia(match)
                            }
                        }, 750L)
                    } else {
                        val infoReply = "${match.title}, rated ${match.rating}, available on ${match.platform.displayName}"
                        recordConversationTurn(rawText, infoReply)
                        speakOut(infoReply, listenForFollowUp = true)
                    }
                }
                return@launch
            }

            // E. Fallback general answer even if not explicitly phrased as a question
            val generalFallback = if (isHowTo) null else catalog.fetchGeneralAnswer(rawText)
            if (visibility == View.VISIBLE && !generalFallback.isNullOrBlank()) {
                recordConversationTurn(rawText, generalFallback)
                playChime(ToneGenerator.TONE_PROP_ACK)
                orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                statusLabel.text = "✦ GEMINI ANSWER"
                answerLabel.text = generalFallback
                answerLabel.visibility = View.VISIBLE
                speakOut(generalFallback, listenForFollowUp = true)
                return@launch
            }

            // F. Fallback streaming platform search
            val cleanQuery = q
                .replace(Regex("\\b(play|watch|open|search|find|chalao|lagao|kholo|karo|on netflix|on hotstar|on prime|on youtube)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            val targetPlatform = when {
                q.contains("netflix") -> Platform.NETFLIX
                q.contains("hotstar") -> Platform.HOTSTAR
                q.contains("prime") -> Platform.PRIME
                q.contains("sony") -> Platform.SONYLIV
                else -> Platform.YOUTUBE
            }

            if (cleanQuery.isNotBlank() && autoLaunch) {
                orbView.setOrbState(GeminiSparkleView.State.LAUNCHING)
                val customPlaybackPkg = prefs.getDefaultAppPackage(DefaultAppRole.PLAYBACK)
                val useCustomPlayback = !q.contains("netflix") && !q.contains("hotstar") &&
                    !q.contains("prime") && !q.contains("sony") && !q.contains("youtube") &&
                    customPlaybackPkg.isNotBlank()
                if (useCustomPlayback) {
                    val label = installedApps.firstOrNull { it.packageName == customPlaybackPkg }?.label ?: "Default Player"
                    statusLabel.text = "PLAYING \"$cleanQuery\" ON ${label.uppercase()}"
                    speakOut("Playing $cleanQuery on $label")
                    catalog.playDirectlyOnYouTube(context, cleanQuery, customPlaybackPkg)
                    if (visibility == View.VISIBLE) dismiss(stopTts = false)
                } else if (targetPlatform == Platform.YOUTUBE) {
                    val ytDefaultPkg = prefs.getDefaultAppPackage(DefaultAppRole.TRAILER).ifBlank { Platform.YOUTUBE.packageName }
                    val label = installedApps.firstOrNull { it.packageName == ytDefaultPkg }?.label ?: "YouTube"
                    statusLabel.text = "PLAYING \"$cleanQuery\" ON ${label.uppercase()}"
                    speakOut("Playing $cleanQuery on $label")
                    catalog.playDirectlyOnYouTube(context, cleanQuery, ytDefaultPkg)
                    if (visibility == View.VISIBLE) dismiss(stopTts = false)
                } else {
                    statusLabel.text = "OPENING ${targetPlatform.displayName.uppercase()} FOR \"$cleanQuery\""
                    speakOut("Searching $cleanQuery on ${targetPlatform.displayName}")
                    postDelayed({
                        if (visibility == View.VISIBLE) {
                            dismiss(stopTts = false)
                            catalog.launchSearchOnPlatform(context, cleanQuery, targetPlatform)
                        }
                    }, 700L)
                }
            } else {
                // Gemini couldn't answer (API limit or network): show live web results instead of "no match".
                statusLabel.text = "SEARCHING THE WEB..."
                val web = if (isChatQuestion || isHowTo || looksGeneralQuestion) catalog.webResultsAnswer(rawText) else null
                if (visibility != View.VISIBLE) return@launch
                orbView.setOrbState(GeminiSparkleView.State.STANDBY)
                if (web != null) {
                    recordConversationTurn(rawText, web)
                    statusLabel.text = "🌐 WEB RESULTS"
                    showAnswerText(web)
                    speakOut("Gemini अभी जवाब नहीं दे पाया, इसलिए web पर मिले नतीजे स्क्रीन पर दिखा रही हूँ।", listenForFollowUp = true)
                } else {
                    statusLabel.text = "GEMINI READY — PICK AN ACTION BELOW"
                    val fallbackMsg = "I didn't find a direct match for $rawText. Try asking for weather, an app, a setting, or open Gemini Web."
                    showAnswerText(fallbackMsg)
                    speakOut("Sorry, I could not match $rawText. Try asking something else.", listenForFollowUp = true)
                }
            }
        }
    }

    private fun resolveMusicOrVideoPackage(q: String, apps: List<AppEntry>): String {
        val explicitPkg = when {
            q.contains("smarttube") || q.contains("smart tube") || q.contains("snaptube") -> "org.smarttube.beta"
            q.contains("youtube music") -> "com.google.android.youtube.tvmusic"
            q.contains("on youtube") || q.contains("youtube pe") || q.contains("youtube par") ||
                q.contains("youtube mein") || q.contains("youtube me") -> "com.google.android.youtube.tv"
            q.contains("on vlc") || q.contains("vlc pe") || q.contains("vlc par") -> "org.videolan.vlc"
            else -> null
        }
        if (explicitPkg != null && apps.any { it.packageName == explicitPkg }) {
            return explicitPkg
        }
        val isAudioOrMusic = Regex(".*\\b(song|songs|gaana|gana|music|audio|bhajan|rap|track|lofi|sunao|bajao)\\b.*").matches(q)
        val role = if (isAudioOrMusic) DefaultAppRole.MUSIC else DefaultAppRole.PLAYBACK
        val saved = prefs.getDefaultAppPackage(role)
        if (saved.isNotBlank() && apps.any { it.packageName == saved }) {
            return saved
        }
        return prefs.getDefaultAppPackage(DefaultAppRole.MUSIC).ifBlank { Platform.YOUTUBE.packageName }
    }

    private fun handleDefaultAppCommand(rawText: String, q: String, installedApps: List<AppEntry>): Boolean {
        if (!q.contains("default") && !q.contains("defult")) return false

        // System-level Default Home / Launcher role requires Android's system dialog
        if (q.contains("home") || q.contains("launcher")) {
            speakOut("Opening Default Home Launcher settings")
            dismiss(stopTts = false)
            onNavigateAction("SETTINGS_DEFAULT_HOME")
            return true
        }

        if (q.contains("reset") || q.contains("clear")) {
            prefs.clearAllDefaultApps()
            val msg = "All Gemini default apps have been reset to standard TV defaults."
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = "✦ DEFAULT APPS RESET"
            answerLabel.text = msg
            answerLabel.visibility = View.VISIBLE
            speakOut("All default apps reset")
            return true
        }

        val role = when {
            q.contains("music") || q.contains("audio") || q.contains("song") || q.contains("gaana") || q.contains("gana") ->
                DefaultAppRole.MUSIC
            q.contains("trailer") -> DefaultAppRole.TRAILER
            q.contains("browser") || q.contains("web") -> DefaultAppRole.BROWSER
            q.contains("file") -> DefaultAppRole.FILES
            q.contains("playback") || q.contains("player") || q.contains("video") || q.contains("streaming") || q.contains("media") ->
                DefaultAppRole.PLAYBACK
            else -> null
        }

        val wantsSave = q.contains("set") || q.contains("save") || q.contains("make") || q.contains("use") ||
            q.contains("keep") || q.contains("karo") || q.contains("kar ") || q.contains("kardo") ||
            q.contains("kar do") || q.contains("rakh") || q.contains("bana") || q.contains("as ") ||
            q.contains("ko ") || q.contains("change")

        if (!wantsSave && (q.contains("show") || q.contains("open") || q.contains("dikhao") || q.contains("check") ||
                q.contains("list") || q.contains("setting") || q.contains("kya") || q.contains("kaun") || role == null)
        ) {
            if (q.contains("system")) {
                speakOut("Opening Android Default Apps settings")
                dismiss(stopTts = false)
                onNavigateAction("SETTINGS_DEFAULT_APPS")
            } else {
                speakOut("Opening your saved Default Apps")
                dismiss(stopTts = false)
                onNavigateAction("DEFAULT_APPS")
            }
            return true
        }

        val candidateText = q
            .replace(Regex("\\b(set|save|make|use|keep|assign|change|as|my|the|for|to|in|app|apps|application|default|defult|mera|meri|mere|ko|ke|ka|ki|roop|rupe|mein|me|karo|kar|kardo|rakh|rakho|bana|banao|banado|de|do|please|pls|music|audio|song|playback|player|video|trailer|browser|web|file|files|manager|streaming|media|isko|is|yeh|ye|that|this)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val matchedApp = if (candidateText.isNotBlank()) findBestAppFromCleaned(candidateText, installedApps) else null
        val targetRole = role ?: DefaultAppRole.PLAYBACK

        if (matchedApp == null) {
            speakOut("Choose which app you want for ${targetRole.displayLabel}")
            dismiss(stopTts = false)
            onNavigateAction("DEFAULT_APPS")
            return true
        }

        prefs.setDefaultAppPackage(targetRole, matchedApp.packageName)
        val confirm = "Saved ${matchedApp.label} as your ${targetRole.displayLabel}."
        playChime(ToneGenerator.TONE_PROP_ACK)
        orbView.setOrbState(GeminiSparkleView.State.STANDBY)
        statusLabel.text = "✓  ${targetRole.displayLabel.uppercase()} SAVED"
        answerLabel.text = "$confirm\nRaw command: \"$rawText\""
        answerLabel.visibility = View.VISIBLE
        speakOut("Saved ${matchedApp.label} as your ${targetRole.displayLabel}")
        return true
    }

    private fun resolveSettingsAction(q: String): Pair<String, String>? {
        val mentionsSettings = q.contains("setting") || q.contains("options") || q.contains("preferences")
        return when {
            q.contains("display") || q.contains("resolution") || q.contains("brightness") ||
                q.contains("screen setting") || q.contains("sound setting") || q.contains("audio setting") ||
                q.contains("picture setting") -> "SETTINGS_DISPLAY" to "Display and Sound settings"
            q.contains("bluetooth") || q.contains("remote pair") || q.contains("accessor") ->
                "SETTINGS_BLUETOOTH" to "Bluetooth and Accessories settings"
            q.contains("wifi") || q.contains("wi-fi") || q.contains("network") || q.contains("internet setting") ->
                "SETTINGS_WIFI" to "Network and Wi-Fi settings"
            q.contains("storage") && (mentionsSettings || q.contains("open") || q.contains("kholo") || q.contains("show")) ->
                "SETTINGS_STORAGE" to "Storage settings"
            (q.contains("app") && q.contains("setting")) || q.contains("manage apps") ->
                "SETTINGS_APPS" to "App settings"
            (q.contains("date") || q.contains("time zone") || q.contains("timezone")) && mentionsSettings ->
                "SETTINGS_DATE_TIME" to "Date and Time settings"
            q.contains("language") || q.contains("bhasha") ->
                "SETTINGS_LANGUAGE" to "Language settings"
            q.contains("keyboard") && (mentionsSettings || q.contains("open") || q.contains("kholo")) ->
                "SETTINGS_KEYBOARD" to "Keyboard settings"
            q.contains("accessibility") || q.contains("caption") ->
                "SETTINGS_ACCESSIBILITY" to "Accessibility settings"
            q.contains("security") || q.contains("privacy") || q.contains("unknown source") ->
                "SETTINGS_SECURITY" to "Security and Privacy settings"
            q.contains("developer") || q.contains("usb debug") ->
                "SETTINGS_DEVELOPER" to "Developer options"
            q.contains("about tv") || q.contains("device info") || q.contains("system info") ->
                "SETTINGS_ABOUT" to "About TV settings"
            q.contains("account") && (mentionsSettings || q.contains("open") || q.contains("kholo") || q.contains("google")) ->
                "SETTINGS_ACCOUNT" to "Account settings"
            q.contains("screensaver") || q.contains("screen saver") || q.contains("ambient mode") ->
                "SETTINGS_AMBIENT" to "Ambient Screen Saver settings"
            q.contains("energy") || q.contains("power setting") ->
                "SETTINGS_ENERGY" to "Power and Energy settings"
            mentionsSettings -> "SETTINGS" to "TV settings"
            else -> null
        }
    }

    private fun isYouTubeDirectPlayRequest(q: String): Boolean {
        if (q.contains("trailer") || q.contains("setting")) return false
        if (q.contains("joke") || q.contains("kahani") || q.contains("story") || q.contains("shayari") ||
            q.contains("haal") || q.contains("suggest") || q.contains("recommend") || q.endsWith("?")
        ) {
            return false
        }
        val strippedApp = stripLaunchVerbs(q)
        if (strippedApp == "youtube" || strippedApp == "youtube tv" || strippedApp == "youtube music" ||
            strippedApp == "smarttube" || strippedApp == "smart tube" || strippedApp == "smarttube beta" || strippedApp == "snaptube"
        ) {
            return false
        }
        val hasSongOrMusicCue = Regex(".*\\b(song|songs|gaana|gana|music|audio|bhajan|rap|track|video|lofi)\\b.*").matches(q)
        val hasExplicitYouTubeTarget = q.contains("on youtube") || q.contains("youtube pe") ||
            q.contains("youtube par") || q.contains("youtube mein") || q.contains("youtube me")
        val hasPlayVerb = q.startsWith("play ") || q.contains("play ") || q.contains("watch ") ||
            q.contains("chalao") || q.contains("lagao") || q.contains("sunao") || q.contains("bajao") || q.contains("kholo")
        return (hasSongOrMusicCue && hasPlayVerb) || (hasExplicitYouTubeTarget && hasPlayVerb) ||
            ((q.contains("sunao") || q.contains("bajao")) && (q.contains("gaana") || q.contains("gana") || q.contains("song") || q.contains("music")))
    }

    private fun extractYouTubeQuery(rawText: String): String {
        val cleaned = rawText.lowercase()
            .replace(Regex("\\b(on youtube|in youtube|youtube pe|youtube par|youtube mein|youtube me|youtube|play|watch|open|sunao|bajao|chalao|lagao|kholo|karo|karna|kar de|karde|kardo|mujhe|koi|ek|mera|meri|mere|please|pls|gaana|gana|pe|par|me|mein)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { rawText.trim() }
    }

    /**
     * True when a restart / power-off phrase is about something else ("wifi restart karo",
     * "subtitles switch off", "youtube band karke chalu"), so the TV itself is never rebooted
     * or turned off by mistake.
     */
    private fun mentionsNonTvTarget(q: String): Boolean {
        val others = listOf(
            "wifi", "wi-fi", "wi fi", "वाईफाई", "router", "internet", "इंटरनेट", "bluetooth", "ब्लूटूथ",
            "youtube", "netflix", "prime", "hotstar", "sony", "smarttube", "video", "वीडियो", "song", "gaana", "gana", "गाना",
            "movie", "film", "show", "episode", "subtitle", "caption", "sound", "volume", "आवाज़", "mic", "माइक",
            "adblock", "ad block", "timer", "टाइमर", "jarvis", "friday", "gemini", "जेमिनी", "remote", "रिमोट",
            "light", "लाइट", "fan", "पंखा", "phone", "फोन", "mobile"
        )
        return others.any { q.contains(it) }
    }

    /** Live TV facts for Gemini, so it answers from reality instead of guessing. */
    private fun buildTvContextForAi(installedApps: List<AppEntry>): String {
        val apps = installedApps.take(40).joinToString(", ") { it.label }
        val watchlist = catalog.getItemsByIds(prefs.getWatchlistIds()).take(10).joinToString(", ") { it.title }
        return buildString {
            append("Installed apps: $apps. ")
            append("Subscriptions: ${SubscriptionTracker.summaryPillText(prefs)}. ")
            append(PlatformAccess.summaryForPrompt()).append(" ")
            append("Watchlist: ${watchlist.ifBlank { "empty" }}. ")
            append("Viewing taste: ${TasteProfile.summaryForPrompt()}. ")
            append(com.liquidtv.launcher.data.TvHealth.line(context)).append(" ")
            val trendIntel = catalog.liveTrendingSummary.ifBlank { AgentNotebook.readSnapshot(context).webIntel }
            if (trendIntel.isNotBlank()) {
                append("Live Google/Web Trending Shows & Movies (Jarvis & Friday): $trendIntel")
            }
        }
    }

    /** Runs Gemini's [PLAY]/[SEARCH]/[OPEN_APP]/[WATCHLIST_ADD] tag. Returns true if handled. */
    private fun runAiExtraAction(kind: String, arg: String, replyText: String, installedApps: List<AppEntry>): Boolean {
        fun showAndSpeak(status: String, followUp: Boolean = false) {
            playChime(ToneGenerator.TONE_PROP_ACK)
            orbView.setOrbState(GeminiSparkleView.State.STANDBY)
            statusLabel.text = status
            answerLabel.text = replyText
            answerLabel.visibility = View.VISIBLE
            speakOut(replyText, listenForFollowUp = followUp)
        }
        when (kind) {
            "PLAY" -> {
                val item = catalog.getItemsByIds(listOf(arg)).firstOrNull() ?: catalog.findBestMatchForVoice(arg) ?: return false
                TasteProfile.record(item, TasteProfile.Signal.GEMINI_PLAY)
                showAndSpeak("✦ PLAYING ${item.title.uppercase()}")
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        onPlayMedia(item)
                    }
                }, 900L)
                return true
            }
            "WATCHLIST_ADD" -> {
                val item = catalog.getItemsByIds(listOf(arg)).firstOrNull() ?: catalog.findBestMatchForVoice(arg) ?: return false
                showAndSpeak("✦ SAVED TO WATCHLIST", followUp = true)
                onNavigateAction("WATCHLIST_ADD:${item.id}")
                return true
            }
            "OPEN_APP" -> {
                val app = matchAppFromQuery(arg.lowercase(), installedApps, stripPinWords = false) ?: return false
                showAndSpeak("✦ OPENING ${app.label.uppercase()}")
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        onLaunchApp(app)
                    }
                }, 900L)
                return true
            }
            "SEARCH" -> {
                val platName = arg.substringBefore(':').trim()
                val query = arg.substringAfter(':', "").trim()
                if (query.isBlank()) return false
                val platform = Platform.values().firstOrNull {
                    it.displayName.equals(platName, true) || platName.contains(it.displayName, true) || it.displayName.contains(platName, true)
                } ?: Platform.YOUTUBE
                showAndSpeak("✦ SEARCHING ${platform.displayName.uppercase()}")
                postDelayed({
                    if (visibility == View.VISIBLE) {
                        dismiss(stopTts = false)
                        catalog.launchSearchOnPlatform(context, query, platform)
                    }
                }, 900L)
                return true
            }
        }
        return false
    }

    private fun matchAppLaunch(q: String, apps: List<AppEntry>): AppEntry? {
        if (apps.isEmpty()) return null
        // Never intercept media/music playback or trailer requests as bare app opens
        if (isYouTubeDirectPlayRequest(q)) return null
        if (q.contains("trailer") || ((q.contains("play ") || q.contains("watch ")) && (q.contains(" on ") || q.contains(" pe ") || q.contains(" par ")))) {
            return null
        }
        val cleaned = stripLaunchVerbs(q)
        if (cleaned.isBlank()) return null
        return findBestAppFromCleaned(cleaned, apps)
    }

    private fun matchAppFromQuery(q: String, apps: List<AppEntry>, stripPinWords: Boolean): AppEntry? {
        val cleaned = stripLaunchVerbs(
            if (stripPinWords) q.replace(Regex("\\b(pin|unpin|uninstall|delete|remove|hatao|from|home|dock|to)\\b"), " ") else q
        )
        if (cleaned.isBlank()) return null
        return findBestAppFromCleaned(cleaned, apps)
    }

    private fun stripLaunchVerbs(q: String): String {
        return q.replace(Regex("\\b(open|launch|start|run|kholo|khol|chalu|chalao|lagao|karo|karna|kar|do|please|pls|plz|bhai|app|application|ko|the|my|tv)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * The app a spoken rule names, as package and label. Only a clear match: a rule runs by itself
     * later, so "9 baje ka match" must not end up as some app with "match" in its name.
     */
    private fun findAppForRule(name: String): Pair<String, String>? {
        val spoken = mapOf("यूट्यूब" to "youtube", "नेटफ्लिक्स" to "netflix", "हॉटस्टार" to "hotstar", "प्राइम वीडियो" to "prime video", "प्राइम" to "prime",
            "स्मार्टट्यूब" to "smarttube", "स्मार्ट ट्यूब" to "smarttube", "सोनी लिव" to "sony liv", "सोनी" to "sony", "वीएलसी" to "vlc", "लाइव टीवी" to "live tv", "यूट्यूब म्यूजिक" to "youtube music")
        val n = name.trim().lowercase().let { spoken[it] ?: it }
        if (n.length < 2) return null
        val app = findBestAppFromCleaned(n, installedAppsProvider()) ?: return null
        val label = app.label.lowercase()
        val clear = label == n || label.replace(" ", "") == n.replace(" ", "") || (n.length >= 3 && label.startsWith(n)) || !label.contains(n) && !n.contains(label)
        return if (clear) app.packageName to app.label else null
    }

    private fun findBestAppFromCleaned(cleaned: String, apps: List<AppEntry>): AppEntry? {
        val aliasPkg = mapOf(
            "hotstar" to "in.startv.hotstar",
            "jiohotstar" to "in.startv.hotstar",
            "jio hotstar" to "in.startv.hotstar",
            "disney hotstar" to "in.startv.hotstar",
            "netflix" to "com.netflix.ninja",
            "prime" to "com.amazon.amazonvideo.livingroom",
            "prime video" to "com.amazon.amazonvideo.livingroom",
            "amazon prime" to "com.amazon.amazonvideo.livingroom",
            "youtube" to "com.google.android.youtube.tv",
            "youtube tv" to "com.google.android.youtube.tv",
            "youtube music" to "com.google.android.youtube.tvmusic",
            "smarttube" to "org.smarttube.beta",
            "smart tube" to "org.smarttube.beta",
            "smarttube beta" to "org.smarttube.beta",
            "smart tube beta" to "org.smarttube.beta",
            "snaptube" to "org.smarttube.beta",
            "sony" to "com.sonyliv",
            "sonyliv" to "com.sonyliv",
            "sony liv" to "com.sonyliv",
            "netmirror" to "app.netmirror.newtv",
            "net mirror" to "app.netmirror.newtv",
            "vlc" to "org.videolan.vlc",
            "browsehere" to "com.tcl.browser",
            "browse here" to "com.tcl.browser",
            "browser" to "com.tcl.browser",
            "fx" to "nextapp.fx",
            "file manager" to "nextapp.fx",
            "files" to "nextapp.fx",
            "live tv" to "com.mediatek.wwtv.tvcenter",
            "localsend" to "org.localsend.localsend_app",
            "local send" to "org.localsend.localsend_app",
            "send files" to "com.yablio.sendfilestotv",
            "nordvpn" to "com.nordvpn.android",
            "nord vpn" to "com.nordvpn.android",
            "nord" to "com.nordvpn.android",
            "vpn 3000" to "com.gi.vpn",
            "vpn" to "com.gi.vpn",
            "play store" to "com.android.vending",
            "playstore" to "com.android.vending",
            "store" to "com.android.vending"
        )
        aliasPkg[cleaned]?.let { pkg ->
            apps.firstOrNull { it.packageName == pkg }?.let { return it }
        }

        // Exact label match first
        apps.firstOrNull { it.label.lowercase() == cleaned }?.let { return it }
        // Starts-with or contains match when query matches an app label tightly
        apps.firstOrNull { it.label.lowercase().startsWith(cleaned) || cleaned == it.label.lowercase().replace(" ", "") }?.let { return it }
        if (cleaned.length >= 3) {
            apps.firstOrNull { it.label.lowercase().contains(cleaned) || cleaned.contains(it.label.lowercase()) }?.let { return it }
        }
        return null
    }

    private fun showAlternatePicks(picks: List<MediaItem>) {
        picksRow.removeAllViews()
        if (picks.size <= 1) {
            picksRow.visibility = View.GONE
            return
        }
        for (item in picks) {
            val chip = makeMiniChip("${item.title} (${item.platform.displayName})") {
                matchedItem = item
                val pct = catalog.computeMatchPercent(item)
                statusLabel.text = "GEMINI PICK • ${item.platform.displayName.uppercase()}"
                answerLabel.text = "${item.title} (${item.year}) • ★ ${item.rating} • ${item.runtimeOrSeasons} • $pct% Match\n${item.synopsis}"
                resultButton.text = "▶  Play on ${item.platform.displayName}"
                resultButton.requestFocus()
            }
            picksRow.addView(chip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = LiquidTheme.dp(context, 8f)
            })
        }
        LiquidTheme.applyNewYorkTree(picksRow)
        picksRow.visibility = View.VISIBLE
    }

    private fun openGeminiWeb(query: String = "") {
        dismiss()
        try {
            val url = if (query.isNotBlank()) {
                "https://gemini.google.com/app?q=" + URLEncoder.encode(query, "UTF-8")
            } else {
                "https://gemini.google.com"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun playChime(tone: Int) {
        try {
            toneGen?.startTone(tone, 80)
        } catch (_: Exception) {
        }
    }

    fun release() {
        // Stop the orb's per-frame callback and any pending mic retry/watchdog, or they keep the
        // destroyed activity alive (and a retry could open a recognizer that is never destroyed).
        orbView.stopAnimation()
        mainHandler.removeCallbacksAndMessages(null)
        releaseRecognizer()
        activeJob?.cancel()
        scope.cancel()
        pendingSpeech = null
        shutdownTtsNow()
        try {
            toneGen?.release()
        } catch (_: Exception) {
        }
    }

    private fun logAvailableIndianVoices() {
        val voices = try { tts?.voices.orEmpty() } catch (_: Exception) { emptySet() }
        voices.filter { it.locale.country.equals("IN", ignoreCase = true) || it.locale.language == "hi" }
            .sortedBy { it.name }
            .forEach { v ->
                Log.i("LiquidTV_TTS", "Voice name=${v.name} locale=${v.locale} q=${v.quality} net=${v.isNetworkConnectionRequired}")
            }
    }

    private fun isFemaleHindiToken(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("hia") || n.contains("hic") || n.contains("hie") || n.contains("hif") || n.contains("female")
    }

    private fun isMaleIndianToken(name: String): Boolean {
        val n = name.lowercase()
        return n.contains("hib") || n.contains("hid") || n.contains("end") || n.contains("enf") || n.contains("male")
    }

    private fun pickBestVoice(language: String, preferFemale: Boolean): Voice? {
        val voices = try { tts?.voices.orEmpty() } catch (_: Exception) { emptySet() }
        val langVoices = voices.filter { v ->
            v.locale.language.equals(language, ignoreCase = true) &&
                v.locale.country.equals("IN", ignoreCase = true) &&
                !v.name.endsWith("-language")
        }
        val filtered = if (preferFemale) {
            langVoices.filter { !isMaleIndianToken(it.name) }.ifEmpty { langVoices }
        } else {
            langVoices.filter { isMaleIndianToken(it.name) }.ifEmpty { langVoices }
        }
        return filtered.sortedWith(
            compareByDescending<Voice> { if (it.name.contains("hic", true)) 2 else if (preferFemale && isFemaleHindiToken(it.name)) 1 else 0 }
                .thenBy { if (it.isNetworkConnectionRequired) 1 else 0 }
                .thenByDescending { it.quality }
        ).firstOrNull()
    }

    private fun applySavedVoice() {
        val engine = tts ?: return
        val preset = prefs.getGeminiVoicePreset()
        val savedName = prefs.getGeminiVoiceName()
        engine.setSpeechRate(prefs.getGeminiSpeechRate())
        if (savedName.isNotBlank()) {
            val match = try { engine.voices.orEmpty().firstOrNull { it.name == savedName } } catch (_: Exception) { null }
            if (match != null) {
                engine.voice = match
                return
            }
        }
        when (preset) {
            "en_in_female" -> {
                val v = pickBestVoice("en", preferFemale = true)
                if (v != null) engine.voice = v else engine.setLanguage(Locale("en", "IN"))
            }
            "hi_male" -> {
                val v = pickBestVoice("hi", preferFemale = false)
                if (v != null) engine.voice = v else engine.setLanguage(Locale("hi", "IN"))
            }
            else -> {
                val v = pickBestVoice("hi", preferFemale = true)
                if (v != null) {
                    engine.voice = v
                } else {
                    val res = engine.setLanguage(Locale("hi", "IN"))
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale("en", "IN"))
                    }
                }
            }
        }
    }

    fun getVoiceOptions(): List<GeminiVoiceOption> {
        val hiLocale = Locale("hi", "IN")
        val enInLocale = Locale("en", "IN")
        val options = mutableListOf<GeminiVoiceOption>()
        val allVoices = try { tts?.voices.orEmpty() } catch (_: Exception) { emptySet() }

        val hiVoices = allVoices
            .filter { it.locale.language == "hi" && !it.name.endsWith("-language") && !it.isNetworkConnectionRequired }
            .ifEmpty { allVoices.filter { it.locale.language == "hi" && !it.name.endsWith("-language") } }
            .sortedBy { if (it.name.contains("hic", true)) "0" else it.name }

        val labelNamesFemale = listOf("Ananya (Warm Default)", "Kavya (Clear)", "Meera (Bright)", "Priya")
        var fIdx = 0
        var mIdx = 0
        for (v in hiVoices.distinctBy { it.name.substringBefore("-local").substringBefore("-network") }.take(4)) {
            val male = isMaleIndianToken(v.name)
            val title = if (male) {
                val n = listOf("Kabir", "Aarav").getOrElse(mIdx++) { "Male ${mIdx + 1}" }
                "🇮🇳  Hindi Male • $n"
            } else {
                val n = labelNamesFemale.getOrElse(fIdx++) { "Female ${fIdx + 1}" }
                "🇮🇳  Hindi Female • $n"
            }
            options.add(
                GeminiVoiceOption(
                    id = "voice:${v.name}",
                    label = title,
                    voiceName = v.name,
                    locale = hiLocale,
                    previewText = "नमस्ते! मैं Gemini हूँ, और अब मैं आपकी टीवी पर इसी भारतीय आवाज़ में बात करूँगी।"
                )
            )
        }

        if (options.isEmpty()) {
            listOf(
                Triple("hi-in-x-hic-local", "🇮🇳  Hindi Female • Ananya (Warm Default)", "नमस्ते! मैं Gemini हूँ, और अब मैं आपकी टीवी पर इसी भारतीय आवाज़ में बात करूँगी।"),
                Triple("hi-in-x-hia-local", "🇮🇳  Hindi Female • Kavya (Clear)", "नमस्ते! मैं Gemini हूँ, और अब मैं आपकी टीवी पर इसी भारतीय आवाज़ में बात करूँगी।"),
                Triple("hi-in-x-hie-local", "🇮🇳  Hindi Female • Meera (Bright)", "नमस्ते! मैं Gemini हूँ, और अब मैं आपकी टीवी पर इसी भारतीय आवाज़ में बात करूँगी।"),
                Triple("hi-in-x-hid-local", "🇮🇳  Hindi Male • Kabir", "नमस्ते! मैं Gemini हूँ, और अब मैं आपकी टीवी पर इसी भारतीय आवाज़ में बात करूँगी।")
            ).forEach { (voiceName, title, sample) ->
                options.add(
                    GeminiVoiceOption(
                        id = "voice:$voiceName",
                        label = title,
                        voiceName = voiceName,
                        locale = hiLocale,
                        previewText = sample
                    )
                )
            }
        }

        val enInVoices = allVoices
            .filter {
                it.locale.language == "en" &&
                    it.locale.country.equals("IN", ignoreCase = true) &&
                    !it.name.endsWith("-language") &&
                    !it.isNetworkConnectionRequired
            }
            .ifEmpty {
                allVoices.filter {
                    it.locale.language == "en" &&
                        it.locale.country.equals("IN", ignoreCase = true) &&
                        !it.name.endsWith("-language")
                }
            }
            .distinctBy { it.name.substringBefore("-local").substringBefore("-network") }
            .take(2)

        var enF = 0
        var enM = 0
        for (v in enInVoices) {
            val male = isMaleIndianToken(v.name)
            val title = if (male) "🎙  Indian English Male ${++enM}" else "🎙  Indian English Female ${++enF}"
            options.add(
                GeminiVoiceOption(
                    id = "voice:${v.name}",
                    label = title,
                    voiceName = v.name,
                    locale = enInLocale,
                    previewText = "Namaste! I am Gemini speaking in an Indian English voice on your TV."
                )
            )
        }
        if (enInVoices.isEmpty()) {
            listOf(
                "en-in-x-ena-local" to "🎙  Indian English Female 1",
                "en-in-x-end-local" to "🎙  Indian English Male 1"
            ).forEach { (voiceName, title) ->
                options.add(
                    GeminiVoiceOption(
                        id = "voice:$voiceName",
                        label = title,
                        voiceName = voiceName,
                        locale = enInLocale,
                        previewText = "Namaste! I am Gemini speaking in an Indian English voice on your TV."
                    )
                )
            }
        }
        return options
    }

    fun currentVoiceId(): String {
        val name = prefs.getGeminiVoiceName()
        if (name.isNotBlank()) return "voice:$name"
        val best = pickBestVoice("hi", preferFemale = true)?.name
        return if (!best.isNullOrBlank()) "voice:$best" else prefs.getGeminiVoicePreset()
    }

    fun selectVoiceOption(option: GeminiVoiceOption, preview: Boolean = true) {
        prefs.setGeminiVoicePreset(option.id)
        prefs.setGeminiVoiceName(option.voiceName.orEmpty())
        applySavedVoice()
        if (preview) {
            speakOut(option.previewText)
        }
    }

    fun setSpeechRateOption(rate: Float, preview: Boolean = true) {
        prefs.setGeminiSpeechRate(rate)
        if (ttsReady) tts?.setSpeechRate(rate)
        if (preview) {
            speakOut("नमस्ते! अब मेरी बोलने की स्पीड अपडेट हो गई है।")
        }
    }

    private fun speakOut(message: String, listenForFollowUp: Boolean = false) {
        if (message.isBlank()) {
            if (listenForFollowUp) {
                allowFollowUpMic = true
                mainHandler.postDelayed({ triggerFollowUpMic() }, 250L)
            }
            return
        }
        allowFollowUpMic = listenForFollowUp
        mainHandler.removeCallbacks(followUpWatchdog)
        if (!ttsReady || tts == null) {
            // Engine starts lazily; speak as soon as it is ready, plus safety watchdog for follow-up mic.
            pendingSpeech = message to listenForFollowUp
            ensureTts()
            if (listenForFollowUp) {
                val estWait = (message.length * 75L + 5500L).coerceIn(6000L, 16000L)
                mainHandler.postDelayed(followUpWatchdog, estWait)
            }
            return
        }
        ttsHandler.removeCallbacks(ttsIdleShutdown)
        try {
            val preset = prefs.getGeminiVoicePreset()
            val savedName = prefs.getGeminiVoiceName()
            // If user uses default Hindi Female mode, auto-pronounce pure Latin English sentences smoothly too
            if (savedName.isBlank() && preset == "hi_female") {
                val hasDevanagari = message.any { it in '\u0900'..'\u097F' }
                val v = if (hasDevanagari) pickBestVoice("hi", true) else pickBestVoice("hi", true) ?: pickBestVoice("en", true)
                if (v != null) tts?.voice = v
            }
            val uid = if (listenForFollowUp) "gem_followup_${System.currentTimeMillis()}" else "gem_${System.currentTimeMillis()}"
            val res = tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, uid) ?: TextToSpeech.ERROR
            if (listenForFollowUp) {
                if (res != TextToSpeech.SUCCESS) {
                    mainHandler.postDelayed({ triggerFollowUpMic() }, 350L)
                } else {
                    val estWait = (message.length * 85L + 4000L).coerceIn(5500L, 18000L)
                    mainHandler.postDelayed(followUpWatchdog, estWait)
                }
            }
        } catch (_: Exception) {
            if (listenForFollowUp) mainHandler.postDelayed({ triggerFollowUpMic() }, 350L)
        }
    }

    private fun stopSpeaking() {
        allowFollowUpMic = false
        pendingSpeech = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        if (tts != null) scheduleTtsIdleShutdown()
    }

    fun dismiss(stopTts: Boolean = true) {
        hideKeyboard()
        allowFollowUpMic = false
        isListeningActive = false
        mainHandler.removeCallbacksAndMessages(null)
        if (stopTts) stopSpeaking()
        activeJob?.cancel()
        releaseRecognizer()
        orbView.stopAnimation()
        visibility = View.GONE
        if (tts != null) scheduleTtsIdleShutdown()
        onDismiss()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            dismiss()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Shows [text] as the answer. Long answers (recipes with steps) get the orb's space, start
     * aligned so numbered steps line up, and scroll from the top.
     */
    private fun showAnswerText(text: String) {
        val isLong = text.length > 320 || text.count { it == '\n' } >= 3
        setLongAnswerMode(isLong)
        answerLabel.gravity = if (isLong) Gravity.START else Gravity.CENTER
        answerLabel.text = text
        answerLabel.visibility = View.VISIBLE
        answerScroll.scrollTo(0, 0)
    }

    private fun setLongAnswerMode(on: Boolean) {
        if (longAnswer == on) return
        longAnswer = on
        orbView.visibility = if (on) View.GONE else View.VISIBLE
        answerScroll.requestLayout()
    }

    private companion object {
        const val SHORT_ANSWER_DP = 138f
        const val LONG_ANSWER_DP = 236f
        const val TTS_BUSY_RECHECK_MS = 1200L
    }
}
