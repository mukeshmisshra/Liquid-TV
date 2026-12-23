package com.liquidtv.launcher.ui

import android.content.Context
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * A grid that keeps one extra row of cards laid out below the screen.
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
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        extraLayoutSpace[0] = 0
        extraLayoutSpace[1] = extraPx
    }
}
