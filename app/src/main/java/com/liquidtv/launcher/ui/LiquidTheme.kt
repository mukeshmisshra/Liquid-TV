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
        get() = if (isJetBlack) 0xFFC9CAD2.toInt() else 0xFF475569.toInt()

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
    /**
     * A soft shadow under text that sits on clear glass, so it stays readable over a bright
     * wallpaper (the glass itself no longer hides what is behind it).
     */
    fun legible(tv: android.widget.TextView) {
        if (isJetBlack) tv.setShadowLayer(7f, 0f, 1.5f, 0xC0000000.toInt())
        else tv.setShadowLayer(5f, 0f, 1f, 0x80FFFFFF.toInt())
    }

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
            // Clear "liquid glass": the backdrop shows through. A thin dark tint keeps text
            // readable, a white sheen and a bright rim give the glass its edge (the old fill was
            // at least 58% opaque, which looked like smoked plastic). Callers' fillAlpha still
            // orders panels (a denser panel stays a little denser) but on a much clearer scale.
            val tint = (fillAlpha * 0.30f).toInt().coerceIn(0x16, 0x50)
            val (tr, tg, tb) = when (preset) {
                ThemePreset.MIDNIGHT_OCEAN -> Triple(6, 18, 36)
                ThemePreset.WARM_CINEMA -> Triple(22, 10, 8)
                else -> Triple(8, 10, 16)
            }
            val ar = Color.red(accentColor)
            val ag = Color.green(accentColor)
            val ab = Color.blue(accentColor)
            baseColor = if (focused) Color.argb(0x8C, ar / 2, ag / 2, ab / 2) else Color.argb(tint + 0x0C, tr, tg, tb)
            baseBottom = if (focused) Color.argb(0x70, ar / 3, ag / 3, ab / 3) else Color.argb(tint, tr, tg, tb)
            strokeColor = if (focused) accentColor else 0x70FFFFFF
            specTop = if (focused) 0x8CFFFFFF.toInt() else 0x33FFFFFF
        } else {
            val alphaTop = if (focused) 0xF2 else (fillAlpha * 0.55f).toInt().coerceIn(0x50, 0x9C)
            val alphaBot = if (focused) 0xE6 else (alphaTop - 0x18).coerceAtLeast(0x3C)
            baseColor = if (focused) Color.argb(alphaTop, 224, 242, 254) else Color.argb(alphaTop, 255, 255, 255)
            baseBottom = if (focused) Color.argb(alphaBot, 165, 216, 255) else Color.argb(alphaBot, 240, 246, 252)
            strokeColor = if (focused) accentColor else 0x99FFFFFF.toInt()
            specTop = if (focused) 0xFAFFFFFF.toInt() else 0xB3FFFFFF.toInt()
        }

        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(baseColor, baseBottom)
        ).apply {
            cornerRadius = r
            setStroke(dp(context, if (focused) 3.6f else 1.2f), strokeColor)
        }

        // Light caught on the upper part of the glass, fading out by the middle.
        val specular = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(specTop, 0x00FFFFFF)
        ).apply {
            cornerRadius = r
        }

        val innerRim = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = (r - dpF(context, 2.2f)).coerceAtLeast(4f)
            setStroke(
                dp(context, if (focused) 1.3f else 0.8f),
                if (focused) (if (isJetBlack) 0xD8FFFFFF.toInt() else 0xFFFFFFFF.toInt())
                else 0x1FFFFFFF
            )
        }
        return LayerDrawable(arrayOf(body, specular, innerRim)).apply {
            val inset = dp(context, 1.5f)
            // The sheen covers the top ~45%: an inset from the bottom proportional to height is
            // not possible here, so a fixed one keeps it on the top half of pills and cards.
            setLayerInset(1, inset, inset, inset, if (focused) dp(context, 10f) else dp(context, 14f))
            val rimInset = dp(context, 2.6f)
            setLayerInset(2, rimInset, rimInset, rimInset, rimInset)
        }
    }

    /**
     * The one panel every popup sheet uses (Status, Clock & Sleep, app actions…): a nearly opaque,
     * even fill with no white sheen, so the white title on top stays readable (the focused glass
     * it used before was light at the top: about 2.7:1 under the title). One colour for all
     * sheets, with the theme's focus colour as the rim.
     */
    fun sheetDrawable(context: Context): Drawable {
        val r = dpF(context, 24f)
        val (top, bottom) = if (isJetBlack) {
            when (preset) {
                ThemePreset.MIDNIGHT_OCEAN -> 0xF20A1628.toInt() to 0xF5050C18.toInt()
                ThemePreset.WARM_CINEMA -> 0xF21C120C.toInt() to 0xF5100A06.toInt()
                else -> 0xF2141A24.toInt() to 0xF50A0E15.toInt()
            }
        } else {
            0xFAFFFFFF.toInt() to 0xFAF1F5F9.toInt()
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = r
            setStroke(dp(context, 2f), FOCUS_PRIMARY)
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

    /**
     * Small labels (tile names, badges, meta lines) in a sans face: thin serif strokes at small
     * sizes are hard to read from the sofa. Headings and titles stay in New York.
     */
    fun labelFont(bold: Boolean = false): Typeface =
        Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)

    /** Dark logos (navy on transparent) vanish on dark glass: those get a light plate. */
    fun isDarkLogo(bmp: android.graphics.Bitmap): Boolean {
        val step = maxOf(1, minOf(bmp.width, bmp.height) / 24)
        var sum = 0.0
        var n = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = try { bmp.getPixel(x, y) } catch (_: Exception) { 0 }
                if (Color.alpha(c) > 160) {
                    // Brightness of the strongest channel: a red logo reads well on dark glass,
                    // a navy or black one does not.
                    sum += maxOf(Color.red(c), Color.green(c), Color.blue(c)) / 255.0
                    n++
                }
                x += step
            }
            y += step
        }
        return n > 12 && sum / n < 0.6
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
                // Buttons, tabs and menu rows (anything the remote lands on) in sans: thin serif
                // strokes at button size are hard to read from the sofa. Titles stay serif.
                view.isFocusable && sp < 18f -> view.typeface = labelFont(bold = isBold)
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
