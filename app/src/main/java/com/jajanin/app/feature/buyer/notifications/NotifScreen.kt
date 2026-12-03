package com.jajanin.app.feature.buyer.notifications

import android.graphics.Canvas
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.unifiedStatusStyle
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.core.util.statusLabelShort
import com.jajanin.app.core.util.statusSortOrder
import com.jajanin.app.feature.seller.dashboard.drawAdminNav
import com.jajanin.app.feature.seller.notifications.drawSellerNotif

/**
 * Halaman Notifikasi: tujuan nyata lonceng (bukan popup). Isi tergantung role:
 * - Penjual: order yang perlu tindakan + undangan/info + peringatan.
 * - Pembeli: undangan jadi penjual + peringatan + pengumuman.
 * Baris belum dibaca disiram tint; ketuk untuk aksi/detail. Riwayat diambil
 * dari mekanisme backend yang sudah ada (tanpa notifikasi palsu).
 */
internal fun JajaninView.drawNotif(c: Canvas, w: Float, h: Float) {
    if (myRole == "seller") {
        drawSellerNotif(c, w, h)
        return
    }
    c.drawColor(kit.bg)
    header(c, "Notifikasi")
    val off = -scroll
    var y = 92f + off
    val seller = myRole == "seller"

    if (seller) {
        val actionable = adminOrders.filter { order ->
            val s = order.status.lowercase()
            s == STATUS_PENDING || s == STATUS_CONFIRMED ||
                (!isTerminalStatus(order.status) && order.paymentStatus == "waiting_verification")
        }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.createdAt }))
        kit.text(c, "PERLU TINDAKAN · ${actionable.size}".uppercase(), 20f, y + 14f, 11f, if (actionable.isEmpty()) kit.muted else kit.danger, true)
        y += 28f
        if (actionable.isEmpty()) {
            kit.text(c, "Semua beres.", 20f, y + 22f, 13f, kit.muted)
            y += 44f
        }
        actionable.take(6).forEach { order ->
            val rowH = 62f
            if (y + rowH >= 78f && y <= h - 82f) {
                kit.card(c, RectF(20f, y, 370f, y + rowH), 12f)
                kit.text(c, "${order.buyerName.take(18)} · ${order.timeLabel}", 34f, y + 25f, 13f, kit.ink, true)
                kit.text(c, "${order.pickupCode} · ${formatRupiah(order.totalIdr)} · ${statusLabelShort(order.status)}", 34f, y + 47f, 11f, kit.blue, true)
                bounds["notifOrder:${order.id}"] = RectF(20f, y, 370f, y + rowH)
            }
            y += rowH + 10f
        }
    }

    if (myRole != "developer" && !seller && myOrders.isNotEmpty()) {
        kit.text(c, "STATUS PESANAN (${myOrders.size})", 20f, y + 14f, 11f, kit.muted, true)
        y += 28f
        myOrders.take(10).forEach { order ->
            val rowH = 72f
            if (y + rowH >= UiGrid.HEADER_H && y <= h - UiGrid.NAV_CLEAR) {
                val st = order.status.lowercase()
                val stStyle = unifiedStatusStyle(kit, st)
                val isCancelled = st == "cancelled"
                val isReady = st == "ready"
                val cardRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH)
                if (!isTerminalStatus(order.status)) {
                    kit.rounded(c, cardRect, kit.tint, UiGrid.CARD_RADIUS, stStyle.accent)
                } else {
                    kit.card(c, cardRect, UiGrid.CARD_RADIUS)
                }
                val title = "Pesanan #${order.pickupCode} · ${stStyle.label}"
                val titleColor = if (isTerminalStatus(order.status) && st != "completed" && !isCancelled) kit.ink else stStyle.accent
                kit.textEllipsized(c, title, 30f, y + 26f, 260f, UiGrid.TEXT_BODY, titleColor, true)
                kit.textRight(c, order.timeLabel, 360f, y + 26f, 64f, UiGrid.TEXT_LABEL, kit.muted)
                val subtitle = when {
                    isCancelled && order.cancelReason.isNotBlank() ->
                        "Alasan: ${order.cancelReason} · Kuota dikembalikan"
                    isCancelled ->
                        "Pesanan dibatalkan · Kuota harian dikembalikan"
                    isReady ->
                        "${order.sellerStoreName.ifBlank { "Warung Jajanin" }} · Siap diambil · ${formatRupiah(order.totalIdr)}"
                    else ->
                        "${order.itemsSummary.ifBlank { "Pesanan Kantin" }} · ${formatRupiah(order.totalIdr)}"
                }
                kit.textEllipsized(
                    c,
                    subtitle,
                    30f,
                    y + 50f,
                    330f,
                    UiGrid.TEXT_LABEL,
                    if (isCancelled) kit.danger else kit.muted,
                    isCancelled,
                )
                bounds["buyerOrder:${order.id}"] = cardRect
            }
            y += rowH + 10f
        }
    }

    kit.text(c, "LAINNYA", UiGrid.PAD, y + 14f, UiGrid.TEXT_LABEL, kit.muted, true)
    y += 28f
    val warnRows = myWarnings.sortedByDescending { it.createdAt }.take(20)
    if (warnRows.isEmpty() && myAnnouncements.isEmpty()) {
        kit.centerText(c, "Belum ada notifikasi.", RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 60f), UiGrid.TEXT_BODY, kit.muted)
        y += 60f
    }
    warnRows.forEach { warn ->
        val rowH = 66f
        if (y + rowH >= UiGrid.HEADER_H && y <= h - UiGrid.NAV_CLEAR) {
            if (!warn.isRead) kit.rounded(c, RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH), kit.tint, UiGrid.CARD_RADIUS)
            else kit.card(c, RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH), UiGrid.CARD_RADIUS)
            val dot = if (warn.isRead) kit.muted else kit.danger
            kit.rounded(c, RectF(30f, y + 20f, 37f, y + 27f), dot, 3.5f)
            kit.textEllipsized(c, warn.title, 46f, y + 27f, 312f, UiGrid.TEXT_BODY, kit.ink, true)
            kit.textEllipsized(c, "${warn.message} · ${warn.createdAt.take(10)}", 46f, y + 49f, 312f, UiGrid.TEXT_LABEL, kit.muted)
            bounds["notifWarn:${warn.id}"] = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH)
        }
        y += rowH + 10f
    }
    myAnnouncements.take(10).forEach { ann ->
        val rowH = 66f
        if (y + rowH >= UiGrid.HEADER_H && y <= h - UiGrid.NAV_CLEAR) {
            kit.card(c, RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH), UiGrid.CARD_RADIUS)
            kit.textEllipsized(c, ann.title, 30f, y + 27f, 328f, UiGrid.TEXT_BODY, kit.ink, true)
            kit.textEllipsized(c, "${ann.message} · ${ann.createdAt.take(10)}", 30f, y + 49f, 328f, UiGrid.TEXT_LABEL, kit.muted)
            bounds["notifAnn:${ann.id}"] = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + rowH)
        }
        y += rowH + 10f
    }

    contentHeight = y - off + UiGrid.NAV_CLEAR
    if (seller) drawAdminNav(c, w, h, "Notifikasi")
    else if (myRole != "developer") drawBottomNav(c, w, h, "")
    // Developer: tanpa nav bawah (navigasinya tab atas); kembali via toolbar.
}
