package com.liquidtv.launcher

import com.liquidtv.launcher.ui.LiquidTheme
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Compact picture-mode popup that floats over ANY app (accessibility overlay window).
 * Opened with the remote's ☰ button, by holding the mic button, or by asking Gemini.
 * Hides by itself after a few seconds without a button press, so it never stays over the movie.
 *
 * Remote keys are routed here by [RemoteButtonService] while the popup is open (so a key can't be
 * lost to the app behind it when that app grabs focus); D-pad focus inside the window also works.
 */
class PictureModePopup(private val context: Context) {

    private data class Mode(val value: Int, val label: String)

    private val modes = listOf(
        Mode(PictureTuning.MOVIE, "Movie"),
        Mode(PictureTuning.SPORT, "Sport"),
        Mode(PictureTuning.VIVID, "Vivid"),
        Mode(PictureTuning.STANDARD, "Standard"),
        Mode(PictureTuning.GAME, "Game"),
        Mode(PictureTuning.ENERGY, "Energy Saving"),
        Mode(PictureTuning.MUSIC, "Music")
    )

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { hide() }
    private var root: LinearLayout? = null
    private var title: TextView? = null
    private val rows = mutableListOf<TextView>()
    private var focusIdx = 0
    /** Where BACK goes (the Status sheet it was opened from); null when it was opened over an app. */
    private var onBack: (() -> Unit)? = null
    // Live preview: moving onto a mode shows it on screen at once; OK keeps it, Back / timeout
    // goes back to the mode that was on when the popup opened.
    private var openedMode = -1
    private var confirmed = false
    private var previewed = false
    private val previewRunnable = Runnable {
        val m = modes.getOrNull(focusIdx) ?: return@Runnable
        val hw = PictureTuning.hardwareModeFor(context, m.value)
        if (root == null || hw == PictureTuning.currentMode(context)) return@Runnable
        try {
            Settings.Global.putInt(context.contentResolver, "picture_mode", hw)
            previewed = true
            refreshTexts(hw)
            title?.text = "Preview: ${m.label}  ·  ${PictureTuning.soundLabel(context, m.value)}  ·  OK to keep"
        } catch (_: Exception) {
        }
    }

    val isShowing: Boolean get() = root != null

    private fun revertPreview() {
        if (previewed && openedMode >= 0 && PictureTuning.currentMode(context) != openedMode) {
            try {
                Settings.Global.putInt(context.contentResolver, "picture_mode", openedMode)
            } catch (_: Exception) {
            }
        }
        previewed = false
    }

