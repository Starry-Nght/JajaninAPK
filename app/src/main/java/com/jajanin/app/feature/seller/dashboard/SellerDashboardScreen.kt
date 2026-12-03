package com.jajanin.app.feature.seller.dashboard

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
import com.jajanin.app.core.ui.FloatNavItem
import com.jajanin.app.core.ui.NavVariant
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.adminActionableCount
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.drawCenteredButtonWithArrow
import com.jajanin.app.core.ui.components.drawOrderCardSurface
import com.jajanin.app.core.ui.components.drawPrimaryButton
import com.jajanin.app.core.ui.components.drawSecondaryButton
import com.jajanin.app.core.ui.components.drawUnifiedStatusBadge
import com.jajanin.app.core.ui.components.unifiedStatusStyle
import com.jajanin.app.core.ui.drawFloatingNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.navBadge
import com.jajanin.app.core.ui.paymentLabel
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.ui.statusNextAction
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
import com.jajanin.app.feature.seller.sellerSection
import com.jajanin.app.feature.seller.sellerSurface
import com.jajanin.app.feature.seller.sellerSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val adminDateFormat = SimpleDateFormat("EEEE, d MMM yyyy", Locale.forLanguageTag("id"))

private const val HEADER_H = UiGrid.HEADER_H
private const val NAV_CLEAR = UiGrid.NAV_CLEAR

