package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.ScrollView

/**
 * How far a page really scrolls when Android asks for [delta], so that it comes to rest at the
 * start of a section ([sectionTops], in order) instead of in the middle of one: a hero cut in half,
 * its title gone and its buttons left over, looked broken.
 *
 * Down: on to the next section start, as long as the focused row keeps its own heading on screen.
 * Up: to the start of the focused row's section, so its heading (or the whole hero) shows again.
 *
 * [ownScreen] (top to bottom) is a section that is a screen by itself: it is shown from its start and
 * doesn't move while the remote is in it.
 *
 * [tail] is the last section and where the page starts while the remote is in it: at the row above,
 * whole, where the page used to end with that part's first row cut in half.
 */
internal fun snappedScroll(
    scrollY: Int,
    delta: Int,
    focusTop: Int,
    focusBottom: Int,
    sectionTops: List<Int>,
    viewport: Int,
    maxScroll: Int,
    ownScreen: IntRange? = null,
    tail: Pair<Int, Int>? = null
): Int {
    if (ownScreen != null && focusTop in ownScreen) return minOf(ownScreen.first, maxScroll) - scrollY
    if (tail != null && focusTop >= tail.first) return minOf(tail.second, maxScroll) - scrollY
    if (delta == 0) return 0
    val own = sectionTops.lastOrNull { it <= focusTop } ?: return delta
    if (delta > 0) {
        val next = sectionTops.firstOrNull { it >= scrollY + delta } ?: return delta
        return if (next <= own && next <= maxScroll) next - scrollY else delta
    }
    return if (focusBottom - own <= viewport) minOf(own - scrollY, 0) else delta
}

/**
 * A page that keeps some room above and below the focused card when it scrolls to it (a focused
 * card grows past its own bounds, and its ring touched the bottom edge of the screen), and that
 * stops at the start of one of its [sections]: see [snappedScroll].
 */
class PageScrollView(context: Context) : ScrollView(context) {
    private val room = LiquidTheme.dp(context, 26f)

    /** The views that start a section, top to bottom, all direct children of the page's column. */
    var sections: List<View> = emptyList()

    /** The section that is shown whole, from its start, while the remote is anywhere in it. */
    var ownScreen: View? = null

    /** A row inside [ownScreen]: the page starts here while the remote is in the last section. */
    var tailFrom: View? = null

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (tail() != null) post { fitTail() }
    }

    /** Top of the last section, and of the row the page starts with then; null when [ownScreen] is the last one. */
    private fun tail(): Pair<Int, Int>? {
        val own = ownScreen?.takeIf { it.visibility == View.VISIBLE } ?: return null
        val from = tailFrom?.takeIf { it.visibility == View.VISIBLE } ?: return null
        val last = sections.lastOrNull { it.visibility == View.VISIBLE }?.takeIf { it !== own } ?: return null
        return last.top to own.top + from.top
    }

    /** Room under the last section, so that the page can start at [tailFrom]. */
    private fun fitTail() {
        val (lastTop, start) = tail() ?: return
        val last = sections.lastOrNull { it.visibility == View.VISIBLE } ?: return
        val room = height - paddingTop - paddingBottom - (getChildAt(0)?.paddingBottom ?: 0) - (lastTop - start)
        if (height > 0 && last.minimumHeight != room.coerceAtLeast(0)) last.minimumHeight = room.coerceAtLeast(0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { fitOwnScreen() }
    }

    /** With nothing below it, [ownScreen] must be a screen high, or the page would end before its start is at the top. */
    fun fitOwnScreen() {
        val own = ownScreen ?: return
        val isLast = sections.lastOrNull { it.visibility == View.VISIBLE } === own
        val fill = if (isLast && height > 0) height - paddingTop - paddingBottom - (getChildAt(0)?.paddingBottom ?: 0) else 0
        if (own.minimumHeight != fill) own.minimumHeight = fill
    }

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        val focusTop = rect.top
        val focusBottom = rect.bottom
        rect.top -= room
        rect.bottom += room
        val delta = super.computeScrollDeltaToGetChildRectOnScreen(rect)
        val content = getChildAt(0) ?: return delta
        // The first section starts at the very top of the page, its padding included.
        val tops = sections.filter { it.visibility == View.VISIBLE }.mapIndexed { i, v -> if (i == 0) 0 else v.top }
        val viewport = height - paddingTop - paddingBottom
        return snappedScroll(scrollY, delta, focusTop, focusBottom, tops, viewport,
            (content.height - viewport).coerceAtLeast(0), ownScreen?.takeIf { it.visibility == View.VISIBLE }?.let { it.top until it.bottom }, tail())
    }
}
