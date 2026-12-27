package com.refview.app

import android.content.Context
import android.graphics.drawable.GradientDrawable

/** Neutral greys, so the interface does not tint how reference colours are seen. */
object Ui {
    val BOARD = 0xFF1C1C1C.toInt()
    val SURFACE = 0xFF2E2E2E.toInt()
    val PRESSED = 0xFF5A5A5A.toInt()
    val TEXT = 0xFFEDEDED.toInt()
    val MUTED = 0xFFA6A6A6.toInt()
    val ACCENT = 0xFFFFB454.toInt()
    val DANGER = 0xFFFF8A80.toInt()

    fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }
}