internal fun JajaninView.drawAdminNav(c: Canvas, w: Float, h: Float, active: String) {
    drawFloatingNav(
        c, w, h,
        listOf(
            FloatNavItem("Dashboard", "grid", true),
            FloatNavItem("Pesanan", "receipt", true),
            FloatNavItem("Produk", "plus", true),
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
        navBadge(index = 3, count = unreadChatTotal)
    } else if (notifCount > 0) {
        navBadge(index = 4, count = notifCount)
    }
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
    val revenue = today.filter {
        it.status.equals(STATUS_COMPLETED, true) &&
            it.paymentStatus.equals("paid", true) &&
            (it.pickupDate.isBlank() || it.pickupDate == todayStrRevenue)
    }.sumOf { it.totalIdr.toLong() }

    val off = -scroll
    val bottomLimit = h - NAV_CLEAR
    fun visible(top: Float, bottom: Float) = bottom >= HEADER_H && top <= bottomLimit

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + UiGrid.GAP_MD + off

    // 1. Kartu Ringkasan Omzet & Pesanan Aktif (mudah dipindai dalam satu pandangan)
    val summaryCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 96f)
    if (visible(summaryCard.top, summaryCard.bottom)) {
        sellerSurface(c, summaryCard)
        val todayStr = OrderRepository.todayWibDateString()
        val activeOrders = today.filter { !isTerminalStatus(it.status) }
        val poActive = activeOrders.count { it.isPreOrder && (it.pickupDate.isBlank() || it.pickupDate > todayStr) }
        val todayActive = (activeOrders.size - poActive).coerceAtLeast(0)

        kit.text(c, "OMZET HARI INI", 32f, y + 24f, UiGrid.TEXT_LABEL, kit.muted, true)
        kit.textFitted(c, formatRupiahLong(revenue), 32f, y + 56f, 198f, 26f, 18f, kit.ink, true)
        kit.textEllipsized(
            c,
            "$completed selesai · $nonCancelledCount pesanan",
            32f,
            y + 80f,
            198f,
            UiGrid.TEXT_LABEL,
            kit.muted,
        )

        kit.line(c, 240f, y + 14f, 240f, y + 82f, kit.divider)

        kit.text(c, "PESANAN AKTIF", 254f, y + 24f, UiGrid.TEXT_LABEL, kit.muted, true)
        kit.text(c, "$active", 254f, y + 56f, 24f, kit.blue, true)
        val activeW = kit.measure("$active", 24f, true)
        kit.text(c, "aktif", 254f + activeW + 6f, y + 54f, UiGrid.TEXT_LABEL, kit.muted, true)
        val poColor = if (poActive > 0) kit.star else kit.muted
        kit.textEllipsized(
            c,
            "$todayActive hari ini · $poActive PO",
            254f,
            y + 80f,
            110f,
            UiGrid.TEXT_LABEL,
            poColor,
            poActive > 0,
        )
    }
    y += 108f

    // 2. Strip 4 Tahap Antrean (ketuk tahap mana pun untuk membuka daftar terfilter)
    val pipeRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 64f)
    if (visible(pipeRect.top, pipeRect.bottom)) {
        sellerSurface(c, pipeRect)
        val colW = UiGrid.WIDTH / 4f
        val stages = listOf(
            Triple("Baru", pending, kit.star),
            Triple("Disiapkan", confirmed + preparing, kit.blue),
            Triple("Siap", ready, kit.success),
            Triple("Selesai", completed, kit.success),
        )
        stages.forEachIndexed { idx, (label, count, color) ->
            val left = UiGrid.PAD + idx * colW
            val cell = RectF(left, y, left + colW, y + 64f)
            if (idx > 0) kit.line(c, left, y + 10f, left, y + 54f, kit.divider)
            kit.text(c, count.toString(), left + 12f, y + 30f, 20f, kit.ink, true)
            sellerDot(c, left + 15f, y + 48f, color, 3.5f)
            kit.textEllipsized(c, label, left + 23f, y + 52f, colW - 26f, UiGrid.TEXT_LABEL, kit.muted, true)
            press(c, "sellerPipeline:$label", cell, UiGrid.CARD_RADIUS)
            bounds.putVisible("sellerPipeline:$label", cell, topLimit = HEADER_H, bottomLimit = bottomLimit)
        }
    }
    y += 80f

    // 3. Antrean Pesanan Aktif (tampilkan pesanan berjalan + empty state informatif bila kosong)
    val urgentOrders = today.filter {
        !isTerminalStatus(it.status)
    }.sortedWith(compareBy({ statusSortOrder(it.status) }, { it.createdAt }))

    if (visible(y, y + 24f)) {
        sellerSection(
            c,
            "Pesanan Aktif (${urgentOrders.size})",
            y + 14f,
            trailing = "Semua pesanan",
            trailingColor = kit.blue,
            trailingArrow = true,
        )
        bounds.putVisible(
            "sellerPipeline:Semua",
            RectF(236f, y - 10f, UiGrid.RIGHT, y + 34f),
            topLimit = HEADER_H,
            bottomLimit = bottomLimit,
        )
    }
    y += 24f

    if (urgentOrders.isEmpty()) {
        val emptyCard = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 132f)
        if (visible(emptyCard.top, emptyCard.bottom)) {
            sellerSurface(c, emptyCard)
            drawIcon(c, "receipt", 38f, y + 34f, 22f, kit.blue)
            kit.text(c, "Belum ada pesanan aktif", 60f, y + 32f, UiGrid.TEXT_SUBTITLE, kit.ink, true)
            val emptyLines = kit.wrap(
                "Pesanan masuk atau Pre-Order dari pembeli akan tampil otomatis di sini.",
                296f,
                UiGrid.TEXT_LABEL,
                maxLines = 2,
            )
            emptyLines.forEachIndexed { idx, line ->
                kit.text(c, line, 60f, y + 52f + idx * 16f, UiGrid.TEXT_LABEL, kit.muted)
            }
            val viewAllBtn = RectF(60f, y + 78f, UiGrid.RIGHT - 16f, y + 120f)
            drawSecondaryButton(c, viewAllBtn, "Lihat Riwayat & Tab Pesanan", "sellerPipeline:Semua", accent = true)
            bounds.putVisible(
                "sellerPipeline:Semua",
                RectF(viewAllBtn.left, viewAllBtn.top - 4f, viewAllBtn.right, viewAllBtn.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }
        y += 148f
    } else {
        val shownUrgent = urgentOrders.take(5)
        shownUrgent.forEach { order ->
            val summaryLines = kit.wrap("${order.itemCount} item · ${order.itemsSummary}", 266f, UiGrid.TEXT_BODY, maxLines = 2, bold = true)
                .ifEmpty { listOf("${order.itemCount} item") }
            val extraH = ((summaryLines.size - 1).coerceAtLeast(0)) * 18f
            val rowH = 128f + extraH
            if (visible(y, y + rowH)) {
                drawCompactOrderRow(c, order, summaryLines, extraH, y, rowH, bottomLimit)
            }
            y += rowH + UiGrid.GAP_SM
        }
        y += UiGrid.GAP_MD
    }

    // 4. Etalase Menu Warung
    val shownProducts = sellerProducts
    if (visible(y, y + 26f)) {
        sellerSection(c, "Etalase Menu (${shownProducts.size})", y + 14f)
        val addLabel = "+ Tambah Produk"
        val addW = kit.measure(addLabel, UiGrid.TEXT_LABEL, true)
        kit.text(c, addLabel, UiGrid.RIGHT - addW, y + 14f, UiGrid.TEXT_LABEL, kit.blue, true)
        bounds.putVisible(
            "productAdd",
            RectF(UiGrid.RIGHT - addW - 14f, y - 10f, UiGrid.RIGHT, y + 34f),
            topLimit = HEADER_H,
            bottomLimit = bottomLimit,
        )
    }
    y += 26f

    if (shownProducts.isEmpty()) {
        val emptyRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 132f)
        if (visible(emptyRect.top, emptyRect.bottom)) {
            sellerSurface(c, emptyRect)
            drawIcon(c, "box", 38f, y + 34f, 22f, kit.blue)
            kit.text(c, "Belum ada menu di etalase", 60f, y + 32f, UiGrid.TEXT_SUBTITLE, kit.ink, true)
            kit.textEllipsized(
                c,
                "Tambahkan produk pertama agar pembeli bisa memesan.",
                60f,
                y + 52f,
                296f,
                UiGrid.TEXT_LABEL,
                kit.muted,
            )
            val addBtn = RectF(60f, y + 72f, 240f, y + 116f)
            drawPrimaryButton(c, addBtn, "+ Tambah Produk", "productAdd")
            bounds.putVisible(
                "productAdd",
                RectF(addBtn.left, addBtn.top - 4f, addBtn.right, addBtn.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }
        y += 144f
    } else {
        val productRowH = 116f
        if (visible(y, y + 4f)) {
            kit.line(c, UiGrid.PAD, y, UiGrid.RIGHT, y, kit.divider)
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
                    last = index == shownProducts.lastIndex,
                )
            }
        }
        y += shownProducts.size * productRowH + 16f
    }

    c.restoreToCount(bodySave)

    contentHeight = (y - off) + NAV_CLEAR

    drawSellerTopHeader(
        c,
        title = myStallName.takeIf { it.isNotBlank() } ?: "Dashboard Warung",
        subtitle = adminDateFormat.format(Date()),
    )
    drawAdminNav(c, w, h, "Dashboard")

    if (adminNotifOpen) drawNotifPanel(c, w, h, today)
}

/**
 * Antrean Pesanan Penjual dengan tab Aktif / Selesai / Dibatalkan dan tanggal pengambilan aktual.
 */
