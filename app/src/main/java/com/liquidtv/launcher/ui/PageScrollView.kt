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
 */
internal fun snappedScroll(
    scrollY: Int,
    delta: Int,
    focusTop: Int,
    focusBottom: Int,
    sectionTops: List<Int>,
    viewport: Int,
    maxScroll: Int
): Int {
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
        return snappedScroll(scrollY, delta, focusTop, focusBottom, tops, viewport, (content.height - viewport).coerceAtLeast(0))
    }
}
