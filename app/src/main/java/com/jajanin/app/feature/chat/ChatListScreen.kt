package com.jajanin.app.feature.chat

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.GLASS_TOP_OFFSET
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.StoreAvatar
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.activeOrderBarInset
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.statusLabelShort
import com.jajanin.app.data.model.ConversationSummary
import com.jajanin.app.data.model.formatChatPreviewBody
import com.jajanin.app.data.repository.SupabaseRepository
import com.jajanin.app.feature.seller.dashboard.drawAdminNav

private const val HEADER_H = 56f
private const val NAV_HEIGHT = 82f

internal fun JajaninView.drawChatList(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val viewerIsSeller = myRole == "seller"
    val myUid = SupabaseRepository.currentUid().orEmpty()
    val off = -scroll
    val orderBarPad = activeOrderBarInset()
    val bottomClip = h - NAV_HEIGHT - orderBarPad
    fun visible(top: Float, bottom: Float): Boolean = bottom >= HEADER_H && top <= bottomClip

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + 8f + off

    // 1. Kolom Cari Pesan (pil penuh lembut, ketik langsung di kotak)
    val searchRect = RectF(20f, y, 370f, y + 42f)
    val chatSearchFocused = inlineSearchActiveTarget == InlineSearchOverlay.TARGET_CHAT
    if (visible(searchRect.top, searchRect.bottom)) {
        val pillBg = if (kit.isDark) kit.card else Color.rgb(241, 244, 249)
        val stroke = when {
            chatSearchFocused -> kit.blue
            kit.isDark -> kit.border
            else -> null
        }
        kit.rounded(c, searchRect, pillBg, 21f, stroke)
        AppIcon.draw(
            c,
            "search",
            searchRect.left + 19f,
            searchRect.centerY(),
            16f,
            if (chatSearchFocused || chatQuery.isNotBlank()) kit.blue else kit.muted,
        )
        if (chatSearchFocused) {
            setInlineSearchFieldBounds(
                left = searchRect.left + 38f,
                top = searchRect.top,
                right = if (chatQuery.isNotBlank()) searchRect.right - 38f else searchRect.right - 14f,
                bottom = searchRect.bottom,
                textSize = 13.5f,
            )
        } else {
            val placeholder = "Cari pesan..."
            val textToShow = chatQuery.ifBlank { placeholder }
            kit.textEllipsized(
                c,
                textToShow,
                searchRect.left + 38f,
                searchRect.centerY() + 4.5f,
                if (chatQuery.isBlank()) searchRect.width() - 54f else searchRect.width() - 78f,
                13.5f,
                if (chatQuery.isBlank()) kit.muted else kit.ink,
                chatQuery.isNotBlank(),
            )
        }
        if (chatQuery.isNotBlank()) {
            val clearRect = RectF(searchRect.right - 38f, searchRect.top + 3f, searchRect.right - 4f, searchRect.bottom - 3f)
            AppIcon.draw(c, "close", clearRect.centerX(), clearRect.centerY(), 14f, kit.muted)
            bounds.putVisible("chatSearchClear", clearRect, HEADER_H, bottomClip)
        }
    }
    bounds.putVisible(
        "chatSearch",
        RectF(searchRect.left, searchRect.top, if (chatQuery.isNotBlank()) searchRect.right - 38f else searchRect.right, searchRect.bottom),
        HEADER_H,
        bottomClip,
    )
    y += 42f + 12f

    // 2. Chip Filter Bulat Penuh ("Semua", "Belum Dibaca", "Pesanan")
    val unifiedConversations = chatConversations.distinctBy { it.id }
    val filters = listOf("Semua", "Belum Dibaca", "Pesanan")
    val activeFilter = if (chatListFilter in filters) chatListFilter else "Semua"

    var chipX = 20f
    filters.forEach { filter ->
        val count = when (filter) {
            "Belum Dibaca" -> unifiedConversations.count { it.unreadCount > 0 }
            "Pesanan" -> unifiedConversations.count { it.orderContext != null }
            else -> unifiedConversations.size
        }
        val label = if (filter != "Semua" && count > 0) "$filter ($count)" else filter
        val chipW = (kit.measure(label, 12.5f, true) + 28f).coerceAtLeast(68f)
        if (chipX > 20f && chipX + chipW > 370f) {
            chipX = 20f
            y += 42f
        }
        val chipRect = RectF(chipX, y, chipX + chipW, y + 34f)
        val isSel = activeFilter == filter
        if (visible(chipRect.top, chipRect.bottom)) {
            val selBg = if (kit.isDark) kit.solidBlue else kit.ink
            kit.rounded(
                c,
                chipRect,
                if (isSel) selBg else kit.card,
                17f,
                if (isSel) null else kit.border,
            )
            kit.centerText(c, label, chipRect, 12.5f, if (isSel) Color.WHITE else kit.muted, isSel)
            bounds.putVisible("chatFilter:$filter", chipRect, HEADER_H, bottomClip)
            press(c, "chatFilter:$filter", chipRect, 17f)
        }
        chipX += chipW + 8f
    }
    y += 34f + 12f
    if (visible(y - 1f, y + 1f)) {
        kit.line(c, 0f, y, w, y, kit.divider)
    }
    y += 4f

    val q = chatQuery.trim().lowercase()
    val filtered = unifiedConversations.filter { convo ->
        val tabOk = when (activeFilter) {
            "Belum Dibaca" -> convo.unreadCount > 0
            "Pesanan" -> convo.orderContext != null
            else -> true
        }
        if (!tabOk) return@filter false
        if (q.isEmpty()) return@filter true
        val isSellerInConvo = if (myUid.isNotBlank() && convo.sellerId.isNotBlank()) convo.sellerId == myUid else viewerIsSeller
        val title = convo.displayTitle(isSellerInConvo).lowercase()
        val preview = formatChatPreviewBody(convo.lastMessageBody, convo.lastMessageType).lowercase()
        val orderCode = convo.orderContext?.pickupCode?.lowercase().orEmpty()
        val orderItems = convo.orderContext?.itemsSummary?.lowercase().orEmpty()
        val prodName = convo.productContext?.name?.lowercase().orEmpty()
        title.contains(q) || preview.contains(q) || orderCode.contains(q) || orderItems.contains(q) || prodName.contains(q)
    }

    when {
        chatListLoading && chatConversations.isEmpty() -> {
            kit.centerText(c, "Memuat daftar percakapan...", RectF(24f, 240f, 366f, 290f), 13.5f, kit.muted)
            contentHeight = 0f
        }
        chatListError != null && chatConversations.isEmpty() -> {
            kit.centerText(c, "Gagal memuat percakapan", RectF(24f, 224f, 366f, 258f), 15f, kit.danger, true)
            kit.centerText(c, (chatListError ?: "").take(64), RectF(24f, 256f, 366f, 286f), 12f, kit.muted)
            val retry = RectF(120f, 300f, 270f, 344f)
            kit.rounded(c, retry, kit.solidBlue, 14f)
            kit.centerText(c, "Coba Lagi", retry, 13.5f, Color.WHITE, true)
            bounds.putVisible("chatRetry", retry, HEADER_H, bottomClip)
            press(c, "chatRetry", retry, 14f)
            contentHeight = 0f
        }
        filtered.isEmpty() -> {
            val emptyCard = RectF(24f, y + 28f, 366f, y + 174f)
            if (visible(emptyCard.top, emptyCard.bottom)) {
                kit.rounded(c, emptyCard, kit.card, 18f, kit.border)
                val iconCircle = RectF(171f, emptyCard.top + 20f, 219f, emptyCard.top + 68f)
                kit.rounded(c, iconCircle, kit.tint, 24f)
                drawIcon(c, "chat", iconCircle.centerX(), iconCircle.centerY(), 21f, kit.blue)
                val emptyTitle = when {
                    q.isNotEmpty() -> "Percakapan tidak ditemukan"
                    activeFilter == "Semua" -> "Belum ada percakapan"
                    else -> "Tidak ada chat di kategori '$activeFilter'"
                }
                kit.centerText(c, emptyTitle, RectF(36f, emptyCard.top + 78f, 354f, emptyCard.top + 102f), 14.5f, kit.ink, true)
                val emptyHint = when {
                    q.isNotEmpty() -> "Coba kata kunci atau filter lain."
                    viewerIsSeller -> "Pertanyaan produk & chat pesanan dari pembeli akan muncul di sini."
                    else -> "Ketuk 'Tanya Penjual' di detail produk atau 'Chat Penjual' di pesananmu."
                }
                kit.textWrapped(c, emptyHint, 40f, emptyCard.top + 122f, 310f, 12f, kit.muted, maxLines = 2)
            }
            contentHeight = 0f
        }
        else -> {
            filtered.forEach { convo ->
                y = drawConversationItem(c, convo, y, viewerIsSeller, myUid, ::visible, bottomClip)
            }

            if (chatHasMore && activeFilter == "Semua" && q.isEmpty()) {
                val moreBtn = RectF(85f, y + 12f, 305f, y + 52f)
                if (visible(moreBtn.top, moreBtn.bottom)) {
                    kit.rounded(c, moreBtn, kit.card, 20f, kit.border)
                    val moreText = if (chatLoadingMore) "Memuat..." else "Muat percakapan lama"
                    kit.centerText(c, moreText, moreBtn, 12.5f, kit.blue, true)
                    if (!chatLoadingMore) {
                        bounds.putVisible("chatLoadMore", moreBtn, HEADER_H, bottomClip)
                        press(c, "chatLoadMore", moreBtn, 20f)
                    }
                }
                y += 64f
            }
            contentHeight = (y - off) + GLASS_TOP_OFFSET + orderBarPad + if (viewerIsSeller) 72f else 20f
        }
    }

    c.restoreToCount(bodySave)

    // Header Minimalis Rata Tengah (mirip referensi Snaps)
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)
    val headerTitle = if (viewerIsSeller) "Chat Pembeli" else "Chat"
    kit.centerText(c, headerTitle, RectF(64f, 8f, 326f, HEADER_H - 4f), 19f, kit.ink, true)

    val refreshRect = RectF(336f, 10f, 372f, 46f)
    drawIcon(c, "refresh", refreshRect.centerX(), refreshRect.centerY(), 18.5f, kit.ink)
    bounds["chatRefresh"] = RectF(328f, 4f, 376f, 52f)
    press(c, "chatRefresh", refreshRect, 18f)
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
    val rowH = 74f
    val rowRect = RectF(0f, top, 390f, top + rowH)
    val hasUnread = convo.unreadCount > 0
    val isOnline = convo.counterpartyId.isNotBlank() && convo.counterpartyId in onlineUserIds
    val isSellerInConvo = if (myUid.isNotBlank() && convo.sellerId.isNotBlank()) convo.sellerId == myUid else viewerIsSeller

    if (visible(rowRect.top, rowRect.bottom)) {
        press(c, "chatConvo:${convo.id}", RectF(10f, top + 2f, 380f, top + rowH - 2f), 14f)

        // 1. Avatar Bulat Penuh (logo warung bila ada, atau inisial rapi + titik online)
        val av = RectF(20f, top + 13f, 68f, top + 61f)
        val title = convo.displayTitle(isSellerInConvo)
        val peerStallId = if (!isSellerInConvo) convo.stallId.orEmpty() else ""
        val peerLogoUrl = peerStallId.takeIf { it.isNotBlank() }?.let { storeDirectoryById[it]?.logoUrl }
        StoreAvatar.draw(this, c, title, peerLogoUrl, av, cornerRadius = 24f)

        if (isOnline) {
            kit.rounded(
                c,
                RectF(av.right - 12f, av.bottom - 12f, av.right, av.bottom),
                kit.success,
                6f,
                kit.bg,
            )
        }

        // 2. Baris Atas: Nama Lawan Bicara (+ Verified / Dev badge) & Waktu di Kanan
        val timeText = convo.timeLabel
        val timeW = kit.measure(timeText, 12f, hasUnread)
        val titleMaxW = (370f - 82f - timeW - 12f).coerceAtLeast(110f)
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
            x = 82f,
            baselineY = top + 31f,
            maxTotalWidth = titleMaxW,
            textSize = 15f,
            textColor = kit.ink,
            bold = true,
            isDev = peerIsDev,
            ownerId = convo.counterpartyId,
            stallId = peerStallId,
        )
        kit.textRight(
            c,
            timeText,
            370f,
            top + 30f,
            timeW + 8f,
            12f,
            if (hasUnread) kit.blue else kit.muted,
            hasUnread,
        )

        // 3. Baris Bawah: Cuplikan Pesan Bersih 1 Baris (+ Ikon Centang / Kode Pesanan ringkas) & Lencana Unread
        val rawPreview = formatChatPreviewBody(convo.lastMessageBody, convo.lastMessageType)
        val sentByMe = rawPreview.isNotEmpty() && convo.lastMessageSenderId == myUid
        var previewStartX = 82f
        if (sentByMe) {
            val iconKey = if (convo.lastMessageIsRead) "checkDouble" else "check"
            val iconClr = if (convo.lastMessageIsRead) kit.blue else kit.muted
            AppIcon.draw(c, iconKey, 88.5f, top + 49f, 13.5f, iconClr)
            previewStartX = 100f
        }
        val orderCtx = convo.orderContext
        val prodCtx = convo.productContext
        val previewText = when {
            sentByMe -> "Anda: $rawPreview"
            rawPreview.isNotEmpty() && orderCtx != null -> "#${orderCtx.pickupCode} · $rawPreview"
            rawPreview.isNotEmpty() -> rawPreview
            orderCtx != null -> "Pesanan #${orderCtx.pickupCode} (${statusLabelShort(orderCtx.status)})"
            prodCtx != null -> "Tanya: ${prodCtx.name}"
            else -> "Belum ada pesan"
        }

        val badgeW = if (hasUnread) {
            val badgeLabel = if (convo.unreadCount > 99) "99+" else convo.unreadCount.toString()
            (kit.measure(badgeLabel, 11f, true) + 12f).coerceAtLeast(20f)
        } else 0f

        val previewMaxW = (370f - (if (hasUnread) badgeW + 10f else 0f)) - previewStartX
        kit.textEllipsized(
            c,
            previewText,
            previewStartX,
            top + 53f,
            previewMaxW.coerceAtLeast(80f),
            13.5f,
            if (hasUnread) kit.ink else kit.muted,
            hasUnread,
        )

        if (hasUnread) {
            val badgeLabel = if (convo.unreadCount > 99) "99+" else convo.unreadCount.toString()
            val badgeRect = RectF(370f - badgeW, top + 39f, 370f, top + 59f)
            kit.rounded(c, badgeRect, kit.solidBlue, 10f)
            kit.centerText(c, badgeLabel, badgeRect, 11f, Color.WHITE, true)
        }

        bounds.putVisible("chatConvo:${convo.id}", rowRect, HEADER_H, bottomClip)
    }

    return top + rowH
}
