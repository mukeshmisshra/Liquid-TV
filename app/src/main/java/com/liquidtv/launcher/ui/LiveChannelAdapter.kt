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
import kotlinx.coroutines.launch

/** Glass cards for the Live TV grid: channel logo (or its initials), name, and a quality badge. */
class LiveChannelAdapter(
    private val scope: CoroutineScope,
    private val onPlay: (LiveChannel, View) -> Unit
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
            textSize = 20f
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
            textSize = 12.5f
            typeface = LiquidTheme.labelFont(bold = true)
            setTextColor(Color.WHITE)
            background = LiquidTheme.solidPill(ctx, 0xB0000000.toInt(), 7f)
            setPadding(LiquidTheme.dp(ctx, 5f), LiquidTheme.dp(ctx, 1f), LiquidTheme.dp(ctx, 5f), LiquidTheme.dp(ctx, 1f))
        }
        card.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = LiquidTheme.dp(ctx, 5f)
            marginEnd = LiquidTheme.dp(ctx, 5f)
        })
        val ring = View(ctx).apply { isDuplicateParentStateEnabled = true }
        card.addView(ring, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(card, LinearLayout.LayoutParams(w, h))

        val label = TextView(ctx).apply {
            textSize = 15f
            typeface = LiquidTheme.labelFont()
            setTextColor(LiquidTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(label, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(ctx, 5f)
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
        } else {
            onBindViewHolder(holder, position)
        }
    }

    private fun bindBadge(holder: Holder, ch: LiveChannel) {
        val badgeText = when {
            LiveTvRepository.isMarkedDead(ch.streamUrl) -> "Offline"
            ch.notAlwaysOn -> "Not 24/7"
            ch.quality.isNotBlank() -> ch.quality
            else -> ""
        }
        holder.badge.text = badgeText
        holder.badge.visibility = if (badgeText.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun bindSkeleton(holder: Holder) {
        holder.label.text = ""
        holder.badge.visibility = View.GONE
        holder.initials.visibility = View.GONE
        holder.logo.tag = null
        holder.logo.setImageDrawable(null)
        holder.logo.background = null
        holder.card.isFocusable = false
        holder.card.setOnClickListener(null)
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

        holder.logo.setImageDrawable(null)
        holder.logo.background = null
        holder.initials.visibility = View.VISIBLE
        holder.logo.tag = ch.logoUrl
        if (ch.logoUrl.isNotBlank()) {
            val w = LiquidTheme.dp(ctx, CARD_W_DP)
            val h = LiquidTheme.dp(ctx, CARD_H_DP)
            scope.launch {
                val bmp = LiveTvRepository.loadLogo(ch.logoUrl, w, h, ctx)
                if (bmp != null && holder.logo.tag == ch.logoUrl) {
                    fitLogo(holder, bmp)
                    holder.logo.setImageBitmap(bmp)
                    holder.logo.background = if (LiquidTheme.isJetBlack && LiquidTheme.isDarkLogo(bmp))
                        logoPlate(ctx) else null
                    holder.initials.visibility = View.GONE
                }
            }
        }

        val normalStroke = if (LiquidTheme.isJetBlack) 0x2EFFFFFF else 0x4464748B
        holder.ring.background = LiquidTheme.focusStateBackground(
            LiquidTheme.focusBorderDrawable(ctx, 14f, false, LiquidTheme.FOCUS_PRIMARY, normalStroke),
            LiquidTheme.focusBorderDrawable(ctx, 14f, true, LiquidTheme.FOCUS_PRIMARY, normalStroke)
        )
        val applyFocus = { focused: Boolean ->
            holder.label.setTextColor(if (focused) LiquidTheme.FOCUS_PRIMARY else LiquidTheme.TEXT_SECONDARY)
            LiquidTheme.applyFocusSpring(holder.root, focused, 1.12f, 5f)
        }
        applyFocus(holder.card.hasFocus())
        holder.card.setOnFocusChangeListener { _, focused -> applyFocus(focused) }
        holder.card.setOnClickListener { onPlay(ch, holder.card) }
    }

    override fun onViewRecycled(holder: Holder) {
        // A card in the pool keeps no logo bitmap; the tag check stops a late load from landing.
        holder.logo.tag = null
        holder.logo.setImageDrawable(null)
        super.onViewRecycled(holder)
    }

    class Holder(
        val root: LinearLayout,
        val card: FrameLayout,
        val logo: ImageView,
        val initials: TextView,
        val badge: TextView,
        val ring: View,
        val label: TextView
    ) : RecyclerView.ViewHolder(root)

    /**
     * Gives every logo about the same visual area: a wide logo used to fill the card's width
     * and a square one its height, so some looked twice as big as others.
     */
    /** A soft light plate behind a dark logo, inset like the logo itself. */
    private fun logoPlate(ctx: android.content.Context): android.graphics.drawable.Drawable {
        val inset = LiquidTheme.dp(ctx, 8f)
        return android.graphics.drawable.InsetDrawable(
            LiquidTheme.solidPill(ctx, 0xE6F1F5F9.toInt(), 10f), inset, inset, inset, inset)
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
                val maxW = w * 0.78f
                val maxH = h * 0.70f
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

        private val CHANNEL_DIFF = object : DiffUtil.ItemCallback<LiveChannel?>() {
            // Null items are loading placeholders: AsyncListDiffer pairs them up by itself.
            override fun areItemsTheSame(oldItem: LiveChannel, newItem: LiveChannel) = oldItem.streamUrl == newItem.streamUrl
            override fun areContentsTheSame(oldItem: LiveChannel, newItem: LiveChannel) = oldItem == newItem
        }
        const val CARD_W_DP = 166f
        const val CARD_H_DP = 84f
    }
}
