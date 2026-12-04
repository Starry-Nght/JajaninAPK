package com.jajanin.app.core.ui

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
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow

internal fun paymentLabel(status: String): Pair<String, Int> = when (status.lowercase()) {
    "paid" -> "Lunas" to Color.rgb(31, 158, 95)
    "waiting_verification" -> "Verifikasi bukti" to Color.rgb(194, 102, 0)
    "rejected" -> "Bukti ditolak" to Color.rgb(206, 60, 60)
    else -> "Belum bayar" to Color.rgb(98, 107, 126)
}

internal fun statusLabel(status: String): Pair<String, Int> = when (status.lowercase()) {
    STATUS_PENDING -> "Menunggu" to Color.rgb(194, 102, 0)
    STATUS_CONFIRMED -> "Dikonfirmasi" to Color.rgb(0, 99, 214)
    STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> "Disiapkan" to Color.rgb(0, 99, 214)
    STATUS_READY -> "Siap diambil" to Color.rgb(31, 158, 95)
    STATUS_COMPLETED -> "Selesai" to Color.rgb(31, 158, 95)
    STATUS_CANCELLED -> "Dibatalkan" to Color.rgb(206, 60, 60)
    else -> status to Color.rgb(98, 107, 126)
}

internal fun statusBadgeVisual(kit: DrawKit, status: String): Triple<String, Int, Int> = when (status.lowercase()) {
    STATUS_PENDING -> Triple("Menunggu", kit.warning, kit.warnBox)
    STATUS_CONFIRMED -> Triple("Dikonfirmasi", kit.blue, kit.tint)
    STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> Triple("Disiapkan", kit.blue, kit.tint)
    STATUS_READY -> Triple("Siap diambil", kit.success, kit.successSoft)
    STATUS_COMPLETED -> Triple("Selesai", kit.success, kit.successSoft)
    STATUS_CANCELLED -> Triple("Dibatalkan", kit.danger, kit.dangerSoft)
    else -> Triple(status, kit.muted, kit.surfaceSoft)
}

internal fun statusNextAction(status: String): Pair<String, String>? = when (status.lowercase()) {
    STATUS_PENDING -> "Konfirmasi" to STATUS_CONFIRMED
    STATUS_CONFIRMED -> "Mulai siapkan" to STATUS_PREPARING
    STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> "Tandai siap diambil" to STATUS_READY
    STATUS_READY -> "Selesaikan pesanan" to STATUS_COMPLETED
    else -> null
}

internal fun isTerminalStatus(status: String): Boolean {
    val s = status.lowercase()
    return s == STATUS_COMPLETED || s == STATUS_CANCELLED
}

/**
 * Badge status terpadu di semua layar: kapsul penuh (fully rounded), warna
 * status konsisten (Menunggu=oranye, Dikonfirmasi/Disiapkan=biru, Siap/Selesai=hijau,
 * Dibatalkan=merah), teks minimal 11.5f agar nyaman dibaca di Light & Dark mode.
 */
internal fun drawStatusBadge(
    c: Canvas,
    kit: DrawKit,
    status: String,
    anchorX: Float,
    top: Float,
    alignRight: Boolean = false,
    height: Float = UiTokens.BADGE_H,
    textSize: Float = 11.5f,
): RectF {
    val (label, fg, bg) = statusBadgeVisual(kit, status)
    val w = (kit.measure(label, textSize, true) + 22f).coerceAtLeast(64f)
    val left = if (alignRight) anchorX - w else anchorX
    val rect = RectF(left, top, left + w, top + height)
    kit.pill(c, label, rect, bg, fg, textSize = textSize, bold = true)
    return rect
}

internal fun statusPill(c: Canvas, kit: DrawKit, label: String, color: Int, left: Float, top: Float) {
    val textSize = 11.5f
    val h = UiTokens.BADGE_H
    val w = kit.measure(label, textSize, true) + 22f
    val r = RectF(left, top, left + w, top + h)
    val (fg, bg) = when (color) {
        Color.rgb(31, 158, 95), kit.success -> kit.success to kit.successSoft
        Color.rgb(206, 60, 60), kit.danger -> kit.danger to kit.dangerSoft
        Color.rgb(183, 116, 0), Color.rgb(194, 102, 0), kit.warning -> kit.warning to kit.warnBox
        Color.rgb(0, 99, 214), kit.blue -> kit.blue to kit.tint
        else -> kit.muted to kit.surfaceSoft
    }
    kit.pill(c, label, r, bg, fg, textSize = textSize, bold = true)
}

