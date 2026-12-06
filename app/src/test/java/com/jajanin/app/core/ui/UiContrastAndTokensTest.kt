package com.jajanin.app.core.ui

import com.jajanin.app.feature.seller.SellerTokens
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards WCAG AA contrast ratios for theme tokens / order labels in both light and dark modes,
 * plus the standardized 11f section eyebrow token.
 */
class UiContrastAndTokensTest {

    private fun linearChannel(channel: Int): Double {
        val c = channel / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(argb: Int): Double {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * linearChannel(r) + 0.7152 * linearChannel(g) + 0.0722 * linearChannel(b)
    }

    private fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun paymentAndStatusFallbackLabels_passWcagAaInBothLightAndDarkModes() {
        val lightBg = 0xFFF7F8FC.toInt()
        val lightCard = 0xFFFFFFFF.toInt()
        val lightTint = 0xFFE8F2FF.toInt()
        val darkCard = 0xFF1A2030.toInt()
        val darkTint = 0xFF1E325A.toInt()

        val (_, lightUnpaid) = paymentLabel("unpaid", dark = false)
        assertTrue(contrastRatio(lightUnpaid, lightBg) >= 4.5)
        assertTrue(contrastRatio(lightUnpaid, lightCard) >= 4.5)
        assertTrue(contrastRatio(lightUnpaid, lightTint) >= 4.5)

        val (_, darkUnpaid) = paymentLabel("unpaid", dark = true)
        assertTrue(contrastRatio(darkUnpaid, darkCard) >= 4.5)
        assertTrue(contrastRatio(darkUnpaid, darkTint) >= 4.5)

        val (_, darkFallback) = statusLabel("custom_state", dark = true)
        assertTrue(contrastRatio(darkFallback, darkCard) >= 4.5)
        assertTrue(contrastRatio(darkFallback, darkTint) >= 4.5)
    }

    @Test
    fun solidBlueButtons_passWcagAaForWhiteTextInBothModes() {
        val white = 0xFFFFFFFF.toInt()
        assertTrue(contrastRatio(white, UiPaletteTokens.solidBlueColor(dark = false)) >= 4.5)
        assertTrue(contrastRatio(white, UiPaletteTokens.solidBlueColor(dark = true)) >= 4.5)
    }

    @Test
    fun sellerEyebrowToken_isStandardizedAt11f() {
        assertEquals(11f, SellerTokens.T_EYEBROW, 0.001f)
    }
}
