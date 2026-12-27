package com.liquidtv.launcher.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Hardware-accelerated Apple Genie mesh-warp transition on App / Media start & close.
 * Uses a 10x10 bitmap mesh with cubic S-curve funneling from source card bounds to full screen.
 */
class GenieOverlayView(context: Context) : View(context) {

    private val cols = 10
    private val rows = 10
    private val verts = FloatArray((cols + 1) * (rows + 1) * 2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var snapshot: Bitmap? = null
    private val proxyBitmap: Bitmap = Bitmap.createBitmap(48, 28, Bitmap.Config.RGB_565).apply {
        val c = Canvas(this)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(
            0f, 0f, 48f, 28f,
            intArrayOf(0xFF0EA5E9.toInt(), 0xFF6366F1.toInt(), 0xFF0F172A.toInt()),
            null,
            android.graphics.Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, 48f, 28f, p)
    }
    private var sourceRect = RectF()
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var lastOriginRect: RectF? = null

    init {
        visibility = GONE
    }

    fun hasPendingReturn(): Boolean = lastOriginRect != null

    fun animateLaunch(originView: View?, onLaunchReady: () -> Unit) {
        val rect = captureOriginRect(originView)
        lastOriginRect = RectF(rect)
        if (width <= 0 || height <= 0) {
            onLaunchReady()
            return
        }

        snapshot = proxyBitmap
        sourceRect.set(rect)
        visibility = VISIBLE
        bringToFront()

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LiquidTheme.Motion.NORMAL
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) { cancelled = true }

                override fun onAnimationEnd(animation: Animator) {
                    // Also called for a cancelled animation: another launch took over, so this one must not start too.
                    if (cancelled) return
                    onLaunchReady()
                    postDelayed({
                        visibility = GONE
                        snapshot = null
                    }, 90L)
                }
            })
            start()
        }
    }

    fun animateReturnFromApp(rootContent: View) {
        val target = lastOriginRect ?: return
        lastOriginRect = null
        if (width <= 0 || height <= 0 || rootContent.width <= 0) return

        snapshot = proxyBitmap
        sourceRect.set(target)
        visibility = VISIBLE
        bringToFront()

        animator?.cancel()
        animator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = LiquidTheme.Motion.NORMAL
            interpolator = PathInterpolator(0.16f, 1f, 0.3f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visibility = GONE
                    snapshot = null
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = snapshot ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // t=0 is source card, t=1 is full screen
        val t = progress.coerceIn(0f, 1f)
        val invT = 1f - t

        // Slight dim behind Genie warp
        canvas.drawColor(((invT * 0f + t * 0.65f) * 255).toInt() shl 24)

        var idx = 0
        for (r in 0..rows) {
            val v = r.toFloat() / rows
            // Genie S-curve funnel factor along vertical axis
            val funnel = (3f * v * v - 2f * v * v * v)
            val rowMix = (t + invT * (0.25f + 0.75f * funnel)).coerceIn(0f, 1f)

            val left = sourceRect.left * (1f - rowMix)
            val right = sourceRect.right + (w - sourceRect.right) * rowMix
            val top = sourceRect.top * invT
            val bottom = sourceRect.bottom + (h - sourceRect.bottom) * t
            val y = top + (bottom - top) * v

            for (c in 0..cols) {
                val u = c.toFloat() / cols
                verts[idx++] = left + (right - left) * u
                verts[idx++] = y
            }
        }
        paint.alpha = (255 * (0.35f + 0.65f * (1f - kotlin.math.abs(t - 0.5f) * 0.4f))).toInt()
        canvas.drawBitmapMesh(bmp, cols, rows, verts, 0, null, 0, paint)
    }

    private fun captureOriginRect(originView: View?): RectF {
        if (originView == null || !originView.isAttachedToWindow) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            return RectF(cx - 120f, cy - 70f, cx + 120f, cy + 70f)
        }
        val loc = IntArray(2)
        originView.getLocationInWindow(loc)
        val selfLoc = IntArray(2)
        getLocationInWindow(selfLoc)
        val l = (loc[0] - selfLoc[0]).toFloat()
        val t = (loc[1] - selfLoc[1]).toFloat()
        return RectF(l, t, l + originView.width, t + originView.height)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        snapshot = null
        proxyBitmap.recycle()
        super.onDetachedFromWindow()
    }
}