/**
 * Header layar seragam (`64f` tinggi): latar bersih + garis pemisah tipis,
 * judul 22f, dan tombol kembali `14f` radius dengan target sentuh 48dp.
 */
internal fun JajaninView.drawUnifiedHeader(
    c: Canvas,
    title: String,
    showBack: Boolean = true,
) {
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, UiTokens.HEADER_H, kit.bgTrans)
    kit.line(c, UiTokens.SCREEN_MARGIN, UiTokens.HEADER_H, UiTokens.CONTENT_RIGHT, UiTokens.HEADER_H, kit.divider)
    if (showBack) {
        val backBtn = RectF(UiTokens.SCREEN_MARGIN, 12f, UiTokens.SCREEN_MARGIN + 40f, 52f)
        kit.rounded(c, backBtn, kit.card, UiTokens.RADIUS_BUTTON, kit.border)
        drawIcon(c, "chevronLeft", backBtn.centerX(), backBtn.centerY(), 18f, kit.ink)
        press(c, "headerBack", backBtn, UiTokens.RADIUS_BUTTON)
        kit.textEllipsized(
            c,
            title,
            backBtn.right + 12f,
            40f,
            UiTokens.CONTENT_RIGHT - (backBtn.right + 12f),
            UiTokens.TEXT_TITLE,
            kit.ink,
            true,
        )
    } else {
        kit.textEllipsized(
            c,
            title,
            UiTokens.SCREEN_MARGIN,
            40f,
            UiTokens.CONTENT_WIDTH,
            UiTokens.TEXT_TITLE,
            kit.ink,
            true,
        )
    }
    c.restore()
    if (showBack) {
        bounds["headerBack"] = RectF(12f, 8f, 68f, 60f)
    }
}

/** Judul section 16f dengan aksi teks opsional rata kanan. */
internal fun JajaninView.drawSectionHeader(
    c: Canvas,
    title: String,
    top: Float,
    trailing: String? = null,
    trailingKey: String? = null,
    trailingColor: Int = kit.blue,
    withArrow: Boolean = false,
    visible: Boolean = true,
    topLimit: Float = UiTokens.HEADER_H,
    bottomLimit: Float = Float.MAX_VALUE,
): Float {
    val baseline = top + 17f
    if (visible) {
        val rightReserved = if (!trailing.isNullOrBlank()) {
            kit.measure(trailing, UiTokens.TEXT_CAPTION, true) + if (withArrow) 24f else 12f
        } else 0f
        kit.textEllipsized(
            c,
            title,
            UiTokens.SCREEN_MARGIN,
            baseline,
            (UiTokens.CONTENT_WIDTH - rightReserved).coerceAtLeast(120f),
            UiTokens.TEXT_SECTION,
            kit.ink,
            true,
        )
        if (!trailing.isNullOrBlank()) {
            if (withArrow) {
                drawTrailingActionWithArrow(
                    c,
                    trailing,
                    UiTokens.CONTENT_RIGHT,
                    baseline,
                    UiTokens.TEXT_CAPTION,
                    trailingColor,
                )
            } else {
                kit.textRight(
                    c,
                    trailing,
                    UiTokens.CONTENT_RIGHT,
                    baseline,
                    150f,
                    UiTokens.TEXT_CAPTION,
                    trailingColor,
                    trailingKey != null,
                )
            }
            if (trailingKey != null) {
                val hitW = (rightReserved + 12f).coerceAtLeast(64f)
                val hit = RectF(UiTokens.CONTENT_RIGHT - hitW, top - 6f, UiTokens.CONTENT_RIGHT + 4f, top + 28f)
                bounds.putVisible(trailingKey, hit, topLimit = topLimit, bottomLimit = bottomLimit)
            }
        }
    }
    return top + 28f
}

internal fun JajaninView.adminActionableCount(): Int = adminOrders.count { order ->
    val s = order.status.lowercase()
    s == STATUS_PENDING || s == STATUS_CONFIRMED
}

/** Highlight sentuhan untuk kontrol; dipakai lintas file layar. */
internal fun JajaninView.press(c: Canvas, key: String, r: RectF, radius: Float = 12f) {
    if (pressedKey == key) kit.rounded(c, r, kit.pressOverlay, radius)
}

/**
 * Append-only hit-test registry preserving draw order without overwriting
 * duplicate action keys (e.g. the same store or product shown in multiple
 * sections on Home/Explore/Payment). Scans back-to-front so topmost controls win.
 */
internal class HitBounds {
    private val entries = ArrayList<Pair<String, RectF>>(64)

