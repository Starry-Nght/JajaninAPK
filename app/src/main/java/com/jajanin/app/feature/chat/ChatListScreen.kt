package com.jajanin.app.feature.chat

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.drawUnifiedStatusBadgeAt
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.data.model.ConversationSummary
import com.jajanin.app.data.model.formatChatPreviewBody
import com.jajanin.app.data.repository.SupabaseRepository
import com.jajanin.app.feature.seller.dashboard.drawAdminNav

private const val HEADER_H = UiGrid.HEADER_H
private const val NAV_HEIGHT = UiGrid.NAV_CLEAR

internal fun JajaninView.drawChatList(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val viewerIsSeller = myRole == "seller"
    val myUid = SupabaseRepository.currentUid().orEmpty()
    val off = -scroll
    val bottomClip = h - NAV_HEIGHT
    fun visible(top: Float, bottom: Float): Boolean = bottom >= HEADER_H && top <= bottomClip

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + 12f + off

    // 1. Filter Chips ("Semua", "Belum Dibaca", "Pesanan")
    val unifiedConversations = chatConversations.distinctBy { it.id }
    val filters = listOf("Semua", "Belum Dibaca", "Pesanan")
    val activeFilter = if (chatListFilter in filters) chatListFilter else "Semua"

    var chipX = UiGrid.PAD
    filters.forEach { filter ->
        val count = when (filter) {
            "Belum Dibaca" -> unifiedConversations.count { it.unreadCount > 0 }
            "Pesanan" -> unifiedConversations.count { it.orderContext != null }
            else -> unifiedConversations.size
        }
        val label = if (count > 0) "$filter ($count)" else filter
        val chipW = kit.measure(label, UiGrid.TEXT_LABEL, true) + 20f
        if (chipX > UiGrid.PAD && chipX + chipW > UiGrid.RIGHT) {
            chipX = UiGrid.PAD
            y += 38f
        }
        val chipRect = RectF(chipX, y, chipX + chipW, y + 32f)
        val isSel = activeFilter == filter
        if (visible(chipRect.top, chipRect.bottom)) {
            kit.rounded(
                c,
                chipRect,
                if (isSel) kit.blue else kit.card,
                UiGrid.PILL_RADIUS,
                if (isSel) null else kit.border,
            )
            kit.centerText(c, label, chipRect, UiGrid.TEXT_LABEL, if (isSel) Color.WHITE else kit.muted, true)
            bounds.putVisible(
                "chatFilter:$filter",
                RectF(chipRect.left, chipRect.top - 8f, chipRect.right, chipRect.bottom + 8f),
                HEADER_H,
                bottomClip,
            )
            press(c, "chatFilter:$filter", chipRect, UiGrid.PILL_RADIUS)
        }
        chipX += chipW + 8f
    }
    y += 42f

    val filtered = unifiedConversations.filter { convo ->
        when (activeFilter) {
            "Belum Dibaca" -> convo.unreadCount > 0
            "Pesanan" -> convo.orderContext != null
            else -> true
        }
    }

    when {
        chatListLoading && chatConversations.isEmpty() -> {
            kit.centerText(c, "Memuat daftar percakapan...", RectF(24f, 240f, 366f, 290f), UiGrid.TEXT_BODY, kit.muted)
            contentHeight = 0f
        }
        chatListError != null && chatConversations.isEmpty() -> {
            kit.centerText(c, "Gagal memuat percakapan", RectF(24f, 224f, 366f, 258f), UiGrid.TEXT_SUBTITLE, kit.danger, true)
            kit.centerText(c, (chatListError ?: "").take(64), RectF(24f, 256f, 366f, 286f), UiGrid.TEXT_LABEL, kit.muted)
            val retry = RectF(120f, 300f, 270f, 348f)
            kit.rounded(c, retry, kit.blue, UiGrid.BTN_RADIUS)
            kit.centerText(c, "Coba Lagi", retry, UiGrid.TEXT_BODY, Color.WHITE, true)
            bounds.putVisible("chatRetry", retry, HEADER_H, bottomClip)
            press(c, "chatRetry", retry, UiGrid.BTN_RADIUS)
            contentHeight = 0f
        }
        filtered.isEmpty() -> {
            val emptyCard = RectF(UiGrid.PAD, y + 24f, UiGrid.RIGHT, y + 174f)
            if (visible(emptyCard.top, emptyCard.bottom)) {
                kit.rounded(c, emptyCard, kit.card, UiGrid.CARD_RADIUS, kit.border)
                val iconCircle = RectF(173f, emptyCard.top + 20f, 217f, emptyCard.top + 64f)
                kit.rounded(c, iconCircle, kit.tint, 22f)
                drawIcon(c, "chat", iconCircle.centerX(), iconCircle.centerY(), 20f, kit.blue)
                val emptyTitle = if (activeFilter == "Semua") {
                    "Belum ada percakapan"
                } else {
                    "Tidak ada chat di kategori '$activeFilter'"
                }
                kit.centerText(c, emptyTitle, RectF(32f, emptyCard.top + 74f, 358f, emptyCard.top + 98f), UiGrid.TEXT_BODY, kit.ink, true)
                val emptyHint = if (viewerIsSeller) {
                    "Pertanyaan produk & chat pesanan dari pembeli akan muncul di sini."
                } else {
                    "Ketuk 'Tanya Penjual' di detail produk atau 'Chat Penjual' di pesananmu."
                }
                val hintLines = kit.wrap(emptyHint, 310f, UiGrid.TEXT_LABEL, maxLines = 2)
                hintLines.forEachIndexed { idx, line ->
                    kit.centerText(
                        c,
                        line,
                        RectF(32f, emptyCard.top + 102f + idx * 18f, 358f, emptyCard.top + 122f + idx * 18f),
                        UiGrid.TEXT_LABEL,
                        kit.muted,
                    )
                }
            }
            contentHeight = 0f
        }
        else -> {
            filtered.forEach { convo ->
                y = drawConversationItem(c, convo, y, viewerIsSeller, myUid, ::visible, bottomClip)
                y += 10f
            }

            if (chatHasMore && activeFilter == "Semua") {
                val moreBtn = RectF(95f, y + 4f, 295f, y + 48f)
                if (visible(moreBtn.top, moreBtn.bottom)) {
                    kit.rounded(c, moreBtn, kit.card, UiGrid.BTN_RADIUS, kit.border)
                    val moreText = if (chatLoadingMore) "Memuat..." else "Muat percakapan lama"
                    kit.centerText(c, moreText, moreBtn, UiGrid.TEXT_LABEL, kit.blue, true)
                    if (!chatLoadingMore) {
                        bounds.putVisible("chatLoadMore", moreBtn, HEADER_H, bottomClip)
                        press(c, "chatLoadMore", moreBtn, UiGrid.BTN_RADIUS)
                    }
                }
                y += 56f
            }
            contentHeight = (y - off) + NAV_HEIGHT
        }
    }

    c.restoreToCount(bodySave)

    // Header Tetap
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)
    val headerTitle = if (viewerIsSeller) "Chat Pembeli" else "Chat Penjual"
    kit.text(c, headerTitle, UiGrid.PAD, 38f, UiGrid.TEXT_TITLE, kit.ink, true)

    if (unreadChatTotal > 0) {
        val badgeText = "$unreadChatTotal baru"
        val bw = kit.measure(badgeText, UiGrid.TEXT_LABEL, true) + 18f
        val titleW = kit.measure(headerTitle, UiGrid.TEXT_TITLE, true)
        val pill = RectF(UiGrid.PAD + titleW + 10f, 19f, UiGrid.PAD + titleW + 10f + bw, 43f)
        kit.rounded(c, pill, kit.tint, UiGrid.PILL_RADIUS)
        kit.centerText(c, badgeText, pill, UiGrid.TEXT_LABEL, kit.blue, true)
    }

    val refreshRect = RectF(326f, 6f, UiGrid.RIGHT, 54f)
    drawIcon(c, "refresh", refreshRect.centerX(), refreshRect.centerY(), 18f, kit.ink)
    bounds["chatRefresh"] = refreshRect
    press(c, "chatRefresh", refreshRect, 8f)

    kit.line(c, UiGrid.PAD, HEADER_H, UiGrid.RIGHT, HEADER_H, kit.divider)
    c.restore()

    if (viewerIsSeller) {
        drawAdminNav(c, w, h, "Chat")
    } else {
        drawBottomNav(c, w, h, "Chat")
    }
}

