package com.jajanin.app.feature.seller

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.UiTokens
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.drawUnifiedHeader
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible

internal object SellerTokens {
    const val PAD = UiTokens.SCREEN_MARGIN
    const val RIGHT = UiTokens.CONTENT_RIGHT
    const val WIDTH = UiTokens.CONTENT_WIDTH

    const val CONTENT_TOP = UiTokens.HEADER_H + 16f
    const val SECTION_GAP = UiTokens.SECTION_GAP
    const val ROW_GAP = UiTokens.CARD_GAP

    const val FIELD_H = UiTokens.BUTTON_H
    const val CONTROL_H = 42f
    const val TOUCH_MIN = UiTokens.TOUCH_MIN

    // Token sudut & tipografi seragam sesuai Design System terpusat
    const val RADIUS_SURFACE = UiTokens.RADIUS_CARD
    const val RADIUS_CONTROL = UiTokens.RADIUS_BUTTON
    const val RADIUS_PILL = UiTokens.RADIUS_CHIP

    const val T_EYEBROW = UiTokens.TEXT_CAPTION
    const val T_LABEL = UiTokens.TEXT_CAPTION
    const val T_BODY = UiTokens.TEXT_BODY
    const val T_TITLE = UiTokens.TEXT_CARD_TITLE
    const val T_METRIC = UiTokens.TEXT_TITLE
}

internal fun JajaninView.sellerSection(
    c: Canvas,
    title: String,
    baseline: Float,
    trailing: String? = null,
    trailingColor: Int = kit.muted,
    trailingArrow: Boolean = false,
) {
    kit.text(c, title, SellerTokens.PAD, baseline, UiTokens.TEXT_SECTION, kit.ink, true)
    if (!trailing.isNullOrBlank()) {
        if (trailingArrow) {
            drawTrailingActionWithArrow(c, trailing, SellerTokens.RIGHT, baseline, UiTokens.TEXT_CAPTION, trailingColor)
        } else {
            kit.text(
                c,
                trailing,
                SellerTokens.RIGHT - kit.measure(trailing, UiTokens.TEXT_CAPTION, true),
                baseline,
                UiTokens.TEXT_CAPTION,
                trailingColor,
                true,
            )
        }
    }
}

/** Permukaan kartu modern seragam (`18f` radius, bayangan lembut + garis tepi). */
internal fun JajaninView.sellerSurface(c: Canvas, r: RectF, radius: Float = SellerTokens.RADIUS_SURFACE) {
    if (r.bottom < UiTokens.HEADER_H || r.top > 2000f) return
    kit.card(c, r, radius)
}

internal fun JajaninView.sellerDivider(c: Canvas, y: Float, left: Float = 20f, right: Float = 370f) {
    kit.line(c, left, y, right, y, kit.divider)
}

internal fun JajaninView.sellerDot(c: Canvas, cx: Float, cy: Float, color: Int, radius: Float = 3.5f) {
    kit.rounded(c, RectF(cx - radius, cy - radius, cx + radius, cy + radius), color, radius)
}

internal fun JajaninView.sellerPill(
    c: Canvas,
    label: String,
    right: Float,
    centerY: Float,
    background: Int,
    foreground: Int,
    height: Float = UiTokens.BADGE_H,
    size: Float = UiTokens.TEXT_BADGE,
): RectF {
    val safeSize = maxOf(size, UiTokens.TEXT_BADGE)
    val safeHeight = maxOf(height, 24f)
    val width = maxOf(42f, kit.measure(label, safeSize, true) + 20f)
    val r = RectF(right - width, centerY - safeHeight / 2f, right, centerY + safeHeight / 2f)
    kit.pill(c, label, r, background, foreground, textSize = safeSize, bold = true)
    return r
}

internal fun JajaninView.sellerChevron(c: Canvas, x: Float, centerY: Float, color: Int = kit.muted) {
    drawIcon(c, "chevronRight", x, centerY, 14f, color)
}

internal fun JajaninView.sellerHeader(c: Canvas, title: String) {
    drawUnifiedHeader(c, title)
}

internal data class SellerSettingRow(
    val title: String,
    val key: String,
    val subtitle: String? = null,
    val value: String? = null,
    val valueColor: Int? = null,
    val badge: String? = null,
    val badgeColor: Int? = null,
    val chevron: Boolean = true,
    val titleColor: Int? = null,
)

