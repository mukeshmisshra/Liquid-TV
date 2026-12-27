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

    /** Heights, in dp: every button, and the pills inside a filter or tab bar (the bar adds 4dp around them). */
    object Height {
        const val BUTTON = 34f
        const val BAR_PILL = 30f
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
        get() = if (isJetBlack) 0xFFE8E8EC.toInt() else 0xFF1E293B.toInt()

    /** Names under app and channel tiles. They sit on the wallpaper itself, so they are brighter than other secondary text. */
    val TILE_LABEL: Int
        get() = if (isJetBlack) 0xFFF4F4F5.toInt() else TEXT_SECONDARY

    val TEXT_MUTED: Int
        get() = if (isJetBlack) 0xFFE0E0E6.toInt() else 0xFF475569.toInt()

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
     * A soft shadow under text that sits on clear glass, so it stays readable over a bright
     * wallpaper (the glass itself hides nothing of what is behind it).
     */
    fun legible(tv: android.widget.TextView) {
        if (isJetBlack) tv.setShadowLayer(7f, 0f, 1.5f, 0xC0000000.toInt())
        else tv.setShadowLayer(5f, 0f, 1f, 0x80FFFFFF.toInt())
    }

    /**
     * Clear glass (owner's choice, 23 Dec): a pill, panel or card is only its thin rim, and the
     * wallpaper shows through all of it. Text on it is kept readable by its own soft shadow
     * ([legible]) and by the wallpaper, which is dimmed where it is too bright for white text
     * ([extraDim]). With [focused] it is lit: a see-through tint of [accentColor] and its rim.
     */
    fun glassDrawable(
        context: Context,
        cornerDp: Float = 20f,
        focused: Boolean = false,
        accentColor: Int = ACCENT_CYAN
    ): Drawable = GradientDrawable().apply {
        cornerRadius = dpF(context, cornerDp)
        if (focused) {
            setColor(withAlpha(if (isJetBlack) mix(accentColor, Color.BLACK, 0.55f) else mix(accentColor, Color.WHITE, 0.6f), 0x80))
            setStroke(dp(context, 3.6f), accentColor)
        } else {
            // No fill at all, so the GPU paints the rim and nothing else.
            setColor(Color.TRANSPARENT)
            setStroke(dp(context, 1.2f), if (isJetBlack) 0x73FFFFFF else 0x80475569.toInt())
        }
    }

    /**
     * The one panel every popup sheet uses (Status, Clock & Sleep, app actions, Gemini…): clear
     * glass with the same quiet rim as every other panel. A blue rim (the colour of the remote's
     * place) made the whole sheet look chosen. The page behind an open sheet steps aside
     * (see MainActivity.syncPageBehindGlass), so what shows through is the wallpaper, not text.
     */
    fun sheetDrawable(context: Context): Drawable = GradientDrawable().apply {
        cornerRadius = dpF(context, 24f)
        setColor(Color.TRANSPARENT)
        setStroke(dp(context, 1.2f), if (isJetBlack) 0x73FFFFFF else 0x80475569.toInt())
    }

    /** Behind an open sheet: a light veil over the wallpaper, so long text on it stays readable. */
    val SHEET_VEIL: Int
        get() = if (isJetBlack) 0x73000000 else 0x66F2F5FA

    /**
     * A small panel that lies over other text or over a film (a button's name tip, the picture-mode
     * popup, a question from the agents): see-through, but tinted enough to read white text on it.
     */
    fun tintedGlass(context: Context, cornerDp: Float): Drawable = GradientDrawable().apply {
        cornerRadius = dpF(context, cornerDp)
        setColor(if (isJetBlack) 0xD00B1220.toInt() else 0xE0FFFFFF.toInt())
        setStroke(dp(context, 1.2f), if (isJetBlack) 0x73FFFFFF else 0x80475569.toInt())
    }

    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

    /**
     * How much black (0..255) to lay over a wallpaper whose bright parts are [bright] (0..255), so
     * white text on clear glass keeps about 5:1 against them. Dark wallpapers are left as they are.
     */
    fun extraDim(bright: Int): Int =
        if (bright <= READABLE_BRIGHT) 0 else ((1f - READABLE_BRIGHT.toFloat() / bright) * 255f).toInt()

    private const val READABLE_BRIGHT = 108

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

    /**
     * The look of every button outside the top bar: the same outlined pill at rest, white with
     * black text while the remote is on it. [scaleTarget] is how much it grows on focus.
     */
    fun stylePill(tv: InkTextView, scaleTarget: Float = 1.14f) {
        val ctx = tv.context
        tv.textSize = Type.LABEL
        tv.setTextColor(TEXT_PRIMARY)
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        legible(tv)
        tv.isFocusable = true
        tv.isClickable = true
        tv.background = focusStateBackground(glassDrawable(ctx, 14f, false), buttonFocusPill(ctx, 14f))
        buttonHeight(tv, 14f)
        tv.setOnFocusChangeListener { v, f -> applyFocusSpring(v, f, scaleTarget, 2f) }
    }

    /** The one height of all buttons, with [sideDp] left and right of the text. */
    fun buttonHeight(tv: TextView, sideDp: Float) {
        val ctx = tv.context
        tv.minHeight = dp(ctx, Height.BUTTON)
        tv.gravity = android.view.Gravity.CENTER_VERTICAL or (tv.gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        tv.setPadding(dp(ctx, sideDp), dp(ctx, 4f), dp(ctx, sideDp), dp(ctx, 4f))
    }

    /** The one height of the tabs and filters inside a bar. */
    fun barPillHeight(tv: TextView, sideDp: Float) {
        val ctx = tv.context
        tv.minHeight = dp(ctx, Height.BAR_PILL)
        tv.gravity = android.view.Gravity.CENTER
        tv.setPadding(dp(ctx, sideDp), 0, dp(ctx, sideDp), 0)
    }

    /** A line icon before the text of [tv], in the text's own colour; null takes it away. */
    fun lineIcon(tv: TextView, iconRes: Int?, sizeDp: Float = 15f) {
        val d = iconRes?.let { tv.context.getDrawable(it)?.mutate() }
        if (d == null) {
            tv.setCompoundDrawablesRelative(null, null, null, null)
            return
        }
        val px = dp(tv.context, sizeDp)
        d.setBounds(0, 0, px, px)
        d.setTint(tv.currentTextColor)
        tv.setCompoundDrawablesRelative(d, null, null, null)
        tv.compoundDrawablePadding = dp(tv.context, 6f)
    }

    /**
     * Keeps a part of the screen that is not in use as one ready-made picture. This TV redraws the
     * whole screen on every frame of any movement, and each card costs it about ten separate
     * drawings (poster, shade, badge, texts, rim), over a hundred in all; as pictures they cost one
     * each. The part the remote is on ([active]) is drawn normally, so it stays sharp as it grows.
     */
    fun restAsPicture(view: View, active: Boolean) {
        val type = if (active) View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE
        if (view.layerType != type) view.setLayerType(type, null)
    }

    /** For buttons that set their own colours by hand: focus look on, or back to [restText]. */
    fun inkFocused(tv: TextView, focused: Boolean, restText: Int) {
        tv.setTextColor(if (focused) BUTTON_FOCUS_INK else restText)
        if (focused) tv.setShadowLayer(0f, 0f, 0f, 0) else legible(tv)
    }

    /** "This one is open": the selected tab or filter. A see-through accent tint, never white (white = focus). */
    fun selectedPill(context: Context, cornerDp: Float): Drawable = GradientDrawable().apply {
        cornerRadius = dpF(context, cornerDp)
        if (isJetBlack) {
            setColor(withAlpha(FOCUS_CTA_FILL, 0x8C))
            setStroke(dp(context, 1.5f), ACCENT_CYAN)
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
        var dark = 0
        var pale = 0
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
                    val light = luminance(Color.red(c), Color.green(c), Color.blue(c))
                    if (light < 0.09) dark++ else if (light > 0.6) pale++
                }
                x += step
            }
            y += step
        }
        return (n > 12 && sum / n < 0.6) || wantsLightPlate(n, pale, dark)
    }

    /** How bright the eye sees a colour, 0 to 1 (WCAG's relative luminance). */
    internal fun luminance(r: Int, g: Int, b: Int): Double {
        fun part(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * part(r) + 0.7152 * part(g) + 0.0722 * part(b)
    }

    /**
     * Much of the logo is too dark for the wallpaper ("ABC" in navy beside a bright red "NEWS") and
     * nothing in it is pale. White letters on a dark box (Aaj Tak, Aaj Ki Khabar) read well as they are.
     */
    internal fun wantsLightPlate(all: Int, pale: Int, dark: Int): Boolean =
        all > 12 && dark > all * 0.4 && pale < all * 0.05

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

    /** [legible] for every text under [view] that has no shadow of its own yet. */
    fun legibleTree(view: View) {
        if (view is TextView) {
            if (view.shadowRadius == 0f) legible(view)
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) legibleTree(view.getChildAt(i))
        }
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
