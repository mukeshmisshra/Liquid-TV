package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.view.View

/**
 * Dual-theme canvas: pure Jet Black (#000000 default) or Apple Light Frosted canvas,
 * pre-baked into RGB_565 + cached on GPU hardware layer so scrolling/focus stay 60fps.
 */
class LiquidBackdropView(context: Context) : View(context) {

    private var cachedBitmap: Bitmap? = null
    private var wallpaperBitmap: Bitmap? = null
    private var bakedWallpaper: Bitmap? = null
    private var renderedPreset: ThemePreset? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val srcRect = Rect()
    private val destRect = Rect()
    private var targetAccent = LiquidTheme.ACCENT_CYAN

    override fun isOpaque(): Boolean = true

    fun hasWallpaper(): Boolean = wallpaperBitmap?.let { !it.isRecycled } == true

    fun setWallpaperBitmap(bmp: Bitmap?) {
        if (wallpaperBitmap === bmp) return
        val old = wallpaperBitmap
        wallpaperBitmap = bmp
        if (old != null && !old.isRecycled) {
            old.recycle()
        }
        bakedWallpaper?.recycle()
        bakedWallpaper = null
        invalidate()
    }

    fun setAccentColor(color: Int) {
        targetAccent = color
    }

    private fun drawAccentTint(c: Canvas, bw: Int, bh: Int) {
        val r = Color.red(targetAccent)
        val g = Color.green(targetAccent)
        val b = Color.blue(targetAccent)
        val glowAlpha = when (LiquidTheme.preset) {
            ThemePreset.JET_BLACK -> 18
            ThemePreset.MIDNIGHT_OCEAN, ThemePreset.WARM_CINEMA -> 32
            ThemePreset.LIGHT -> 24
            ThemePreset.GOOGLE_WALLPAPER -> 22
        }
        val p = Paint().apply {
            shader = RadialGradient(
                bw * 0.78f,
                bh * 0.18f,
                bw * 0.45f,
                intArrayOf(Color.argb(glowAlpha, r, g, b), Color.argb(0, r, g, b)),
                null,
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
    }

    /**
     * Darker behind the top bar and the lower rows, lighter in the middle so the wallpaper still
     * shows (dark themes only). Baked into the backdrop once, instead of a full-screen see-through
     * view the GPU had to paint over the whole screen on every frame.
     */
    private fun drawReadabilityScrim(c: Canvas, bw: Int, bh: Int) {
        if (!LiquidTheme.isJetBlack) return
        val p = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, bh.toFloat(),
                intArrayOf(0xB3000000.toInt(), 0x59000000, 0x73000000, 0xB3000000.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
    }

    private fun ensureBakedWallpaper(wp: Bitmap, w: Int, h: Int): Bitmap {
        bakedWallpaper?.takeIf { !it.isRecycled }?.let { return it }
        val bw = 640
        val bh = 360
        val out = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
        val c = Canvas(out)
        val viewRatio = w.toFloat() / h.toFloat()
        val bmpRatio = wp.width.toFloat() / wp.height.toFloat()
        if (bmpRatio > viewRatio) {
            val cw = (wp.height * viewRatio).toInt()
            val left = ((wp.width - cw) / 2).coerceAtLeast(0)
            srcRect.set(left, 0, left + cw, wp.height)
        } else {
            val ch = (wp.width / viewRatio).toInt()
            val top = ((wp.height - ch) / 2).coerceAtLeast(0)
            srcRect.set(0, top, wp.width, top + ch)
        }
        c.drawBitmap(wp, srcRect, Rect(0, 0, bw, bh), bitmapPaint)
        val scrim = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, bh.toFloat(),
                // Lighter than before: with clear glass the wallpaper is part of the look.
                intArrayOf(0x4C04070E, 0x1804070E, 0x8C04070E.toInt()),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), scrim)
        drawAccentTint(c, bw, bh)
        drawReadabilityScrim(c, bw, bh)
        // Every panel is clear glass, so the wallpaper itself has to carry the white text.
        val dim = LiquidTheme.extraDim(brightPart(out))
        if (LiquidTheme.isJetBlack && dim > 0) c.drawColor(dim shl 24)
        bakedWallpaper = out
        return out
    }

    /** How bright (0..255) the picture's bright parts are: only a 33rd of it is brighter than this. */
    private fun brightPart(bmp: Bitmap): Int {
        val seen = ArrayList<Int>(32 * 18)
        for (y in 0 until 18) for (x in 0 until 32) {
            val c = bmp.getPixel(x * bmp.width / 32, y * bmp.height / 18)
            seen.add((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000)
        }
        seen.sort()
        return seen[seen.size * 97 / 100]
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        destRect.set(0, 0, w, h)
        renderCanvas()
    }

    private fun renderCanvas() {
        val wantPreset = LiquidTheme.preset
        if (cachedBitmap != null && renderedPreset == wantPreset) return
        cachedBitmap?.recycle()
        renderedPreset = wantPreset

        val bw = 640
        val bh = 360
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
        val c = Canvas(bmp)
        when (wantPreset) {
            ThemePreset.JET_BLACK -> {
                c.drawColor(Color.BLACK)
            }
            ThemePreset.MIDNIGHT_OCEAN -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(
                    0f, 0f, bw.toFloat(), bh.toFloat(),
                    intArrayOf(0xFF020617.toInt(), 0xFF071B3B.toInt(), 0xFF030B1C.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)

                p.shader = RadialGradient(
                    bw * 0.22f, bh * 0.14f, bw * 0.62f,
                    intArrayOf(0x3D0EA5E9, 0x180284C7, 0x00000000),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
            }
            ThemePreset.WARM_CINEMA -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(
                    0f, 0f, bw.toFloat(), bh.toFloat(),
                    intArrayOf(0xFF080303.toInt(), 0xFF1E0B07.toInt(), 0xFF0C0504.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)

                p.shader = RadialGradient(
                    bw * 0.25f, bh * 0.16f, bw * 0.60f,
                    intArrayOf(0x3CD97706, 0x1AE11D48, 0x00000000),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
            }
            ThemePreset.LIGHT -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(
                    0f, 0f, bw.toFloat(), bh.toFloat(),
                    intArrayOf(0xFFF6F9FE.toInt(), 0xFFEAF1FA.toInt(), 0xFFE3ECF8.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)

                p.shader = RadialGradient(
                    bw * 0.18f, bh * 0.12f, bw * 0.55f,
                    intArrayOf(0xFFFFFFFF.toInt(), 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
            }
            ThemePreset.GOOGLE_WALLPAPER -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(
                    0f, 0f, bw.toFloat(), bh.toFloat(),
                    intArrayOf(0xFF040914.toInt(), 0xFF0B1528.toInt(), 0xFF050810.toInt()),
                    null,
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), p)
            }
        }
        drawAccentTint(c, bw, bh)
        drawReadabilityScrim(c, bw, bh)
        cachedBitmap = bmp
    }

    override fun onDraw(canvas: Canvas) {
        if (renderedPreset != LiquidTheme.preset && width > 0 && height > 0) {
            renderCanvas()
        }
        val wp = if (LiquidTheme.preset == ThemePreset.GOOGLE_WALLPAPER) wallpaperBitmap?.takeIf { !it.isRecycled } else null
        if (wp != null && width > 0 && height > 0) {
            val baked = ensureBakedWallpaper(wp, width, height)
            canvas.drawBitmap(baked, null, destRect, bitmapPaint)
        } else {
            val bmp = cachedBitmap ?: return
            canvas.drawBitmap(bmp, null, destRect, bitmapPaint)
        }
    }

    override fun onDetachedFromWindow() {
        cachedBitmap?.recycle()
        cachedBitmap = null
        bakedWallpaper?.recycle()
        bakedWallpaper = null
        wallpaperBitmap?.recycle()
        wallpaperBitmap = null
        super.onDetachedFromWindow()
    }
}
