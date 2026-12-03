package com.jajanin.app.feature.buyer.orders

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.SERVICE_FEE
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.drawDangerButton
import com.jajanin.app.core.ui.components.drawOrderCardSurface
import com.jajanin.app.core.ui.components.drawPrimaryButton
import com.jajanin.app.core.ui.components.drawRedCalloutCard
import com.jajanin.app.core.ui.components.drawSecondaryButton
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.components.drawUnifiedHeader
import com.jajanin.app.core.ui.components.drawUnifiedStatusBadge
import com.jajanin.app.core.ui.components.unifiedStatusStyle
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.paymentLabel
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.data.repository.AdminOrder

private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = 1.2f
    pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
}

/**
 * Detail Pesanan Pembeli:
 * - Status, hitungan mundur pembayaran, & tombol "Bayar Sekarang" solid di bagian paling atas.
 * - Kode Pengambilan tampil menonjol hanya setelah pembayaran lunas.
 * - Rincian harga (Subtotal, Biaya layanan, Total) memakai teks minimal 14sp.
 * - "Laporkan Penjual" tampil sebagai aksi sekunder ringkas.
 */
internal fun JajaninView.drawReady(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val explicitOrderId = selectedBuyerOrderId ?: lastOrderId
    val matchedOrder = if (explicitOrderId != null) {
        myOrders.firstOrNull { it.id == explicitOrderId }
    } else {
        myOrders.firstOrNull()
    }

    val targetOrderId = matchedOrder?.id ?: lastOrderId
    val pickupCode = matchedOrder?.pickupCode ?: lastOrderPickup ?: "—"
    val status = matchedOrder?.status ?: lastOrderStatus
    val totalIdr = matchedOrder?.totalIdr ?: lastOrderTotal
    val method = (matchedOrder?.paymentMethod ?: lastOrderMethod).lowercase()
    val payStatus = (matchedOrder?.paymentStatus ?: "unpaid").lowercase()
    val timeText = matchedOrder?.timeLabel?.takeIf { it.isNotBlank() } ?: "Baru saja"

    val isPaid = payStatus == "paid"
    val isCancelled = status.equals(STATUS_CANCELLED, ignoreCase = true)
    val isActive = !isTerminalStatus(status)
    val canPayNow = matchedOrder?.let { com.jajanin.app.data.repository.buyerCanPayOrder(it) }
        ?: (isActive && method == "qris" && !isPaid)
    val canBuyerCancel = matchedOrder?.let { com.jajanin.app.data.repository.buyerCanCancelOrder(it) } ?: false
    val deadlineIso = matchedOrder?.effectiveDeadlineIso ?: qrisExpiresAt.takeIf { targetOrderId == qrisOrderId }
    val remSec = if (isActive && !isPaid) {
        com.jajanin.app.data.repository.remainingPaymentSeconds(deadlineIso)
    } else {
        null
    }
    if (remSec != null && remSec > 0L && currentScreen == com.jajanin.app.core.navigation.Screen.READY) {
        postInvalidateDelayed(1000)
    }

    val storeName = matchedOrder?.sellerStoreName?.takeIf { it.isNotBlank() }
        ?: cartStallName.takeIf { it.isNotBlank() }
        ?: "Warung Jajanin"
    val sellerOwner = matchedOrder?.sellerOwnerName.orEmpty()
    val sellerPhone = matchedOrder?.sellerPhone.orEmpty()

    val bottomDockTop = h - 76f
    val off = -scroll
    val bodySave = c.save()
    c.clipRect(0f, UiGrid.HEADER_H, w, bottomDockTop)

    var y = UiGrid.HEADER_H + UiGrid.GAP_MD + off

    // 1. Top Status + Payment Countdown + Primary "Bayar Sekarang" Card
    val stStyle = unifiedStatusStyle(kit, status)
    val (payText, payAccent) = paymentLabel(payStatus)
    val methodText = if (method == "cash") "Tunai (bayar saat ambil)" else "Midtrans (QRIS / E-Wallet / VA)"
    val hasCountdown = isActive && !isPaid && remSec != null
    val hasPayButton = canPayNow && matchedOrder != null
    val heroPadding = 16f
    var heroContentH = 74f
    if (hasCountdown) heroContentH += 44f
    if (hasPayButton) heroContentH += 56f
    val heroCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + heroContentH)
    drawOrderCardSurface(c, kit, heroCard, status)

    drawUnifiedStatusBadge(c, kit, status, heroCard.right - heroPadding, heroCard.top + 14f, height = 26f)
    kit.textEllipsized(
        c,
        if (matchedOrder?.isPreOrder == true) "Pre-Order · $timeText" else "Pesanan Hari Ini · $timeText",
        heroCard.left + heroPadding,
        heroCard.top + 31f,
        210f,
        UiGrid.TEXT_LABEL,
        kit.muted,
        true,
    )
    kit.textEllipsized(
        c,
        "Pembayaran: $payText",
        heroCard.left + heroPadding,
        heroCard.top + 56f,
        heroCard.width() - heroPadding * 2f,
        UiGrid.TEXT_BODY,
        payAccent,
        true,
    )

    var cursorY = heroCard.top + 68f
    if (remSec != null && hasCountdown) {
        val expiredNow = remSec <= 0L
        val urgentNow = remSec in 1L..120L
        val timerBg = if (expiredNow || urgentNow) kit.dangerBorder else kit.warnBox
        val timerFg = if (expiredNow || urgentNow) kit.danger else kit.star
        val timerBox = RectF(heroCard.left + heroPadding, cursorY, heroCard.right - heroPadding, cursorY + 34f)
        kit.rounded(c, timerBox, timerBg, UiGrid.PILL_RADIUS)
        val timerMsg = if (expiredNow) {
            "Batas pembayaran habis · Segera dibatalkan"
        } else {
            "Batas bayar: ${com.jajanin.app.data.repository.formatCountdownMmSs(remSec)}"
        }
        kit.centerText(c, timerMsg, timerBox, UiGrid.TEXT_LABEL, timerFg, true)
        cursorY += 42f
    }

    if (hasPayButton) {
        val payOrderId = matchedOrder?.id ?: targetOrderId.orEmpty()
        val payBtn = RectF(heroCard.left + heroPadding, cursorY, heroCard.right - heroPadding, cursorY + UiGrid.TOUCH_H)
        drawPrimaryButton(c, payBtn, "Bayar Sekarang", hitKey = "myOrderPaid:$payOrderId")
        bounds.putVisible("myOrderPaid:$payOrderId", payBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)
    }

    y = heroCard.bottom + UiGrid.GAP_MD

    // 1b. Red Cancelled Card OR Prominent Paid Pickup Code OR Pending Progress
    if (isCancelled) {
        val reason = matchedOrder?.cancelReason?.takeIf { it.isNotBlank() }
            ?: "Pesanan telah dibatalkan atau melewati batas waktu pembayaran."
        val titleText = if (matchedOrder?.needsRefund == true) {
            "DIBATALKAN · PERLU REFUND ADMIN"
        } else {
            "PESANAN DIBATALKAN"
        }
        y = drawRedCalloutCard(c, kit, UiGrid.PAD, y, UiGrid.RIGHT, titleText, reason) + UiGrid.GAP_MD
    } else if (isPaid) {
        // Prominent Pickup Code ONLY after payment
        val codeCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 148f)
        kit.rounded(c, codeCard, kit.card, UiGrid.CARD_RADIUS, kit.blue)
        kit.text(c, "KODE PENGAMBILAN", UiGrid.PAD + 16f, codeCard.top + 26f, UiGrid.TEXT_LABEL, kit.muted, true)
        val paidTag = RectF(codeCard.right - 92f, codeCard.top + 12f, codeCard.right - 16f, codeCard.top + 36f)
        kit.rounded(c, paidTag, kit.successSoft, UiGrid.PILL_RADIUS)
        kit.centerText(c, "LUNAS", paidTag, UiGrid.TEXT_LABEL, kit.success, true)

        kit.text(c, "#$pickupCode", UiGrid.PAD + 16f, codeCard.top + 66f, 32f, kit.blue, true)
        kit.textEllipsized(
            c,
            "Tunjukkan kode ini ke penjual saat mengambil pesanan",
            UiGrid.PAD + 16f,
            codeCard.top + 88f,
            UiGrid.WIDTH - 32f,
            UiGrid.TEXT_LABEL,
            kit.muted,
        )
        drawOrderProgressTrack(c, status, UiGrid.PAD + 16f, UiGrid.RIGHT - 16f, codeCard.top + 100f)
        y = codeCard.bottom + UiGrid.GAP_MD
    } else {
        // Unpaid order: show muted order number + progress track (pickup code NOT prominent yet)
        val progCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 108f)
        kit.rounded(c, progCard, kit.card, UiGrid.CARD_RADIUS, kit.border)
        kit.textEllipsized(
            c,
            "Nomor Pesanan #$pickupCode",
            UiGrid.PAD + 16f,
            progCard.top + 26f,
            UiGrid.WIDTH - 32f,
            UiGrid.TEXT_BODY,
            kit.ink,
            true,
        )
        kit.textEllipsized(
            c,
            if (method == "cash") "Bayar tunai langsung saat mengambil pesanan." else "Kode pengambilan aktif setelah pembayaran lunas.",
            UiGrid.PAD + 16f,
            progCard.top + 46f,
            UiGrid.WIDTH - 32f,
            UiGrid.TEXT_LABEL,
            stStyle.accent,
        )
        drawOrderProgressTrack(c, status, UiGrid.PAD + 16f, UiGrid.RIGHT - 16f, progCard.top + 58f)
        y = progCard.bottom + UiGrid.GAP_MD
    }

    // 2. Price Breakdown & Items Card (Subtotal, Biaya Layanan, Total)
    val items = matchedOrder?.items.orEmpty()
    data class BuyerTicketItemLayout(
        val sub: String,
        val subW: Float,
        val titleLines: List<String>,
        val variantLines: List<String>,
        val variantStartRelY: Float,
        val rowH: Float,
    )
    val bTitleStep = 18f
    val bVarStep = 16f
    val ticketItems = items.map { item ->
        val sub = formatRupiah(item.unitPriceIdr * item.quantity)
        val subW = kit.measure(sub, UiGrid.TEXT_BODY, true)
        val textMaxW = (UiGrid.WIDTH - 32f - subW - 12f).coerceAtLeast(160f)
        val titleLines = kit.wrap("${item.quantity}× ${item.displayBaseName}", textMaxW, UiGrid.TEXT_BODY, maxLines = 3, bold = true)
            .ifEmpty { listOf("${item.quantity}× ${item.displayBaseName}") }
        val variant = item.resolvedVariantLabel
        val variantLines = if (variant.isNotBlank()) {
            kit.wrap(variant, textMaxW, UiGrid.TEXT_LABEL, maxLines = 4, bold = true)
        } else {
            emptyList()
        }
        val titleEndRelY = 18f + (titleLines.size - 1) * bTitleStep
        val variantStartRelY = titleEndRelY + 16f
        val lastLineRelY = if (variantLines.isNotEmpty()) {
            variantStartRelY + (variantLines.size - 1) * bVarStep
        } else {
            titleEndRelY
        }
        val rowH = maxOf(36f, lastLineRelY + 12f)
        BuyerTicketItemLayout(sub, subW, titleLines, variantLines, variantStartRelY, rowH)
    }

    val itemBlockH = if (ticketItems.isEmpty()) 38f else ticketItems.sumOf { it.rowH.toDouble() }.toFloat() + 6f
    val itemsSubtotal = if (items.isNotEmpty()) {
        items.sumOf { it.unitPriceIdr * it.quantity }
    } else {
        (totalIdr - SERVICE_FEE).coerceAtLeast(0)
    }
    val feeIdr = (totalIdr - itemsSubtotal).coerceAtLeast(0)

    val breakdownCardH = 44f + itemBlockH + 106f
    val receiptCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + breakdownCardH)
    kit.rounded(c, receiptCard, kit.card, UiGrid.CARD_RADIUS, kit.border)

    kit.text(c, "RINCIAN PESANAN", UiGrid.PAD + 16f, y + 26f, UiGrid.TEXT_LABEL, kit.muted, true)
    kit.textRight(c, methodText, UiGrid.RIGHT - 16f, y + 26f, 200f, UiGrid.TEXT_LABEL, kit.muted)

    var itemY = y + 40f
    if (ticketItems.isEmpty()) {
        kit.text(c, "1× Pesanan Kantin Jajanin", UiGrid.PAD + 16f, itemY + 20f, UiGrid.TEXT_BODY, kit.ink, true)
        kit.textRight(c, formatRupiah(itemsSubtotal), UiGrid.RIGHT - 16f, itemY + 20f, 110f, UiGrid.TEXT_BODY, kit.ink, true)
        itemY += 36f
    } else {
        ticketItems.forEachIndexed { idx, row ->
            row.titleLines.forEachIndexed { lIdx, line ->
                kit.text(c, line, UiGrid.PAD + 16f, itemY + 18f + lIdx * bTitleStep, UiGrid.TEXT_BODY, kit.ink, true)
            }
            row.variantLines.forEachIndexed { lIdx, line ->
                kit.text(c, line, UiGrid.PAD + 16f, itemY + row.variantStartRelY + lIdx * bVarStep, UiGrid.TEXT_LABEL, kit.blue, true)
            }
            kit.textRight(c, row.sub, UiGrid.RIGHT - 16f, itemY + 18f, row.subW + 14f, UiGrid.TEXT_BODY, kit.ink, true)
            if (idx < ticketItems.lastIndex) {
                kit.line(c, UiGrid.PAD + 16f, itemY + row.rowH - 1f, UiGrid.RIGHT - 16f, itemY + row.rowH - 1f, kit.divider)
            }
            itemY += row.rowH
        }
    }

    val dashY = itemY + 8f
    dashedPaint.color = kit.divider
    c.drawLine(UiGrid.PAD + 16f, dashY, UiGrid.RIGHT - 16f, dashY, dashedPaint)

    val subY = dashY + 24f
    kit.text(c, "Subtotal", UiGrid.PAD + 16f, subY, UiGrid.TEXT_BODY, kit.muted)
    kit.textRight(c, formatRupiah(itemsSubtotal), UiGrid.RIGHT - 16f, subY, 140f, UiGrid.TEXT_BODY, kit.ink, true)

    val feeY = subY + 24f
    kit.text(c, "Biaya layanan", UiGrid.PAD + 16f, feeY, UiGrid.TEXT_BODY, kit.muted)
    kit.textRight(c, formatRupiah(feeIdr), UiGrid.RIGHT - 16f, feeY, 140f, UiGrid.TEXT_BODY, kit.ink, true)

    kit.line(c, UiGrid.PAD + 16f, feeY + 12f, UiGrid.RIGHT - 16f, feeY + 12f, kit.divider)

    val totalY = feeY + 34f
    kit.text(c, "Total", UiGrid.PAD + 16f, totalY, UiGrid.TEXT_SUBTITLE, kit.ink, true)
    kit.textRight(c, formatRupiah(totalIdr), UiGrid.RIGHT - 16f, totalY, 160f, 17f, kit.blue, true)

    y = receiptCard.bottom + UiGrid.GAP_MD

    // 3. Warung, Jadwal & Lokasi Ambil + Chat / Telepon
    val unreadForOrder = targetOrderId?.let { unreadChatByOrder[it] ?: 0 } ?: 0
    val hasSellerPhone = sellerPhone.isNotBlank()
    val orderStallId = matchedOrder?.stallId?.takeIf { it.isNotBlank() }
    val firstMenuId = matchedOrder?.items?.firstNotNullOfOrNull { it.menuItemId }
    val localProduct = firstMenuId?.let { id -> products.firstOrNull { it.id == id } }
    val pickupRoom = matchedOrder?.pickupRoom?.takeIf { it.isNotBlank() }
        ?: localProduct?.pickupRoom?.takeIf { it.isNotBlank() }
        ?: orderStallId?.let { storeDirectoryById[it]?.location?.trim()?.takeIf { loc -> loc.isNotBlank() } }
        ?: ""
    val schedLabel = matchedOrder?.pickupScheduleLabel?.takeIf { it.isNotBlank() } ?: "Ambil Hari Ini"

    val roomBonus = if (pickupRoom.isNotBlank()) 22f else 0f
    val roomCardH = 148f + roomBonus
    val roomCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + roomCardH)
    kit.rounded(c, roomCard, kit.card, UiGrid.CARD_RADIUS, kit.border)

    kit.text(c, "WARUNG & PENGAMBILAN", UiGrid.PAD + 16f, y + 26f, UiGrid.TEXT_LABEL, kit.muted, true)
    if (orderStallId != null) {
        drawTrailingActionWithArrow(c, "Profil Toko", UiGrid.RIGHT - 16f, y + 26f, UiGrid.TEXT_LABEL, kit.blue)
        bounds.putVisible(
            "openStore:$orderStallId",
            RectF(UiGrid.PAD, y + 6f, UiGrid.RIGHT, y + 54f),
            topLimit = UiGrid.HEADER_H,
            bottomLimit = bottomDockTop,
        )
    }

    val storeVerified = orderStallId?.let { storeDirectoryById[it]?.isVerified } == true
    StoreVerifiedBadge.drawInlineWithStoreName(
        view = this,
        c = c,
        storeName = storeName,
        isVerified = storeVerified,
        x = UiGrid.PAD + 16f,
        baselineY = y + 50f,
        maxTotalWidth = UiGrid.WIDTH - 32f,
        textSize = 16f,
        textColor = kit.blue,
        bold = true,
    )

    val schedColor = if (matchedOrder?.isPreOrder == true) kit.star else kit.ink
    kit.textEllipsized(c, schedLabel, UiGrid.PAD + 16f, y + 72f, UiGrid.WIDTH - 32f, UiGrid.TEXT_BODY, schedColor, true)
    if (pickupRoom.isNotBlank()) {
        kit.textEllipsized(c, "Lokasi ambil: $pickupRoom", UiGrid.PAD + 16f, y + 94f, UiGrid.WIDTH - 32f, UiGrid.TEXT_LABEL, kit.muted)
    } else if (sellerOwner.isNotBlank()) {
        kit.textEllipsized(c, "Penjual: $sellerOwner", UiGrid.PAD + 16f, y + 94f, UiGrid.WIDTH - 32f, UiGrid.TEXT_LABEL, kit.muted)
    }

    val btnTop = y + 90f + roomBonus
    val btnBot = btnTop + UiGrid.TOUCH_H
    if (hasSellerPhone && !targetOrderId.isNullOrBlank()) {
        val phoneBtn = RectF(UiGrid.PAD + 16f, btnTop, 174f, btnBot)
        drawSecondaryButton(c, phoneBtn, "Telepon", hitKey = "dialPhone:$sellerPhone")
        bounds.putVisible("dialPhone:$sellerPhone", phoneBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)

        val chatBtn = RectF(182f, btnTop, UiGrid.RIGHT - 16f, btnBot)
        val chatLabel = if (unreadForOrder > 0) "Chat ($unreadForOrder)" else "Chat Penjual"
        drawSecondaryButton(c, chatBtn, chatLabel, hitKey = "chatOrder:$targetOrderId", accent = true)
        bounds.putVisible("chatOrder:$targetOrderId", chatBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)
    } else if (!targetOrderId.isNullOrBlank()) {
        val chatBtn = RectF(UiGrid.PAD + 16f, btnTop, UiGrid.RIGHT - 16f, btnBot)
        val chatLabel = if (unreadForOrder > 0) "Chat Penjual ($unreadForOrder)" else "Chat Penjual"
        drawSecondaryButton(c, chatBtn, chatLabel, hitKey = "chatOrder:$targetOrderId", accent = true)
        bounds.putVisible("chatOrder:$targetOrderId", chatBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)
    }

    y = roomCard.bottom + UiGrid.GAP_MD

    // 4. Rating Card (hanya jika Selesai)
    if (targetOrderId != null && status.equals(STATUS_COMPLETED, ignoreCase = true)) {
        val existingRating = myOrderRatings[targetOrderId]
        val rateCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 72f)
        kit.rounded(
            c,
            rateCard,
            if (existingRating != null) kit.card else kit.warnBox,
            UiGrid.CARD_RADIUS,
            if (existingRating != null) kit.border else kit.star,
        )
        if (existingRating != null) {
            val avgStr = String.format(java.util.Locale.US, "%.1f", existingRating.ratingOverall)
            kit.text(c, "Rating Terkirim · ★ $avgStr / 5.0", UiGrid.PAD + 16f, y + 29f, UiGrid.TEXT_BODY, kit.star, true)
            kit.textEllipsized(
                c,
                "Toko ${existingRating.ratingStore} · Durasi ${existingRating.ratingDuration} · Rasa ${existingRating.ratingTaste}",
                UiGrid.PAD + 16f,
                y + 51f,
                220f,
                UiGrid.TEXT_LABEL,
                kit.muted,
            )
            val editBtn = RectF(UiGrid.RIGHT - 86f, y + 16f, UiGrid.RIGHT - 14f, y + 56f)
            drawSecondaryButton(c, editBtn, "Ubah", hitKey = "rateOrder:$targetOrderId", accent = true)
        } else {
            kit.text(c, "Beri Rating Pesanan", UiGrid.PAD + 16f, y + 29f, UiGrid.TEXT_BODY, kit.star, true)
            kit.textEllipsized(c, "Nilai toko, durasi & rasa (1–5)", UiGrid.PAD + 16f, y + 51f, 210f, UiGrid.TEXT_LABEL, kit.ink)
            val rateBtn = RectF(UiGrid.RIGHT - 108f, y + 16f, UiGrid.RIGHT - 14f, y + 56f)
            kit.rounded(c, rateBtn, kit.star, UiGrid.BTN_RADIUS)
            kit.centerText(c, "Beri Nilai", rateBtn, UiGrid.TEXT_BODY, Color.WHITE, true)
        }
        press(c, "rateOrder:$targetOrderId", rateCard, UiGrid.CARD_RADIUS)
        bounds.putVisible("rateOrder:$targetOrderId", rateCard, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)
        y = rateCard.bottom + UiGrid.GAP_MD
    }

    // 5. Laporkan Penjual — smaller, understated secondary action inside Order Detail only
    if (targetOrderId != null && matchedOrder != null) {
        val repRow = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 48f)
        kit.text(c, "Ada masalah dengan pesanan ini?", UiGrid.PAD + 4f, y + 29f, UiGrid.TEXT_LABEL, kit.muted)
        val repPill = RectF(UiGrid.RIGHT - 116f, y + 4f, UiGrid.RIGHT, y + 44f)
        kit.rounded(c, repPill, kit.bg, UiGrid.BTN_RADIUS, kit.border)
        kit.centerText(c, "Laporkan", repPill, UiGrid.TEXT_LABEL, kit.muted, true)
        press(c, "reportOrder:$targetOrderId", repPill, UiGrid.BTN_RADIUS)
        bounds.putVisible("reportOrder:$targetOrderId", repPill, topLimit = UiGrid.HEADER_H, bottomLimit = bottomDockTop)
        y = repRow.bottom + UiGrid.GAP_MD
    }

    c.restoreToCount(bodySave)
    contentHeight = (y - off) + UiGrid.GAP_LG

    // Unified Header
    drawUnifiedHeader(c, "Detail Pesanan", showBack = true)

    // Bottom Sticky Action Bar (Hide Batalkan completely if paid or expired!)
    kit.rect(c, 0f, bottomDockTop, w, h, kit.bg)
    kit.line(c, UiGrid.PAD, bottomDockTop, UiGrid.RIGHT, bottomDockTop, kit.divider)
    val dockBtnTop = bottomDockTop + 14f
    val dockBtnBot = dockBtnTop + UiGrid.TOUCH_H
    if (canBuyerCancel && targetOrderId != null) {
        val cancelBtn = RectF(UiGrid.PAD, dockBtnTop, 140f, dockBtnBot)
        drawDangerButton(c, cancelBtn, "Batalkan", hitKey = "buyerCancel:$targetOrderId")
        bounds["buyerCancel:$targetOrderId"] = cancelBtn

        val cta = RectF(152f, dockBtnTop, UiGrid.RIGHT, dockBtnBot)
        drawSecondaryButton(c, cta, "Lihat Semua Pesanan", hitKey = "orders", accent = true)
        bounds["orders"] = cta
    } else {
        val cta = RectF(UiGrid.PAD, dockBtnTop, UiGrid.RIGHT, dockBtnBot)
        drawSecondaryButton(c, cta, "Lihat Semua Pesanan", hitKey = "orders", accent = true)
        bounds["orders"] = cta
    }
}

