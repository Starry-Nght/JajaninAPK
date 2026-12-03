package com.jajanin.app.core.ui.components

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.DrawKit
import com.jajanin.app.core.ui.GLASS_TOP_OFFSET
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.press

/** Token jarak & ukuran grid 8dp konsisten di seluruh layar Jajanin. */
internal object UiGrid {
    const val PAD = 16f
    const val RIGHT = 374f
    const val WIDTH = RIGHT - PAD // 358f
    const val GAP_SM = 8f
    const val GAP_MD = 16f
    const val GAP_LG = 24f

    const val HEADER_H = 60f
    const val CARD_RADIUS = 12f
    const val BTN_RADIUS = 10f
    const val PILL_RADIUS = 8f

    const val TOUCH_H = 48f
    const val NAV_CLEAR = GLASS_TOP_OFFSET + 20f // 84f bottom clearance

    const val TEXT_LABEL = 12f
    const val TEXT_BODY = 14f
    const val TEXT_SUBTITLE = 15f
    const val TEXT_TITLE = 18f
}

internal data class UnifiedStatusStyle(
    val label: String,
    val accent: Int,
    val softBg: Int,
)

/**
 * Satu warna pasti per status di seluruh aplikasi:
 * - Menunggu = Oranye
 * - Dikonfirmasi / Disiapkan = Biru
 * - Siap / Selesai = Hijau
 * - Dibatalkan = Merah
 */
internal fun unifiedStatusStyle(kit: DrawKit, status: String): UnifiedStatusStyle =
    when (status.lowercase()) {
        STATUS_PENDING -> UnifiedStatusStyle("Menunggu", kit.star, kit.warnBox)
        STATUS_CONFIRMED -> UnifiedStatusStyle("Dikonfirmasi", kit.blue, kit.tint)
        STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> UnifiedStatusStyle("Disiapkan", kit.blue, kit.tint)
        STATUS_READY -> UnifiedStatusStyle("Siap diambil", kit.success, kit.successSoft)
        STATUS_COMPLETED -> UnifiedStatusStyle("Selesai", kit.success, kit.successSoft)
        STATUS_CANCELLED -> UnifiedStatusStyle("Dibatalkan", kit.danger, kit.dangerBorder)
        else -> UnifiedStatusStyle(status.ifBlank { "Menunggu" }, kit.muted, kit.bg)
    }

/** Lencana status konsisten (min 12sp label, radius 8dp). */
internal fun drawUnifiedStatusBadge(
    c: Canvas,
    kit: DrawKit,
    status: String,
    right: Float,
    top: Float,
    height: Float = 26f,
): RectF {
    val st = unifiedStatusStyle(kit, status)
    val w = maxOf(68f, kit.measure(st.label, UiGrid.TEXT_LABEL, true) + 20f)
    val rect = RectF(right - w, top, right, top + height)
    kit.rounded(c, rect, st.softBg, UiGrid.PILL_RADIUS)
    kit.centerText(c, st.label, rect, UiGrid.TEXT_LABEL, st.accent, true)
    return rect
}

internal fun drawUnifiedStatusBadgeAt(
    c: Canvas,
    kit: DrawKit,
    status: String,
    left: Float,
    top: Float,
    height: Float = 26f,
): RectF {
    val st = unifiedStatusStyle(kit, status)
    val w = maxOf(68f, kit.measure(st.label, UiGrid.TEXT_LABEL, true) + 20f)
    val rect = RectF(left, top, left + w, top + height)
    kit.rounded(c, rect, st.softBg, UiGrid.PILL_RADIUS)
    kit.centerText(c, st.label, rect, UiGrid.TEXT_LABEL, st.accent, true)
    return rect
}

/** Permukaan kartu pesanan standar dengan strip aksen warna status & sudut 12dp. */
internal fun drawOrderCardSurface(
    c: Canvas,
    kit: DrawKit,
    rect: RectF,
    status: String,
) {
    val st = unifiedStatusStyle(kit, status)
    kit.rounded(c, rect, kit.card, UiGrid.CARD_RADIUS, kit.border)
    kit.rounded(c, RectF(rect.left, rect.top + 10f, rect.left + 4f, rect.bottom - 10f), st.accent, 2f)
}

