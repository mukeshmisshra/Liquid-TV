package com.liquidtv.launcher.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import android.view.View
import androidx.annotation.RequiresApi

/**
 * The picture on a big film card. A new film's picture can come in behind a lens of glass that
 * sweeps across the old one from the right, bending both.
 *
 * Made to stay smooth on a small TV GPU: pictures are cut to exactly this view's size beforehand
 * ([frame], off the main thread), only the narrow lens does real work (everything beside it is one
 * plain copy), and at rest nothing runs. A TV that still can't keep up gets a short fade instead.
 */
class HeroArtView(context: Context) : View(context) {

    private var art: Bitmap? = null
    private var oldArt: Bitmap? = null
    private var placeholder: Drawable? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var glass: GlassSweep? = null
    private var sweeping = false
    private var startedAt = 0L
    private var frames = 0

    val hasArt: Boolean get() = art != null

    /** Shows [colours] until the next picture is there. */
    fun clear(colours: Drawable) {
        finish()
        waiting = null
        art = null
        placeholder = colours
        invalidate()
    }

    /** Shows [framed] (made by [frame]); with [sweep] it comes in behind the glass. */
    fun show(framed: Bitmap, sweep: Boolean) {
        finish()
        waiting = null
        val before = art
        art = framed
        placeholder = null
        if (sweep && before != null && before !== framed && isShown && ValueAnimator.areAnimatorsEnabled()) {
            oldArt = before
            sweeping = !glassTooSlow && startGlass(before, framed)
            // Hands both pictures to the GPU now, so the first frame doesn't wait for them.
            before.prepareToDraw()
            framed.prepareToDraw()
        }
        invalidate()
    }

    /** For a page that has not been laid out yet: [src] is cut to size and shown as soon as it is. */
    fun showWhenSized(src: Bitmap) {
        if (width > 0 && height > 0) show(frame(src, width, height), sweep = false) else waiting = src
    }