private fun JajaninView.drawSellerOrdersBoard(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val allOrders = adminOrders
    val nonCancelledOrders = allOrders.filter { !it.status.equals(STATUS_CANCELLED, true) }
    val pending = nonCancelledOrders.count { it.status.equals(STATUS_PENDING, true) }
    val confirmed = nonCancelledOrders.count { it.status.equals(STATUS_CONFIRMED, true) }
    val preparing = nonCancelledOrders.count {
        it.status.equals(STATUS_PREPARING, true) || it.status.equals(STATUS_PROCESSING_LEGACY, true)
    }
    val ready = nonCancelledOrders.count { it.status.equals(STATUS_READY, true) }
    val completed = nonCancelledOrders.count { it.status.equals(STATUS_COMPLETED, true) }
    val cancelled = allOrders.count { it.status.equals(STATUS_CANCELLED, true) }
    val active = pending + confirmed + preparing + ready

    val todayStr = OrderRepository.todayWibDateString()
    val todayChip = formatCalendarShortChip(todayStr)
    val poCount = nonCancelledOrders.count {
        it.isPreOrder && (it.pickupDate.isBlank() || it.pickupDate > todayStr)
    }
    val sameDayCount = (nonCancelledOrders.size - poCount).coerceAtLeast(0)

    val filtered = allOrders.filter { order ->
        val s = order.status.lowercase()
        val statusOk = when (adminFilter) {
            "Baru" -> s == STATUS_PENDING
            "Disiapkan" -> s == STATUS_CONFIRMED || s == STATUS_PREPARING || s == STATUS_PROCESSING_LEGACY
            "Siap" -> s == STATUS_READY
            "Selesai" -> s == STATUS_COMPLETED
            "Dibatalkan" -> s == STATUS_CANCELLED
            // Tab default ("Semua" / Aktif) tidak menyertakan pesanan dibatalkan atau selesai
            else -> s != STATUS_CANCELLED && s != STATUS_COMPLETED
        }
        val isPoFuture = order.isPreOrder && (order.pickupDate.isBlank() || order.pickupDate > todayStr)
        val schedOk = when (adminScheduleFilter) {
            "Hari Ini" -> !isPoFuture
            "Pre-Order", "PO Besok" -> isPoFuture
            else -> true
        }
        statusOk && schedOk
    }.sortedWith(
        compareBy(
            { statusSortOrder(it.status) },
            { it.pickupDate.ifBlank { "9999-12-31" } },
            { it.createdAt },
        )
    )

    val off = -scroll
    val bottomLimit = h - NAV_CLEAR
    fun visible(top: Float, bottom: Float) = bottom >= HEADER_H && top <= bottomLimit

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + 12f + off

    // 1. Tab Segmented Utama: Aktif | Selesai | Dibatalkan
    val segBg = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 44f)
    if (visible(segBg.top - 4f, segBg.bottom + 4f)) {
        kit.rounded(c, segBg, kit.card, UiGrid.CARD_RADIUS, kit.border)
        val mainTabs = listOf(
            "Semua" to "Aktif ($active)",
            "Selesai" to "Selesai ($completed)",
            "Dibatalkan" to "Dibatalkan ($cancelled)",
        )
        val isActiveGroup = adminFilter !in setOf("Selesai", "Dibatalkan")
        val tabW = UiGrid.WIDTH / mainTabs.size
        mainTabs.forEachIndexed { idx, (key, label) ->
            val selected = if (key == "Semua") isActiveGroup else adminFilter == key
            val rect = RectF(UiGrid.PAD + idx * tabW + 3f, y + 3f, UiGrid.PAD + (idx + 1) * tabW - 3f, y + 41f)
            if (selected) {
                val fill = if (key == "Dibatalkan") kit.dangerBorder else kit.tint
                val border = if (key == "Dibatalkan") kit.danger else kit.blue
                kit.rounded(c, rect, fill, UiGrid.BTN_RADIUS, border)
            }
            val fg = when {
                selected && key == "Dibatalkan" -> kit.danger
                selected -> kit.blue
                else -> kit.muted
            }
            kit.centerText(c, label, rect, UiGrid.TEXT_LABEL, fg, selected)
            bounds.putVisible(
                "adminFilter:$key",
                RectF(rect.left, rect.top - 4f, rect.right, rect.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }
    }
    y += 52f

    // 1b. Sub-filter Tahap Antrean Aktif (saat tab Aktif dipilih)
    if (adminFilter !in setOf("Selesai", "Dibatalkan")) {
        if (visible(y, y + 34f)) {
            val stageChips = listOf(
                "Semua" to "Semua",
                "Baru" to "Baru ($pending)",
                "Disiapkan" to "Disiapkan (${confirmed + preparing})",
                "Siap" to "Siap ($ready)",
            )
            var sx = UiGrid.PAD
            stageChips.forEach { (key, label) ->
                val isSel = adminFilter == key
                val cw = kit.measure(label, UiGrid.TEXT_LABEL, true) + 20f
                val chip = RectF(sx, y + 2f, sx + cw, y + 32f)
                kit.rounded(
                    c,
                    chip,
                    if (isSel) kit.tint else kit.card,
                    UiGrid.PILL_RADIUS,
                    if (isSel) kit.blue else kit.border,
                )
                kit.centerText(c, label, chip, UiGrid.TEXT_LABEL, if (isSel) kit.blue else kit.muted, isSel)
                bounds.putVisible(
                    "adminFilter:$key",
                    RectF(chip.left, chip.top - 8f, chip.right, chip.bottom + 8f),
                    topLimit = HEADER_H,
                    bottomLimit = bottomLimit,
                )
                sx += cw + 8f
            }
        }
        y += 42f
    }

    // 1c. Filter Jadwal Ambil (menampilkan tanggal hari ini aktual alih-alih sekadar "Hari Ini")
    if (visible(y, y + 36f)) {
        val schedSpecs = listOf(
            "Semua" to "Semua Jadwal",
            "Hari Ini" to "$todayChip ($sameDayCount)",
            "Pre-Order" to "Pre-Order ($poCount)",
        )
        var sx = UiGrid.PAD
        schedSpecs.forEach { (key, label) ->
            val activeSched = adminScheduleFilter == key || (key == "Pre-Order" && adminScheduleFilter == "PO Besok")
            val sw = kit.measure(label, UiGrid.TEXT_LABEL, true) + 20f
            val pill = RectF(sx, y + 2f, sx + sw, y + 32f)
            val isPoPill = key == "Pre-Order"
            val bg = when {
                activeSched && isPoPill -> kit.warnBox
                activeSched -> kit.tint
                else -> kit.card
            }
            val border = when {
                activeSched && isPoPill -> kit.star
                activeSched -> kit.blue
                else -> kit.border
            }
            val fg = when {
                activeSched && isPoPill -> kit.star
                activeSched -> kit.blue
                else -> kit.muted
            }
            kit.rounded(c, pill, bg, UiGrid.PILL_RADIUS, border)
            kit.centerText(c, label, pill, UiGrid.TEXT_LABEL, fg, activeSched)
            bounds.putVisible(
                "adminSchedule:$key",
                RectF(pill.left, pill.top - 8f, pill.right, pill.bottom + 8f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
            sx += sw + 8f
        }
    }
    y += 42f

    // 1d. Rekap Produksi PO per Tanggal & Sesi (hanya pesanan aktif non-batal)
    if (adminScheduleFilter == "Pre-Order" || adminScheduleFilter == "PO Besok") {
        val upcomingPo = nonCancelledOrders.filter {
            it.isPreOrder && !isTerminalStatus(it.status) && (it.pickupDate.isBlank() || it.pickupDate > todayStr)
        }
        if (upcomingPo.isNotEmpty()) {
            val grouped = upcomingPo
                .groupBy { (it.pickupDate.ifBlank { todayStr }) to it.pickupSession.ifBlank { "Istirahat 1" } }
                .toSortedMap(compareBy<Pair<String, String>>({ it.first }, { it.second }))
            val entries = grouped.entries.take(4)
            val recapH = 44f + entries.size * 40f
            val recapRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + recapH)
            if (visible(recapRect.top, recapRect.bottom)) {
                kit.rounded(c, recapRect, kit.warnBox, UiGrid.CARD_RADIUS, kit.star)
                kit.text(c, "REKAP PRODUKSI PO (${upcomingPo.size} PESANAN)", 32f, y + 24f, UiGrid.TEXT_LABEL, kit.star, true)
                var ry = y + 36f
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
                        ry + 14f,
                        326f,
                        UiGrid.TEXT_LABEL,
                        kit.ink,
                        true,
                    )
                    kit.textEllipsized(c, itemsText.ifBlank { "Pesanan PO" }, 32f, ry + 32f, 326f, UiGrid.TEXT_LABEL, kit.muted)
                    ry += 40f
                    if (idx < entries.size - 1) {
                        kit.line(c, 32f, ry - 2f, 358f, ry - 2f, kit.divider)
                    }
                }
            }
            y += recapH + 12f
        }
    }

    // 2. Kartu Pesanan
    if (filtered.isEmpty()) {
        drawOrdersEmpty(c, y, h)
        y += 120f
    } else {
        filtered.forEach { order ->
            val hasNext = statusNextAction(order.status) != null
            val isCancelled = order.status.equals(STATUS_CANCELLED, true)
            val totalStr = formatRupiah(order.totalIdr)
            val totalWidth = kit.measure(totalStr, UiGrid.TEXT_BODY, true)
            val summaryMaxW = (UiGrid.RIGHT - 16f - 82f - totalWidth - 8f).coerceAtLeast(150f)
            val summaryLines = kit.wrap("${order.itemCount} item · ${order.itemsSummary}", summaryMaxW, UiGrid.TEXT_BODY, maxLines = 2, bold = true)
                .ifEmpty { listOf("${order.itemCount} item") }
            val extraH = ((summaryLines.size - 1).coerceAtLeast(0)) * 18f
            val cancelLines = if (isCancelled && order.cancelReason.isNotBlank()) {
                kit.wrap("Alasan: ${order.cancelReason}", 326f, UiGrid.TEXT_LABEL, maxLines = 2)
            } else emptyList()
            val cancelExtraH = if (cancelLines.isNotEmpty()) cancelLines.size * 16f + 6f else 0f
            val rowH = (if (hasNext) 174f else 132f) + extraH + cancelExtraH
            if (visible(y, y + rowH)) {
                drawOrderCard(c, order, summaryLines, cancelLines, extraH, cancelExtraH, y, rowH, bottomLimit)
            }
            y += rowH + 10f
        }
    }

    c.restoreToCount(bodySave)
    contentHeight = (y - off) + NAV_CLEAR

    drawSellerTopHeader(
        c,
        title = "Antrean Pesanan",
        subtitle = "$active aktif · $completed selesai · $cancelled batal",
    )
    drawAdminNav(c, w, h, "Pesanan")

    if (adminNotifOpen) drawNotifPanel(c, w, h, allOrders)
}