    fun show(onBack: (() -> Unit)? = null) {
        this.onBack = onBack
        if (root != null) {
            bumpTimer()
            return
        }
        rows.clear()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            // See-through, so the film behind it shows what each mode does.
            background = LiquidTheme.tintedGlass(context, 18f)
            // The panel itself is the only focusable view; the highlighted row is tracked in
            // focusIdx, so Android's automatic "focus the first row" can't move the highlight.
        }
        title = TextView(context).apply {
            textSize = LiquidTheme.Type.LABEL
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            LiquidTheme.legible(this)
            typeface = com.liquidtv.launcher.ui.LiquidTheme.fontSemibold(context)
            letterSpacing = 0.02f
            setPadding(dp(4), 0, 0, dp(8))
        }
        panel.addView(title)
        // Bottom bar: one horizontal row of mode chips, then the tuning toggle.
        val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(bar)
        val count = modes.size + 2 // + tuning toggle + auto toggle
        for (i in 0 until count) {
            val row = TextView(context).apply {
                textSize = LiquidTheme.Type.BODY
                setTextColor(LiquidTheme.TEXT_PRIMARY)
                typeface = com.liquidtv.launcher.ui.LiquidTheme.fontRegular(context)
                gravity = Gravity.CENTER
                minWidth = dp(84)
                setPadding(dp(16), dp(9), dp(16), dp(9))
                isFocusable = false
                setSingleLine(true)
            }
            rows.add(row)
            bar.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = if (i == modes.size - 1) dp(16) else if (i == count - 1) 0 else dp(6)
            })
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Not focusable: keys the popup doesn't use (Play/Pause, media keys) still reach the app.
            // The remote's D-pad / OK / Back are routed here by RemoteButtonService.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28)
        }
        try {
            wm.addView(panel, lp)
            root = panel
            AutoPictureMode.popupOpen = true
            openedMode = PictureTuning.currentMode(context)
            confirmed = false
            previewed = false
            panel.alpha = 0f
            panel.translationY = dp(60).toFloat()
            panel.animate().alpha(1f).translationY(0f).setDuration(LiquidTheme.Motion.NORMAL)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            val current = PictureTuning.currentMode(context)
            focusIdx = modes.indexOfFirst { it.value == PictureTuning.baseMode(current) }.coerceAtLeast(0)
            refreshTexts(null)
            paint()
            bumpTimer()
        } catch (_: Exception) {
            root = null
        }
    }

    fun hide() {
        handler.removeCallbacks(autoHide)
        handler.removeCallbacks(previewRunnable)
        if (root != null && !confirmed) revertPreview()
        previewed = false
        root?.let { v ->
            // Slide back down, then remove.
            v.animate().cancel()
            v.animate().alpha(0f).translationY(dp(60).toFloat()).setDuration(LiquidTheme.Motion.FAST)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction {
                    try {
                        wm.removeView(v)
                    } catch (_: Exception) {
                    }
                }.start()
        }
        root = null
        title = null
        onBack = null
        rows.clear()
        AutoPictureMode.popupOpen = false
    }

    /** Remote key routed by the accessibility service. Returns true if consumed. */
    fun handleKey(event: KeyEvent): Boolean {
        if (root == null) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        // A mode was chosen and the popup is about to close: another press must not preview the next
        // mode, which then stayed on instead of the chosen one.
        if (confirmed) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && !down) hide()
            return event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER ||
                event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || event.keyCode == KeyEvent.KEYCODE_BACK
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> if (down) moveFocus(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> if (down) moveFocus(+1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (!down && event.repeatCount == 0) activate(focusIdx)
            KeyEvent.KEYCODE_BACK -> if (!down) {
                val back = onBack
                hide()
                back?.invoke()
            }
            else -> return false
        }
        if (down) bumpTimer()
        return true
    }

    private fun moveFocus(delta: Int) {
        if (rows.isEmpty()) return
        focusIdx = (focusIdx + delta).coerceIn(0, rows.size - 1)
        paint()
        handler.removeCallbacks(previewRunnable)
        if (focusIdx < modes.size) {
            handler.postDelayed(previewRunnable, PREVIEW_DELAY_MS)
        } else if (previewed && !confirmed) {
            // On the Tuning / Auto buttons: undo any preview, so they act on the mode that was on
            // screen when the popup opened (scrolling past the modes must not change anything).
            revertPreview()
            refreshTexts(openedMode)
        }
    }

    private fun activate(i: Int) {
        when {
            i < modes.size -> applyMode(modes[i])
            i == modes.size -> toggleTuning()
            else -> toggleAuto()
        }
    }

    private fun applyMode(m: Mode) {
        handler.removeCallbacks(previewRunnable)
        confirmed = true
        val hw = PictureTuning.hardwareModeFor(context, m.value)
        try {
            Settings.Global.putInt(context.contentResolver, "picture_mode", hw)
        } catch (_: Exception) {
            confirmed = false
            title?.text = "Could not change picture mode"
            return
        }
        refreshTexts(hw)
        title?.text = if (AutoPictureMode.isEnabled(context)) {
            val where = AutoPictureMode.rememberUserPick(context, m.value)
            when (where) {
                "home" -> "${m.label} set as everyday default"
                "sport" -> "${m.label} remembered for sport"
                "songs" -> "${m.label} remembered for songs"
                else -> "${m.label} remembered for $where"
            }
        } else "${m.label} applied"
        // Tuning (incl. HDR/SDR picture values, Dolby sound/Atmos/Bass, and night rules) after TV loads the mode.
        handler.postDelayed({ PictureTuning.applyFor(context, hw) }, 1200L)
        handler.postDelayed({ PictureTuning.applyFor(context, hw) }, 3500L)
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, 700L)
    }

    private fun toggleAuto() {
        val on = !AutoPictureMode.isEnabled(context)
        AutoPictureMode.setEnabled(context, on)
        refreshTexts(PictureTuning.currentMode(context))
        title?.text = if (on) "Auto mode on: picture follows what you watch" else "Auto mode off"
        bumpTimer()
    }

    private fun toggleTuning() {
        val mode = PictureTuning.currentMode(context)
        if (!PictureTuning.isManaged(mode)) {
            title?.text = "User mode keeps your own settings"
            return
        }
        handler.removeCallbacks(previewRunnable)
        val nowOriginal = !PictureTuning.usesOriginal(context, mode)
        PictureTuning.setUsesOriginal(context, mode, nowOriginal)
        PictureTuning.applyFor(context, mode)
        refreshTexts(mode)
        title?.text = if (nowOriginal) "Original settings applied" else "Expert tuning applied"
        bumpTimer()
    }

    private fun refreshTexts(selectedOverride: Int?) {
        val current = selectedOverride ?: PictureTuning.currentMode(context)
        val base = PictureTuning.baseMode(current)
        if (selectedOverride == null) {
            val hdrTag = if (PictureTuning.isHdrMode(current)) " HDR" else if (PictureTuning.isDolbyVisionMode(current)) " DV" else ""
            val nightTag = if (PictureTuning.isNight()) "  ·  Night" else ""
            title?.text = "Picture Mode$hdrTag$nightTag  ·  ${PictureTuning.soundLabel(context, base)}"
        }
        modes.forEachIndexed { i, m -> rows.getOrNull(i)?.text = m.label }
        val toggle = rows.getOrNull(modes.size) ?: return
        toggle.text = when {
            !PictureTuning.isManaged(current) -> "Tuning: Off"
            PictureTuning.usesOriginal(context, base) -> "Tuning: Original"
            else -> "Tuning: Expert"
        }
        rows.getOrNull(modes.size + 1)?.text = if (AutoPictureMode.isEnabled(context)) "Auto: On" else "Auto: Off"
        paint(base)
    }

    private fun paint(current: Int = PictureTuning.baseMode(PictureTuning.currentMode(context))) {
        val baseCurrent = PictureTuning.baseMode(current)
        rows.forEachIndexed { i, row ->
            val selected = i < modes.size && modes[i].value == baseCurrent
            row.background = pill(i == focusIdx, selected, i >= modes.size)
            row.typeface = if (i == focusIdx || selected) com.liquidtv.launcher.ui.LiquidTheme.fontSemibold(context)
            else com.liquidtv.launcher.ui.LiquidTheme.fontRegular(context)
            row.setTextColor(if (i == focusIdx) LiquidTheme.BUTTON_FOCUS_INK else LiquidTheme.TEXT_PRIMARY)
        }
    }

    private fun bumpTimer() {
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, AUTO_HIDE_MS)
    }

    private fun pill(focused: Boolean, selected: Boolean, isToggle: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(
            when {
                focused -> LiquidTheme.BUTTON_FOCUS_FILL // white, as on every other button
                selected -> 0x553B82F6
                else -> 0
            }
        )
        if (selected && !focused) setStroke(dp(2), 0xFF60A5FA.toInt())
        else if (!focused) setStroke(dp(1), if (isToggle) 0x9938BDF8.toInt() else 0x73FFFFFF)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val AUTO_HIDE_MS = 6_000L
        private const val PREVIEW_DELAY_MS = 600L
    }
}
