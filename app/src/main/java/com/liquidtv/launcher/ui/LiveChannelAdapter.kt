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
import androidx.recyclerview.widget.RecyclerView
import com.liquidtv.launcher.data.LiveChannel
import com.liquidtv.launcher.data.LiveTvRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Glass cards for the Live TV grid: channel logo (or its initials), name, and a quality badge. */
class LiveChannelAdapter(
    private val scope: CoroutineScope,
    private val onPlay: (LiveChannel, View) -> Unit
) : RecyclerView.Adapter<LiveChannelAdapter.Holder>() {

    private var channels: List<LiveChannel> = emptyList()

    fun submit(list: List<LiveChannel>) {
        channels = list
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = channels.size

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
        val initials = TextView(ctx).apply {
            textSize = 20f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(LiquidTheme.TEXT_SECONDARY)
        }
        card.addView(initials, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val logo = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = LiquidTheme.dp(ctx, 12f)
            setPadding(p, p, p, p)
        }
        card.addView(logo, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val badge = TextView(ctx).apply {
            textSize = 9f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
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
            textSize = 11.5f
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
        if (channels.isNotEmpty()) notifyItemRangeChanged(0, channels.size, PAYLOAD_BADGE)
    }

    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_BADGE }) {
            bindBadge(holder, channels[position])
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

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ch = channels[position]
        val ctx = holder.card.context
        holder.label.text = ch.name
        holder.card.contentDescription = ch.name
        holder.initials.text = ch.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
        bindBadge(holder, ch)

        holder.logo.setImageDrawable(null)
        holder.initials.visibility = View.VISIBLE
        holder.logo.tag = ch.logoUrl
        if (ch.logoUrl.isNotBlank()) {
            val w = LiquidTheme.dp(ctx, CARD_W_DP)
            val h = LiquidTheme.dp(ctx, CARD_H_DP)
            scope.launch {
                val bmp = LiveTvRepository.loadLogo(ch.logoUrl, w, h, ctx)
                if (bmp != null && holder.logo.tag == ch.logoUrl) {
                    holder.logo.setImageBitmap(bmp)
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

    class Holder(
        val root: LinearLayout,
        val card: FrameLayout,
        val logo: ImageView,
        val initials: TextView,
        val badge: TextView,
        val ring: View,
        val label: TextView
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private const val PAYLOAD_BADGE = "badge"
        const val CARD_W_DP = 166f
        const val CARD_H_DP = 84f
    }
}
