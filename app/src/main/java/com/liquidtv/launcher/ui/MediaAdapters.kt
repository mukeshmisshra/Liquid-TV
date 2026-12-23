package com.liquidtv.launcher.ui

import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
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
import com.liquidtv.launcher.data.AppEntry
import com.liquidtv.launcher.data.ArtworkLoader
import com.liquidtv.launcher.data.CatalogRepository
import com.liquidtv.launcher.data.MediaItem
import com.liquidtv.launcher.data.PlatformAccess
import com.liquidtv.launcher.data.DailyPicks
import com.liquidtv.launcher.data.PrefsManager
import com.liquidtv.launcher.data.SubscriptionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Titles in a row, each once (first one kept), compared without case and outer spaces. */
internal fun distinctTitles(list: List<MediaItem>): List<MediaItem> = list.distinctBy { it.title.trim().lowercase() }

/** New cards put in front of the old ones stayed hidden to the left; a list in use (focus in it) is left alone. */
internal fun RecyclerView.showFromStart() {
    if (!hasFocus()) scrollToPosition(0)
}

/**
 * Fills [view] (of the given size) with [bmp]. A picture taller than the card is cut mostly at the bottom: faces are
 * near its top, and an even cut went through them.
 */
internal fun showCardArt(view: ImageView, bmp: android.graphics.Bitmap, w: Int, h: Int) {
    if (bmp.width.toLong() * h >= bmp.height.toLong() * w) {
        view.scaleType = ImageView.ScaleType.CENTER_CROP
    } else {
        val scale = maxOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        view.scaleType = ImageView.ScaleType.MATRIX
        view.imageMatrix = android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate((w - bmp.width * scale) / 2f, (h - bmp.height * scale) * POSTER_TOP_BIAS)
        }
    }
    view.setImageBitmap(bmp)
}

/** Share of a tall poster's cut taken from its top (0.5 = the middle of the poster is shown). */
private const val POSTER_TOP_BIAS = 0.2f

/** Cards show their match % only at or above this; the hero always shows it. */
private const val TOP_MATCH_PERCENT = 90