internal fun JajaninView.sellerSettingsGroup(
    c: Canvas,
    top: Float,
    rows: List<SellerSettingRow>,
    visible: (Float, Float) -> Boolean,
    bottomLimit: Float = Float.MAX_VALUE,
): Float {
    if (rows.isEmpty()) return top
    val rowH = 56f
    val bottom = top + rows.size * rowH
    if (visible(top, bottom)) sellerSurface(c, RectF(SellerTokens.PAD, top, SellerTokens.RIGHT, bottom))
    rows.forEachIndexed { index, row ->
        val rowTop = top + index * rowH
        val rowRect = RectF(SellerTokens.PAD, rowTop, SellerTokens.RIGHT, rowTop + rowH)
        if (visible(rowTop, rowTop + rowH)) {
            kit.textEllipsized(
                c, row.title, 34f, rowTop + 24f, 206f,
                SellerTokens.T_BODY + .5f, row.titleColor ?: kit.ink, true,
            )
            if (!row.subtitle.isNullOrBlank()) {
                kit.textEllipsized(
                    c, row.subtitle, 34f, rowTop + 42f, 224f,
                    11f, kit.muted,
                )
            }
            val centerY = rowTop + rowH / 2f
            val rightEdge = if (row.chevron) 340f else 356f
            if (!row.badge.isNullOrBlank()) {
                sellerPill(
                    c, row.badge, rightEdge, centerY,
                    row.badgeColor?.let { withSoft(it) } ?: kit.tint,
                    row.badgeColor ?: kit.blue,
                    height = 20f, size = 9.5f,
                )
            } else if (!row.value.isNullOrBlank()) {
                kit.textRight(
                    c, row.value, rightEdge, centerY + 4f, 128f,
                    11.5f, row.valueColor ?: kit.muted, true,
                )
            }
            if (row.chevron) sellerChevron(c, 352f, centerY)
            press(c, row.key, RectF(rowRect.left + 2f, rowRect.top + 2f, rowRect.right - 2f, rowRect.bottom - 2f), SellerTokens.RADIUS_SURFACE)
            if (index < rows.size - 1) sellerDivider(c, rowTop + rowH, 34f, 356f)
        }
        bounds.putVisible(row.key, rowRect, topLimit = 60f, bottomLimit = bottomLimit)
    }
    return bottom
}

internal fun JajaninView.withSoft(color: Int): Int = when (color) {
    kit.success -> kit.successSoft
    kit.danger -> kit.dangerBorder
    kit.star -> kit.warnBox
    else -> kit.tint
}

internal fun JajaninView.sellerFormField(
    c: Canvas,
    label: String,
    value: String,
    placeholder: String,
    key: String,
    top: Float,
    x: Float = SellerTokens.PAD,
    width: Float = SellerTokens.WIDTH,
    height: Float = SellerTokens.FIELD_H,
): Float {
    kit.text(c, label, x, top + 10f, SellerTokens.T_LABEL, kit.muted, true)
    val field = RectF(x, top + 16f, x + width, top + 16f + height)
    val filled = value.isNotBlank()
    kit.rounded(
        c,
        field,
        kit.card,
        SellerTokens.RADIUS_CONTROL,
        if (pressedKey == key) kit.blue else kit.border,
    )
    kit.textEllipsized(
        c,
        if (filled) value else placeholder,
        x + 14f,
        field.centerY() + 4.5f,
        width - 28f,
        13.5f,
        if (filled) kit.ink else kit.muted,
        filled,
    )
    press(c, key, field, SellerTokens.RADIUS_CONTROL)
    bounds[key] = RectF(field)
    return top + 16f + height + 12f
}

internal fun JajaninView.sellerSwitch(c: Canvas, on: Boolean, right: Float, centerY: Float) {
    val track = RectF(right - 42f, centerY - 12f, right, centerY + 12f)
    kit.rounded(c, track, if (on) kit.blue else kit.border, 12f)
    val knobCx = if (on) track.right - 12f else track.left + 12f
    kit.rounded(
        c,
        RectF(knobCx - 8.5f, centerY - 8.5f, knobCx + 8.5f, centerY + 8.5f),
        Color.WHITE,
        8.5f,
    )
}
