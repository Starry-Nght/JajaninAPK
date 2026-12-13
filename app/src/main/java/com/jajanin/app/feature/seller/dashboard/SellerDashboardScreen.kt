package com.jajanin.app.feature.seller.dashboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.FloatNavItem
import com.jajanin.app.core.ui.GLASS_MARGIN
import com.jajanin.app.core.ui.GLASS_TOP_OFFSET
import com.jajanin.app.core.ui.NavVariant
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.adminActionableCount
import com.jajanin.app.core.ui.components.drawCenteredButtonWithArrow
import com.jajanin.app.core.ui.drawFloatingNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.navBadge
import com.jajanin.app.core.ui.paymentLabel
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.ui.statusLabel
import com.jajanin.app.core.ui.statusNextAction
import com.jajanin.app.core.ui.withPressScale
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.core.util.formatRupiahLong
import com.jajanin.app.core.util.statusSortOrder
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.OrderRepository
import com.jajanin.app.data.repository.formatCalendarShortChip
import com.jajanin.app.data.repository.formatShortIdDate
import com.jajanin.app.data.repository.sellerPoAdvanceBlockReason
import com.jajanin.app.feature.seller.SellerTokens
import com.jajanin.app.feature.seller.loadProductImage
import com.jajanin.app.feature.seller.sellerDivider
import com.jajanin.app.feature.seller.sellerDot
import com.jajanin.app.feature.seller.sellerPill
import com.jajanin.app.feature.seller.sellerSection
import com.jajanin.app.feature.seller.sellerSurface
import com.jajanin.app.feature.seller.sellerSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val adminDateFormat = SimpleDateFormat("EEEE, d MMM yyyy", Locale.forLanguageTag("id"))
private val fabPlusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeWidth = 2.6f
}

private const val HEADER_H = 64f
private const val NAV_CLEAR = GLASS_TOP_OFFSET + 8f
private const val FAB_SIZE = 56f
private const val FAB_BOTTOM_GAP = 14f

internal fun JajaninView.drawAdminNav(c: Canvas, w: Float, h: Float, active: String) {
    drawFloatingNav(
        c, w, h,
        listOf(
            FloatNavItem("Dashboard", "grid", true),
            FloatNavItem("Pesanan", "receipt", true),
            FloatNavItem("Chat", "chat", true),
            FloatNavItem("Notifikasi", "bell", true),
            FloatNavItem("Profil", "person", true),
        ),
        active,
        "stab:",
        variant = NavVariant.STANDARD,
    )
    val notifCount = adminActionableCount()
    if (unreadChatTotal > 0) {
        navBadge(index = 2, count = unreadChatTotal)
    } else if (notifCount > 0) {
        navBadge(index = 3, count = notifCount)
    }
    drawSellerProductFab(c, w, h)
}

/** Tombol aksi mengambang (+ Produk) di kanan bawah atas dock penjual. */
private fun JajaninView.drawSellerProductFab(c: Canvas, w: Float, h: Float) {
    val fabRight = w - GLASS_MARGIN - 2f
    val fabLeft = fabRight - FAB_SIZE
    val fabBottom = h - GLASS_TOP_OFFSET - FAB_BOTTOM_GAP
    val fabTop = fabBottom - FAB_SIZE
    val fab = RectF(fabLeft, fabTop, fabRight, fabBottom)
    val radius = FAB_SIZE / 2f

    c.save()
    c.translate(-slideX, 0f)

    // Bayangan lembut dua lapis agar tombol terasa mengambang di atas konten & dock
    val shadowNear = RectF(fab.left, fab.top + 2f, fab.right, fab.bottom + 3f)
    val shadowFar = RectF(fab.left, fab.top + 5f, fab.right, fab.bottom + 7f)
    kit.rounded(c, shadowFar, if (kit.isDark) Color.argb(64, 0, 0, 0) else Color.argb(26, 0, 50, 140), radius)
    kit.rounded(c, shadowNear, if (kit.isDark) Color.argb(88, 0, 0, 0) else Color.argb(40, 0, 60, 160), radius)

    val fabColor = if (kit.isDark) Color.rgb(24, 118, 242) else kit.blue
    val rimColor = Color.argb(if (kit.isDark) 78 else 56, 255, 255, 255)
    kit.rounded(c, fab, fabColor, radius, rimColor)
    press(c, "stab:Produk", fab, radius)

    val cx = fab.centerX()
    val cy = fab.centerY()
    val arm = 8.5f
    c.drawLine(cx - arm, cy, cx + arm, cy, fabPlusPaint)
    c.drawLine(cx, cy - arm, cx, cy + arm, fabPlusPaint)

    c.restore()

    bounds["stab:Produk"] = fab
}