class MediaCardAdapter(
    private val scope: CoroutineScope,
    private val catalog: CatalogRepository,
    private val artworkLoader: ArtworkLoader,
    private val onFocusItem: (MediaItem) -> Unit,
    private val onClickItem: (MediaItem, View) -> Unit,
    private val onLongClickItem: ((MediaItem) -> Unit)? = null,
    /** The "90% MATCH" badge: advice on what to watch, so not for titles that were already played. */
    private val showMatch: Boolean = true
) : ListAdapter<MediaItem, MediaCardAdapter.Holder>(MEDIA_DIFF) {

    /**
     * New list for the row. DiffUtil (run off the main thread by ListAdapter) re-binds only the
     * cards that changed, instead of every card in the row: the rest keep their poster and focus.
     */
    fun submit(incoming: List<MediaItem>) {
        // One title once per row: the same show from two sources ("The Mentalist" on Prime and on
        // Netflix) showed up twice side by side.
        val list = distinctTitles(incoming)
        val changed = list.map { it.id } != currentList.map { it.id }
        submitList(list) { if (changed) attachedRow?.showFromStart() }
    }

    private var attachedRow: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        attachedRow = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRow = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val cardW = LiquidTheme.dp(ctx, CARD_W_DP)
        val cardH = LiquidTheme.dp(ctx, CARD_H_DP)

        val container = FrameLayout(ctx).apply {
            layoutParams = RecyclerView.LayoutParams(cardW, cardH).apply {
                marginEnd = LiquidTheme.dp(ctx, 14f)
            }
            isFocusable = true
            isClickable = true
            isLongClickable = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, LiquidTheme.dpF(ctx, 18f))
                }
            }
        }

        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        container.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Only behind the text at the bottom: a full-card see-through layer was drawn over every
        // poster pixel (overdraw on the TV's small GPU), though its top half was nearly clear.
        // One plain fill, so its fading needs no separate layer: ten cards on screen meant ten
        // extra layers on every single frame.
        val scrim = object : View(ctx) {
            override fun hasOverlappingRendering() = false
        }.apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00020408, 0xE0020408.toInt())
            )
        }
        container.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, LiquidTheme.dp(ctx, SCRIM_DP), Gravity.BOTTOM))

        val sheen = LiquidSheenView(ctx)
        container.addView(sheen, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val badgeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            val pad = LiquidTheme.dp(ctx, 10f)
            setPadding(pad, pad, pad, 0)
        }
        val platformPill = TextView(ctx).apply {
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f), LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f))
        }
        val matchText = TextView(ctx).apply {
            textSize = LiquidTheme.Type.CAPTION
            // Info (match, trending) in the accent; green now means only "subscription OK".
            setTextColor(LiquidTheme.INFO_TEXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f), LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f))
            background = LiquidTheme.solidPill(ctx, LiquidTheme.INFO_FILL, 8f)
        }
        badgeRow.addView(platformPill)
        badgeRow.addView(matchText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = LiquidTheme.dp(ctx, 6f)
        })
        container.addView(badgeRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        val bottomCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = LiquidTheme.dp(ctx, 12f)
            setPadding(pad, 0, pad, pad)
        }
        val title = TextView(ctx).apply {
            textSize = LiquidTheme.Type.BODY_LARGE
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            textSize = LiquidTheme.Type.CAPTION
            setTextColor(0xFFCBD5E1.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bottomCol.addView(title)
        bottomCol.addView(sub)
        container.addView(bottomCol, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        val borderOverlay = View(ctx).apply {
            isDuplicateParentStateEnabled = true
        }
        container.addView(borderOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        LiquidTheme.applyNewYorkTree(container)
        // Small text (badges, the year/rating line) reads better in sans from the sofa.
        platformPill.typeface = LiquidTheme.labelFont(bold = true)
        matchText.typeface = LiquidTheme.labelFont(bold = true)
        sub.typeface = LiquidTheme.labelFont()
        sub.textSize = LiquidTheme.Type.LABEL
        return Holder(container, image, scrim, bottomCol, sheen, platformPill, matchText, title, sub, borderOverlay)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val ctx = holder.container.context
        holder.boundId = item.id
        val expired = PlatformAccess.isExpired(item.platform)
        holder.platformPill.text = if (expired) "${item.platform.displayName.uppercase()} • EXPIRED" else item.platform.displayName.uppercase()
        holder.platformPill.background = LiquidTheme.solidPill(ctx, if (expired) 0xE6475569.toInt() else item.platform.badgeColor, 8f)
        // Match % only on strong matches; a number on every card stops meaning anything.
        val match = catalog.computeMatchPercent(item)
        holder.matchText.text = "$match% MATCH"
        holder.matchText.visibility = if (!showMatch || expired || match < TOP_MATCH_PERCENT) View.GONE else View.VISIBLE
        holder.container.alpha = if (expired) 0.72f else 1f
        holder.title.text = item.title
        // The poster is the whole card for TalkBack: read its title (the title text only shows on focus).
        holder.itemView.contentDescription = item.title
        val normalSub = "${item.year} • ★ ${item.rating} • ${item.tags.firstOrNull() ?: ""}"
        val reason = DailyPicks.reasonFor(item.id)
        holder.sub.text = normalSub

        val fallback = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(item.accentColor, item.secondaryColor)
        )
        holder.image.setImageDrawable(fallback)
        holder.hasArt = false

        // The title is always written on the card: many posters carry no readable name from the
        // sofa. The year / rating line joins it on focus (or while there is no artwork yet).
        val showText = { focused: Boolean ->
            val full = focused || !holder.hasArt
            holder.textBlock.visibility = View.VISIBLE
            // Hidden but still measured, with the title moved down over its place: taking the line
            // out of the layout made the whole row lay itself out again on every focus change.
            holder.sub.visibility = if (full) View.VISIBLE else View.INVISIBLE
            holder.textBlock.translationY = if (full) 0f else holder.sub.lineHeight.toFloat()
            holder.scrim.alpha = if (full) 1f else 0.8f
            // Two lines of text need a taller dark band: with only the title's 76dp, the second
            // line sat on the poster's own lettering. Scaled from the bottom edge, no relayout.
            holder.scrim.pivotY = LiquidTheme.dpF(ctx, SCRIM_DP)
            holder.scrim.scaleY = if (full) SCRIM_FULL_DP / SCRIM_DP else 1f
        }

        holder.artJob?.cancel()
        holder.artJob = scope.launch {
            val show = { bmp: android.graphics.Bitmap? ->
                if (bmp != null && holder.boundId == item.id) {
                    showCardArt(holder.image, bmp, LiquidTheme.dp(ctx, CARD_W_DP), LiquidTheme.dp(ctx, CARD_H_DP))
                    holder.hasArt = true
                    showText(holder.container.hasFocus())
                }
            }
            // Wide art fits the card whole; a tall poster stands in until (or unless) there is some.
            val wide = artworkLoader.loadBackdrop(item, 320, 200, savedOnly = true)
            if (wide != null) return@launch show(wide)
            val poster = artworkLoader.loadArtwork(item, 320, 200)
            show(poster)
            if (poster == null || poster.height > poster.width) show(artworkLoader.loadCardBackdrop(item, 320, 200))
        }

        val normalStroke = if (LiquidTheme.isJetBlack) 0x36FFFFFF else 0x3894A3B8
        val activeAccent = if (LiquidTheme.preset == ThemePreset.JET_BLACK) item.accentColor else LiquidTheme.FOCUS_PRIMARY
        holder.borderOverlay.background = LiquidTheme.focusStateBackground(
            LiquidTheme.focusBorderDrawable(ctx, 18f, false, activeAccent, normalStroke),
            LiquidTheme.focusBorderDrawable(ctx, 18f, true, activeAccent, normalStroke)
        )

        val updateFocus = { focused: Boolean ->
            holder.container.alpha = when {
                focused -> if (expired) 0.96f else 1f
                expired -> 0.72f
                else -> 1f
            }
            LiquidTheme.restAsPicture(holder.container, active = focused)
            LiquidTheme.applyFocusSpring(holder.container, focused, 1.13f, 6f)
            if (focused) holder.sheen.triggerSweep() else holder.sheen.clearSweep()
            // Gemini's reason replaces the meta line while the card is focused.
            holder.sub.text = if (focused && !reason.isNullOrBlank()) "✦ $reason" else normalSub
            showText(focused)
        }
        updateFocus(holder.container.hasFocus())

        holder.container.setOnFocusChangeListener { _, hasFocus ->
            updateFocus(hasFocus)
            if (hasFocus) onFocusItem(item)
        }
        holder.container.setOnClickListener { onClickItem(item, holder.container) }
        holder.container.setOnLongClickListener {
            onLongClickItem?.invoke(item)
            onLongClickItem != null
        }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.artJob?.cancel()
        // Let go of the poster: a card waiting in the shared pool must not keep its bitmap alive
        // (the memory cache still has it if the card comes back).
        holder.boundId = ""
        holder.image.setImageDrawable(null)
        holder.hasArt = false
        super.onViewRecycled(holder)
    }

    class Holder(
        val container: FrameLayout,
        val image: ImageView,
        val scrim: View,
        val textBlock: View,
        val sheen: LiquidSheenView,
        val platformPill: TextView,
        val matchText: TextView,
        val title: TextView,
        val sub: TextView,
        val borderOverlay: View
    ) : RecyclerView.ViewHolder(container) {
        var boundId: String = ""
        var artJob: Job? = null
        var hasArt = false
    }

    companion object {
        /** View type shared by every poster row, so they can share one RecycledViewPool. */
        const val VIEW_TYPE_POSTER = 0
        private const val CARD_W_DP = 204f
        private const val CARD_H_DP = 128f

        /** Dark band behind the card's text: title only, and title plus the focused second line. */
        private const val SCRIM_DP = 76f
        private const val SCRIM_FULL_DP = 118f

        private val MEDIA_DIFF = object : DiffUtil.ItemCallback<MediaItem>() {
            override fun areItemsTheSame(oldItem: MediaItem, newItem: MediaItem) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: MediaItem, newItem: MediaItem) = oldItem == newItem
        }
    }
}

