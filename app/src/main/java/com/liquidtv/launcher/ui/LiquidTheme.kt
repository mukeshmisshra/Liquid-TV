package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import com.liquidtv.launcher.R

enum class ThemePreset(val id: Int, val label: String, val pillText: String) {
    JET_BLACK(0, "Jet Black (Default)", "🌓 Theme: Jet Black"),
    MIDNIGHT_OCEAN(1, "Midnight Ocean Glow", "🌊 Theme: Ocean"),
    WARM_CINEMA(2, "Warm Cinema Glow", "🍿 Theme: Cinema"),
    LIGHT(3, "Light", "☀ Theme: Light"),
    GOOGLE_WALLPAPER(4, "Google TV Wallpapers", "🖼 Theme: Google")
}

object LiquidTheme {
    /** Active theme preset (Jet Black default, Midnight Ocean, Warm Cinema, Light, or Google TV Wallpapers). */
    var preset: ThemePreset = ThemePreset.JET_BLACK

    var isJetBlack: Boolean
        get() = preset != ThemePreset.LIGHT
        set(value) {
            preset = if (value) ThemePreset.JET_BLACK else ThemePreset.LIGHT
        }

    val BG_VOID: Int
        get() = when (preset) {
            ThemePreset.JET_BLACK -> 0xFF000000.toInt()
            ThemePreset.MIDNIGHT_OCEAN -> 0xFF020817.toInt()
            ThemePreset.WARM_CINEMA -> 0xFF0A0404.toInt()
            ThemePreset.LIGHT -> 0xFFF2F5FA.toInt()
            ThemePreset.GOOGLE_WALLPAPER -> 0xFF060913.toInt()
        }

    val TEXT_PRIMARY: Int
        get() = if (isJetBlack) 0xFFFFFFFF.toInt() else 0xFF0F172A.toInt()

    val TEXT_SECONDARY: Int
        get() = if (isJetBlack) 0xFFD4D4D8.toInt() else 0xFF1E293B.toInt()

    val TEXT_MUTED: Int
        get() = if (isJetBlack) 0xFF8E929B.toInt() else 0xFF475569.toInt()

    val ACCENT_CYAN: Int
        get() = when (preset) {
            ThemePreset.MIDNIGHT_OCEAN -> 0xFF22D3EE.toInt()
            ThemePreset.WARM_CINEMA -> 0xFFFBBF24.toInt()
            ThemePreset.LIGHT -> 0xFF0284C7.toInt()
            ThemePreset.GOOGLE_WALLPAPER -> 0xFF60A5FA.toInt()
            else -> 0xFF38BDF8.toInt()
        }

    /** Primary focus highlight color matched to the currently active TV theme. */
    val FOCUS_PRIMARY: Int
        get() = ACCENT_CYAN

    /** Vivid solid focus fill color for primary CTA buttons so they light up in the active theme. */
    val FOCUS_CTA_FILL: Int
        get() = when (preset) {
            ThemePreset.MIDNIGHT_OCEAN -> 0xFF0891B2.toInt()
            ThemePreset.WARM_CINEMA -> 0xFFD97706.toInt()
            ThemePreset.LIGHT -> 0xFF0369A1.toInt()
            ThemePreset.GOOGLE_WALLPAPER -> 0xFF2563EB.toInt()
            else -> 0xFF0284C7.toInt()
        }

    val ACCENT_TEAL: Int
        get() = if (isJetBlack) 0xFF22D3EE.toInt() else 0xFF0891B2.toInt()

    val ACCENT_GOLD: Int
        get() = if (isJetBlack) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()

    val ACCENT_GREEN: Int
        get() = if (isJetBlack) 0xFF10B981.toInt() else 0xFF059669.toInt()

