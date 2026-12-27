package com.liquidtv.launcher.ui

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/**
 * The RAM Boost button's animation ring: a glowing arc that sweeps round the button while
 * memory is being freed. Set as the button's foreground and drive [progress] from 0 to 1.
 */
class BoostRingDrawable(
    private val color: Int,
    private val strokePx: Float
) : Drawable() {

    var progress: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidateSelf()
        }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = strokePx
        this.color = this@BoostRingDrawable.color
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = strokePx * 2.4f
        this.color = this@BoostRingDrawable.color
        alpha = 0x70
        maskFilter = BlurMaskFilter(strokePx * 2f, BlurMaskFilter.Blur.NORMAL)
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        this.color = this@BoostRingDrawable.color
        alpha = 0x30
    }
    private val oval = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val inset = strokePx * 1.5f
        oval.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
        canvas.drawOval(oval, track)
        val sweep = 360f * progress
        if (sweep <= 0f) return
        canvas.drawArc(oval, -90f, sweep, false, glow)
        canvas.drawArc(oval, -90f, sweep, false, ring)
    }

    override fun setAlpha(alpha: Int) {
        ring.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        ring.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