    fun clear() {
        entries.clear()
    }

    operator fun set(key: String, rect: RectF) {
        entries.add(key to rect)
    }

    fun put(key: String, rect: RectF) {
        entries.add(key to rect)
    }

    /**
     * Two-pass accessible hit-testing:
     * 1) Exact visual hit (back-to-front so topmost overlays win and adjacent controls never collide).
     * 2) 48dp minimum touch target expansion (Android accessibility guideline) — when a user taps
     *    slightly outside a compact icon/chip (< 48dp), expands eligible bounds symmetrically around
     *    their center to at least [minTargetSize] and selects the nearest target center.
     */
    fun hitTest(x: Float, y: Float, minTargetSize: Float = ResponsiveLayout.MIN_TOUCH_TARGET_DP): String? {
        if (entries.isEmpty()) return null
        val boxes = entries.map { (k, r) -> ResponsiveLayout.HitBox(k, r.left, r.top, r.right, r.bottom) }
        return ResponsiveLayout.resolveAccessibleHit(x, y, boxes, minTargetSize)
    }
}

internal fun HitBounds.putVisible(
    key: String,
    r: RectF,
    topLimit: Float = 86f,
    bottomLimit: Float = Float.MAX_VALUE,
) {
    val top = r.top.coerceAtLeast(topLimit)
    val bottom = r.bottom.coerceAtMost(bottomLimit)
    if (bottom > top && r.right > r.left) put(key, RectF(r.left, top, r.right, bottom))
}

internal fun JajaninView.summaryRow(c: Canvas, a: String, b: String, y: Float, strong: Boolean = false) {
    val rightW = kit.measure(b, 13f, true)
    val labelMaxW = (368f - rightW - 34f).coerceAtLeast(100f)
    kit.textEllipsized(c, a, 24f, y, labelMaxW, 13f, if (strong) kit.ink else kit.muted, strong)
    kit.text(c, b, 368f - rightW, y, 13f, kit.ink, true)
}

internal fun JajaninView.drawQr(c: Canvas, r: RectF) {
    val n = 25
    val cell = r.width() / n
    for (row in 0 until n) for (col in 0 until n) {
        val finder = (col < 7 && row < 7) || (col > n - 8 && row < 7) || (col < 7 && row > n - 8)
        val insideFinder = finder && (col % (n - 1) < 7) && (row % (n - 1) < 7)
        val drawn = (insideFinder && (col % (n - 1) in 0..1 || col % (n - 1) == 5 || row % (n - 1) in 0..1 || row % (n - 1) == 5 || (col % (n - 1) in 2..4 && row % (n - 1) in 2..4))) ||
            (!finder && ((row * 17 + col * 13 + row * col) % 7 < 3))
        if (drawn) {
            kit.rect(c, r.left + col * cell, r.top + row * cell, r.left + (col + 1) * cell, r.top + (row + 1) * cell, kit.ink)
        }
    }
}

/**
 * Hitung mundur blackout dari jam server WIB: (label jam buka kembali "HH:mm", sisa menit).
 * Null bila tidak blackout atau jam server belum sinkron.
 */
internal fun JajaninView.blackoutReopen(): Pair<String, Int>? {
    if (!orderingBlocked) return null
    val now = serverNowMillis()
    if (now == 0L) return null
    val tz = java.util.TimeZone.getTimeZone("Asia/Jakarta")
    val cal = java.util.Calendar.getInstance(tz).apply { timeInMillis = now }
    val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
    val minute = cal.get(java.util.Calendar.MINUTE)
    val (endHour, endMinute) = when {
        hour == 9 -> 10 to 0
        hour == 12 && minute < 30 -> 12 to 30
        else -> return null
    }
    val end = java.util.Calendar.getInstance(tz).apply {
        timeInMillis = now
        set(java.util.Calendar.HOUR_OF_DAY, endHour)
        set(java.util.Calendar.MINUTE, endMinute)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val mins = ((end - now).coerceAtLeast(0) / 60000).toInt()
    return "%02d:%02d".format(endHour, endMinute) to mins
}

/**
 * Hitung mundur blackout dari jam server WIB: "Buka kembali pukul 12:30 WIB
 * · 12 mnt lagi". Null bila tidak blackout atau jam server belum sinkron.
 */
internal fun JajaninView.blackoutReopenLabel(): String? {
    val (endTime, mins) = blackoutReopen() ?: return null
    return "Buka kembali pukul %s WIB · %d mnt lagi".format(endTime, mins)
}