internal fun JajaninView.drawAdminDashboard(c: Canvas, w: Float, h: Float) {
    if (pendingScrollToOrders) {
        pendingScrollToOrders = false
        sellerTab = "Pesanan"
        scroll = 0f
    }

    if (sellerTab == "Pesanan") {
        drawSellerOrdersBoard(c, w, h)
        return
    }

    c.drawColor(kit.bg)
    val today = adminOrders
    val pending = today.count { it.status.equals(STATUS_PENDING, true) }
    val confirmed = today.count { it.status.equals(STATUS_CONFIRMED, true) }
    val preparing = today.count {
        it.status.equals(STATUS_PREPARING, true) || it.status.equals(STATUS_PROCESSING_LEGACY, true)
    }
    val ready = today.count { it.status.equals(STATUS_READY, true) }
    val todayStrRevenue = OrderRepository.todayWibDateString()
    val completed = today.count {
        it.status.equals(STATUS_COMPLETED, true) &&
            (it.pickupDate.isBlank() || it.pickupDate == todayStrRevenue)
    }
    val nonCancelledCount = today.count { !it.status.equals(STATUS_CANCELLED, true) }
    val active = pending + confirmed + preparing + ready
    val revenue = SellerRevenueCalculator.computeTodayRevenueIdr(today, todayStrRevenue)

    val off = -scroll
    val bottomLimit = h - NAV_CLEAR
    fun visible(top: Float, bottom: Float) = bottom >= HEADER_H && top <= bottomLimit

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = 78f + off

    val nowMs = android.os.SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    motion.sellerDashboardStagger.triggerIfChanged(if (today.isEmpty()) "empty" else "loaded:dash", nowMs)

    // 1. Open Editorial Revenue & Queue Capacity Section (Rolling numbers for revenue & counters)
    if (visible(y, y + 76f)) {
        kit.text(c, "Omzet hari ini", 20f, y + 12f, 11f, kit.muted, true)
        val revText = formatRupiahLong(revenue)
        var revSize = 28f
        while (revSize > 18f && kit.measure(revText, revSize, true) > 220f) {
            revSize -= 1f
        }
        motion.drawRollingText(
            c = c,
            key = "admin_rev_today",
            value = revenue,
            formatted = revText,
            x = 20f,
            baselineY = y + 44f,
            textSize = revSize,
            color = kit.ink,
            bold = true,
            nowMs = nowMs,
            reducedMotion = reduced,
        )
        kit.text(c, "$completed selesai  ·  $nonCancelledCount total pesanan", 20f, y + 64f, 11f, kit.muted)

        // Vertical divider + Active Orders & Pre-Order Breakdown (tanpa batas 10 maks)
        val todayStr = OrderRepository.todayWibDateString()
        val activeOrders = today.filter { !isTerminalStatus(it.status) }
        val poActive = activeOrders.count { it.isPreOrder && (it.pickupDate.isBlank() || it.pickupDate > todayStr) }
        val todayActive = (activeOrders.size - poActive).coerceAtLeast(0)
        kit.line(c, 246f, y + 4f, 246f, y + 66f, kit.divider)
        kit.text(c, "Pesanan aktif", 260f, y + 12f, 11f, kit.muted, true)
        motion.drawRollingText(
            c = c,
            key = "admin_active_cnt",
            value = active.toLong(),
            formatted = "$active",
            x = 260f,
            baselineY = y + 42f,
            textSize = 24f,
            color = kit.blue,
            bold = true,
            nowMs = nowMs,
            reducedMotion = reduced,
        )
        val activeW = kit.measure("$active", 24f, true)
        kit.text(c, "aktif", 260f + activeW + 5f, y + 40f, 11f, kit.muted, true)
        kit.textEllipsized(
            c,
            "$todayActive hari ini · $poActive PO",
            260f,
            y + 62f,
            110f,
            10f,
            if (poActive > 0) Color.rgb(183, 116, 0) else kit.muted,
            poActive > 0,
        )
    }
    y += 78f

    // 2. Interactive 4-Stage Pipeline Strip (Tap any stage to open Pesanan filtered to that status)
    val pipeRect = RectF(20f, y, 370f, y + 54f)
    if (visible(pipeRect.top, pipeRect.bottom)) {
        sellerSurface(c, pipeRect)
        val colW = SellerTokens.WIDTH / 4f
        val stages = listOf(
            Triple("Baru", pending, kit.star),
            Triple("Disiapkan", confirmed + preparing, kit.blue),
            Triple("Siap", ready, kit.success),
            Triple("Selesai", completed, kit.muted),
        )
        stages.forEachIndexed { idx, (label, count, color) ->
            val left = 20f + idx * colW
            val cell = RectF(left, y, left + colW, y + 54f)
            if (idx > 0) kit.line(c, left, y + 8f, left, y + 46f, kit.divider)
            motion.drawRollingText(
                c = c,
                key = "admin_pipe_$idx",
                value = count.toLong(),
                formatted = count.toString(),
                x = left + 14f,
                baselineY = y + 25f,
                textSize = 18f,
                color = kit.ink,
                bold = true,
                nowMs = nowMs,
                reducedMotion = reduced,
            )
            sellerDot(c, left + 17f, y + 40f, color, 3f)
            kit.textEllipsized(c, label, left + 24f, y + 43.5f, colW - 28f, 10f, kit.muted, true)
            press(c, "sellerPipeline:$label", cell, 8f)
            bounds.putVisible("sellerPipeline:$label", cell, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }
    }
    y += 72f

    // 3. Active Orders Queue ("PESANAN AKTIF") — Tampilkan semua pesanan berjalan sampai Selesai/Dibatalkan
    val urgentOrders = today.filter {
        !isTerminalStatus(it.status)
    }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.createdAt }))

    if (urgentOrders.isNotEmpty()) {
        if (visible(y, y + 20f)) {
            sellerSection(
                c,
                "Pesanan aktif (${urgentOrders.size})",
                y + 12f,
                trailing = "Semua pesanan",
                trailingColor = kit.blue,
                trailingArrow = true,
            )
            bounds.putVisible(
                "sellerPipeline:Semua",
                RectF(250f, y - 4f, 370f, y + 20f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit
            )
        }
        y += 20f

        val shownUrgent = urgentOrders.take(5)
        shownUrgent.forEachIndexed { idx, order ->
            val summaryLines = kit.wrap("${order.itemCount} item · ${order.itemsSummary}", 280f, 11.5f, maxLines = 3, bold = true)
                .ifEmpty { listOf("${order.itemCount} item") }
            val extraH = ((summaryLines.size - 1).coerceAtLeast(0)) * 14.5f
            val rowH = 112f + extraH
            val stagger = motion.sellerDashboardStagger.sample(idx, nowMs, reduced)
            motion.requestFrameIf(stagger.isAnimating)
            if (visible(y + stagger.offsetY, y + rowH + stagger.offsetY)) {
                val save = if (stagger.alpha < 0.995f) {
                    c.saveLayerAlpha(null, (stagger.alpha * 255f).toInt().coerceIn(0, 255))
                } else {
                    c.save()
                }
                if (stagger.offsetY != 0f) c.translate(0f, stagger.offsetY)
                withPressScale(c, "adminOrder:${order.id}", RectF(20f, y, 370f, y + rowH)) {
                    drawCompactOrderRow(c, order, summaryLines, extraH, y, rowH, bottomLimit)
                }
                c.restoreToCount(save)
            }
            y += rowH + 8f
        }
        y += 12f
    }

    // 4. Etalase Menu Warung (Open Hairline-Divided Product Rows — No Individual Boxes)
    val shownProducts = sellerProducts
    if (visible(y, y + 22f)) {
        sellerSection(c, "Etalase menu (${shownProducts.size})", y + 13f)
        val addLabel = "+ Tambah Produk"
        val addW = kit.measure(addLabel, 11f, true)
        kit.text(c, addLabel, 370f - addW, y + 13f, 11f, kit.blue, true)
        bounds.putVisible(
            "productAdd",
            RectF(370f - addW - 12f, y - 6f, 370f, y + 22f),
            topLimit = HEADER_H,
            bottomLimit = bottomLimit
        )
    }
    y += 22f

    if (shownProducts.isEmpty()) {
        val emptyRect = RectF(20f, y, 370f, y + 96f)
        if (visible(emptyRect.top, emptyRect.bottom)) {
            sellerSurface(c, emptyRect)
            drawIcon(c, "box", 42f, y + 34f, 20f, kit.blue)
            kit.text(c, "Belum ada menu di etalase", 64f, y + 32f, 13f, kit.ink, true)
            kit.textEllipsized(c, "Tambahkan produk pertama agar pembeli bisa memesan.", 64f, y + 50f, 290f, 11f, kit.muted)
            val addBtn = RectF(64f, y + 60f, 184f, y + 86f)
            kit.rounded(c, addBtn, kit.tint, 6f)
            kit.centerText(c, "+ Tambah Produk", addBtn, 11f, kit.blue, true)
            bounds.putVisible("productAdd", addBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }
        y += 108f
    } else {
        val productRowH = 104f
        if (visible(y, y + 4f)) {
            kit.line(c, 20f, y, 370f, y, kit.divider)
        }
        shownProducts.forEachIndexed { index, product ->
            val rowTop = y + index * productRowH
            if (visible(rowTop, rowTop + productRowH)) {
                drawCleanSellerProductRow(
                    c = c,
                    product = product,
                    inv = sellerInventory[product.id],
                    top = rowTop,
                    height = productRowH,
                    bottomLimit = bottomLimit,
                    last = index == shownProducts.lastIndex
                )
            }
        }
        y += shownProducts.size * productRowH + 16f
    }

    c.restoreToCount(bodySave)

    contentHeight = (y - off) + FAB_SIZE + FAB_BOTTOM_GAP + 8f

    drawSellerTopHeader(
        c,
        title = myStallName.takeIf { it.isNotBlank() } ?: "Dashboard Warung",
        subtitle = adminDateFormat.format(Date())
    )
    drawAdminNav(c, w, h, "Dashboard")

    if (adminNotifOpen || motion.adminNotifSheet.progress > 0.005f) {
        drawNotifPanel(c, w, h, today)
    }
}

/**
 * Dedicated Kitchen Display / POS Order Board when Seller selects the "Pesanan" tab.
 */
private fun JajaninView.drawSellerOrdersBoard(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val today = adminOrders
    val pending = today.count { it.status.equals(STATUS_PENDING, true) }
    val confirmed = today.count { it.status.equals(STATUS_CONFIRMED, true) }
    val preparing = today.count {
        it.status.equals(STATUS_PREPARING, true) || it.status.equals(STATUS_PROCESSING_LEGACY, true)
    }
    val ready = today.count { it.status.equals(STATUS_READY, true) }
    val completed = today.count { it.status.equals(STATUS_COMPLETED, true) }
    val active = pending + confirmed + preparing + ready

    val todayStr = OrderRepository.todayWibDateString()
    val poCount = today.count { it.isPreOrder && (it.pickupDate.isBlank() || it.pickupDate > todayStr) }
    val sameDayCount = (today.size - poCount).coerceAtLeast(0)

    val filtered = today.filter { order ->
        val s = order.status.lowercase()
        val statusOk = when (adminFilter) {
            "Baru" -> s == STATUS_PENDING
            "Disiapkan" -> s == STATUS_CONFIRMED || s == STATUS_PREPARING || s == STATUS_PROCESSING_LEGACY
            "Siap" -> s == STATUS_READY
            "Selesai" -> s == STATUS_COMPLETED || s == STATUS_CANCELLED
            else -> true
        }
        val isPoFuture = order.isPreOrder && (order.pickupDate.isBlank() || order.pickupDate > todayStr)
        val schedOk = when (adminScheduleFilter) {
            "Hari Ini" -> !isPoFuture
            "Pre-Order", "PO Besok" -> isPoFuture
            else -> true
        }
        statusOk && schedOk
    }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.pickupDate.ifBlank { "9999-12-31" } }, { it.createdAt }))

    val off = -scroll
    val bottomLimit = h - NAV_CLEAR
    fun visible(top: Float, bottom: Float) = bottom >= HEADER_H && top <= bottomLimit

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = 74f + off

    // 1. Clean Underline Status Filter Tabs (No boxy chips)
    if (visible(y, y + 34f)) {
        kit.line(c, 20f, y + 32f, 370f, y + 32f, kit.divider)
        val filterSpecs = listOf(
            "Semua" to "Semua (${today.size})",
            "Baru" to if (pending > 0) "Baru ($pending)" else "Baru",
            "Disiapkan" to if (confirmed + preparing > 0) "Disiapkan (${confirmed + preparing})" else "Disiapkan",
            "Siap" to if (ready > 0) "Siap ($ready)" else "Siap",
            "Selesai" to "Selesai"
        )
        var tx = 20f
        filterSpecs.forEach { (key, label) ->
            val isSel = adminFilter == key
            val lw = kit.measure(label, 11.5f, true)
            val tabRect = RectF(tx, y, tx + lw + 10f, y + 32f)
            kit.text(
                c,
                label,
                tx,
                y + 21f,
                11.5f,
                if (isSel) kit.blue else kit.muted,
                isSel
            )
            if (isSel) {
                kit.rect(c, tx, y + 30f, tx + lw, y + 32.5f, kit.blue)
            }
            bounds.putVisible("adminFilter:$key", tabRect, topLimit = HEADER_H, bottomLimit = bottomLimit)
            tx += lw + 16f
        }
    }
    y += 40f

    // 1b. Schedule Filter Pills (Semua / Hari Ini / Pre-Order)
    if (visible(y, y + 32f)) {
        val schedSpecs = listOf(
            "Semua" to "Semua Jadwal",
            "Hari Ini" to "Hari Ini ($sameDayCount)",
            "Pre-Order" to "Pre-Order ($poCount)",
        )
        var sx = 20f
        schedSpecs.forEach { (key, label) ->
            val active = adminScheduleFilter == key || (key == "Pre-Order" && adminScheduleFilter == "PO Besok")
            val sw = kit.measure(label, 10.5f, true) + 20f
            val pill = RectF(sx, y + 2f, sx + sw, y + 28f)
            val isPoPill = key == "Pre-Order"
            val bg = when {
                active && isPoPill -> kit.warnBox
                active -> kit.tint
                else -> kit.card
            }
            val border = when {
                active && isPoPill -> Color.rgb(183, 116, 0)
                active -> kit.blue
                else -> kit.border
            }
            val fg = when {
                active && isPoPill -> Color.rgb(183, 116, 0)
                active -> kit.blue
                else -> kit.muted
            }
            kit.rounded(c, pill, bg, 7f, border)
            kit.centerText(c, label, pill, 10.5f, fg, active)
            bounds.putVisible("adminSchedule:$key", pill, topLimit = HEADER_H, bottomLimit = bottomLimit)
            sx += sw + 8f
        }
    }
    y += 38f

    // 1c. Rekap Produksi PO per Tanggal & Sesi (tampil di tab Pre-Order)
    if (adminScheduleFilter == "Pre-Order" || adminScheduleFilter == "PO Besok") {
        val upcomingPo = today.filter {
            it.isPreOrder && !isTerminalStatus(it.status) && (it.pickupDate.isBlank() || it.pickupDate > todayStr)
        }
        if (upcomingPo.isNotEmpty()) {
            val grouped = upcomingPo
                .groupBy { (it.pickupDate.ifBlank { todayStr }) to it.pickupSession.ifBlank { "Istirahat 1" } }
                .toSortedMap(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            val entries = grouped.entries.take(4)
            val recapH = 38f + entries.size * 34f
            val recapRect = RectF(SellerTokens.PAD, y, SellerTokens.RIGHT, y + recapH)
            if (visible(recapRect.top, recapRect.bottom)) {
                val poAccent = Color.rgb(183, 116, 0)
                kit.rounded(c, recapRect, kit.warnBox, SellerTokens.RADIUS_SURFACE, poAccent)
                kit.text(c, "Rekap produksi PO (${upcomingPo.size} pesanan)", 32f, y + 20f, 11f, poAccent, true)
                var ry = y + 32f
                entries.forEachIndexed { idx, (keyPair, grpOrders) ->
                    val (iso, sess) = keyPair
                    val itemCounts = LinkedHashMap<String, Int>()
                    grpOrders.forEach { o ->
                        o.items.forEach { itRow ->
                            itemCounts[itRow.itemName] = (itemCounts[itRow.itemName] ?: 0) + itRow.quantity
                        }
                    }
                    val itemsText = itemCounts.entries.joinToString(", ") { "${it.value}× ${it.key}" }
                    kit.textEllipsized(
                        c,
                        "${formatCalendarShortChip(iso)} · $sess (${grpOrders.size} order)",
                        32f,
                        ry + 11f,
                        324f,
                        10.5f,
                        kit.ink,
                        true,
                    )
                    kit.textEllipsized(c, itemsText.ifBlank { "Pesanan PO" }, 32f, ry + 26f, 324f, 10f, kit.muted)
                    ry += 34f
                    if (idx < entries.size - 1) {
                        kit.line(c, 32f, ry - 2f, 358f, ry - 2f, kit.divider)
                    }
                }
            }
            y += recapH + 10f
        }
    }

    // 2. POS Order Rows (stagger on enter/load + layout animation on filter change)
    val boardNowMs = android.os.SystemClock.uptimeMillis()
    val boardReduced = isReducedMotion()
    motion.sellerDashboardStagger.triggerIfChanged(if (filtered.isEmpty()) "empty:board" else "loaded:board", boardNowMs)
    motion.sellerLayout.beginFrame()
    if (filtered.isEmpty()) {
        drawOrdersEmpty(c, y, h)
        y += 96f
    } else {
        filtered.forEachIndexed { idx, order ->
            val hasNext = statusNextAction(order.status) != null
            val totalStr = formatRupiah(order.totalIdr)
            val totalWidth = kit.measure(totalStr, 12.5f, true)
            val summaryMaxW = (350f - 81f - totalWidth - 8f).coerceAtLeast(150f)
            val summaryLines = kit.wrap("${order.itemCount} item · ${order.itemsSummary}", summaryMaxW, 11.5f, maxLines = 3, bold = true)
                .ifEmpty { listOf("${order.itemCount} item") }
            val extraH = ((summaryLines.size - 1).coerceAtLeast(0)) * 14.5f
            val rowH = (if (hasNext) 150f else 116f) + extraH
            val logicalTop = y - off
            val layoutSample = motion.sellerLayout.sampleItem(
                id = order.id,
                targetLeft = 20f,
                targetTop = logicalTop,
                targetRight = 370f,
                targetBottom = logicalTop + rowH,
                nowMs = boardNowMs,
                reducedMotion = boardReduced,
            )
            val stagger = motion.sellerDashboardStagger.sample(idx, boardNowMs, boardReduced)
            motion.requestFrameIf(layoutSample.isAnimating || stagger.isAnimating)
            if (visible(y + layoutSample.dy + stagger.offsetY, y + rowH + layoutSample.dy + stagger.offsetY)) {
                val combinedAlpha = (layoutSample.alpha * stagger.alpha).coerceIn(0f, 1f)
                val save = if (combinedAlpha < 0.995f) {
                    c.saveLayerAlpha(null, (combinedAlpha * 255f).toInt().coerceIn(0, 255))
                } else {
                    c.save()
                }
                if (layoutSample.dx != 0f || layoutSample.dy != 0f || stagger.offsetY != 0f) {
                    c.translate(layoutSample.dx, layoutSample.dy + stagger.offsetY)
                }
                withPressScale(c, "adminOrder:${order.id}", RectF(20f, y, 370f, y + rowH)) {
                    drawOrderCard(c, order, summaryLines, extraH, y, rowH, bottomLimit)
                }
                c.restoreToCount(save)
            }
            y += rowH + 10f
        }
    }
    val exitAlpha = motion.sellerLayout.exitingSlots(boardNowMs, motion.scratchExiting)
    if (exitAlpha > 0.01f) {
        motion.drawExitingGhosts(c, kit, off, 8f, exitAlpha)
        motion.requestFrameIf(true)
    }
    motion.requestFrameIf(motion.sellerLayout.endFrame(boardNowMs, boardReduced))

    c.restoreToCount(bodySave)
    contentHeight = (y - off) + FAB_SIZE + FAB_BOTTOM_GAP + 8f

    drawSellerTopHeader(
        c,
        title = "Antrean Pesanan",
        subtitle = "$active pesanan aktif  ·  $completed selesai hari ini"
    )
    drawAdminNav(c, w, h, "Pesanan")

    if (adminNotifOpen || motion.adminNotifSheet.progress > 0.005f) {
        drawNotifPanel(c, w, h, today)
    }
}