/** Header halaman seragam tinggi 60dp dengan padding 16dp dan target tombol kembali >= 48dp. */
internal fun JajaninView.drawUnifiedHeader(
    c: Canvas,
    title: String,
    subtitle: String? = null,
    showBack: Boolean = false,
) {
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, UiGrid.HEADER_H, kit.bg)
    val titleX = if (showBack) {
        val backRect = RectF(4f, 6f, 52f, 54f)
        drawIcon(c, "chevronLeft", backRect.centerX(), backRect.centerY(), 20f, kit.ink)
        press(c, "headerBack", backRect, 10f)
        bounds["headerBack"] = backRect
        56f
    } else {
        UiGrid.PAD
    }
    if (!subtitle.isNullOrBlank()) {
        kit.textEllipsized(c, title, titleX, 27f, 240f, UiGrid.TEXT_TITLE, kit.ink, true)
        kit.textEllipsized(c, subtitle, titleX, 46f, 240f, UiGrid.TEXT_LABEL, kit.muted)
    } else {
        kit.textEllipsized(c, title, titleX, 37f, UiGrid.RIGHT - titleX, UiGrid.TEXT_TITLE, kit.ink, true)
    }
    kit.line(c, UiGrid.PAD, UiGrid.HEADER_H, UiGrid.RIGHT, UiGrid.HEADER_H, kit.divider)
    c.restore()
}

/** Tombol utama solid biru (>= 48dp touch height, 14sp bold). */
internal fun JajaninView.drawPrimaryButton(
    c: Canvas,
    rect: RectF,
    label: String,
    hitKey: String? = null,
    enabled: Boolean = true,
) {
    kit.rounded(c, rect, if (enabled) kit.blue else kit.muted, UiGrid.BTN_RADIUS)
    kit.centerText(c, label, rect, UiGrid.TEXT_BODY, Color.WHITE, true)
    if (hitKey != null && enabled) {
        press(c, hitKey, rect, UiGrid.BTN_RADIUS)
    }
}

/** Tombol sekunder netral/tint (>= 48dp touch height, 14sp bold). */
internal fun JajaninView.drawSecondaryButton(
    c: Canvas,
    rect: RectF,
    label: String,
    hitKey: String? = null,
    accent: Boolean = false,
) {
    kit.rounded(
        c,
        rect,
        if (accent) kit.tint else kit.card,
        UiGrid.BTN_RADIUS,
        if (accent) kit.blue else kit.border,
    )
    kit.centerText(c, label, rect, UiGrid.TEXT_BODY, if (accent) kit.blue else kit.ink, true)
    if (hitKey != null) {
        press(c, hitKey, rect, UiGrid.BTN_RADIUS)
    }
}

/** Tombol bahaya / batalkan dengan garis tepi merah. */
internal fun JajaninView.drawDangerButton(
    c: Canvas,
    rect: RectF,
    label: String,
    hitKey: String? = null,
) {
    kit.rounded(c, rect, kit.dangerBorder, UiGrid.BTN_RADIUS, kit.danger)
    kit.centerText(c, label, rect, UiGrid.TEXT_BODY, kit.danger, true)
    if (hitKey != null) {
        press(c, hitKey, rect, UiGrid.BTN_RADIUS)
    }
}

/** Kartu pesan merah berpadding penuh agar pesan pembatalan panjang membungkus rapi tanpa meluber. */
internal fun drawRedCalloutCard(
    c: Canvas,
    kit: DrawKit,
    left: Float,
    top: Float,
    right: Float,
    title: String,
    message: String,
    lineStep: Float = 18f,
): Float {
    val innerPad = 14f
    val maxTextW = (right - left - innerPad * 2f).coerceAtLeast(160f)
    val lines = if (message.isBlank()) emptyList() else kit.wrap(message, maxTextW, UiGrid.TEXT_BODY, maxLines = 4, bold = false)
    val bodyH = lines.size * lineStep
    val totalH = innerPad + 16f + (if (lines.isNotEmpty()) 6f + bodyH else 0f) + innerPad
    val cardRect = RectF(left, top, right, top + totalH)
    kit.rounded(c, cardRect, kit.dangerBorder, UiGrid.CARD_RADIUS, kit.danger)
    kit.text(c, title, left + innerPad, top + innerPad + 12f, UiGrid.TEXT_LABEL, kit.danger, true)
    var cy = top + innerPad + 34f
    lines.forEach { line ->
        kit.text(c, line, left + innerPad, cy, UiGrid.TEXT_BODY, kit.ink, false)
        cy += lineStep
    }
    return cardRect.bottom
}
