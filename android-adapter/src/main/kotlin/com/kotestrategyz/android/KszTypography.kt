package com.kotestrategyz.android

import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView

/**
 * Consistent Roboto typography for KSZ-owned Android screens.
 * Keeps Cyrillic metrics predictable and avoids platform font-padding drift.
 */
object KszTypography {
    fun applyRecursively(root: View) {
        if (root is Button) root.isAllCaps = false
        if (root is TextView) {
            val current = root.typeface
            val style = (if (current?.isBold == true) Typeface.BOLD else Typeface.NORMAL) or
                (if (current?.isItalic == true) Typeface.ITALIC else Typeface.NORMAL)
            val density = root.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
            val sizeSp = if (root.textSize > 0f) root.textSize / density else 14f
            val family = if (sizeSp >= 18f) "sans-serif-medium" else "sans-serif"
            root.typeface = Typeface.create(family, style)
            root.includeFontPadding = false
            root.textScaleX = 1f
            if (root.letterSpacing == 0f) root.letterSpacing = 0.005f
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                applyRecursively(root.getChildAt(index))
            }
        }
    }
}