/**
 * Pesanan Saya Pembeli:
 * - Tab "Aktif", "Selesai", "Dibatalkan" dengan warna status konsisten.
 * - Kartu lebih ringkas; alasan pembatalan tampil penuh hingga 2 baris.
 * - "Laporkan Penjual" dipindah ke Detail Pesanan agar daftar pesanan nyaman dibaca.
 */
internal fun JajaninView.drawOrders(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val off = -scroll
    val bottomClip = h - UiGrid.NAV_CLEAR
    fun visible(top: Float, bottom: Float) = bottom >= UiGrid.HEADER_H && top <= bottomClip

    val orders = myOrders
    val activeList = orders.filter { !isTerminalStatus(it.status) }
    val completedList = orders.filter { it.status.equals(STATUS_COMPLETED, ignoreCase = true) }
    val cancelledList = orders.filter { it.status.equals(STATUS_CANCELLED, ignoreCase = true) }
    val currentTab = if (buyerOrdersFilter in listOf("Aktif", "Selesai", "Dibatalkan")) buyerOrdersFilter else "Aktif"

    val shownList = when (currentTab) {
        "Selesai" -> completedList
        "Dibatalkan" -> cancelledList
        else -> activeList
    }

    val bodySave = c.save()
    c.clipRect(0f, UiGrid.HEADER_H, w, h)

    var y = UiGrid.HEADER_H + UiGrid.GAP_SM + off

    // Tab Filter Bar: Aktif / Selesai / Dibatalkan
    if (visible(y, y + 40f)) {
        kit.line(c, UiGrid.PAD, y + 38f, UiGrid.RIGHT, y + 38f, kit.divider)
        val tabSpecs = listOf(
            "Aktif" to "Aktif (${activeList.size})",
            "Selesai" to "Selesai (${completedList.size})",
            "Dibatalkan" to "Dibatalkan (${cancelledList.size})",
        )
        val tabW = UiGrid.WIDTH / 3f
        tabSpecs.forEachIndexed { idx, (key, label) ->
            val left = UiGrid.PAD + idx * tabW
            val tabRect = RectF(left, y, left + tabW, y + 38f)
            val isSel = currentTab == key
            val activeAccent = when (key) {
                "Selesai" -> kit.success
                "Dibatalkan" -> kit.danger
                else -> kit.blue
            }
            kit.centerText(
                c,
                label,
                RectF(tabRect.left, tabRect.top, tabRect.right, tabRect.bottom - 3f),
                13f,
                if (isSel) activeAccent else kit.muted,
                isSel,
            )
            if (isSel) {
                kit.rect(c, left + 10f, y + 35.5f, left + tabW - 10f, y + 38.5f, activeAccent)
            }
            bounds.putVisible("ordersTab:$key", tabRect, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)
        }
    }
    y += 50f

    when {
        myOrdersLoading && orders.isEmpty() -> {
            kit.centerText(c, "Memuat pesanan...", RectF(UiGrid.PAD, 240f, UiGrid.RIGHT, 300f), UiGrid.TEXT_BODY, kit.muted)
            contentHeight = 0f
        }
        myOrdersError != null && orders.isEmpty() -> {
            kit.centerText(c, "Gagal memuat pesanan.", RectF(UiGrid.PAD, 210f, UiGrid.RIGHT, 248f), UiGrid.TEXT_BODY, kit.danger, true)
            kit.centerText(c, (myOrdersError ?: "").take(60), RectF(UiGrid.PAD, 248f, UiGrid.RIGHT, 278f), UiGrid.TEXT_LABEL, kit.muted)
            val retry = RectF(120f, 292f, 270f, 340f)
            drawPrimaryButton(c, retry, "Muat Ulang", hitKey = "myOrdersRetry")
            bounds["myOrdersRetry"] = retry
            contentHeight = 0f
        }
        shownList.isEmpty() -> {
            val emptyCard = RectF(UiGrid.PAD, y + 16f, UiGrid.RIGHT, y + 160f)
            if (visible(emptyCard.top, emptyCard.bottom)) {
                kit.rounded(c, emptyCard, kit.card, UiGrid.CARD_RADIUS, kit.border)
                drawIcon(c, "receipt", emptyCard.centerX(), emptyCard.top + 46f, 28f, kit.blue)
                val emptyTitle = when (currentTab) {
                    "Selesai" -> "Belum ada pesanan selesai"
                    "Dibatalkan" -> "Tidak ada pesanan dibatalkan"
                    else -> "Belum ada pesanan aktif"
                }
                kit.centerText(c, emptyTitle, RectF(UiGrid.PAD + 16f, emptyCard.top + 74f, UiGrid.RIGHT - 16f, emptyCard.top + 100f), UiGrid.TEXT_BODY, kit.ink, true)
                kit.centerText(c, "Pesananmu di kantin akan tampil di sini.", RectF(UiGrid.PAD + 16f, emptyCard.top + 100f, UiGrid.RIGHT - 16f, emptyCard.top + 126f), UiGrid.TEXT_LABEL, kit.muted)
            }
            contentHeight = 0f
        }
        else -> {
            shownList.forEach { order ->
                y = drawCompactBuyerOrderCard(c, order, y, ::visible, bottomClip)
                y += UiGrid.GAP_SM + 4f
            }
            contentHeight = (y - off) + UiGrid.NAV_CLEAR + UiGrid.GAP_MD
        }
    }

    c.restoreToCount(bodySave)

    drawUnifiedHeader(c, "Pesanan Saya", showBack = true)
    drawBottomNav(c, w, h, "Pesanan")
}

