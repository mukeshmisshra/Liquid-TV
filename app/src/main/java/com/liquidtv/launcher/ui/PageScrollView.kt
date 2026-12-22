package com.liquidtv.launcher.ui

import android.content.Context
import android.graphics.Rect
import android.widget.ScrollView

/**
 * A page that keeps some room above and below the focused card when it scrolls to it: a focused
 * card grows past its own bounds, and its ring touched the bottom edge of the screen.
 */
class PageScrollView(context: Context) : ScrollView(context) {
    private val room = LiquidTheme.dp(context, 26f)

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        rect.top -= room
        rect.bottom += room
        return super.computeScrollDeltaToGetChildRectOnScreen(rect)
    }
}
