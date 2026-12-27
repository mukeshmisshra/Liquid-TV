package com.liquidtv.launcher.ui

import android.graphics.Color
import android.graphics.Outline
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.liquidtv.launcher.data.LiveChannel
import com.liquidtv.launcher.data.LiveTvRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Glass cards for the Live TV grid: channel logo (or its initials), name, and a quality badge. */
class LiveChannelAdapter(
    private val scope: CoroutineScope,
    private val onPlay: (LiveChannel, View) -> Unit,
    /** OK held down: keep the channel in "★ My Channels", or let it go. */
    private val onKeep: (LiveChannel) -> Unit = {},
    private val isKept: (LiveChannel) -> Boolean = { false }
) : ListAdapter<LiveChannel?, LiveChannelAdapter.Holder>(CHANNEL_DIFF) {

    /** The last list asked for (the shown one can lag behind while DiffUtil runs in the background). */
    private var channels: List<LiveChannel> = emptyList()

    /**
     * New channel list. DiffUtil (off the main thread) re-binds only the cards that changed;
     * [onShown] runs once the new list is on screen (e.g. to scroll back to the start).
     */
    fun submit(list: List<LiveChannel>, onShown: (() -> Unit)? = null) {
        channels = list
        submitList(list, onShown?.let { Runnable { it() } })
    }

    /** True while the empty cards of [showSkeleton] stand in for the channels. */
    val isSkeleton: Boolean get() = currentList.firstOrNull() == null

    /** Empty cards (null items) while the list loads, so the page never looks stuck. */
    fun showSkeleton(count: Int) {
        if (channels.isNotEmpty()) return
        submitList(List(count) { null })
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val w = LiquidTheme.dp(ctx, CARD_W_DP)
        val h = LiquidTheme.dp(ctx, CARD_H_DP)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = LiquidTheme.dp(ctx, 12f)
                bottomMargin = LiquidTheme.dp(ctx, 14f)
            }
        }
        val card = FrameLayout(ctx).apply {
            isFocusable = true
            isClickable = true
            background = LiquidTheme.glassDrawable(ctx, 14f, false)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, LiquidTheme.dpF(ctx, 14f))
                }
            }
        }
        // Channels without a logo: their initials on a coloured disc, not bare letters.
        val initials = TextView(ctx).apply {
            textSize = LiquidTheme.Type.HEADLINE
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val disc = LiquidTheme.dp(ctx, 60f)
        card.addView(initials, FrameLayout.LayoutParams(disc, disc, Gravity.CENTER))
        val logo = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = LiquidTheme.dp(ctx, 12f)
            setPadding(p, p, p, p)
        }
        card.addView(logo, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val badge = TextView(ctx).apply {
            textSize = LiquidTheme.Type.LABEL
            typeface = LiquidTheme.labelFont(bold = true)
            setTextColor(Color.WHITE)
            background = LiquidTheme.solidPill(ctx, 0xB0000000.toInt(), 7f)
            setPadding(LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 1f), LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 1f))
        }
        card.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = LiquidTheme.dp(ctx, 6f)
            marginEnd = LiquidTheme.dp(ctx, 6f)
        })
        val ring = View(ctx).apply { isDuplicateParentStateEnabled = true }
        card.addView(ring, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(card, LinearLayout.LayoutParams(w, h))

        val label = TextView(ctx).apply {
            textSize = LiquidTheme.Type.BODY_LARGE
            typeface = LiquidTheme.labelFont()
            setTextColor(LiquidTheme.TILE_LABEL)
            LiquidTheme.legible(this)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(label, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(ctx, 6f)
        })
        return Holder(root, card, logo, initials, badge, ring, label)
    }

    /**
     * Refreshes only the "Offline"/quality badges after a stream check: the same cards stay, so the
     * remote's focus stays on the channel (a full refresh rebuilt every card and reloaded every logo).
     */
    fun refreshBadges() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PAYLOAD_BADGE)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        val ch = getItem(position) ?: return bindSkeleton(holder)
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_BADGE }) {
            bindBadge(holder, ch)
        } else if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_ART }) {
            loadLogo(holder, ch)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    private fun bindBadge(holder: Holder, ch: LiveChannel) {
        val warning = when {
            LiveTvRepository.isMarkedDead(ch.streamUrl) -> "Offline"
            ch.notAlwaysOn -> "Not 24/7"
            else -> ""
        }
        val kept = isKept(ch)
        holder.badge.text = listOf(if (kept) "★" else "", warning.ifEmpty { if (kept) "" else ch.quality }).filter { it.isNotEmpty() }.joinToString(" ")
        // Warnings and the star of a kept channel always show; the picture quality (1080p, 720p...)
        // only on the focused card, so the grid isn't a wall of identical badges.
        holder.qualityOnly = warning.isEmpty() && !kept
        showBadge(holder, holder.card.hasFocus())
    }

    private fun showBadge(holder: Holder, focused: Boolean) {
        val shown = holder.badge.text.isNotEmpty() && (!holder.qualityOnly || focused)
        // Invisible, not "gone": that would lay the grid out again in the middle of its scroll.
        holder.badge.visibility = if (shown) View.VISIBLE else View.INVISIBLE
    }

    private fun bindSkeleton(holder: Holder) {
        holder.label.text = ""
        holder.badge.visibility = View.GONE
        holder.initials.visibility = View.GONE
        dropLogo(holder)
        holder.card.isFocusable = false
        holder.card.setOnClickListener(null)
        holder.card.setOnLongClickListener(null)
        holder.card.setOnFocusChangeListener(null)
        holder.root.alpha = 0.55f
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ch = getItem(position) ?: return bindSkeleton(holder)
        holder.root.alpha = 1f
        holder.card.isFocusable = true
        val ctx = holder.card.context
        holder.label.text = ch.name
        holder.card.contentDescription = ch.name
        holder.initials.text = ch.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
        holder.initials.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(DISC_COLORS[Math.floorMod(ch.name.hashCode(), DISC_COLORS.size)])
        }
        bindBadge(holder, ch)
        loadLogo(holder, ch)

        val normalStroke = if (LiquidTheme.isJetBlack) 0x2EFFFFFF else 0x4464748B
        holder.ring.background = LiquidTheme.focusStateBackground(
            LiquidTheme.focusBorderDrawable(ctx, 14f, false, LiquidTheme.FOCUS_PRIMARY, normalStroke),
            LiquidTheme.focusBorderDrawable(ctx, 14f, true, LiquidTheme.FOCUS_PRIMARY, normalStroke)
        )
        val applyFocus = { focused: Boolean ->
            holder.label.setTextColor(if (focused) LiquidTheme.TEXT_PRIMARY else LiquidTheme.TILE_LABEL)
            LiquidTheme.restAsPicture(holder.root, active = focused)
            LiquidTheme.applyFocusSpring(holder.root, focused, 1.12f, 5f)
            showBadge(holder, focused)
        }
        applyFocus(holder.card.hasFocus())
        holder.card.setOnFocusChangeListener { _, focused -> applyFocus(focused) }
        holder.card.setOnClickListener { onPlay(ch, holder.card) }
        holder.card.setOnLongClickListener {
            onKeep(ch)
            true
        }
    }

    private fun loadLogo(holder: Holder, ch: LiveChannel) {
        val ctx = holder.card.context
        dropLogo(holder)
        holder.initials.visibility = View.VISIBLE
        if (ch.logoUrl.isBlank()) return
        holder.logo.tag = ch.logoUrl
        // The most fitLogo() shows, with the focused card's growth: the pictures were 5 to 10 times that.
        val w = (LiquidTheme.dp(ctx, CARD_W_DP) * LOGO_W * 1.12f).toInt()
        val h = (LiquidTheme.dp(ctx, CARD_H_DP) * LOGO_H * 1.12f).toInt()
        holder.logoJob = scope.launch {
            val bmp = LiveTvRepository.loadLogo(ch.logoUrl, w, h, ctx)
            if (bmp != null && holder.logo.tag == ch.logoUrl) {
                holder.logo.setImageBitmap(bmp)
                // Logos drawn on their own solid box (white, red...) get a plate of that same
                // colour, so every such tile shows one even rounded plate instead of a hard box.
                val boxColor = solidCornerColor(bmp)
                holder.logo.background = when {
                    boxColor != null -> logoPlate(ctx, boxColor)
                    LiquidTheme.isJetBlack && LiquidTheme.isDarkLogo(bmp) -> logoPlate(ctx, 0xE6F1F5F9.toInt())
                    !LiquidTheme.isJetBlack && LiquidTheme.isLightLogo(bmp) -> logoPlate(ctx, 0xF01E293B.toInt())
                    else -> null
                }
                // After the plate: a background with insets resets the view's own padding, and
                // wide logos then ran to the plate's edges.
                fitLogo(holder, bmp)
                holder.initials.visibility = View.GONE
            }
        }
    }

    /** A card in the pool keeps no logo, and a load it no longer needs stops waiting for its turn. */
    private fun dropLogo(holder: Holder) {
        holder.logoJob?.cancel()
        holder.logo.tag = null
        holder.logo.setImageDrawable(null)
        holder.logo.background = null
    }

    override fun onViewRecycled(holder: Holder) {
        dropLogo(holder)
        super.onViewRecycled(holder)
    }

    private var grid: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        grid = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        grid = null
    }

    /** The page is out of sight: its logos go, the cards and the remote's place stay. */
    fun releaseArt() {
        val g = grid ?: return
        g.dropSpareCards(SPARE_CARDS)
        g.forEachCard<Holder> { if (it.logo.tag != null) { dropLogo(it); it.initials.visibility = View.VISIBLE } }
    }

    fun restoreArt() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PAYLOAD_ART)
    }

    class Holder(
        val root: LinearLayout,
        val card: FrameLayout,
        val logo: ImageView,
        val initials: TextView,
        val badge: TextView,
        val ring: View,
        val label: TextView
    ) : RecyclerView.ViewHolder(root) {
        var qualityOnly = true
        var logoJob: Job? = null
    }

    /**
     * Gives every logo about the same visual area: a wide logo used to fill the card's width
     * and a square one its height, so some looked twice as big as others.
     */
    /** A plate behind the logo, inset like the logo itself. */
    private fun logoPlate(ctx: android.content.Context, color: Int): android.graphics.drawable.Drawable {
        val inset = LiquidTheme.dp(ctx, 8f)
        return android.graphics.drawable.InsetDrawable(
            LiquidTheme.solidPill(ctx, color, 10f), inset, inset, inset, inset)
    }

    /** The logo's own background colour when all four corners are the same opaque colour, else null. */
    private fun solidCornerColor(bmp: android.graphics.Bitmap): Int? {
        if (bmp.width < 4 || bmp.height < 4) return null
        val m = 1
        val corners = try {
            listOf(bmp.getPixel(m, m), bmp.getPixel(bmp.width - 1 - m, m),
                bmp.getPixel(m, bmp.height - 1 - m), bmp.getPixel(bmp.width - 1 - m, bmp.height - 1 - m))
        } catch (_: Exception) { return null }
        if (corners.any { Color.alpha(it) < 250 }) return null
        val c0 = corners[0]
        val same = corners.all {
            Math.abs(Color.red(it) - Color.red(c0)) < 18 && Math.abs(Color.green(it) - Color.green(c0)) < 18 &&
                Math.abs(Color.blue(it) - Color.blue(c0)) < 18
        }
        return if (same) c0 else null
    }

    private fun fitLogo(holder: Holder, bmp: android.graphics.Bitmap) {
        val view = holder.logo
        val apply = {
            val w = holder.card.width
            val h = holder.card.height
            if (w > 0 && h > 0 && bmp.width > 0 && bmp.height > 0) {
                val aspect = bmp.width.toFloat() / bmp.height
                // Target: 40% of the card's area, never more than 78% wide or 70% high.
                var lw = Math.sqrt(0.40 * w * h * aspect).toFloat()
                var lh = lw / aspect
                val maxW = w * LOGO_W
                val maxH = h * LOGO_H
                if (lw > maxW) { lw = maxW; lh = lw / aspect }
                if (lh > maxH) { lh = maxH; lw = lh * aspect }
                val padX = ((w - lw) / 2f).toInt().coerceAtLeast(0)
                val padY = ((h - lh) / 2f).toInt().coerceAtLeast(0)
                view.setPadding(padX, padY, padX, padY)
            }
        }
        if (holder.card.width > 0) apply() else holder.card.post { apply() }
    }

    companion object {
        /** Muted disc colours for channels without a logo. */
        private val DISC_COLORS = intArrayOf(
            0xFF0E7490.toInt(), 0xFF7C3AED.toInt(), 0xFFB45309.toInt(), 0xFF047857.toInt(),
            0xFFBE123C.toInt(), 0xFF1D4ED8.toInt(), 0xFF4D7C0F.toInt(), 0xFF9D174D.toInt()
        )
        private const val PAYLOAD_BADGE = "badge"
        private const val PAYLOAD_ART = "art"
        /** The most of a card's width and height that a logo takes. */
        private const val LOGO_W = 0.78f
        private const val LOGO_H = 0.70f
        /** Cards the grid keeps ready beside the ones on screen (RecyclerView's own number). */
        private const val SPARE_CARDS = 2

        private val CHANNEL_DIFF = object : DiffUtil.ItemCallback<LiveChannel?>() {
            // Null items are loading placeholders: AsyncListDiffer pairs them up by itself.
            override fun areItemsTheSame(oldItem: LiveChannel, newItem: LiveChannel) = oldItem.streamUrl == newItem.streamUrl
            override fun areContentsTheSame(oldItem: LiveChannel, newItem: LiveChannel) = oldItem == newItem
        }
        const val CARD_W_DP = AppTileAdapter.GRID_W_DP
        const val CARD_H_DP = 84f
    }
}