private fun JajaninView.drawCompactBuyerOrderCard(
    c: Canvas,
    order: AdminOrder,
    top: Float,
    visible: (Float, Float) -> Boolean,
    bottomClip: Float,
): Float {
    val isCancelled = order.status.equals(STATUS_CANCELLED, ignoreCase = true)
    val isCompleted = order.status.equals(STATUS_COMPLETED, ignoreCase = true)
    val isActive = !isTerminalStatus(order.status)

    val canCancel = isActive && com.jajanin.app.data.repository.buyerCanCancelOrder(order)
    val canPay = isActive && com.jajanin.app.data.repository.buyerCanPayOrder(order)
    val canRate = isCompleted
    val hasActionRow = (isActive && (canPay || canCancel)) || canRate

    val totalStr = formatRupiah(order.totalIdr)
    val totalW = kit.measure(totalStr, UiGrid.TEXT_BODY, true)
    val summaryMaxW = (UiGrid.WIDTH - 32f - totalW - 12f).coerceAtLeast(160f)
    val summaryText = order.itemsSummary.ifBlank { "Pesanan Kantin" }
    val summaryLines = kit.wrap(summaryText, summaryMaxW, UiGrid.TEXT_BODY, maxLines = 2, bold = true)
        .ifEmpty { listOf(summaryText) }
    val summaryStep = 18f
    val extraSummaryH = ((summaryLines.size - 1).coerceAtLeast(0)) * summaryStep

    val cancelReasonLines = if (isCancelled && order.cancelReason.isNotBlank()) {
        kit.wrap("Alasan: ${order.cancelReason}", UiGrid.WIDTH - 32f, UiGrid.TEXT_LABEL, maxLines = 2, bold = false)
    } else {
        emptyList()
    }
    val cancelBoxH = if (cancelReasonLines.isNotEmpty()) 14f + cancelReasonLines.size * 15f else 0f

    val baseH = when {
        hasActionRow -> 150f
        cancelBoxH > 0f -> 108f + cancelBoxH
        else -> 104f
    }
    val cardH = baseH + extraSummaryH
    val card = RectF(UiGrid.PAD, top, UiGrid.RIGHT, top + cardH)

    if (visible(card.top, card.bottom)) {
        drawOrderCardSurface(c, kit, card, order.status)

        // Row 1: #Kode + Waktu + Status Badge
        val padL = UiGrid.PAD + 16f
        val padR = UiGrid.RIGHT - 14f
        val badgeRect = drawUnifiedStatusBadge(c, kit, order.status, padR, top + 12f, height = 24f)

        val codeStr = "#${order.pickupCode}"
        val codeW = kit.measure(codeStr, UiGrid.TEXT_LABEL, true) + 14f
        val codeTag = RectF(padL, top + 12f, padL + codeW, top + 36f)
        kit.rounded(c, codeTag, kit.tint, UiGrid.PILL_RADIUS)
        kit.centerText(c, codeStr, codeTag, UiGrid.TEXT_LABEL, kit.blue, true)

        val timeMaxW = (badgeRect.left - codeTag.right - 14f).coerceAtLeast(48f)
        kit.textEllipsized(c, order.timeLabel, codeTag.right + 8f, top + 28f, timeMaxW, UiGrid.TEXT_LABEL, kit.muted)

        // Row 2: Items Summary (up to 2 lines, 14sp) + Total (14sp bold)
        val itemStartY = top + 58f
        summaryLines.forEachIndexed { idx, line ->
            kit.text(c, line, padL, itemStartY + idx * summaryStep, UiGrid.TEXT_BODY, kit.ink, true)
        }
        kit.textRight(c, totalStr, padR, itemStartY, totalW + 8f, UiGrid.TEXT_BODY, kit.ink, true)

        // Row 3: Store Name + Schedule + Payment Countdown / Status
        val metaY = itemStartY + extraSummaryH + 20f
        val storeLabel = order.sellerStoreName.takeIf { it.isNotBlank() } ?: "Warung Jajanin"
        val isVerified = order.stallId.isNotBlank() && storeDirectoryById[order.stallId]?.isVerified == true
        val remSec = if (canPay) com.jajanin.app.data.repository.remainingPaymentSeconds(order.effectiveDeadlineIso) else null
        if (remSec != null && remSec > 0L && currentScreen == com.jajanin.app.core.navigation.Screen.ORDERS) {
            postInvalidateDelayed(1000)
        }

        val rightStatusStr = when {
            isCancelled -> if (order.needsRefund) "Perlu refund admin" else "Dibatalkan"
            remSec != null && remSec <= 0L -> "Waktu bayar habis"
            remSec != null -> "Sisa ${com.jajanin.app.data.repository.formatCountdownMmSs(remSec)}"
            else -> {
                val (payLabel, _) = paymentLabel(order.paymentStatus)
                val m = if (order.paymentMethod == "cash") "Tunai" else "Midtrans"
                "$m · $payLabel"
            }
        }
        val rightStatusColor = when {
            isCancelled -> kit.danger
            remSec != null && remSec <= 120L -> kit.danger
            remSec != null -> kit.star
            else -> paymentLabel(order.paymentStatus).second
        }
        val rightStatusW = kit.measure(rightStatusStr, UiGrid.TEXT_LABEL, true)
        val storeMaxW = (padR - padL - rightStatusW - 10f).coerceAtLeast(110f)
        if (isVerified) {
            StoreVerifiedBadge.drawInlineWithStoreName(
                view = this,
                c = c,
                storeName = storeLabel,
                isVerified = true,
                x = padL,
                baselineY = metaY,
                maxTotalWidth = storeMaxW,
                textSize = UiGrid.TEXT_LABEL,
                textColor = kit.muted,
                bold = false,
                stallId = order.stallId,
            )
        } else {
            kit.textEllipsized(c, storeLabel, padL, metaY, storeMaxW, UiGrid.TEXT_LABEL, kit.muted)
        }
        kit.textRight(c, rightStatusStr, padR, metaY, rightStatusW + 6f, UiGrid.TEXT_LABEL, rightStatusColor, true)

        // Row 4: Full cancel reason up to 2 lines OR compact action row
        if (cancelReasonLines.isNotEmpty()) {
            val crTop = metaY + 10f
            val crRect = RectF(padL, crTop, padR, crTop + cancelBoxH - 4f)
            kit.rounded(c, crRect, kit.dangerBorder, UiGrid.PILL_RADIUS)
            cancelReasonLines.forEachIndexed { idx, line ->
                kit.text(c, line, padL + 10f, crTop + 15f + idx * 15f, UiGrid.TEXT_LABEL, kit.danger, false)
            }
        } else if (hasActionRow) {
            val actionTop = metaY + 14f
            val actionBot = actionTop + 42f
            if (canCancel && canPay) {
                val cancelBtn = RectF(padL, actionTop, 136f, actionBot)
                drawDangerButton(c, cancelBtn, "Batalkan", hitKey = "buyerCancel:${order.id}")
                bounds.putVisible("buyerCancel:${order.id}", cancelBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)

                val payBtn = RectF(144f, actionTop, padR, actionBot)
                drawPrimaryButton(c, payBtn, "Bayar Sekarang", hitKey = "myOrderPaid:${order.id}")
                bounds.putVisible("myOrderPaid:${order.id}", payBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)
            } else if (canPay) {
                val payBtn = RectF(padL, actionTop, padR, actionBot)
                drawPrimaryButton(c, payBtn, "Bayar Sekarang", hitKey = "myOrderPaid:${order.id}")
                bounds.putVisible("myOrderPaid:${order.id}", payBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)
            } else if (canCancel) {
                val cancelBtn = RectF(padL, actionTop, padR, actionBot)
                drawDangerButton(c, cancelBtn, "Batalkan Pesanan", hitKey = "buyerCancel:${order.id}")
                bounds.putVisible("buyerCancel:${order.id}", cancelBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)
            } else if (canRate) {
                val existingRate = myOrderRatings[order.id]
                val rateBtn = RectF(padL, actionTop, padR, actionBot)
                kit.rounded(
                    c,
                    rateBtn,
                    if (existingRate != null) kit.card else kit.warnBox,
                    UiGrid.BTN_RADIUS,
                    if (existingRate != null) kit.border else kit.star,
                )
                val rateText = if (existingRate != null) {
                    "★ ${String.format(java.util.Locale.US, "%.1f", existingRate.ratingOverall)} · Ubah Rating"
                } else {
                    "Beri Rating Pesanan (1–5)"
                }
                kit.centerText(c, rateText, rateBtn, UiGrid.TEXT_LABEL, kit.star, true)
                press(c, "rateOrder:${order.id}", rateBtn, UiGrid.BTN_RADIUS)
                bounds.putVisible("rateOrder:${order.id}", rateBtn, topLimit = UiGrid.HEADER_H, bottomLimit = bottomClip)
            }
        }

        press(c, "buyerOrder:${order.id}", card, UiGrid.CARD_RADIUS)
    }

    val bodyHitBottom = if (hasActionRow) top + 90f + extraSummaryH else top + cardH
    bounds.putVisible(
        "buyerOrder:${order.id}",
        RectF(card.left, card.top, card.right, bodyHitBottom),
        topLimit = UiGrid.HEADER_H,
        bottomLimit = bottomClip,
    )
    return top + cardH
}

