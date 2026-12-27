package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * How far a grid scrolls to show the focused row ([itemTop] to [itemBottom]) so that it always comes
 * to rest with a whole row at its top ([areaTop]): Android scrolls only as far as it must, which left
 * the first row cut in half, its logos gone and its names left over.
 *
 * Up: the focused row goes to the top. Down: the smallest step that shows the row and puts some row
 * at the top. 0 when the row is on screen already.
 */
internal fun gridSnap(itemTop: Int, itemBottom: Int, rowHeight: Int, areaTop: Int, areaBottom: Int): Int {
    if (itemTop < areaTop) return itemTop - areaTop
    val need = itemBottom - areaBottom
    if (need <= 0) return 0
    val toTop = itemTop - areaTop
    if (rowHeight <= 0 || toTop <= need) return toTop.coerceAtLeast(0)
    return toTop - (toTop - need) / rowHeight * rowHeight
}

/** The room to leave under the last row so that the end of the list, too, rests on a whole row. */
internal fun gridEndPadding(areaHeight: Int, rowHeight: Int, atLeast: Int): Int {
    if (rowHeight <= 0 || areaHeight - atLeast < rowHeight) return atLeast
    return areaHeight - (areaHeight - atLeast) / rowHeight * rowHeight
}

/**
 * A grid that keeps one extra row of cards laid out below the screen, and rests on whole rows
 * ([gridSnap]).
 *
 * DOWN on the last visible row puts focus on a card that is still under the bottom edge while the
 * grid scrolls to it. A layout pass in that moment (a channel logo arriving is enough) fills only
 * the visible area, so it threw that card away, and focus fell to the first button on the screen,
 * Wi-Fi in the top bar: the rows below the fourth could not be reached. With the extra row the
 * card survives the pass. The next row is also ready before it is needed.
 *
 * None above: a layout pass always keeps a focused card that is over the top edge, and spare cards
 * up there sat, unseen, at the height of the top bar, where RIGHT from the "Live TV" tab found them.
 */
class SteadyGridLayoutManager(context: Context, span: Int, private val extraPx: Int) : GridLayoutManager(context, span) {
    /** Kept clear under the focused card, which grows past its own edge. */
    private val room = LiquidTheme.dp(context, 6f)
    private var grid: RecyclerView? = null

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        extraLayoutSpace[0] = 0
        extraLayoutSpace[1] = extraPx
    }

    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        grid = view
    }

    override fun onDetachedFromWindow(view: RecyclerView, recycler: RecyclerView.Recycler) {
        grid = null
        super.onDetachedFromWindow(view, recycler)
    }

    private fun rowHeight(child: View): Int {
        val lp = child.layoutParams as RecyclerView.LayoutParams
        return getDecoratedMeasuredHeight(child) + lp.topMargin + lp.bottomMargin
    }

    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
        val lp = child.layoutParams as RecyclerView.LayoutParams
        val by = gridSnap(getDecoratedTop(child) - lp.topMargin, getDecoratedBottom(child), rowHeight(child), paddingTop, height - room)
        if (by == 0) return false
        if (immediate) parent.scrollBy(0, by) else parent.smoothScrollBy(0, by)
        return true
    }

    override fun onLayoutCompleted(state: RecyclerView.State) {
        super.onLayoutCompleted(state)
        val g = grid ?: return
        val first = getChildAt(0) ?: return
        val end = gridEndPadding(height - paddingTop, rowHeight(first), room)
        if (end != g.paddingBottom) g.post { g.setPadding(g.paddingLeft, g.paddingTop, g.paddingRight, end) }
    }

    /** Puts the row of [position] at the top. */
    fun showRowOf(position: Int) = scrollToPositionWithOffset(position - position % spanCount, 0)
}
