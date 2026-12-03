package com.jajanin.app.feature.seller.orders

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.drawCenteredButtonWithArrow
import com.jajanin.app.core.ui.components.drawRedCalloutCard
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.components.drawUnifiedHeader
import com.jajanin.app.core.ui.components.drawUnifiedStatusBadge
import com.jajanin.app.core.ui.drawBitmapCenterCrop
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.ui.statusNextAction
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.core.util.formatRupiahLong
import com.jajanin.app.feature.seller.loadProductImage
import com.jajanin.app.feature.seller.sellerPill
import com.jajanin.app.feature.seller.sellerSurface

private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = 1.2f
    pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
}

internal fun JajaninView.drawAdminDetail(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val off = -scroll
    val order = adminDetailOrder
    val bottomClear = 74f

    when {
        order == null && adminDetailLoading -> {
            kit.centerText(c, "Memuat pesanan...", RectF(24f, 300f, 366f, 360f), UiGrid.TEXT_BODY, kit.muted)
            contentHeight = 0f
        }
        order == null && adminDetailError != null -> {
            kit.centerText(c, adminDetailError ?: "Gagal memuat pesanan.", RectF(24f, 280f, 366f, 350f), UiGrid.TEXT_BODY, kit.danger)
            val retry = RectF(120f, 368f, 270f, 416f)
            kit.rounded(c, retry, kit.blue, UiGrid.BTN_RADIUS)
            kit.centerText(c, "Muat ulang", retry, UiGrid.TEXT_BODY, Color.WHITE, true)
            bounds["adminRetry"] = RectF(retry)
            contentHeight = 0f
        }
        order == null -> {
            kit.centerText(c, "Pesanan tidak ditemukan.", RectF(24f, 300f, 366f, 360f), UiGrid.TEXT_BODY, kit.muted)
            contentHeight = 0f
        }
        else -> {
            val isCancelled = order.status.equals(STATUS_CANCELLED, ignoreCase = true)
            val bodySave = c.save()
            c.clipRect(0f, UiGrid.HEADER_H, w, h - bottomClear)

            var y = UiGrid.HEADER_H + UiGrid.GAP_MD + off

            if (adminDetailError != null) {
                y = drawRedCalloutCard(
                    c,
                    kit,
                    UiGrid.PAD,
                    y,
                    UiGrid.RIGHT,
                    "TERJADI KENDALA",
                    adminDetailError ?: "",
                ) + 12f
            }

            // 1. Header Pembeli & Kode Ambil + Lencana Status Konsisten
            kit.text(c, "KODE AMBIL", UiGrid.PAD, y + 12f, UiGrid.TEXT_LABEL, kit.muted, true)
            kit.text(c, "#${order.pickupCode}", UiGrid.PAD, y + 48f, 32f, kit.blue, true)

            drawUnifiedStatusBadge(c, kit, order.status, UiGrid.RIGHT, y + 12f, height = 26f)

            val (cleanBuyerName, buyerNis) = com.jajanin.app.data.repository.splitBuyerNameAndNis(order.buyerName)
            val buyerNameLines = kit.wrap(cleanBuyerName, 224f, UiGrid.TEXT_SUBTITLE, maxLines = 2, bold = true)
            val nameStep = 20f
            buyerNameLines.forEachIndexed { i, line ->
                kit.text(c, line, UiGrid.PAD, y + 72f + i * nameStep, UiGrid.TEXT_SUBTITLE, kit.ink, true)
            }
            val phone = order.buyerPhone.takeIf { it.isNotBlank() }
            val phoneLine = if (phone != null) "HP: ${displayPhone(phone)}" else "Nomor HP belum diisi"
            val buyerMetaText = buildList {
                if (!buyerNis.isNullOrBlank()) add("NIS $buyerNis")
                add(phoneLine)
                add("Masuk ${order.timeLabel}")
            }.joinToString(" · ")
            val buyerMetaLines = kit.wrap(buyerMetaText, 226f, UiGrid.TEXT_LABEL, maxLines = 2)
            val metaStartY = y + 72f + (buyerNameLines.size - 1).coerceAtLeast(0) * nameStep + 20f
            val metaStep = 16f
            buyerMetaLines.forEachIndexed { i, line ->
                kit.text(c, line, UiGrid.PAD, metaStartY + i * metaStep, UiGrid.TEXT_LABEL, kit.muted)
            }
            val metaBottomY = metaStartY + (buyerMetaLines.size - 1).coerceAtLeast(0) * metaStep + 8f

            val unreadForOrder = unreadChatByOrder[order.id] ?: 0
            val chatBtn = RectF(252f, y + 56f, UiGrid.RIGHT, y + 104f)
            kit.rounded(
                c,
                chatBtn,
                if (unreadForOrder > 0) kit.blue else kit.tint,
                UiGrid.BTN_RADIUS,
                if (unreadForOrder > 0) null else kit.blue,
            )
            val chatLabel = if (unreadForOrder > 0) "Chat ($unreadForOrder)" else "Chat Pembeli"
            kit.centerText(c, chatLabel, chatBtn, UiGrid.TEXT_LABEL, if (unreadForOrder > 0) Color.WHITE else kit.blue, true)
            press(c, "chatOrder:${order.id}", chatBtn, UiGrid.BTN_RADIUS)
            bounds.putVisible("chatOrder:${order.id}", chatBtn, topLimit = UiGrid.HEADER_H, bottomLimit = h - bottomClear)
            y = maxOf(y + 114f, metaBottomY + 12f)

            // 1b. Kartu Pembatalan Merah Berpadding Penuh ATAU Progress Steps
            if (isCancelled) {
                val cancelTitle = if (order.needsRefund) "DIBATALKAN · PERLU REFUND ADMIN" else "PESANAN DIBATALKAN"
                val cancelMsg = order.cancelReason.ifBlank { "Pesanan ini telah dibatalkan." }
                y = drawRedCalloutCard(c, kit, UiGrid.PAD, y, UiGrid.RIGHT, cancelTitle, cancelMsg) + 12f
            } else {
                val stepLabels = listOf("Baru", "Diterima", "Siapkan", "Siap", "Selesai")
                val stage = when (order.status.lowercase()) {
                    STATUS_PENDING -> 0
                    STATUS_CONFIRMED -> 1
                    STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> 2
                    STATUS_READY -> 3
                    STATUS_COMPLETED -> 4
                    else -> -1
                }
                val segW = UiGrid.WIDTH / stepLabels.size
                val trackY = y + 12f
                val firstCx = UiGrid.PAD + segW / 2f
                val lastCx = UiGrid.RIGHT - segW / 2f
                kit.line(c, firstCx, trackY, lastCx, trackY, kit.divider)
                if (stage > 0) {
                    kit.rect(c, firstCx, trackY - 1.5f, UiGrid.PAD + segW * stage + segW / 2f, trackY + 1.5f, kit.blue)
                }
                stepLabels.forEachIndexed { index, stepLabel ->
                    val cx = UiGrid.PAD + segW * index + segW / 2f
                    val done = stage >= 0 && index <= stage
                    val current = index == stage
                    val r = if (current) 6f else 4.5f
                    if (done) {
                        kit.rounded(c, RectF(cx - r, trackY - r, cx + r, trackY + r), kit.blue, r)
                    } else {
                        kit.rounded(c, RectF(cx - r, trackY - r, cx + r, trackY + r), kit.card, r, kit.border)
                    }
                    kit.centerText(
                        c, stepLabel,
                        RectF(cx - segW / 2f, y + 24f, cx + segW / 2f, y + 42f),
                        UiGrid.TEXT_LABEL, if (current) kit.blue else if (done) kit.ink else kit.muted, current || done,
                    )
                }
                y += 54f
            }

            // 2. Jadwal & Lokasi Pengambilan
            val roomNote = order.pickupRoom.takeIf { it.isNotBlank() }
            val schedH = if (roomNote != null) 66f else 44f
            val schedRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + schedH)
            val isPo = order.isPreOrder
            kit.rounded(
                c,
                schedRect,
                if (isPo) kit.warnBox else kit.tint,
                UiGrid.CARD_RADIUS,
                if (isPo) kit.star else kit.border,
            )
            kit.text(c, "JADWAL AMBIL", 30f, y + 26f, UiGrid.TEXT_LABEL, kit.muted, true)
            kit.textRight(
                c,
                order.pickupScheduleLabel,
                360f,
                y + 26f,
                210f,
                UiGrid.TEXT_LABEL,
                if (isPo) kit.star else kit.blue,
                true,
            )
            if (roomNote != null) {
                kit.text(c, "RUANGAN", 30f, y + 50f, UiGrid.TEXT_LABEL, kit.muted, true)
                kit.textRight(c, roomNote, 360f, y + 50f, 200f, UiGrid.TEXT_LABEL, kit.ink, true)
            }
            y += schedH + 12f

            // 2b. Sorotan Produk Utama & Varian
            val primaryItem = order.items.firstOrNull()
            if (primaryItem != null) {
                val matchedProd = resolveOrderItemProduct(primaryItem.menuItemId, primaryItem.displayBaseName)
                val isConfirmedHighlight = order.status.equals(STATUS_CONFIRMED, ignoreCase = true) ||
                    order.status.equals(STATUS_PREPARING, ignoreCase = true) ||
                    order.status.equals(STATUS_PROCESSING_LEGACY, ignoreCase = true)

                val extraItems = (order.items.size - 1).coerceAtLeast(0)
                val mainHeadline = if (extraItems > 0) {
                    "${primaryItem.quantity}× ${primaryItem.displayBaseName} (+$extraItems menu lain)"
                } else {
                    "${primaryItem.quantity}× ${primaryItem.displayBaseName}"
                }
                val headlineLines = kit.wrap(mainHeadline, 258f, UiGrid.TEXT_BODY, maxLines = 2, bold = true)
                val primaryVariant = primaryItem.resolvedVariantLabel
                val variantLines = if (primaryVariant.isNotBlank()) {
                    kit.wrap(primaryVariant, 258f, UiGrid.TEXT_LABEL, maxLines = 3, bold = true)
                } else {
                    emptyList()
                }
                val headlineStartRelY = 44f
                val headlineStep = 18f
                val variantStep = 16f
                val afterHeadlineRelY = headlineStartRelY + (headlineLines.size - 1).coerceAtLeast(0) * headlineStep
                val variantStartRelY = afterHeadlineRelY + 18f
                val metaRelY = if (variantLines.isNotEmpty()) {
                    variantStartRelY + (variantLines.size - 1) * variantStep + 18f
                } else {
                    afterHeadlineRelY + 18f
                }
                val prodBannerH = maxOf(86f, metaRelY + 16f)
                val prodBanner = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + prodBannerH)
                kit.rounded(
                    c,
                    prodBanner,
                    if (isConfirmedHighlight) kit.tint else kit.card,
                    UiGrid.CARD_RADIUS,
                    if (isConfirmedHighlight) kit.blue else kit.border,
                )

                val pThumbTop = y + ((prodBannerH - 56f) / 2f).coerceAtLeast(14f)
                val pThumb = RectF(30f, pThumbTop, 86f, pThumbTop + 56f)
                val pUrl = matchedProd?.imageUrl?.takeIf { it.startsWith("https://") }
                val pBmp = pUrl?.let { ProductImageCache.images[it] }
                if (pBmp != null) {
                    drawBitmapCenterCrop(c, pBmp, pThumb, 8f)
                } else {
                    kit.rounded(c, pThumb, kit.tint, 8f)
                    val initChar = primaryItem.displayBaseName.firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                    kit.centerText(c, initChar, pThumb, 18f, kit.blue, true)
                    if (pUrl != null) activity()?.loadProductImage(pUrl)
                }

                val bannerTag = if (order.status.equals(STATUS_CONFIRMED, ignoreCase = true)) {
                    "PRODUK PESANAN · DIKONFIRMASI"
                } else {
                    "PRODUK YANG DIBELI"
                }
                kit.textEllipsized(c, bannerTag, 98f, y + 24f, 260f, UiGrid.TEXT_LABEL, kit.blue, true)

                headlineLines.forEachIndexed { idx, line ->
                    kit.text(c, line, 98f, y + headlineStartRelY + idx * headlineStep, UiGrid.TEXT_BODY, kit.ink, true)
                }
                variantLines.forEachIndexed { idx, line ->
                    kit.text(c, line, 98f, y + variantStartRelY + idx * variantStep, UiGrid.TEXT_LABEL, kit.blue, true)
                }

                val stockMeta = matchedProd?.stock?.let { "Sisa stok etalase: $it porsi" }
                    ?: "Subtotal: ${formatRupiahLong(primaryItem.unitPriceIdr.toLong() * primaryItem.quantity.toLong())}"
                kit.textEllipsized(c, stockMeta, 98f, y + metaRelY, 260f, UiGrid.TEXT_LABEL, kit.muted)

                y += prodBannerH + 12f
            }

            // 3. Struk Rincian Item + Total
            data class ReceiptItemLayout(
                val item: com.jajanin.app.data.repository.OrderItemRow,
                val subtotal: String,
                val subtotalW: Float,
                val titleLines: List<String>,
                val variantLines: List<String>,
                val variantStartRelY: Float,
                val priceRelY: Float,
                val rowH: Float,
            )
            val titleStep = 18f
            val varStep = 16f
            val receiptLayouts = order.items.map { item ->
                val subtotal = formatRupiahLong(item.unitPriceIdr.toLong() * item.quantity.toLong())
                val subtotalW = kit.measure(subtotal, UiGrid.TEXT_BODY, true)
                val textMaxW = (358f - subtotalW - 12f - 76f).coerceAtLeast(140f)
                val titleLines = kit.wrap("${item.quantity}× ${item.displayBaseName}", textMaxW, UiGrid.TEXT_BODY, maxLines = 3, bold = true)
                    .ifEmpty { listOf("${item.quantity}× ${item.displayBaseName}") }
                val variant = item.resolvedVariantLabel
                val variantLines = if (variant.isNotBlank()) {
                    kit.wrap(variant, textMaxW, UiGrid.TEXT_LABEL, maxLines = 4, bold = true)
                } else {
                    emptyList()
                }
                val titleEndRelY = 20f + (titleLines.size - 1) * titleStep
                val variantStartRelY = titleEndRelY + 17f
                val priceRelY = if (variantLines.isNotEmpty()) {
                    variantStartRelY + (variantLines.size - 1) * varStep + 16f
                } else {
                    titleEndRelY + 17f
                }
                val rowH = maxOf(54f, priceRelY + 14f)
                ReceiptItemLayout(item, subtotal, subtotalW, titleLines, variantLines, variantStartRelY, priceRelY, rowH)
            }
            val itemsH = if (receiptLayouts.isEmpty()) 44f else receiptLayouts.sumOf { it.rowH.toDouble() }.toFloat()
            val receiptTop = y
            val receiptBottom = receiptTop + 38f + itemsH + 56f
            sellerSurface(c, RectF(UiGrid.PAD, receiptTop, UiGrid.RIGHT, receiptBottom))

            kit.text(c, "RINCIAN PESANAN (${order.itemCount} ITEM)", 30f, receiptTop + 26f, UiGrid.TEXT_LABEL, kit.muted, true)

            var iy = receiptTop + 38f
            if (receiptLayouts.isEmpty()) {
                kit.text(c, "Tidak ada rincian item.", 30f, iy + 22f, UiGrid.TEXT_BODY, kit.muted)
            } else {
                receiptLayouts.forEachIndexed { index, row ->
                    val item = row.item
                    val itemProd = resolveOrderItemProduct(item.menuItemId, item.displayBaseName)
                    val rowThumb = RectF(30f, iy + 8f, 66f, iy + 44f)
                    val rowUrl = itemProd?.imageUrl?.takeIf { it.startsWith("https://") }
                    val rowBmp = rowUrl?.let { ProductImageCache.images[it] }
                    if (rowBmp != null) {
                        drawBitmapCenterCrop(c, rowBmp, rowThumb, 6f)
                    } else {
                        kit.rounded(c, rowThumb, kit.tint, 6f)
                        val ch = item.displayBaseName.firstOrNull()?.uppercaseChar()?.toString() ?: "M"
                        kit.centerText(c, ch, rowThumb, UiGrid.TEXT_BODY, kit.blue, true)
                        if (rowUrl != null) activity()?.loadProductImage(rowUrl)
                    }

                    row.titleLines.forEachIndexed { lIdx, line ->
                        kit.text(c, line, 76f, iy + 20f + lIdx * titleStep, UiGrid.TEXT_BODY, kit.ink, true)
                    }
                    row.variantLines.forEachIndexed { lIdx, line ->
                        kit.text(c, line, 76f, iy + row.variantStartRelY + lIdx * varStep, UiGrid.TEXT_LABEL, kit.blue, true)
                    }
                    kit.text(
                        c, "@${formatRupiah(item.unitPriceIdr)}", 76f, iy + row.priceRelY,
                        UiGrid.TEXT_LABEL, kit.muted,
                    )
                    kit.textRight(c, row.subtotal, 360f, iy + 20f, row.subtotalW + 16f, UiGrid.TEXT_BODY, kit.ink, true)
                    if (index < receiptLayouts.lastIndex) {
                        kit.line(c, 76f, iy + row.rowH - 1f, 360f, iy + row.rowH - 1f, kit.divider)
                    }
                    iy += row.rowH
                }
            }

            val dashY = receiptBottom - 48f
            dashedPaint.color = kit.divider
            c.drawLine(28f, dashY, 362f, dashY, dashedPaint)

            kit.text(c, "Total Pembayaran", 30f, receiptBottom - 18f, UiGrid.TEXT_BODY, kit.ink, true)
            kit.textRight(c, formatRupiah(order.totalIdr), 360f, receiptBottom - 17f, 180f, 16f, kit.blue, true)

            y = receiptBottom + 14f

            // 4. Status Pembayaran & Midtrans
            val isCash = order.paymentMethod == "cash"
            val proofUrl = order.paymentProofUrl.takeIf { it.isNotBlank() }
            val hasProof = !isCash && proofUrl != null
            val needsAction = !isCancelled && isCash && order.paymentStatus == "unpaid"
            val effectiveDeadline = order.effectiveDeadlineIso
            val qrisRemSec = if (!isCash && !isCancelled && (order.paymentStatus == "unpaid" || order.paymentStatus == "rejected" || order.paymentStatus == "waiting_verification")) {
                com.jajanin.app.data.repository.remainingPaymentSeconds(effectiveDeadline)
            } else {
                null
            }
            if (qrisRemSec != null && qrisRemSec > 0L && currentScreen == com.jajanin.app.core.navigation.Screen.ADMIN_DETAIL) {
                postInvalidateDelayed(1000)
            }
            val hint = when {
                isCancelled -> "Pesanan dibatalkan · stok yang sempat terpotong otomatis dikembalikan."
                order.paymentStatus == "paid" -> if (isCash) "Pembayaran tunai telah ditandai lunas." else "Lunas otomatis via Midtrans Sandbox · Masuk ke saldo warung."
                qrisRemSec != null && qrisRemSec <= 0L -> "Batas waktu bayar habis · dibatalkan otomatis."
                qrisRemSec != null -> "Menunggu pembayaran Midtrans (${com.jajanin.app.data.repository.formatCountdownMmSs(qrisRemSec)}) · Stok dipotong saat memesan & dilepas jika batal."
                else -> "Menunggu pembayaran · Batas bayar 24 jam."
            }
            val hintLines = if (needsAction) emptyList() else kit.wrap(hint, 326f, UiGrid.TEXT_LABEL, maxLines = 3)
            val proofStripH = if (hasProof) 66f else 0f
            val basePayH = if (needsAction) 118f else maxOf(78f, 48f + hintLines.size * 16f + 12f)
            val payH = basePayH + proofStripH
            val payCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + payH)
            sellerSurface(c, payCard)

            kit.textEllipsized(
                c, if (isCash) "Pembayaran Tunai" else "Pembayaran Midtrans",
                30f, y + 28f, 210f, UiGrid.TEXT_BODY, kit.ink, true,
            )
            val payLabel = paymentLabelFor(order.paymentStatus)
            sellerPill(
                c, payLabel, 360f, y + 24f,
                paymentSoft(order.paymentStatus), paymentColor(order.paymentStatus),
                height = 24f, size = UiGrid.TEXT_LABEL,
            )

            var innerY = y + 52f
            if (proofUrl != null && !isCash) {
                val strip = RectF(30f, y + 44f, 360f, y + 100f)
                kit.rounded(c, strip, kit.bg, 8f, kit.blue)
                val thumb = RectF(36f, y + 50f, 80f, y + 94f)
                kit.rounded(c, thumb, kit.card, 6f, kit.border)
                val bmp = ProductImageCache.images[proofUrl]
                if (bmp != null) {
                    drawBitmapCenterCrop(c, bmp, thumb, 6f)
                } else {
                    kit.centerText(c, "Foto", thumb, UiGrid.TEXT_LABEL, kit.muted)
                    activity()?.loadProductImage(proofUrl)
                }
                kit.textEllipsized(c, "Lampiran Bukti", 90f, y + 68f, 185f, UiGrid.TEXT_LABEL, kit.ink, true)
                kit.textEllipsized(c, "Ketuk untuk melihat lampiran", 90f, y + 86f, 185f, UiGrid.TEXT_LABEL, kit.muted)
                drawTrailingActionWithArrow(c, "Lihat", 348f, y + 76f, UiGrid.TEXT_LABEL, kit.blue)
                press(c, "viewProof:${order.id}", strip, 8f)
                bounds.putVisible("viewProof:${order.id}", strip, topLimit = UiGrid.HEADER_H, bottomLimit = h - bottomClear)
                innerY = y + 114f
            }

            if (isCash && !isCancelled && order.paymentStatus == "unpaid") {
                kit.textEllipsized(
                    c, "Tandai lunas setelah pembeli menyerahkan uang tunai.",
                    30f, innerY, 326f, UiGrid.TEXT_LABEL, kit.muted,
                )
                val paidBtn = RectF(30f, innerY + 12f, 360f, innerY + 56f)
                kit.rounded(c, paidBtn, kit.successSoft, UiGrid.BTN_RADIUS, kit.success)
                kit.centerText(c, "Tandai Sudah Dibayar Lunas", paidBtn, UiGrid.TEXT_BODY, kit.success, true)
                press(c, "payPaid:${order.id}", paidBtn, UiGrid.BTN_RADIUS)
                bounds.putVisible("payPaid:${order.id}", paidBtn, topLimit = UiGrid.HEADER_H, bottomLimit = h - bottomClear)
            } else {
                hintLines.forEachIndexed { idx, line ->
                    kit.text(c, line, 30f, innerY + idx * 16f, UiGrid.TEXT_LABEL, kit.muted)
                }
            }

            var endPayY = y + payH
            if (!isCancelled && !com.jajanin.app.core.ui.isTerminalStatus(order.status) && !com.jajanin.app.data.repository.sellerCanCancelOrder(order)) {
                val lockBannerText = when {
                    order.paymentStatus.equals("paid", ignoreCase = true) ->
                        "Pesanan terkunci · pembayaran sudah lunas, penjual tidak bisa membatalkan."
                    order.status.equals(STATUS_READY, ignoreCase = true) ->
                        "Pesanan sudah siap diambil dan tidak dapat dibatalkan."
                    else ->
                        "Pembayaran Midtrans sedang diproses, penjual tidak dapat membatalkan pesanan."
                }
                val lockLines = kit.wrap(lockBannerText, 326f, UiGrid.TEXT_LABEL, maxLines = 3, bold = true)
                val lockLineH = 16f
                val lockH = maxOf(46f, 16f + lockLines.size * lockLineH + 10f)
                val lockBanner = RectF(UiGrid.PAD, endPayY + 12f, UiGrid.RIGHT, endPayY + 12f + lockH)
                kit.rounded(c, lockBanner, kit.warnBox, UiGrid.CARD_RADIUS, kit.star)
                val lockTextTop = lockBanner.top + 24f
                lockLines.forEachIndexed { idx, line ->
                    kit.text(c, line, 30f, lockTextTop + idx * lockLineH, UiGrid.TEXT_LABEL, kit.star, true)
                }
                endPayY = lockBanner.bottom
            }

            c.restoreToCount(bodySave)
            contentHeight = (endPayY - off) + 28f
        }
    }

    // Sticky Bottom Action Bar (48dp touch height, aman dari overflow teks)
    val next = statusNextAction(order?.status ?: "")
    if (next != null && order != null) {
        kit.rect(c, 0f, h - 72f, w, h, kit.bg)
        kit.line(c, 0f, h - 72f, w, h - 72f, kit.divider)
        val canCancel = com.jajanin.app.data.repository.sellerCanCancelOrder(order)
        if (canCancel) {
            val cancelBtn = RectF(UiGrid.PAD, h - 60f, 128f, h - 12f)
            kit.rounded(c, cancelBtn, kit.dangerBorder, UiGrid.BTN_RADIUS, kit.danger)
            kit.centerText(c, "Batalkan", cancelBtn, UiGrid.TEXT_BODY, kit.danger, true)
            press(c, "adminCancel:${order.id}", cancelBtn, UiGrid.BTN_RADIUS)
            bounds["adminCancel:${order.id}"] = RectF(cancelBtn)
        }

        val ctaLeft = if (canCancel) 136f else UiGrid.PAD
        val cta = RectF(ctaLeft, h - 60f, UiGrid.RIGHT, h - 12f)
        val lockReason = com.jajanin.app.data.repository.sellerPoAdvanceBlockReason(order, next.second)
        if (lockReason != null) {
            val needsQrisFirst = order.paymentMethod.equals("qris", ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val needsCashPaid = next.second.equals(STATUS_COMPLETED, ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val lockedLabel = when {
                needsQrisFirst -> "Tunggu Bayar Midtrans"
                needsCashPaid -> "Tandai Lunas Dulu"
                order.pickupDate.isNotBlank() && order.pickupDate > com.jajanin.app.data.repository.OrderRepository.todayWibDateString() ->
                    "Terkunci s/d ${com.jajanin.app.data.repository.formatShortIdDate(order.pickupDate)}"
                else -> "Terkunci"
            }
            kit.rounded(c, cta, kit.warnBox, UiGrid.BTN_RADIUS, kit.star)
            kit.centerText(c, lockedLabel, cta, UiGrid.TEXT_LABEL, kit.star, true)
            bounds["adminSet:${next.second}"] = RectF(cta)
        } else {
            kit.rounded(c, cta, kit.blue, UiGrid.BTN_RADIUS)
            drawCenteredButtonWithArrow(c, next.first, cta, UiGrid.TEXT_BODY, Color.WHITE)
            press(c, "adminSet:${next.second}", cta, UiGrid.BTN_RADIUS)
            bounds["adminSet:${next.second}"] = RectF(cta)
        }
    } else if (order != null) {
        kit.rect(c, 0f, h - 72f, w, h, kit.bg)
        kit.line(c, 0f, h - 72f, w, h - 72f, kit.divider)
        val terminal = order.status.lowercase() == STATUS_CANCELLED
        val statusCard = RectF(UiGrid.PAD, h - 60f, UiGrid.RIGHT, h - 12f)
        kit.rounded(
            c,
            statusCard,
            if (terminal) kit.dangerBorder else kit.successSoft,
            UiGrid.BTN_RADIUS,
            if (terminal) kit.danger else kit.success,
        )
        val conciseLabel = if (terminal) {
            if (order.needsRefund) "Pesanan Dibatalkan · Perlu Refund" else "Pesanan Dibatalkan"
        } else {
            "Pesanan Selesai"
        }
        kit.centerText(
            c,
            conciseLabel,
            statusCard,
            UiGrid.TEXT_BODY,
            if (terminal) kit.danger else kit.success,
            true,
        )
    }

    drawUnifiedHeader(c, title = "Detail Pesanan", showBack = true)
}

private fun displayPhone(raw: String): String =
    if (raw.startsWith("+62")) "0" + raw.removePrefix("+62") else raw

private fun paymentLabelFor(status: String): String = when (status.lowercase()) {
    "paid" -> "Lunas"
    "waiting_verification" -> "Verifikasi bukti"
    "rejected" -> "Ditolak"
    else -> "Belum bayar"
}

private fun JajaninView.paymentColor(status: String): Int = when (status.lowercase()) {
    "paid" -> kit.success
    "waiting_verification" -> kit.star
    "rejected" -> kit.danger
    else -> kit.muted
}

private fun JajaninView.paymentSoft(status: String): Int = when (status.lowercase()) {
    "paid" -> kit.successSoft
    "waiting_verification" -> kit.warnBox
    "rejected" -> kit.dangerBorder
    else -> kit.bg
}