private fun JajaninView.drawCompactOrderRow(
    c: Canvas,
    order: AdminOrder,
    summaryLines: List<String>,
    extraH: Float,
    top: Float,
    height: Float,
    bottomLimit: Float
) {
    val card = RectF(20f, top, 370f, top + height)
    sellerSurface(c, card)
    val stripeColor = when (order.status.lowercase()) {
        STATUS_PENDING -> kit.star
        STATUS_CONFIRMED, STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> kit.blue
        else -> kit.success
    }
    kit.rect(c, 20f, top + 8f, 23f, top + height - 8f, stripeColor)

    val codeTag = RectF(32f, top + 10f, 80f, top + 29f)
    kit.rounded(c, codeTag, kit.tint, 4f)
    kit.centerText(c, "#${order.pickupCode}", codeTag, 10.5f, kit.blue, true)

    val (cleanBuyer, _) = com.jajanin.app.data.repository.splitBuyerNameAndNis(order.buyerName)
    kit.textEllipsized(c, cleanBuyer, 88f, top + 24f, 180f, 13f, kit.ink, true)
    kit.textRight(c, formatRupiah(order.totalIdr), 358f, top + 24f, 95f, 13f, kit.ink, true)

    val firstCompactItem = order.items.firstOrNull()
    val compactProd = firstCompactItem?.let { resolveOrderItemProduct(it.menuItemId, it.displayBaseName) }
    val compactThumb = RectF(32f, top + 34f, 68f, top + 70f)
    drawProductImageUrl(c, compactProd?.imageUrl, compactThumb)

    summaryLines.forEachIndexed { idx, line ->
        kit.text(c, line, 76f, top + 48f + idx * 14.5f, 11.5f, kit.ink, true)
    }

    val schedColor = if (order.isPreOrder) Color.rgb(183, 116, 0) else kit.blue
    kit.textEllipsized(c, "Jadwal: ${order.pickupScheduleLabel}", 76f, top + 65f + extraH, 280f, 10f, schedColor, true)

    val (payLabel, payColor) = paymentLabel(order.paymentStatus, kit.isDark)
    val method = if (order.paymentMethod == "cash") "Tunai" else "Midtrans"
    val (stLabel, _) = statusLabel(order.status, kit.isDark)
    kit.textEllipsized(c, "$stLabel · $method · $payLabel", 32f, top + 92f + extraH, 132f, 10.5f, payColor, true)

    bounds.putVisible(
        "adminOrder:${order.id}",
        RectF(card.left, card.top, if (statusNextAction(order.status) != null) 164f else card.right, card.bottom),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit
    )

    val nextAction = statusNextAction(order.status)
    if (nextAction != null) {
        val canCancel = com.jajanin.app.data.repository.sellerCanCancelOrder(order)
        if (canCancel) {
            val cancelBtn = RectF(168f, top + 74f + extraH, 238f, top + 102f + extraH)
            kit.rounded(c, cancelBtn, kit.card, 6f, kit.dangerBorder)
            kit.centerText(c, "Batal", cancelBtn, 10.5f, kit.danger, true)
            press(c, "adminCancel:${order.id}", cancelBtn, 6f)
            bounds.putVisible("adminCancel:${order.id}", cancelBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }

        val actionBtn = RectF(if (canCancel) 244f else 168f, top + 74f + extraH, 358f, top + 102f + extraH)
        val lockReason = sellerPoAdvanceBlockReason(order, nextAction.second)
        if (lockReason != null) {
            val needsQris = order.paymentMethod.equals("qris", ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val lockLabel = if (needsQris) "Tunggu Midtrans" else "Terkunci"
            kit.rounded(c, actionBtn, kit.warnBox, 6f, Color.rgb(183, 116, 0))
            kit.centerText(c, lockLabel, actionBtn, 10.5f, Color.rgb(183, 116, 0), true)
            bounds.putVisible("adminStatus:${order.id}", actionBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)
        } else {
            kit.rounded(c, actionBtn, kit.solidBlue, 6f)
            kit.centerText(c, nextAction.first, actionBtn, 10.5f, Color.WHITE, true)
            press(c, "adminStatus:${order.id}", actionBtn, 6f)
            bounds.putVisible("adminStatus:${order.id}", actionBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }
    }
}

private fun JajaninView.drawCleanSellerProductRow(
    c: Canvas,
    product: com.jajanin.app.data.model.ProductRow,
    inv: com.jajanin.app.data.model.ProductInventoryInfo?,
    top: Float,
    height: Float,
    bottomLimit: Float,
    last: Boolean,
) {
    val id = product.id
    val thumbnail = RectF(20f, top + 14f, 80f, top + 74f)
    drawProductImageUrl(c, product.imageUrl, thumbnail)

    val statusText = product.sellerStatusLabel(inv)
    val isOut = statusText == "HABIS" || statusText == "KUOTA PO HABIS"
    val isPo = statusText == "PO"
    val isOff = statusText == "Nonaktif"

    if (isOut) {
        val overlay = RectF(thumbnail.left, thumbnail.bottom - 18f, thumbnail.right, thumbnail.bottom)
        kit.rounded(c, overlay, Color.argb(215, 220, 38, 38), 5f)
        kit.centerText(c, if (statusText == "HABIS") "HABIS" else "PO HABIS", overlay, 8.5f, Color.WHITE, true)
    }

    val textX = 92f
    val pillColor = when {
        isOut -> kit.danger
        isOff -> kit.muted
        isPo -> Color.rgb(183, 116, 0)
        else -> kit.success
    }
    val pillBg = when {
        isOut -> kit.dangerBorder
        isOff -> kit.divider
        isPo -> kit.warnBox
        else -> kit.successSoft
    }
    val pillW = (kit.measure(statusText, 8.5f, true) + 12f).coerceAtMost(84f)
    val nameMaxW = (306f - textX - pillW - 6f).coerceAtLeast(110f)
    kit.textEllipsized(c, product.name, textX, top + 24f, nameMaxW, 13.5f, kit.ink, true)
    val stPill = RectF(textX + minOf(kit.measure(product.name, 13.5f, true), nameMaxW) + 6f, top + 11f, 306f, top + 27f)
    val pillRect = RectF(stPill.left, stPill.top, minOf(stPill.left + pillW, 306f), stPill.bottom)
    kit.rounded(c, pillRect, pillBg, 4f)
    kit.centerText(c, statusText, pillRect, 8.5f, pillColor, true)

    // Real-time Dual-Bucket inventory metrics directly from DB
    val invLine = if (product.orderSchedule == "next_day") {
        val quota = inv?.poQuota ?: product.effectivePoQuota ?: 0
        val poRes = inv?.poReservedQty ?: 0
        val poSold = inv?.poSoldQty ?: 0
        "Kuota PO $quota/tgl · Reservasi $poRes · Terjual $poSold"
    } else {
        val avail = inv?.availableStock ?: product.effectiveAvailableStock() ?: 0
        val reserved = inv?.reservedStock ?: 0
        val sold = inv?.soldStock ?: 0
        val total = inv?.totalStock ?: (avail + reserved + sold)
        "Hari Ini $avail/$total · Reservasi $reserved · Terjual $sold"
    }
    kit.textEllipsized(
        c,
        invLine,
        textX,
        top + 43f,
        214f,
        10.2f,
        if (isOut) kit.danger else kit.muted,
        isOut,
    )

    // Price + Schedule + Live PO Quota remaining
    val poSuffix = if (product.allowsNextDay) {
        val rem = inv?.poRemaining
        val quota = inv?.poQuota ?: product.effectivePoQuota
        when {
            rem != null && rem <= 0 -> " · KUOTA PO HABIS"
            rem != null && quota != null -> " · Sisa PO $rem/$quota"
            rem != null -> " · Sisa PO $rem"
            quota != null -> " · Kuota PO $quota/tgl"
            else -> ""
        }
    } else ""
    val metaColor = if (poSuffix.contains("HABIS")) kit.danger else if (product.allowsNextDay) Color.rgb(183, 116, 0) else kit.muted
    kit.textEllipsized(
        c,
        "${formatRupiah(product.priceIdr)} · ${product.scheduleBadgeLabel}$poSuffix",
        textX,
        top + 61f,
        214f,
        10.5f,
        metaColor,
        poSuffix.contains("HABIS"),
    )

    // Quick inline Edit & Delete links
    kit.text(c, "Ubah", textX, top + 84f, 11f, kit.blue, true)
    val editW = kit.measure("Ubah", 11f, true)
    kit.text(c, "·", textX + editW + 6f, top + 84f, 11f, kit.muted)
    kit.text(c, "Hapus", textX + editW + 14f, top + 84f, 11f, kit.danger, true)

    bounds.putVisible(
        "productEdit:$id",
        RectF(textX - 4f, top + 68f, textX + editW + 8f, top + height),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )
    bounds.putVisible(
        "productDelete:$id",
        RectF(textX + editW + 10f, top + 68f, textX + editW + 66f, top + height),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    // Right side: Availability Toggle Switch
    val toggle = RectF(316f, top + 34f, 370f, top + 70f)
    sellerSwitch(c, product.available, 370f, top + 52f, key = "dashProd:${product.id}")
    bounds.putVisible(
        "productToggle:$id",
        toggle,
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    // Tapping row body opens edit form
    bounds.putVisible(
        "productEdit:$id",
        RectF(20f, top, 306f, top + 68f),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    if (!last) sellerDivider(c, top + height, 92f, 370f)
}

private fun JajaninView.drawProductImageUrl(c: Canvas, imageUrl: String?, rect: RectF) {
    val url = imageUrl?.takeIf { it.startsWith("https://") }
    val bitmap = url?.let { ProductImageCache.images[it] }
    if (bitmap == null) {
        kit.rounded(c, rect, kit.tint, 7f)
        kit.centerText(c, "J", rect, 20f, kit.blue, true)
        if (url != null) activity()?.loadProductImage(url)
        return
    }
    com.jajanin.app.core.ui.drawBitmapCenterCrop(c, bitmap, rect, 7f)
}

private fun JajaninView.drawOrderCard(
    c: Canvas,
    order: AdminOrder,
    summaryLines: List<String>,
    extraH: Float,
    top: Float,
    height: Float,
    bottomLimit: Float
) {
    val card = RectF(SellerTokens.PAD, top, SellerTokens.RIGHT, top + height)
    sellerSurface(c, card)

    val stripe = when (order.status.lowercase()) {
        STATUS_PENDING -> kit.star
        STATUS_CONFIRMED, STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> kit.blue
        STATUS_READY, STATUS_COMPLETED -> kit.success
        else -> kit.border
    }
    kit.rect(c, 20f, top + 8f, 23f, top + height - 8f, stripe)

    // Row 1: Pickup Code badge + Buyer Name + Time + Status Pill
    val codeTag = RectF(32f, top + 11f, 82f, top + 31f)
    kit.rounded(c, codeTag, kit.tint, 4f)
    kit.centerText(c, "#${order.pickupCode}", codeTag, 10.5f, kit.blue, true)

    val (label, color) = statusLabel(order.status, kit.isDark)
    val pillRect = sellerPill(
        c, label, 358f, top + 21f,
        softBackground(order.status), color,
        height = 20f, size = 9.5f,
    )

    val (cleanBuyer, _) = com.jajanin.app.data.repository.splitBuyerNameAndNis(order.buyerName)
    val buyerMaxW = (pillRect.left - 90f - 8f).coerceAtLeast(80f)
    kit.textEllipsized(c, "$cleanBuyer · ${order.timeLabel}", 90f, top + 25f, buyerMaxW, 12.5f, kit.ink, true)

    // Row 2: Product Banner Strip (Thumbnail + Wrapped Items Summary + Schedule + Total Price)
    val isConfirmedBanner = order.status.equals(STATUS_CONFIRMED, ignoreCase = true) ||
        order.status.equals(STATUS_PREPARING, ignoreCase = true) ||
        order.status.equals(STATUS_PROCESSING_LEGACY, ignoreCase = true)
    val prodStrip = RectF(32f, top + 36f, 358f, top + 82f + extraH)
    kit.rounded(
        c,
        prodStrip,
        if (isConfirmedBanner) kit.tint else kit.bg,
        6f,
        if (isConfirmedBanner) kit.blue else kit.border,
    )
    val firstOrderItem = order.items.firstOrNull()
    val matchedOrderProd = firstOrderItem?.let { resolveOrderItemProduct(it.menuItemId, it.displayBaseName) }
    val itemThumb = RectF(37f, top + 41f, 73f, top + 77f)
    drawProductImageUrl(c, matchedOrderProd?.imageUrl, itemThumb)

    val total = formatRupiah(order.totalIdr)
    val totalWidth = kit.measure(total, 12.5f, true)
    summaryLines.forEachIndexed { idx, line ->
        kit.text(c, line, 81f, top + 55f + idx * 14.5f, 11.5f, kit.ink, true)
    }
    kit.textRight(c, total, 350f, top + 55f, totalWidth + 12f, 12.5f, kit.blue, true)

    val schedColor = if (order.isPreOrder) Color.rgb(183, 116, 0) else kit.muted
    kit.textEllipsized(c, "Jadwal: ${order.pickupScheduleLabel}", 81f, top + 72f + extraH, 266f, 10f, schedColor, order.isPreOrder)

    // Row 4: Payment method & status
    val (payLabel, payColor) = paymentLabel(order.paymentStatus, kit.isDark)
    val payment = if (order.paymentMethod == "cash") "Tunai" else "Midtrans"
    kit.text(c, "$payment · $payLabel", 32f, top + 99f + extraH, 10.5f, payColor, true)

    val unreadOrder = unreadChatByOrder[order.id] ?: 0
    val chatLabel = if (unreadOrder > 0) "Chat ($unreadOrder)" else "Chat"
    val nextAction = statusNextAction(order.status)
    if (nextAction != null) {
        kit.line(c, 32f, top + 109f + extraH, 358f, top + 109f + extraH, kit.divider)

        val chatBtn = RectF(32f, top + 115f + extraH, 110f, top + 143f + extraH)
        kit.rounded(
            c,
            chatBtn,
            if (unreadOrder > 0) kit.solidBlue else kit.tint,
            6f,
            if (unreadOrder > 0) null else kit.blue,
        )
        kit.centerText(c, chatLabel, chatBtn, 10.5f, if (unreadOrder > 0) Color.WHITE else kit.blue, true)
        press(c, "chatOrder:${order.id}", chatBtn, 6f)
        bounds.putVisible("chatOrder:${order.id}", chatBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)

        val canCancel = com.jajanin.app.data.repository.sellerCanCancelOrder(order)
        if (canCancel) {
            val cancel = RectF(118f, top + 115f + extraH, 204f, top + 143f + extraH)
            kit.rounded(c, cancel, kit.card, 6f, kit.dangerBorder)
            kit.centerText(c, "Batalkan", cancel, 10.5f, kit.danger, true)
            press(c, "adminCancel:${order.id}", cancel, 6f)
            bounds.putVisible("adminCancel:${order.id}", cancel, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }

        val action = RectF(if (canCancel) 212f else 118f, top + 115f + extraH, 358f, top + 143f + extraH)
        val lockReason = sellerPoAdvanceBlockReason(order, nextAction.second)
        if (lockReason != null) {
            val needsQris = order.paymentMethod.equals("qris", ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val needsCashPaid = nextAction.second.equals(STATUS_COMPLETED, ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val lockedLabel = when {
                needsQris -> "Tunggu Bayar Midtrans"
                needsCashPaid -> "Tandai Lunas Dulu"
                order.pickupDate.isNotBlank() && order.pickupDate > OrderRepository.todayWibDateString() ->
                    "Hari-H: ${formatShortIdDate(order.pickupDate)}"
                else -> "Terkunci"
            }
            kit.rounded(c, action, kit.warnBox, 6f, Color.rgb(183, 116, 0))
            kit.centerText(c, lockedLabel, action, 10f, Color.rgb(183, 116, 0), true)
            bounds.putVisible("adminStatus:${order.id}", action, topLimit = HEADER_H, bottomLimit = bottomLimit)
        } else {
            kit.rounded(c, action, kit.solidBlue, 6f)
            drawCenteredButtonWithArrow(c, nextAction.first, action, 11f, Color.WHITE)
            press(c, "adminStatus:${order.id}", action, 6f)
            bounds.putVisible("adminStatus:${order.id}", action, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }
    } else {
        val chatBtn = RectF(286f, top + 86f + extraH, 358f, top + 108f + extraH)
        kit.rounded(
            c,
            chatBtn,
            if (unreadOrder > 0) kit.solidBlue else kit.tint,
            5f,
            if (unreadOrder > 0) null else kit.blue,
        )
        kit.centerText(c, chatLabel, chatBtn, 10f, if (unreadOrder > 0) Color.WHITE else kit.blue, true)
        press(c, "chatOrder:${order.id}", chatBtn, 5f)
        bounds.putVisible("chatOrder:${order.id}", chatBtn, topLimit = HEADER_H, bottomLimit = bottomLimit)
    }

    val bodyHitBottom = if (nextAction != null) top + 109f + extraH else top + height
    bounds.putVisible(
        "adminOrder:${order.id}",
        RectF(card.left, card.top, card.right, bodyHitBottom),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit
    )
}

private fun JajaninView.softBackground(status: String): Int = when (status.lowercase()) {
    STATUS_PENDING -> kit.warnBox
    STATUS_CONFIRMED, STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> kit.tint
    STATUS_READY, STATUS_COMPLETED -> kit.successSoft
    STATUS_CANCELLED -> kit.dangerBorder
    else -> kit.tint
}

private fun JajaninView.drawOrdersEmpty(c: Canvas, top: Float, h: Float) {
    if (top > h - NAV_CLEAR) return
    when {
        adminLoading && adminOrders.isEmpty() -> kit.centerText(
            c, "Memuat pesanan...", RectF(24f, top, 366f, top + 60f), 13f, kit.muted,
        )
        adminError != null && adminOrders.isEmpty() -> kit.centerText(
            c, "Gagal memuat pesanan. Coba lagi.",
            RectF(24f, top, 366f, top + 60f), 12f, kit.danger,
        )
        else -> {
            val panel = RectF(SellerTokens.PAD, top, SellerTokens.RIGHT, top + 78f)
            sellerSurface(c, panel)
            drawIcon(c, "receipt", 42f, panel.centerY(), 18f, kit.muted)
            kit.text(
                c,
                if (adminOrders.isEmpty()) "Belum ada pesanan hari ini" else "Tidak ada pesanan di status ini",
                64f, top + 34f, 13f, kit.ink, true,
            )
            kit.textEllipsized(
                c, "Pesanan baru yang masuk akan tampil otomatis di sini.",
                64f, top + 53f, 286f, 11f, kit.muted,
            )
        }
    }
}

private fun JajaninView.drawSellerTopHeader(
    c: Canvas,
    title: String,
    subtitle: String
) {
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)

    kit.textEllipsized(c, title, 20f, 30f, 236f, 18.5f, kit.ink, true)
    kit.textEllipsized(c, subtitle, 20f, 48f, 236f, 10.5f, kit.muted)

    // Refresh
    drawIcon(c, "refresh", 290f, 34f, 18.5f, kit.ink)
    press(c, "adminRefresh", RectF(272f, 14f, 308f, 54f), 6f)
    bounds["adminRefresh"] = RectF(272f, 14f, 308f, 54f)

    // Bell
    drawIcon(c, "bell", 326f, 34f, 19f, kit.ink)
    press(c, "adminBell", RectF(308f, 14f, 344f, 54f), 6f)
    bounds["adminBell"] = RectF(308f, 14f, 344f, 54f)
    val notifCount = adminActionableCount()
    if (notifCount > 0) {
        sellerDot(c, 334f, 24f, kit.danger, 3.5f)
    }

    // Profile Avatar
    val stallInitial = (myStallName.trim().firstOrNull() ?: 'W').uppercaseChar().toString()
    val avatar = RectF(346f, 21f, 370f, 45f)
    kit.rounded(c, avatar, kit.tint, 12f)
    kit.centerText(c, stallInitial, avatar, 11f, kit.blue, true)
    bounds["adminProfile"] = RectF(342f, 14f, 376f, 54f)

    kit.line(c, SellerTokens.PAD, HEADER_H, SellerTokens.RIGHT, HEADER_H, kit.divider)
    c.restore()
}

private fun JajaninView.drawNotifPanel(c: Canvas, w: Float, h: Float, today: List<AdminOrder>) {
    val nowMs = android.os.SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    val sample = motion.adminNotifSheet.sample(nowMs, reduced)
    motion.requestFrameIf(sample.isAnimating)
    if (!sample.isVisible) return

    val scrimAlpha = (150f * sample.scrimAlpha).toInt().coerceIn(0, 150)
    kit.rect(c, 0f, 0f, w, h, Color.argb(scrimAlpha, 15, 20, 35))
    if (adminNotifOpen) {
        bounds["adminNotifClose"] = RectF(0f, 0f, w, h)
    }

    val rows = ArrayList<Pair<AdminOrder, Boolean>>()
    today.filter { order ->
        val s = order.status.lowercase()
        s == STATUS_PENDING || s == STATUS_CONFIRMED
    }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.createdAt }))
        .forEach { rows.add(it to true) }
    today.filter { order ->
        order.paymentStatus == "waiting_verification" && !isTerminalStatus(order.status)
    }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.createdAt }))
        .forEach { rows.add(it to false) }

    val shown = rows.take(8)
    val panelTop = 72f
    val lineH = 58f
    val panelBottom = minOf(panelTop + 46f + shown.size * lineH + 10f, h - 94f)

    val panelSave = if (sample.progress < 0.995f) {
        c.saveLayerAlpha(null, (sample.progress * 255f).toInt().coerceIn(0, 255))
    } else {
        c.save()
    }
    if (!reduced) {
        val slideY = (1f - sample.translateFactor) * -32f
        c.translate(0f, slideY)
    }

    sellerSurface(c, RectF(16f, panelTop, w - 16f, panelBottom))
    kit.text(c, "Notifikasi Cepat", SellerTokens.PAD + 4f, panelTop + 30f, 15f, kit.ink, true)

    val close = RectF(336f, panelTop + 8f, 372f, panelTop + 44f)
    drawIcon(c, "close", close.centerX(), close.centerY(), 15f, kit.muted)
    if (adminNotifOpen) bounds["adminNotifCloseBtn"] = RectF(close)
    kit.line(c, 24f, panelTop + 44f, 366f, panelTop + 44f, kit.divider)

    if (shown.isEmpty()) {
        kit.textEllipsized(c, "Belum ada notifikasi baru.", 24f, panelTop + 72f, 330f, 12f, kit.muted)
        c.restoreToCount(panelSave)
        return
    }
    shown.forEachIndexed { index, (order, isNew) ->
        val top = panelTop + 46f + index * lineH
        if (top + lineH > panelBottom) return@forEachIndexed
        sellerDot(c, 28f, top + 21f, if (isNew) kit.star else kit.blue, 3.5f)
        val title = if (isNew) "Pesanan baru · ${order.buyerName}" else "Menunggu bayar Midtrans · ${order.buyerName}"
        kit.textEllipsized(c, title, 40f, top + 21f, 300f, 12f, kit.ink, true)
        kit.textEllipsized(
            c,
            "#${order.pickupCode} · ${order.timeLabel} · ${formatRupiah(order.totalIdr)}",
            40f, top + 40f, 306f, 10.5f, kit.muted,
        )
        if (index < shown.size - 1) sellerDivider(c, top + lineH, 24f, 366f)
        press(c, "adminNotifOrder:${order.id}", RectF(20f, top + 2f, 370f, top + lineH - 2f), 6f)
        if (adminNotifOpen) {
            bounds["adminNotifOrder:${order.id}"] = RectF(20f, top + 2f, 370f, top + lineH - 2f)
        }
    }
    c.restoreToCount(panelSave)
}
