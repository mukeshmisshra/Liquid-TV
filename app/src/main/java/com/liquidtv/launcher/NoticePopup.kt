package com.liquidtv.launcher

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.liquidtv.launcher.ui.LiquidTheme

/**
 * A small card in the top right corner, over any app: one line from Jarvis and Friday, with up to
 * two buttons when it asks something. Without buttons it takes no keys at all. With buttons,
 * [RemoteButtonService] sends it left, right, OK and Back; every other key still reaches the app.
 */
class NoticePopup(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var root: LinearLayout? = null
    private var chips: List<TextView> = emptyList()
    private var focus = 0
    private var shownAt = 0L
    private var onClose: ((Int) -> Unit)? = null
    private val timeout = Runnable { close(NONE) }

    val isShowing: Boolean get() = root != null
    val takesKeys: Boolean get() = root != null && chips.isNotEmpty()

    /** [closed] gets the index of the button chosen, or -1. */
    fun show(text: String, buttons: List<String>, showMs: Long, closed: (Int) -> Unit): Boolean {
        if (root != null) return false
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = LiquidTheme.tintedGlass(context, 18f)
        }
        panel.addView(TextView(context).apply {
            this.text = "Jarvis & Friday"
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(LiquidTheme.TEXT_SECONDARY)
            typeface = LiquidTheme.fontRegular(context)
        })
        panel.addView(TextView(context).apply {
            this.text = text
            textSize = LiquidTheme.Type.BODY_LARGE
            setTextColor(LiquidTheme.TEXT_PRIMARY)
            typeface = LiquidTheme.fontSemibold(context)
            maxWidth = dp(360)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        if (buttons.isNotEmpty()) {
            val bar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
            chips = buttons.mapIndexed { i, label ->
                TextView(context).apply {
                    this.text = label
                    textSize = LiquidTheme.Type.BODY
                    typeface = LiquidTheme.fontSemibold(context)
                    gravity = Gravity.CENTER
                    minWidth = dp(92)
                    setPadding(dp(18), dp(8), dp(18), dp(8))
                    bar.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) })
                }
            }
            panel.addView(bar)
        } else chips = emptyList()
        focus = 0
        paint()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(32); y = dp(28) }
        return try {
            wm.addView(panel, lp)
            root = panel
            onClose = closed
            shownAt = SystemClock.uptimeMillis()
            panel.alpha = 0f
            panel.translationX = dp(40).toFloat()
            panel.animate().alpha(1f).translationX(0f).setDuration(LiquidTheme.Motion.NORMAL).start()
            handler.postDelayed(timeout, showMs)
            true
        } catch (_: Exception) {
            root = null
            chips = emptyList()
            false
        }
    }

    fun close(choice: Int = NONE) {
        handler.removeCallbacks(timeout)
        val v: View = root ?: return
        root = null
        chips = emptyList()
        v.animate().cancel()
        v.animate().alpha(0f).setDuration(LiquidTheme.Motion.FAST).withEndAction { try { wm.removeView(v) } catch (_: Exception) { } }.start()
        onClose.also { onClose = null }?.invoke(choice)
    }

    /** True if the key was used. A press that was already on its way when the card appeared is not an answer. */
    fun handleKey(event: KeyEvent): Boolean {
        // By when the button went down: letting go of one held since before the card used to answer it.
        if (!takesKeys || event.downTime < shownAt + SETTLE_MS) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) move(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) move(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!down) close(focus)
            // Back sends it away: a no where there is one, else nothing.
            KeyEvent.KEYCODE_BACK -> if (!down) close(if (chips.size > 1) 1 else 0)
            else -> return false
        }
        return true
    }

    private fun move(by: Int) {
        focus = (focus + by).coerceIn(0, chips.size - 1)
        paint()
    }

    private fun paint() = chips.forEachIndexed { i, chip ->
        val on = i == focus
        chip.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (on) LiquidTheme.BUTTON_FOCUS_FILL else 0)
            if (!on) setStroke(dp(1), 0x73FFFFFF)
        }
        chip.setTextColor(if (on) LiquidTheme.BUTTON_FOCUS_INK else LiquidTheme.TEXT_PRIMARY)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    companion object {
        const val NONE = -1
        private const val SETTLE_MS = 700L
    }
}