private fun JajaninView.drawCompactOrderRow(
    c: Canvas,
    order: AdminOrder,
    summaryLines: List<String>,
    extraH: Float,
    top: Float,
    height: Float,
    bottomLimit: Float,
) {
    val card = RectF(UiGrid.PAD, top, UiGrid.RIGHT, top + height)
    drawOrderCardSurface(c, kit, card, order.status)

    val codeTag = RectF(30f, top + 12f, 80f, top + 34f)
    kit.rounded(c, codeTag, kit.tint, UiGrid.PILL_RADIUS)
    kit.centerText(c, "#${order.pickupCode}", codeTag, UiGrid.TEXT_LABEL, kit.blue, true)

    val (cleanBuyer, _) = com.jajanin.app.data.repository.splitBuyerNameAndNis(order.buyerName)
    kit.textEllipsized(c, cleanBuyer, 88f, top + 28f, 180f, UiGrid.TEXT_BODY, kit.ink, true)
    kit.textRight(c, formatRupiah(order.totalIdr), 360f, top + 28f, 95f, UiGrid.TEXT_BODY, kit.ink, true)

    val firstCompactItem = order.items.firstOrNull()
    val compactProd = firstCompactItem?.let { resolveOrderItemProduct(it.menuItemId, it.displayBaseName) }
    val compactThumb = RectF(30f, top + 40f, 68f, top + 78f)
    drawProductImageUrl(c, compactProd?.imageUrl, compactThumb)

    summaryLines.forEachIndexed { idx, line ->
        kit.text(c, line, 76f, top + 56f + idx * 18f, UiGrid.TEXT_BODY, kit.ink, true)
    }

    val schedColor = if (order.isPreOrder) kit.star else kit.blue
    kit.textEllipsized(
        c,
        order.pickupScheduleLabel,
        76f,
        top + 76f + extraH,
        282f,
        UiGrid.TEXT_LABEL,
        schedColor,
        true,
    )

    val (payLabel, payColor) = paymentLabel(order.paymentStatus)
    val method = if (order.paymentMethod == "cash") "Tunai" else "Midtrans"
    val stStyle = unifiedStatusStyle(kit, order.status)
    kit.textEllipsized(
        c,
        "${stStyle.label} · $method · $payLabel",
        30f,
        top + 106f + extraH,
        134f,
        UiGrid.TEXT_LABEL,
        payColor,
        true,
    )

    bounds.putVisible(
        "adminOrder:${order.id}",
        RectF(card.left, card.top, if (statusNextAction(order.status) != null) 164f else card.right, card.bottom),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    val nextAction = statusNextAction(order.status)
    if (nextAction != null) {
        val canCancel = com.jajanin.app.data.repository.sellerCanCancelOrder(order)
        if (canCancel) {
            val cancelBtn = RectF(168f, top + 84f + extraH, 240f, top + 122f + extraH)
            kit.rounded(c, cancelBtn, kit.dangerBorder, UiGrid.BTN_RADIUS, kit.danger)
            kit.centerText(c, "Batal", cancelBtn, UiGrid.TEXT_LABEL, kit.danger, true)
            press(c, "adminCancel:${order.id}", cancelBtn, UiGrid.BTN_RADIUS)
            bounds.putVisible(
                "adminCancel:${order.id}",
                RectF(cancelBtn.left, cancelBtn.top - 5f, cancelBtn.right, cancelBtn.bottom + 5f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }

        val actionBtn = RectF(if (canCancel) 246f else 168f, top + 84f + extraH, 360f, top + 122f + extraH)
        val lockReason = sellerPoAdvanceBlockReason(order, nextAction.second)
        if (lockReason != null) {
            val needsQris = order.paymentMethod.equals("qris", ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val lockLabel = if (needsQris) "Tunggu Bayar" else "Terkunci"
            kit.rounded(c, actionBtn, kit.warnBox, UiGrid.BTN_RADIUS, kit.star)
            kit.centerText(c, lockLabel, actionBtn, UiGrid.TEXT_LABEL, kit.star, true)
            bounds.putVisible(
                "adminStatus:${order.id}",
                RectF(actionBtn.left, actionBtn.top - 5f, actionBtn.right, actionBtn.bottom + 5f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        } else {
            kit.rounded(c, actionBtn, kit.blue, UiGrid.BTN_RADIUS)
            kit.centerText(c, nextAction.first, actionBtn, UiGrid.TEXT_LABEL, Color.WHITE, true)
            press(c, "adminStatus:${order.id}", actionBtn, UiGrid.BTN_RADIUS)
            bounds.putVisible(
                "adminStatus:${order.id}",
                RectF(actionBtn.left, actionBtn.top - 5f, actionBtn.right, actionBtn.bottom + 5f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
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
    val thumbnail = RectF(UiGrid.PAD, top + 16f, UiGrid.PAD + 64f, top + 80f)
    drawProductImageUrl(c, product.imageUrl, thumbnail)

    val statusText = product.sellerStatusLabel(inv)
    val isOut = statusText == "HABIS" || statusText == "KUOTA PO HABIS"
    val isPo = statusText == "PO"
    val isOff = statusText == "Nonaktif"

    if (isOut) {
        val overlay = RectF(thumbnail.left, thumbnail.bottom - 20f, thumbnail.right, thumbnail.bottom)
        kit.rounded(c, overlay, Color.argb(220, 220, 38, 38), 6f)
        kit.centerText(c, if (statusText == "HABIS") "HABIS" else "PO HABIS", overlay, 10.5f, Color.WHITE, true)
    }

    val textX = 92f
    val pillColor = when {
        isOut -> kit.danger
        isOff -> kit.muted
        isPo -> kit.star
        else -> kit.success
    }
    val pillBg = when {
        isOut -> kit.dangerBorder
        isOff -> kit.divider
        isPo -> kit.warnBox
        else -> kit.successSoft
    }
    val pillW = (kit.measure(statusText, UiGrid.TEXT_LABEL, true) + 14f).coerceAtMost(96f)
    val nameMaxW = (314f - textX - pillW - 6f).coerceAtLeast(100f)
    kit.textEllipsized(c, product.name, textX, top + 28f, nameMaxW, UiGrid.TEXT_BODY, kit.ink, true)
    val badgeLeft = textX + minOf(kit.measure(product.name, UiGrid.TEXT_BODY, true), nameMaxW) + 6f
    val pillRect = RectF(badgeLeft, top + 12f, minOf(badgeLeft + pillW, 316f), top + 32f)
    kit.rounded(c, pillRect, pillBg, 6f)
    kit.centerText(c, statusText, pillRect, UiGrid.TEXT_LABEL, pillColor, true)

    val avail = inv?.availableStock ?: product.stock ?: 0
    val reserved = inv?.reservedStock ?: 0
    val sold = inv?.soldStock ?: 0
    val total = inv?.totalStock ?: (avail + reserved + sold)
    val invLine = "Total $total · Sisa $avail · Reservasi $reserved · Terjual $sold"
    kit.textEllipsized(
        c,
        invLine,
        textX,
        top + 50f,
        224f,
        UiGrid.TEXT_LABEL,
        if (isOut) kit.danger else kit.muted,
        isOut,
    )

    val poSuffix = if (product.allowsNextDay) {
        val rem = inv?.poRemaining
        val quota = inv?.poQuota ?: product.poDailyQuota
        when {
            rem != null && rem <= 0 -> " · KUOTA PO HABIS"
            rem != null && quota != null -> " · Sisa PO $rem/$quota"
            rem != null -> " · Sisa PO $rem"
            quota != null -> " · Kuota PO $quota"
            else -> ""
        }
    } else ""
    val metaColor = if (poSuffix.contains("HABIS")) kit.danger else if (product.allowsNextDay) kit.star else kit.muted
    kit.textEllipsized(
        c,
        "${formatRupiah(product.priceIdr)} · ${product.scheduleBadgeLabel}$poSuffix",
        textX,
        top + 69f,
        224f,
        UiGrid.TEXT_LABEL,
        metaColor,
        poSuffix.contains("HABIS"),
    )

    kit.text(c, "Ubah", textX, top + 96f, UiGrid.TEXT_LABEL, kit.blue, true)
    val editW = kit.measure("Ubah", UiGrid.TEXT_LABEL, true)
    kit.text(c, "·", textX + editW + 8f, top + 96f, UiGrid.TEXT_LABEL, kit.muted)
    kit.text(c, "Hapus", textX + editW + 18f, top + 96f, UiGrid.TEXT_LABEL, kit.danger, true)

    bounds.putVisible(
        "productEdit:$id",
        RectF(textX - 6f, top + 68f, textX + editW + 12f, top + height),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )
    bounds.putVisible(
        "productDelete:$id",
        RectF(textX + editW + 14f, top + 68f, textX + editW + 76f, top + height),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    val toggle = RectF(320f, top + 30f, UiGrid.RIGHT, top + 78f)
    sellerSwitch(c, product.available, UiGrid.RIGHT, top + 54f)
    bounds.putVisible(
        "productToggle:$id",
        toggle,
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    bounds.putVisible(
        "productEdit:$id",
        RectF(UiGrid.PAD, top, 316f, top + 68f),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )

    if (!last) sellerDivider(c, top + height, textX, UiGrid.RIGHT)
}

private fun JajaninView.drawProductImageUrl(c: Canvas, imageUrl: String?, rect: RectF) {
    val url = imageUrl?.takeIf { it.startsWith("https://") }
    val bitmap = url?.let { ProductImageCache.images[it] }
    if (bitmap == null) {
        kit.rounded(c, rect, kit.tint, 8f)
        kit.centerText(c, "J", rect, 20f, kit.blue, true)
        if (url != null) activity()?.loadProductImage(url)
        return
    }
    com.jajanin.app.core.ui.drawBitmapCenterCrop(c, bitmap, rect, 8f)
}

private fun JajaninView.drawOrderCard(
    c: Canvas,
    order: AdminOrder,
    summaryLines: List<String>,
    cancelLines: List<String>,
    extraH: Float,
    cancelExtraH: Float,
    top: Float,
    height: Float,
    bottomLimit: Float,
) {
    val card = RectF(UiGrid.PAD, top, UiGrid.RIGHT, top + height)
    drawOrderCardSurface(c, kit, card, order.status)

    // Row 1: Kode ambil + Nama Pembeli + Lencana Status Konsisten
    val codeTag = RectF(30f, top + 12f, 82f, top + 36f)
    kit.rounded(c, codeTag, kit.tint, UiGrid.PILL_RADIUS)
    kit.centerText(c, "#${order.pickupCode}", codeTag, UiGrid.TEXT_LABEL, kit.blue, true)

    val pillRect = drawUnifiedStatusBadge(c, kit, order.status, 360f, top + 12f, height = 24f)

    val (cleanBuyer, _) = com.jajanin.app.data.repository.splitBuyerNameAndNis(order.buyerName)
    val buyerMaxW = (pillRect.left - 90f - 8f).coerceAtLeast(80f)
    kit.textEllipsized(c, "$cleanBuyer · ${order.timeLabel}", 90f, top + 29f, buyerMaxW, UiGrid.TEXT_BODY, kit.ink, true)

    // Row 2: Strip Produk + Harga + Tanggal Pengambilan Aktual
    val isConfirmedBanner = order.status.equals(STATUS_CONFIRMED, true) ||
        order.status.equals(STATUS_PREPARING, true) ||
        order.status.equals(STATUS_PROCESSING_LEGACY, true)
    val prodStrip = RectF(30f, top + 44f, 360f, top + 96f + extraH)
    kit.rounded(
        c,
        prodStrip,
        if (isConfirmedBanner) kit.tint else kit.bg,
        8f,
        if (isConfirmedBanner) kit.blue else kit.border,
    )
    val firstOrderItem = order.items.firstOrNull()
    val matchedOrderProd = firstOrderItem?.let { resolveOrderItemProduct(it.menuItemId, it.displayBaseName) }
    val itemThumb = RectF(36f, top + 50f, 76f, top + 90f)
    drawProductImageUrl(c, matchedOrderProd?.imageUrl, itemThumb)

    val total = formatRupiah(order.totalIdr)
    val totalWidth = kit.measure(total, UiGrid.TEXT_BODY, true)
    summaryLines.forEachIndexed { idx, line ->
        kit.text(c, line, 84f, top + 64f + idx * 18f, UiGrid.TEXT_BODY, kit.ink, true)
    }
    kit.textRight(c, total, 352f, top + 64f, totalWidth + 12f, UiGrid.TEXT_BODY, kit.blue, true)

    val schedColor = if (order.isPreOrder) kit.star else kit.muted
    kit.textEllipsized(
        c,
        "Ambil: ${order.pickupScheduleLabel}",
        84f,
        top + 86f + extraH,
        266f,
        UiGrid.TEXT_LABEL,
        schedColor,
        order.isPreOrder,
    )

    // Alasan batal dibungkus rapi jika pesanan dibatalkan
    var curY = top + 116f + extraH
    if (cancelLines.isNotEmpty()) {
        cancelLines.forEach { line ->
            kit.text(c, line, 30f, curY, UiGrid.TEXT_LABEL, kit.danger)
            curY += 16f
        }
        curY += 4f
    }

    val (payLabel, payColor) = paymentLabel(order.paymentStatus)
    val payment = if (order.paymentMethod == "cash") "Tunai" else "Midtrans"
    kit.text(c, "$payment · $payLabel", 30f, curY + 2f, UiGrid.TEXT_LABEL, payColor, true)

    val unreadOrder = unreadChatByOrder[order.id] ?: 0
    val chatLabel = if (unreadOrder > 0) "Chat ($unreadOrder)" else "Chat"
    val nextAction = statusNextAction(order.status)
    if (nextAction != null) {
        val btnTop = curY + 12f
        val btnBot = btnTop + 40f
        kit.line(c, 30f, btnTop - 5f, 360f, btnTop - 5f, kit.divider)

        val chatBtn = RectF(30f, btnTop, 110f, btnBot)
        kit.rounded(
            c,
            chatBtn,
            if (unreadOrder > 0) kit.blue else kit.tint,
            UiGrid.BTN_RADIUS,
            if (unreadOrder > 0) null else kit.blue,
        )
        kit.centerText(c, chatLabel, chatBtn, UiGrid.TEXT_LABEL, if (unreadOrder > 0) Color.WHITE else kit.blue, true)
        press(c, "chatOrder:${order.id}", chatBtn, UiGrid.BTN_RADIUS)
        bounds.putVisible(
            "chatOrder:${order.id}",
            RectF(chatBtn.left, chatBtn.top - 4f, chatBtn.right, chatBtn.bottom + 4f),
            topLimit = HEADER_H,
            bottomLimit = bottomLimit,
        )

        val canCancel = com.jajanin.app.data.repository.sellerCanCancelOrder(order)
        if (canCancel) {
            val cancel = RectF(118f, btnTop, 206f, btnBot)
            kit.rounded(c, cancel, kit.dangerBorder, UiGrid.BTN_RADIUS, kit.danger)
            kit.centerText(c, "Batalkan", cancel, UiGrid.TEXT_LABEL, kit.danger, true)
            press(c, "adminCancel:${order.id}", cancel, UiGrid.BTN_RADIUS)
            bounds.putVisible(
                "adminCancel:${order.id}",
                RectF(cancel.left, cancel.top - 4f, cancel.right, cancel.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }

        val action = RectF(if (canCancel) 214f else 118f, btnTop, 360f, btnBot)
        val lockReason = sellerPoAdvanceBlockReason(order, nextAction.second)
        if (lockReason != null) {
            val needsQris = order.paymentMethod.equals("qris", ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val needsCashPaid = nextAction.second.equals(STATUS_COMPLETED, ignoreCase = true) &&
                !order.paymentStatus.equals("paid", ignoreCase = true)
            val lockedLabel = when {
                needsQris -> "Tunggu Midtrans"
                needsCashPaid -> "Tandai Lunas"
                order.pickupDate.isNotBlank() && order.pickupDate > OrderRepository.todayWibDateString() ->
                    "Hari-H: ${formatShortIdDate(order.pickupDate)}"
                else -> "Terkunci"
            }
            kit.rounded(c, action, kit.warnBox, UiGrid.BTN_RADIUS, kit.star)
            kit.centerText(c, lockedLabel, action, UiGrid.TEXT_LABEL, kit.star, true)
            bounds.putVisible(
                "adminStatus:${order.id}",
                RectF(action.left, action.top - 4f, action.right, action.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        } else {
            kit.rounded(c, action, kit.blue, UiGrid.BTN_RADIUS)
            drawCenteredButtonWithArrow(c, nextAction.first, action, UiGrid.TEXT_LABEL, Color.WHITE)
            press(c, "adminStatus:${order.id}", action, UiGrid.BTN_RADIUS)
            bounds.putVisible(
                "adminStatus:${order.id}",
                RectF(action.left, action.top - 4f, action.right, action.bottom + 4f),
                topLimit = HEADER_H,
                bottomLimit = bottomLimit,
            )
        }
    } else {
        val chatBtn = RectF(276f, curY - 14f, 360f, curY + 14f)
        kit.rounded(
            c,
            chatBtn,
            if (unreadOrder > 0) kit.blue else kit.tint,
            UiGrid.PILL_RADIUS,
            if (unreadOrder > 0) null else kit.blue,
        )
        kit.centerText(c, chatLabel, chatBtn, UiGrid.TEXT_LABEL, if (unreadOrder > 0) Color.WHITE else kit.blue, true)
        press(c, "chatOrder:${order.id}", chatBtn, UiGrid.PILL_RADIUS)
        bounds.putVisible(
            "chatOrder:${order.id}",
            RectF(chatBtn.left, chatBtn.top - 10f, chatBtn.right, chatBtn.bottom + 10f),
            topLimit = HEADER_H,
            bottomLimit = bottomLimit,
        )
    }

    val bodyHitBottom = if (nextAction != null) top + 112f + extraH + cancelExtraH else top + height
    bounds.putVisible(
        "adminOrder:${order.id}",
        RectF(card.left, card.top, card.right, bodyHitBottom),
        topLimit = HEADER_H,
        bottomLimit = bottomLimit,
    )
}

private fun JajaninView.drawOrdersEmpty(c: Canvas, top: Float, h: Float) {
    if (top > h - NAV_CLEAR) return
    when {
        adminLoading && adminOrders.isEmpty() -> kit.centerText(
            c, "Memuat pesanan...", RectF(24f, top, 366f, top + 64f), UiGrid.TEXT_BODY, kit.muted,
        )
        adminError != null && adminOrders.isEmpty() -> kit.centerText(
            c, "Gagal memuat pesanan. Coba lagi.",
            RectF(24f, top, 366f, top + 64f), UiGrid.TEXT_BODY, kit.danger,
        )
        else -> {
            val panel = RectF(UiGrid.PAD, top, UiGrid.RIGHT, top + 92f)
            sellerSurface(c, panel)
            drawIcon(c, "receipt", 38f, panel.centerY(), 20f, kit.muted)
            val emptyTitle = when (adminFilter) {
                "Dibatalkan" -> "Belum ada pesanan yang dibatalkan"
                "Selesai" -> "Belum ada pesanan selesai"
                else -> if (adminOrders.isEmpty()) "Belum ada pesanan masuk" else "Tidak ada pesanan aktif di tahap ini"
            }
            kit.text(c, emptyTitle, 60f, top + 38f, UiGrid.TEXT_BODY, kit.ink, true)
            kit.textEllipsized(
                c,
                "Pesanan sesuai filter akan tampil otomatis di sini.",
                60f,
                top + 60f,
                296f,
                UiGrid.TEXT_LABEL,
                kit.muted,
            )
        }
    }
}

private fun JajaninView.drawSellerTopHeader(
    c: Canvas,
    title: String,
    subtitle: String,
) {
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)

    kit.textEllipsized(c, title, UiGrid.PAD, 27f, 240f, UiGrid.TEXT_TITLE, kit.ink, true)
    kit.textEllipsized(c, subtitle, UiGrid.PAD, 46f, 240f, UiGrid.TEXT_LABEL, kit.muted)

    drawIcon(c, "refresh", 286f, 30f, 18f, kit.ink)
    press(c, "adminRefresh", RectF(264f, 6f, 308f, 54f), 8f)
    bounds["adminRefresh"] = RectF(264f, 6f, 308f, 54f)

    drawIcon(c, "bell", 322f, 30f, 18f, kit.ink)
    press(c, "adminBell", RectF(308f, 6f, 344f, 54f), 8f)
    bounds["adminBell"] = RectF(308f, 6f, 344f, 54f)
    val notifCount = adminActionableCount()
    if (notifCount > 0) {
        sellerDot(c, 330f, 21f, kit.danger, 3.5f)
    }

    val stallInitial = (myStallName.trim().firstOrNull() ?: 'W').uppercaseChar().toString()
    val avatar = RectF(346f, 16f, UiGrid.RIGHT, 44f)
    kit.rounded(c, avatar, kit.tint, 14f)
    kit.centerText(c, stallInitial, avatar, UiGrid.TEXT_LABEL, kit.blue, true)
    bounds["adminProfile"] = RectF(342f, 6f, UiGrid.RIGHT + 4f, 54f)

    kit.line(c, UiGrid.PAD, HEADER_H, UiGrid.RIGHT, HEADER_H, kit.divider)
    c.restore()
}

private fun JajaninView.drawNotifPanel(c: Canvas, w: Float, h: Float, today: List<AdminOrder>) {
    kit.rect(c, 0f, 0f, w, h, Color.argb(150, 15, 20, 35))
    bounds["adminNotifClose"] = RectF(0f, 0f, w, h)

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
    val lineH = 62f
    val panelBottom = minOf(panelTop + 48f + shown.size * lineH + 12f, h - NAV_CLEAR)
    sellerSurface(c, RectF(UiGrid.PAD, panelTop, UiGrid.RIGHT, panelBottom))
    kit.text(c, "Notifikasi Cepat", 32f, panelTop + 30f, UiGrid.TEXT_SUBTITLE, kit.ink, true)

    val close = RectF(326f, panelTop + 2f, 374f, panelTop + 50f)
    drawIcon(c, "close", close.centerX(), close.centerY(), 16f, kit.muted)
    bounds["adminNotifCloseBtn"] = RectF(close)
    kit.line(c, 28f, panelTop + 48f, 362f, panelTop + 48f, kit.divider)

    if (shown.isEmpty()) {
        kit.textEllipsized(c, "Belum ada notifikasi baru.", 32f, panelTop + 76f, 326f, UiGrid.TEXT_BODY, kit.muted)
        return
    }
    shown.forEachIndexed { index, (order, isNew) ->
        val top = panelTop + 48f + index * lineH
        if (top + lineH > panelBottom) return@forEachIndexed
        sellerDot(c, 32f, top + 24f, if (isNew) kit.star else kit.blue, 3.5f)
        val title = if (isNew) "Pesanan baru · ${order.buyerName}" else "Menunggu bayar Midtrans · ${order.buyerName}"
        kit.textEllipsized(c, title, 44f, top + 24f, 304f, UiGrid.TEXT_BODY, kit.ink, true)
        kit.textEllipsized(
            c,
            "#${order.pickupCode} · ${order.timeLabel} · ${formatRupiah(order.totalIdr)}",
            44f, top + 45f, 304f, UiGrid.TEXT_LABEL, kit.muted,
        )
        if (index < shown.size - 1) sellerDivider(c, top + lineH, 28f, 362f)
        press(c, "adminNotifOrder:${order.id}", RectF(24f, top + 2f, 366f, top + lineH - 2f), 8f)
        bounds["adminNotifOrder:${order.id}"] = RectF(24f, top + 2f, 366f, top + lineH - 2f)
    }
}
