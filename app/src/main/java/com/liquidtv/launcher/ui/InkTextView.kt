package com.liquidtv.launcher.ui

import android.content.Context
import android.content.res.ColorStateList
import android.widget.TextView

/**
 * A button label that follows the one focus look every button shares (owner's choice, 22 Dec):
 * while focused its text and line icon turn [LiquidTheme.BUTTON_FOCUS_INK] (black on the white
 * focus pill) and its text shadow is dropped; otherwise they keep whatever colour the code last
 * set with [setTextColor]. Code that recolours a button for its own state (Wi-Fi offline, RAM
 * gauge, sleep timer) keeps working: that colour is simply the resting one.
 *
 * Also reacts to a parent's focus when `isDuplicateParentStateEnabled` is on (the Gemini pill).
 */
open class InkTextView(context: Context) : TextView(context) {

    private var restShadow: FloatArray? = null
    private var restShadowColor = 0

    override fun setTextColor(color: Int) {
        val colors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(LiquidTheme.BUTTON_FOCUS_INK, color)
        )
        super.setTextColor(colors)
        compoundDrawableTintList = colors
    }

    private fun showsFocus(): Boolean = drawableState.contains(android.R.attr.state_focused)

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (showsFocus()) {
            if (shadowRadius > 0f) {
                restShadow = floatArrayOf(shadowRadius, shadowDx, shadowDy)
                restShadowColor = shadowColor
                super.setShadowLayer(0f, 0f, 0f, 0)
            }
        } else {
            restShadow?.let {
                super.setShadowLayer(it[0], it[1], it[2], restShadowColor)
                restShadow = null
            }
        }
    }

    override fun setShadowLayer(radius: Float, dx: Float, dy: Float, color: Int) {
        if (showsFocus()) {
            // Remembered for when focus leaves; black text on white needs no shadow.
            restShadow = floatArrayOf(radius, dx, dy)
            restShadowColor = color
        } else {
            super.setShadowLayer(radius, dx, dy, color)
        }
    }
}