    val ACCENT_ROSE: Int
        get() = if (isJetBlack) 0xFFF43F5E.toInt() else 0xFFE11D48.toInt()

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun dpF(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    /**
     * Builds an iOS/tvOS Liquid Glass capsule/card drawable adapting cleanly to Jet Black or Light.
     */
    fun glassDrawable(
        context: Context,
        cornerDp: Float = 20f,
        focused: Boolean = false,
        accentColor: Int = ACCENT_CYAN,
        fillAlpha: Int = if (isJetBlack) {
            if (focused) 0xD4 else 0xA8
        } else {
            if (focused) 0xF2 else 0xC8
        }
    ): Drawable {
        val r = dpF(context, cornerDp)
        val baseColor: Int
        val baseBottom: Int
        val strokeColor: Int
        val specTop: Int

        if (isJetBlack) {
            val topA = if (focused) 0xFA else fillAlpha.coerceAtLeast(0x94)
            val botA = if (focused) 0xFC else (fillAlpha + 20).coerceAtMost(0xEE)
            when (preset) {
                ThemePreset.MIDNIGHT_OCEAN -> {
                    baseColor = if (focused) Color.argb(topA, 14, 78, 114) else Color.argb(topA, 10, 20, 38)
                    baseBottom = if (focused) Color.argb(botA, 7, 42, 68) else Color.argb(botA, 4, 10, 20)
                    strokeColor = if (focused) accentColor else 0x3C38BDF8
                    specTop = if (focused) 0x8CE0F2FE.toInt() else 0x2A7DD3FC
                }
                ThemePreset.WARM_CINEMA -> {
                    baseColor = if (focused) Color.argb(topA, 112, 54, 18) else Color.argb(topA, 22, 12, 11)
                    baseBottom = if (focused) Color.argb(botA, 58, 25, 9) else Color.argb(botA, 10, 5, 5)
                    strokeColor = if (focused) accentColor else 0x3CF59E0B
                    specTop = if (focused) 0x8CFEF3C7.toInt() else 0x2AFBBF24
                }
                ThemePreset.GOOGLE_WALLPAPER -> {
                    baseColor = if (focused) Color.argb(topA, 24, 64, 122) else Color.argb(topA, 13, 15, 20)
                    baseBottom = if (focused) Color.argb(botA, 13, 35, 74) else Color.argb(botA, 5, 6, 10)
                    strokeColor = if (focused) accentColor else 0x38FFFFFF
                    specTop = if (focused) 0x88DBEAFE.toInt() else 0x26FFFFFF
                }
                else -> {
                    baseColor = if (focused) Color.argb(topA, 19, 60, 102) else Color.argb(topA, 13, 15, 20)
                    baseBottom = if (focused) Color.argb(botA, 9, 31, 58) else Color.argb(botA, 5, 6, 10)
                    strokeColor = if (focused) accentColor else 0x30FFFFFF
                    specTop = if (focused) 0x88FFFFFF.toInt() else 0x26FFFFFF
                }
            }
        } else {
            val alphaTop = if (focused) 0xFF else fillAlpha.coerceAtLeast(0xAC)
            val alphaBot = if (focused) 0xFA else (fillAlpha - 8).coerceAtLeast(0x9C)
            baseColor = if (focused) Color.argb(alphaTop, 224, 242, 254) else Color.argb(alphaTop, 248, 251, 255)
            baseBottom = if (focused) Color.argb(alphaBot, 165, 216, 255) else Color.argb(alphaBot, 230, 238, 248)
            strokeColor = if (focused) accentColor else 0x5264748B
            specTop = if (focused) 0xFAFFFFFF.toInt() else 0x94FFFFFF.toInt()
        }

        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(baseColor, baseBottom)
        ).apply {
            cornerRadius = r
            setStroke(dp(context, if (focused) 3.6f else 1f), strokeColor)
        }

        // Single-pass GradientDrawable for resting controls cuts GPU shader draws in half across the TV screen
        if (!focused) return body

        val specular = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(specTop, 0x00FFFFFF)
        ).apply {
            cornerRadius = r
        }