class AppTileAdapter(
    private val compactDock: Boolean,
    private val prefs: PrefsManager? = null,
    private val onFocusApp: ((AppEntry) -> Unit)? = null,
    private val onClickApp: (AppEntry, View) -> Unit,
    private val onLongClickApp: (AppEntry) -> Unit
) : ListAdapter<AppEntry, AppTileAdapter.Holder>(APP_DIFF) {

    private var uninstallMode: Boolean = false
    /** The subscription badges the cards show now, to refresh them only when they change. */
    private var shownBadges: List<Pair<String, Int>?> = emptyList()

    private fun badgesNow(list: List<AppEntry> = currentList): List<Pair<String, Int>?> =
        list.map { if (!uninstallMode) SubscriptionTracker.getBadgeForApp(prefs, it) else null }

    /**
     * New tiles. DiffUtil re-binds only the tiles that were added, removed or changed; switching
     * Uninstall mode on or off changes how every tile looks, so then all of them are re-bound.
     */
    fun submit(list: List<AppEntry>, uninstallMode: Boolean = false) {
        val modeChanged = this.uninstallMode != uninstallMode
        this.uninstallMode = uninstallMode
        shownBadges = badgesNow(list)
        val changed = list.map { it.packageName } != currentList.map { it.packageName }
        submitList(list) {
            if (modeChanged && itemCount > 0) notifyItemRangeChanged(0, itemCount)
            if (changed) attachedRow?.showFromStart()
        }
    }

    private var attachedRow: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        attachedRow = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        attachedRow = null
    }

    /**
     * Re-draws the cards only when a subscription badge ("5d left", "Expired") changed, and as an
     * update of the same cards: a full refresh on every return to the launcher rebuilt every card,
     * and the remote's focus could jump to the Wi-Fi button.
     */
    fun refreshBadges() {
        val now = badgesNow()
        if (now == shownBadges) return
        shownBadges = now
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, PAYLOAD_BADGES)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val w = LiquidTheme.dp(ctx, if (compactDock) 144f else 166f)
        val h = LiquidTheme.dp(ctx, if (compactDock) 81f else 94f)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = RecyclerView.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = LiquidTheme.dp(ctx, 12f)
                bottomMargin = LiquidTheme.dp(ctx, if (compactDock) 0f else 16f)
            }
        }

        val card = FrameLayout(ctx).apply {
            isFocusable = true
            isClickable = true
            isLongClickable = true
            background = LiquidTheme.glassDrawable(ctx, 16f, false)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, LiquidTheme.dpF(ctx, 16f))
                }
            }
        }
        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        card.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val sheen = LiquidSheenView(ctx)
        card.addView(sheen, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val uninstallBadge = TextView(ctx).apply {
            text = "✕"
            textSize = LiquidTheme.Type.CAPTION
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = LiquidTheme.solidPill(ctx, 0xE6E11D48.toInt(), 9f)
            setPadding(LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f), LiquidTheme.dp(ctx, 8f), LiquidTheme.dp(ctx, 2f))
            visibility = View.GONE
        }
        card.addView(uninstallBadge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = LiquidTheme.dp(ctx, 8f)
            marginEnd = LiquidTheme.dp(ctx, 8f)
        })
        val expiryBadge = TextView(ctx).apply {
            textSize = LiquidTheme.Type.CAPTION
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 2f), LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 2f))
            visibility = View.GONE
        }
        card.addView(expiryBadge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = LiquidTheme.dp(ctx, 6f)
            marginEnd = LiquidTheme.dp(ctx, 6f)
        })
        val focusRing = View(ctx).apply {
            isDuplicateParentStateEnabled = true
        }
        card.addView(focusRing, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(card, LinearLayout.LayoutParams(w, h))

        // Pinned apps: "★ Pinned" on the focused tile only. A star on every pinned tile (10 of 15)
        // was noise rather than information.
        val pinBadge = TextView(ctx).apply {
            text = "★ Pinned"
            textSize = LiquidTheme.Type.CAPTION
            typeface = LiquidTheme.labelFont(bold = true)
            setTextColor(0xFFFBBF24.toInt())
            gravity = Gravity.CENTER
            background = LiquidTheme.solidPill(ctx, 0xB0000000.toInt(), 9f)
            setPadding(LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 1f), LiquidTheme.dp(ctx, 6f), LiquidTheme.dp(ctx, 1f))
            visibility = View.GONE
        }
        card.addView(pinBadge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            topMargin = LiquidTheme.dp(ctx, 6f)
            marginStart = LiquidTheme.dp(ctx, 6f)
        })
        expiryBadge.typeface = LiquidTheme.labelFont(bold = true)
        val label = TextView(ctx).apply {
            textSize = LiquidTheme.Type.BODY
            typeface = LiquidTheme.labelFont()
            setTextColor(LiquidTheme.TILE_LABEL)
            LiquidTheme.legible(this)
            letterSpacing = 0.01f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(label, LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = LiquidTheme.dp(ctx, 6f)
        })

        return Holder(root, card, image, sheen, uninstallBadge, expiryBadge, focusRing, label, pinBadge)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = getItem(position)
        val ctx = holder.card.context
        holder.label.text = app.label
        val pinned = app.isFavorite && !compactDock && !uninstallMode
        // Badges that come and go with focus turn invisible, not "gone": that would lay the whole
        // grid out again in the middle of its scroll.
        val onFocusOnly = { shown: Boolean, focused: Boolean ->
            if (!shown) View.GONE else if (focused) View.VISIBLE else View.INVISIBLE
        }
        holder.pinBadge.visibility = onFocusOnly(pinned, holder.card.hasFocus())
        holder.uninstallBadge.visibility = if (uninstallMode) View.VISIBLE else View.GONE
        val badgeInfo = if (!uninstallMode) SubscriptionTracker.getBadgeForApp(prefs, app) else null
        // "Set Plan" (no expiry entered yet) only shows on the focused tile, so a row of
        // streaming apps isn't covered in the same badge; real "Nd left" badges always show.
        val setPlanOnly = badgeInfo != null && badgeInfo.first == SubscriptionTracker.SET_PLAN_BADGE
        if (badgeInfo != null) {
            holder.expiryBadge.text = badgeInfo.first
            holder.expiryBadge.background = LiquidTheme.solidPill(ctx, badgeInfo.second, 8f)
            holder.expiryBadge.visibility = if (setPlanOnly) onFocusOnly(true, holder.card.hasFocus()) else View.VISIBLE
        } else {
            holder.expiryBadge.visibility = View.GONE
        }

        if (app.banner != null) {
            holder.image.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.image.setPadding(0, 0, 0, 0)
            holder.image.setImageDrawable(app.banner)
        } else {
            holder.image.scaleType = ImageView.ScaleType.FIT_CENTER
            val p = LiquidTheme.dp(ctx, 12f)
            holder.image.setPadding(p, p, p, p)
            holder.image.setImageDrawable(app.icon)
        }

        val clashingTile = app.packageName in brightSoftTiles || app.banner == null
        val normalStroke = if (LiquidTheme.isJetBlack) 0x2EFFFFFF else 0x4464748B
        val activeAccent = if (uninstallMode) LiquidTheme.ACCENT_ROSE else LiquidTheme.FOCUS_PRIMARY
        holder.focusRing.background = LiquidTheme.focusStateBackground(
            LiquidTheme.focusBorderDrawable(ctx, 16f, false, activeAccent, normalStroke),
            LiquidTheme.focusBorderDrawable(ctx, 16f, true, activeAccent, normalStroke)
        )
        val applyRing = { hasFocus: Boolean ->
            // Bright banners are dimmed a little on the image itself (a colour filter), not with
            // a see-through layer over the whole tile: same look, one less layer for the GPU.
            val dim = when {
                hasFocus -> 0
                clashingTile && LiquidTheme.isJetBlack -> 0x28
                clashingTile -> 0x14
                else -> 0x0E
            }
            if (dim == 0) holder.image.clearColorFilter()
            else holder.image.setColorFilter(Color.argb(dim, 0, 0, 0), android.graphics.PorterDuff.Mode.SRC_ATOP)
            // White, not the accent: blue on a bright part of the wallpaper was 2.2:1.
            holder.label.setTextColor(if (hasFocus) LiquidTheme.TEXT_PRIMARY else LiquidTheme.TILE_LABEL)
            if (setPlanOnly) holder.expiryBadge.visibility = onFocusOnly(true, hasFocus)
            holder.pinBadge.visibility = onFocusOnly(pinned, hasFocus)
            LiquidTheme.restAsPicture(holder.root, active = hasFocus)
            LiquidTheme.applyFocusSpring(holder.root, hasFocus, 1.16f, 5f)
            if (hasFocus) holder.sheen.triggerSweep() else holder.sheen.clearSweep()
        }
        applyRing(holder.card.hasFocus())

        holder.card.setOnFocusChangeListener { _, hasFocus ->
            applyRing(hasFocus)
            if (hasFocus) onFocusApp?.invoke(app)
        }
        holder.card.setOnClickListener { onClickApp(app, holder.card) }
        holder.card.setOnLongClickListener {
            onLongClickApp(app)
            true
        }
    }

    class Holder(
        val root: LinearLayout,
        val card: FrameLayout,
        val image: ImageView,
        val sheen: LiquidSheenView,
        val uninstallBadge: TextView,
        val expiryBadge: TextView,
        val focusRing: View,
        val label: TextView,
        val pinBadge: TextView
    ) : RecyclerView.ViewHolder(root)

    companion object {
        private const val PAYLOAD_BADGES = "badges"

        private val APP_DIFF = object : DiffUtil.ItemCallback<AppEntry>() {
            override fun areItemsTheSame(oldItem: AppEntry, newItem: AppEntry) = oldItem.packageName == newItem.packageName
            // Same fields the old "nothing changed" check used, plus the name.
            override fun areContentsTheSame(oldItem: AppEntry, newItem: AppEntry) =
                oldItem.isFavorite == newItem.isFavorite && oldItem.label == newItem.label
        }
        private val brightSoftTiles = setOf(
            "com.gi.vpn",
            "org.smarttube.beta",
            "com.netflix.ninja",
            "com.android.vending",
            "org.localsend.localsend_app",
            "com.mediatek.wwtv.tvcenter"
        )
    }
}