private fun JajaninView.drawOrderProgressTrack(
    c: Canvas,
    status: String,
    left: Float,
    right: Float,
    top: Float,
) {
    val stepLabels = listOf("Baru", "Diterima", "Siapkan", "Siap", "Selesai")
    val stage = when (status.lowercase()) {
        STATUS_PENDING -> 0
        STATUS_CONFIRMED -> 1
        STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> 2
        STATUS_READY -> 3
        STATUS_COMPLETED -> 4
        else -> -2
    }
    if (stage < 0) return

    val st = unifiedStatusStyle(kit, status)
    val segW = (right - left) / stepLabels.size
    val lineY = top + 10f
    val firstCx = left + segW / 2f
    val lastCx = right - segW / 2f
    kit.line(c, firstCx, lineY, lastCx, lineY, kit.divider)
    if (stage > 0) {
        val activeEndCx = left + segW * stage + segW / 2f
        kit.rect(c, firstCx, lineY - 1.5f, activeEndCx, lineY + 1.5f, st.accent)
    }

    stepLabels.forEachIndexed { idx, label ->
        val cx = left + segW * idx + segW / 2f
        val done = idx <= stage
        val current = idx == stage
        val r = if (current) 6f else 4.5f
        if (done) {
            kit.rounded(c, RectF(cx - r, lineY - r, cx + r, lineY + r), st.accent, r)
        } else {
            kit.rounded(c, RectF(cx - r, lineY - r, cx + r, lineY + r), kit.card, r, kit.border)
        }
        kit.centerText(
            c,
            label,
            RectF(cx - segW / 2f, top + 22f, cx + segW / 2f, top + 40f),
            12f,
            if (current) st.accent else if (done) kit.ink else kit.muted,
            current || done,
        )
    }
}