    private var waiting: Bitmap? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val src = waiting ?: return
        if (w > 0 && h > 0) show(frame(src, w, h), sweep = false)
    }

    private fun startGlass(from: Bitmap, to: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            (glass ?: GlassSweep().also { glass = it }).setPictures(from, to)
            true
        } catch (e: Exception) {
            Log.w(TAG, "No glass on this TV: ${e.message}")
            glassTooSlow = true
            false
        }
    }

    private fun finish() {
        oldArt = null
        sweeping = false
        startedAt = 0L
        frames = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) glass?.release()
    }

    override fun onDraw(canvas: Canvas) {
        val now = art
        if (now == null) {
            placeholder?.let { it.setBounds(0, 0, width, height); it.draw(canvas) }
            return
        }
        val before = oldArt
        if (before == null) {
            drawWhole(canvas, now, 255)
            return
        }
        // The clock starts with the first frame really drawn.
        if (startedAt == 0L) startedAt = drawingTime
        val length = if (sweeping) SWEEP_MS else FADE_MS
        val t = (drawingTime - startedAt).toFloat() / length
        if (t >= 1f) {
            if (sweeping) judge(frames, drawingTime - startedAt)
            finish()
            drawWhole(canvas, now, 255)
            return
        }
        frames++
        if (sweeping && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            glass?.draw(canvas, width.toFloat(), height.toFloat(), eased(t))
        } else {
            drawWhole(canvas, before, 255)
            drawWhole(canvas, now, (eased(t) * 255).toInt())
        }
        postInvalidateOnAnimation()
    }

    private val whole = Rect()
    private fun drawWhole(canvas: Canvas, bmp: Bitmap, alpha: Int) {
        paint.alpha = alpha
        whole.set(0, 0, width, height)
        canvas.drawBitmap(bmp, null, whole, paint)
    }

    private fun judge(frames: Int, ms: Long) {
        Log.i(TAG, "Glass: $frames frames in $ms ms")
        slowSweeps = if (tooSlow(frames, ms)) slowSweeps + 1 else 0
        if (slowSweeps >= 2) glassTooSlow = true
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // Left in the middle of a sweep: the new picture is simply there on coming back.
        if (!isVisible) finish()
    }

    /** The glass itself: a bowed lens moving right to left, the old picture on its left, the new on its right. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class GlassSweep {
        private val shader = RuntimeShader(GLASS)
        private val paint = Paint()

        fun setPictures(from: Bitmap, to: Bitmap) {
            shader.setInputShader("oldArt", picture(from))
            shader.setInputShader("newArt", picture(to))
        }

        private fun picture(bmp: Bitmap) = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }

        fun draw(canvas: Canvas, w: Float, h: Float, t: Float) {
            shader.setFloatUniform("size", w, h)
            shader.setFloatUniform("t", t)
            paint.shader = shader
            canvas.drawRect(0f, 0f, w, h, paint)
        }

        /** Lets go of the pictures between sweeps. */
        fun release() {
            if (nothing == null) nothing = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            nothing?.let { setPictures(it, it) }
        }

        private var nothing: Bitmap? = null
    }

    companion object {
        private const val TAG = "HeroArt"
        private const val SWEEP_MS = 900L
        private const val FADE_MS = 300L
        /** Fewer frames a second than this looks like stutter, not like glass. */
        private const val MIN_FPS = 24

        private var slowSweeps = 0
        private var glassTooSlow = false

        internal fun tooSlow(frames: Int, ms: Long): Boolean = ms > 0 && frames * 1000L / ms < MIN_FPS

        /** Starts and ends softly. */
        internal fun eased(t: Float): Float = t * t * (3f - 2f * t)

        /** The part of a [bw] x [bh] picture that fills a [w] x [h] frame: left, top, right, bottom. */
        internal fun coverCrop(bw: Int, bh: Int, w: Int, h: Int): IntArray {
            val cw = minOf(bw, (bh.toLong() * w / h).toInt()).coerceAtLeast(1)
            val ch = minOf(bh, (bw.toLong() * h / w).toInt()).coerceAtLeast(1)
            val left = (bw - cw) / 2
            val top = (bh - ch) / 2
            return intArrayOf(left, top, left + cw, top + ch)
        }

        /**
         * [src] as it will stand in a [w] x [h] frame. Wide art fills it. A tall poster cropped into
         * it left only a dark slice (a face, a letter), so a tall one is shown whole, over a soft
         * blurred copy of itself.
         */
        fun frame(src: Bitmap, w: Int, h: Int): Bitmap {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            if (src.height > src.width) {
                val tiny = Bitmap.createScaledBitmap(src, 12, 18, true)
                c.drawBitmap(tiny, null, Rect(0, 0, w, h), p)
                c.drawColor(0x8C000000.toInt())
                val shownW = h.toFloat() * src.width / src.height
                c.drawBitmap(src, null, RectF((w - shownW) / 2, 0f, (w + shownW) / 2, h.toFloat()), p)
            } else {
                val (l, t, r, b) = coverCrop(src.width, src.height, w, h)
                c.drawBitmap(src, Rect(l, t, r, b), Rect(0, 0, w, h), p)
            }
            out.setHasAlpha(false)
            return out
        }

        private const val GLASS = """
uniform shader oldArt;
uniform shader newArt;
uniform float2 size;
uniform float t;

half4 main(float2 p) {
  float v = p.y / size.y - 0.5;
  float amount = smoothstep(0.0, 0.14, min(t, 1.0 - t));
  float reach = size.x * 0.17;
  float front = size.x * (1.20 - 1.40 * t + amount * (0.24 * v * v + 0.012 * sin(v * 6.3 + t * 5.0)));
  float d = (p.x - front) / reach;
  float left = 1.0 - t;
  float2 oldP = float2(p.x + size.x * 0.10 * t * t, p.y);
  float2 newP = float2(p.x - size.x * 0.10 * left * left, p.y);
  if (d <= -1.0) return oldArt.eval(oldP);
  if (d >= 1.0) return newArt.eval(newP);

  float edge = 1.0 - d * d;
  float lens = edge * edge * amount;
  float2 bend = float2(d * reach * 1.1 * lens, v * size.y * 0.09 * lens);
  float2 split = float2(size.x * 0.007 * lens, 0.0);
  half3 c;
  if (d < 0.0) {
    float2 q = oldP + bend;
    c = half3(oldArt.eval(q - split).r, oldArt.eval(q).g, oldArt.eval(q + split).b);
  } else {
    float2 q = newP + bend;
    c = half3(newArt.eval(q - split).r, newArt.eval(q).g, newArt.eval(q + split).b);
  }
  float seam = 1.0 - smoothstep(0.0, 0.05, abs(d));
  float rim = 1.0 - smoothstep(0.0, 0.13, abs(d + 0.60));
  float glint = 1.0 - smoothstep(0.0, 0.20, abs(d - 0.66));
  float light = (0.20 * seam + 0.20 * rim + 0.26 * glint * glint + 0.07 * edge) * amount;
  c += half3(light * (1.0 - 0.6 * c));
  return half4(min(c, half3(1.0)), 1.0);
}
"""
    }
}
