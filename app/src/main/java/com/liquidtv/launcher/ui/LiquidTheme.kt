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
    // ---- Design tokens. New UI uses these instead of raw numbers. ----

    /** Type scale, in sp. Seven steps for the UI plus one for the standby clock. */
    object Type {
        const val CAPTION = 12f      // badges, small meta
        const val LABEL = 13f        // buttons, chips, tabs' secondary text
        const val BODY = 14f         // synopsis, rows in sheets
        const val BODY_LARGE = 16f   // card titles, channel names
        const val TITLE = 18f        // section and sheet headings (serif from here up)
        const val HEADLINE = 20f
        const val DISPLAY = 28f      // hero title
        const val DISPLAY_XL = 56f   // standby clock
    }

    /** Spacing scale, in dp: a 4-step grid (2 for hairline gaps). */
    object Space {
        const val XXS = 2f
        const val XS = 4f
        const val S = 8f
        const val M = 12f
        const val L = 16f
        const val XL = 24f
        const val XXL = 32f
    }

    /** Corner radius, in dp. */
    object Radius {
        const val BADGE = 8f
        const val CONTROL = 14f      // buttons, chips, channel tiles
        const val CARD = 18f         // posters, hero, app tiles
        const val SHEET = 24f
    }

    /** Animation lengths, in ms. */
    object Motion {
        const val FAST = 150L        // focus in/out, tips
        const val NORMAL = 220L      // sliding pills, sheets
        const val SLOW = 360L
    }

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

    /** Information pills (trending, % match): accent-tinted. Green means only "subscription OK". */
    val INFO_TEXT: Int
        get() = if (isJetBlack) mix(ACCENT_CYAN, Color.WHITE, 0.45f) else 0xFF075985.toInt()

    val INFO_FILL: Int
        get() = if (isJetBlack) mix(ACCENT_CYAN, 0xFF0B1220.toInt(), 0.78f) else mix(ACCENT_CYAN, Color.WHITE, 0.85f)

    val ACCENT_ROSE: Int
        get() = if (isJetBlack) 0xFFF43F5E.toInt() else 0xFFE11D48.toInt()

    /** [a] blended toward [b] by [t] (0 = a, 1 = b), fully opaque: flat fills instead of see-through layers. */
    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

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
        // Flat and opaque: one gradient with a rim, nothing see-through. The old clear "liquid
        // glass" was three stacked layers (see-through fill, white sheen, inner rim) over the
        // backdrop on every pill and panel, which this TV's small GPU paid for on every frame.
        // fillAlpha still orders panels: a denser panel is a little lighter than a plain one.
        val lift = ((fillAlpha - 0xA8) / 6).coerceIn(-6, 10)
        val top: Int
        val bottom: Int
        val strokeColor: Int
        if (isJetBlack) {
            if (focused) {
                val ar = Color.red(accentColor)
                val ag = Color.green(accentColor)
                val ab = Color.blue(accentColor)
                top = Color.rgb(ar * 3 / 10, ag * 3 / 10, ab * 3 / 10)
                bottom = Color.rgb(ar / 5, ag / 5, ab / 5)
            } else {
                val (tr, tg, tb) = when (preset) {
                    ThemePreset.MIDNIGHT_OCEAN -> Triple(14, 28, 50)
                    ThemePreset.WARM_CINEMA -> Triple(34, 18, 14)
                    else -> Triple(22, 26, 34)
                }
                top = Color.rgb(tr + lift, tg + lift, tb + lift)
                bottom = Color.rgb((tr - 6 + lift).coerceAtLeast(0), (tg - 7 + lift).coerceAtLeast(0), (tb - 8 + lift).coerceAtLeast(0))
            }
            strokeColor = if (focused) accentColor else Color.rgb(70, 76, 88)
        } else {
            top = if (focused) Color.rgb(224, 242, 254) else Color.rgb(255, 255, 255)
            bottom = if (focused) Color.rgb(165, 216, 255) else Color.rgb(240, 246, 252)
            strokeColor = if (focused) accentColor else Color.rgb(203, 213, 225)
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply {
            cornerRadius = r
            setStroke(dp(context, if (focused) 3.6f else 1.2f), strokeColor)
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

    /**
     * One focus look for every button (owner's choice, 22 Dec): the button the remote is on turns
     * white with black text and icons, as Play Now always did. On the light theme a white pill
     * would vanish, so there it is the accent fill with white text.
     */
    val BUTTON_FOCUS_FILL: Int
        get() = if (isJetBlack) Color.WHITE else FOCUS_CTA_FILL
    val BUTTON_FOCUS_INK: Int
        get() = if (isJetBlack) Color.BLACK else Color.WHITE

    fun buttonFocusPill(context: Context, cornerDp: Float): Drawable =
        solidPill(context, BUTTON_FOCUS_FILL, cornerDp, focused = true, focusRingColor = FOCUS_PRIMARY)

    /** For buttons that set their own colours by hand: focus look on, or back to [restText]. */
    fun inkFocused(tv: TextView, focused: Boolean, restText: Int) {
        tv.setTextColor(if (focused) BUTTON_FOCUS_INK else restText)
        if (focused) tv.setShadowLayer(0f, 0f, 0f, 0) else legible(tv)
    }

    /** "This one is open": the selected tab or filter. A solid accent tint, never white (white = focus). */
    fun selectedPill(context: Context, cornerDp: Float): Drawable = GradientDrawable().apply {
        cornerRadius = dpF(context, cornerDp)
        if (isJetBlack) {
            setColor(mix(FOCUS_CTA_FILL, 0xFF0B1220.toInt(), 0.35f))
            setStroke(dp(context, 1.5f), mix(ACCENT_CYAN, 0xFF0B1220.toInt(), 0.2f))
        } else {
            setColor(mix(FOCUS_CTA_FILL, Color.WHITE, 0.78f))
            setStroke(dp(context, 1.5f), FOCUS_CTA_FILL)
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

    /**
     * Logos with white or pale parts on their outside (9XM's "9X", "AASTHA") vanish on the Light
     * theme's cards: those get a dark plate. Only the outer edge counts, since white letters inside
     * a red box (Aaj Tak) read well anywhere.
     */
    fun isLightLogo(bmp: android.graphics.Bitmap): Boolean {
        val step = maxOf(1, minOf(bmp.width, bmp.height) / 32)
        fun clear(x: Int, y: Int) =
            x !in 0 until bmp.width || y !in 0 until bmp.height || Color.alpha(bmp.getPixel(x, y)) < 60
        var pale = 0
        var dark = 0
        var edge = 0
        for (y in 0 until bmp.height step step) for (x in 0 until bmp.width step step) {
            val c = bmp.getPixel(x, y)
            if (Color.alpha(c) <= 160) continue
            if (!clear(x - step, y) && !clear(x + step, y) && !clear(x, y - step) && !clear(x, y + step)) continue
            edge++
            val light = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
            // Dark by its strongest channel, as in [isDarkLogo]: a red logo still reads on a dark plate.
            if (light > 185) pale++ else if (maxOf(Color.red(c), Color.green(c), Color.blue(c)) < 100) dark++
        }
        // Dark parts would vanish on the dark plate instead, so a logo with both keeps the plain card.
        return edge > 12 && pale > edge * 0.15 && dark < edge * 0.2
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