        val innerRim = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = (r - dpF(context, 2.2f)).coerceAtLeast(4f)
            setStroke(dp(context, 1.3f), if (isJetBlack) 0xD8FFFFFF.toInt() else 0xFFFFFFFF.toInt())
        }
        return LayerDrawable(arrayOf(body, specular, innerRim)).apply {
            val inset = dp(context, 1.5f)
            setLayerInset(1, inset, inset, inset, dp(context, 10f))
            val rimInset = dp(context, 2.6f)
            setLayerInset(2, rimInset, rimInset, rimInset, rimInset)
        }
    }

    /**
     * Two-layer glowing border for media posters and app tiles (unfocused thin glass rim vs
     * high-contrast outer accent ring + crisp icy inner rim when focused on TV).
     */
    fun focusBorderDrawable(
        context: Context,
        cornerDp: Float,
        focused: Boolean,
        accentColor: Int,
        normalStrokeColor: Int
    ): Drawable {
        val r = dpF(context, cornerDp)
        val outer = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = r
            setStroke(dp(context, if (focused) 5f else 1f), if (focused) accentColor else normalStrokeColor)
        }
        if (!focused) return outer
        // Dark inner rim right inside the accent ring: the ring stays visible on white tiles
        // (Netflix, Play Store), where a light rim used to disappear into the artwork.
        val innerRim = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = (r - dpF(context, 4.5f)).coerceAtLeast(4f)
            setStroke(dp(context, 2f), 0xD9050A14.toInt())
        }
        return LayerDrawable(arrayOf(outer, innerRim)).apply {
            val rimInset = dp(context, 4.5f)
            setLayerInset(1, rimInset, rimInset, rimInset, rimInset)
        }
    }

    fun solidPill(
        context: Context,
        color: Int,
        cornerDp: Float = 14f,
        focused: Boolean = false,
        focusRingColor: Int = Color.WHITE
    ): Drawable {
        val r = dpF(context, cornerDp)
        val base = GradientDrawable().apply {
            setColor(color)
            cornerRadius = r
            if (focused) {
                setStroke(dp(context, 3f), focusRingColor)
            }
        }
        if (!focused) return base
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x52FFFFFF, 0x00FFFFFF)
        ).apply {
            cornerRadius = (r - dpF(context, 2f)).coerceAtLeast(4f)
        }
        return LayerDrawable(arrayOf(base, gloss)).apply {
            val inset = dp(context, 2f)
            setLayerInset(1, inset, inset, inset, dp(context, 8f))
        }
    }

    fun focusStateBackground(normal: Drawable, focused: Drawable): StateListDrawable {
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
    }

    private const val TAG_SHADOW_HOOK = 0x7F0A0008
    private val focusInEase = OvershootInterpolator(1.25f)
    private val focusOutEase = DecelerateInterpolator(1.6f)

    @Suppress("UNUSED_PARAMETER")
    fun applyFocusSpring(
        view: View,
        focused: Boolean,
        targetScale: Float = 1.11f,
        liftDp: Float = 2f,
        pulse: Boolean = true
    ) {
        if (view.getTag(TAG_SHADOW_HOOK) == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            view.setTag(TAG_SHADOW_HOOK, true)
            // Keep z-ordering via translationZ while skipping expensive GPU drop-shadow shaders on 1GB TVs
            view.outlineAmbientShadowColor = Color.TRANSPARENT
            view.outlineSpotShadowColor = Color.TRANSPARENT
        }

        view.animate().cancel()
        if (!focused && !view.isLaidOut) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            view.translationZ = 0f
            return
        }

        val scale = if (focused) targetScale else 1.0f
        val baseTy = if (focused) -dpF(view.context, liftDp) else 0f
        view.translationZ = if (focused) 24f else 0f
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationY(baseTy)
            .setDuration(if (focused) 140L else 110L)
            .setInterpolator(if (focused) focusInEase else focusOutEase)
            .start()
    }

    private var nyRegular: Typeface? = null
    private var nySemibold: Typeface? = null
    private var nyBold: Typeface? = null
    private var nyLargeBold: Typeface? = null

    fun fontRegular(ctx: Context): Typeface = nyRegular ?: run {
        serifWithDevanagari(ctx, R.font.new_york_regular, 400).also { nyRegular = it }
    }

    fun fontSemibold(ctx: Context): Typeface = nySemibold ?: run {
        serifWithDevanagari(ctx, R.font.new_york_semibold, 600).also { nySemibold = it }
    }

    fun fontBold(ctx: Context): Typeface = nyBold ?: run {
        serifWithDevanagari(ctx, R.font.new_york_bold, 700).also { nyBold = it }
    }

    fun fontLargeBold(ctx: Context): Typeface = nyLargeBold ?: run {
        serifWithDevanagari(ctx, R.font.new_york_large_bold, 700).also { nyLargeBold = it }
    }

    private const val DEVANAGARI_SERIF = "/system/fonts/NotoSerifDevanagari-VF.ttf"

    /**
     * The serif UI font with a serif Hindi fallback. Without it, Devanagari fell back to the
     * system's sans font, which looked lighter and different next to the serif English text.
     * Uses the TV's own Noto Serif Devanagari (no font is bundled); falls back to the plain font.
     */
    private fun serifWithDevanagari(ctx: Context, resId: Int, weight: Int): Typeface {
        val plain = ctx.resources.getFont(resId)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return plain
        return try {
            val deva = java.io.File(DEVANAGARI_SERIF)
            if (!deva.canRead()) return plain
            val main = android.graphics.fonts.FontFamily.Builder(
                android.graphics.fonts.Font.Builder(ctx.resources, resId).setWeight(weight).build()
            ).build()
            val hindi = android.graphics.fonts.FontFamily.Builder(
                android.graphics.fonts.Font.Builder(deva)
                    .setWeight(weight)
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            ).build()
            Typeface.CustomFallbackBuilder(main)
                .addCustomFallback(hindi)
                .setSystemFallback("serif")
                .setStyle(android.graphics.fonts.FontStyle(weight, android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                .build()
        } catch (_: Exception) {
            plain
        }
    }

    fun applyNewYorkTree(view: View) {
        if (view is TextView) {
            val ctx = view.context
            val isBold = view.typeface?.isBold == true
            val sp = view.textSize / (ctx.resources.configuration.fontScale * ctx.resources.displayMetrics.density).coerceAtLeast(1f)
            when {
                sp >= 18f -> {
                    view.typeface = fontLargeBold(ctx)
                    view.letterSpacing = -0.02f
                }
                isBold -> view.typeface = fontBold(ctx)
                else -> view.typeface = fontRegular(ctx)
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                applyNewYorkTree(view.getChildAt(i))
            }
        }
    }
}