private fun JajaninView.drawConversationItem(
    c: Canvas,
    convo: ConversationSummary,
    top: Float,
    viewerIsSeller: Boolean,
    myUid: String,
    visible: (Float, Float) -> Boolean,
    bottomClip: Float,
): Float {
    val cardH = 104f
    val card = RectF(UiGrid.PAD, top, UiGrid.RIGHT, top + cardH)
    val hasUnread = convo.unreadCount > 0
    val isOnline = convo.counterpartyId.isNotBlank() && convo.counterpartyId in onlineUserIds
    val isSellerInConvo = if (myUid.isNotBlank() && convo.sellerId.isNotBlank()) convo.sellerId == myUid else viewerIsSeller

    if (visible(card.top, card.bottom)) {
        kit.rounded(
            c,
            card,
            kit.card,
            UiGrid.CARD_RADIUS,
            if (hasUnread) kit.blue else kit.border,
        )
        if (hasUnread) {
            kit.rounded(c, RectF(card.left, top + 10f, card.left + 4f, top + cardH - 10f), kit.blue, 2f)
        }

        // Avatar + Indikator Online
        val av = RectF(30f, top + 16f, 74f, top + 60f)
        kit.rounded(c, av, kit.tint, 12f)
        val title = convo.displayTitle(isSellerInConvo)
        val initial = title.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "J"
        kit.centerText(c, initial, av, 16f, kit.blue, true)
        if (isOnline) {
            kit.rounded(
                c,
                RectF(av.right - 9f, av.bottom - 9f, av.right + 2f, av.bottom + 2f),
                kit.success,
                5.5f,
                kit.card,
            )
        }

        // Baris 1: Nama Pembeli (untuk penjual) / Nama Warung (untuk pembeli) + Waktu
        val timeText = convo.timeLabel
        val timeW = kit.measure(timeText, UiGrid.TEXT_LABEL, hasUnread)
        val titleMaxW = (360f - 84f - timeW - 8f).coerceAtLeast(110f)
        val peerStallId = if (!isSellerInConvo) convo.stallId.orEmpty() else ""
        val peerStoreVerified = peerStallId.isNotBlank() && storeDirectoryById[peerStallId]?.isVerified == true
        val peerIsDev = StoreVerifiedBadge.isDevIdentity(
            view = this,
            name = title,
            ownerId = convo.counterpartyId,
            stallId = peerStallId,
        )
        StoreVerifiedBadge.drawInlineWithStoreName(
            view = this,
            c = c,
            storeName = title,
            isVerified = peerStoreVerified || peerIsDev,
            x = 84f,
            baselineY = top + 28f,
            maxTotalWidth = titleMaxW,
            textSize = UiGrid.TEXT_BODY,
            textColor = kit.ink,
            bold = true,
            isDev = peerIsDev,
            ownerId = convo.counterpartyId,
            stallId = peerStallId,
        )
        kit.textRight(
            c,
            timeText,
            360f,
            top + 27f,
            timeW + 8f,
            UiGrid.TEXT_LABEL,
            if (hasUnread) kit.blue else kit.muted,
            hasUnread,
        )

        // Baris 2: Nomor Pesanan + Lencana Status Bahasa Indonesia berwarna konsisten
        val orderCtx = convo.orderContext
        val prodCtx = convo.productContext
        if (orderCtx != null) {
            val codeText = "#${orderCtx.pickupCode}"
            val codeW = kit.measure(codeText, UiGrid.TEXT_LABEL, true) + 14f
            val codeRect = RectF(84f, top + 38f, 84f + codeW, top + 60f)
            kit.rounded(c, codeRect, kit.tint, 6f)
            kit.centerText(c, codeText, codeRect, UiGrid.TEXT_LABEL, kit.blue, true)

            val stBadge = drawUnifiedStatusBadgeAt(
                c = c,
                kit = kit,
                status = orderCtx.status,
                left = codeRect.right + 6f,
                top = top + 38f,
                height = 22f,
            )
            val summaryText = orderCtx.itemsSummary.takeIf { it.isNotBlank() }.orEmpty()
            if (summaryText.isNotBlank() && 360f - stBadge.right > 56f) {
                kit.textEllipsized(
                    c,
                    summaryText,
                    stBadge.right + 6f,
                    top + 53f,
                    360f - stBadge.right - 6f,
                    UiGrid.TEXT_LABEL,
                    kit.muted,
                )
            }
        } else if (prodCtx != null) {
            val statusPrefix = when {
                prodCtx.deleted -> "Produk dihapus: "
                !prodCtx.available -> "Stok habis: "
                else -> "Tanya Produk: "
            }
            val priceSuffix = if (prodCtx.priceIdr > 0) " · ${formatRupiah(prodCtx.priceIdr)}" else ""
            val fg = if (prodCtx.deleted || !prodCtx.available) kit.danger else kit.blue
            val bg = if (prodCtx.deleted || !prodCtx.available) kit.dangerBorder else kit.tint
            val label = "$statusPrefix${prodCtx.name}$priceSuffix"
            val pillW = (kit.measure(label.take(34), UiGrid.TEXT_LABEL, true) + 14f).coerceAtMost(276f)
            val ctxRect = RectF(84f, top + 38f, 84f + pillW, top + 60f)
            kit.rounded(c, ctxRect, bg, 6f)
            kit.textEllipsized(c, label, ctxRect.left + 7f, ctxRect.top + 15f, pillW - 14f, UiGrid.TEXT_LABEL, fg, true)
        } else {
            kit.textEllipsized(c, convo.displaySubtitle(isSellerInConvo), 84f, top + 53f, 276f, UiGrid.TEXT_LABEL, kit.muted)
        }

        // Baris 3: Pratinjau pesan terakhir (sembunyikan pesan terima kasih lawas jika pesanan dibatalkan/belum dibayar)
        var rawPreview = formatChatPreviewBody(convo.lastMessageBody, convo.lastMessageType)
        if (orderCtx != null && rawPreview.contains("terima kasih atas pembelian", ignoreCase = true)) {
            val stLow = orderCtx.status.lowercase()
            val matchedAdmin = adminOrders.firstOrNull { it.id == orderCtx.id }
            val matchedBuyer = myOrders.firstOrNull { it.id == orderCtx.id }
            val paySt = (matchedAdmin?.paymentStatus ?: matchedBuyer?.paymentStatus).orEmpty().lowercase()
            val isUnpaidOrCancelled = stLow == "cancelled" || (paySt.isNotBlank() && paySt != "paid") || (paySt.isBlank() && stLow == "pending")
            if (isUnpaidOrCancelled) {
                rawPreview = "Ringkasan pesanan #${orderCtx.pickupCode}"
            }
        }
        val sentByMe = rawPreview.isNotEmpty() && convo.lastMessageSenderId == myUid
        var previewStartX = 84f
        if (sentByMe) {
            val iconKey = if (convo.lastMessageIsRead) "checkDouble" else "check"
            val iconClr = if (convo.lastMessageIsRead) kit.blue else kit.muted
            AppIcon.draw(c, iconKey, 90f, top + 82f, 14f, iconClr)
            previewStartX = 102f
        }
        val previewText = when {
            rawPreview.isEmpty() -> "Belum ada pesan · Ketuk untuk mulai chat"
            sentByMe -> "Anda: $rawPreview"
            else -> rawPreview
        }
        val previewMaxW = (if (hasUnread) 320f else 358f) - previewStartX
        kit.textEllipsized(
            c,
            previewText,
            previewStartX,
            top + 86f,
            previewMaxW,
            UiGrid.TEXT_LABEL,
            if (hasUnread) kit.ink else kit.muted,
            hasUnread,
        )

        if (hasUnread) {
            val badgeLabel = if (convo.unreadCount > 99) "99+" else convo.unreadCount.toString()
            val bw = (kit.measure(badgeLabel, UiGrid.TEXT_LABEL, true) + 12f).coerceAtLeast(22f)
            val badgeRect = RectF(360f - bw, top + 70f, 360f, top + 92f)
            kit.rounded(c, badgeRect, kit.blue, 11f)
            kit.centerText(c, badgeLabel, badgeRect, UiGrid.TEXT_LABEL, Color.WHITE, true)
        }

        bounds.putVisible("chatConvo:${convo.id}", card, HEADER_H, bottomClip)
        press(c, "chatConvo:${convo.id}", card, UiGrid.CARD_RADIUS)
    }

    return top + cardH
}
