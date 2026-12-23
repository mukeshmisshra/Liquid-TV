package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Hardware-layer diagonal Liquid Glass specular highlight sweep.
 * Animates translationX + alpha on GPU without re-recording display lists.
 */
class LiquidSheenView(context: Context) : View(context) {
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastW = 0
    private var lastH = 0
    private val ease = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    init {
        alpha = 0f
        visibility = GONE
    }

    /** One plain fill: without this, fading it made the GPU paint every frame of the sweep into a separate layer first. */
    override fun hasOverlappingRendering() = false

    fun triggerSweep() {
        val w = width.toFloat().takeIf { it > 0f } ?: 200f
        animate().cancel()
        visibility = VISIBLE
        translationX = -w * 0.72f
        alpha = 1f
        animate()
            .translationX(w * 0.92f)
            .alpha(0f)
            .setDuration(LiquidTheme.Motion.NORMAL)
            .setInterpolator(ease)
            .withEndAction { visibility = GONE }
            .start()
    }

    fun clearSweep() {
        animate().cancel()
        alpha = 0f
        visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (width != lastW || height != lastH) {
            lastW = width
            lastH = height
            sheenPaint.shader = LinearGradient(
                0f, 0f, width * 0.48f, height * 0.68f,
                intArrayOf(0x00FFFFFF, 0x58FFFFFF, 0x7A7DD3FC, 0x00FFFFFF),
                floatArrayOf(0f, 0.42f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sheenPaint)
    }
}
