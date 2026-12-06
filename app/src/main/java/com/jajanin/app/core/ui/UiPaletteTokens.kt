package com.jajanin.app.core.ui

/**
 * Pure-Kotlin ARGB palette tokens shared between [DrawKit], [OrderUiHelpers],
 * and JVM WCAG AA contrast tests without mocking android.graphics.Color.
 */
internal object UiPaletteTokens {
    const val LIGHT_MUTED: Int = 0xFF626A7A.toInt() // rgb(98, 106, 122)
    const val DARK_MUTED: Int = 0xFF969EAF.toInt() // rgb(150, 158, 175)
    const val LIGHT_SOLID_BLUE: Int = 0xFF0063D6.toInt() // rgb(0, 99, 214)
    const val DARK_SOLID_BLUE: Int = 0xFF2563EB.toInt() // rgb(37, 99, 235)

    fun mutedColor(dark: Boolean): Int = if (dark) DARK_MUTED else LIGHT_MUTED

    fun solidBlueColor(dark: Boolean): Int = if (dark) DARK_SOLID_BLUE else LIGHT_SOLID_BLUE
}
