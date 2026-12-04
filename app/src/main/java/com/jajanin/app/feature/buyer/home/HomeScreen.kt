package com.jajanin.app.feature.buyer.home

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.GLASS_TOP_OFFSET
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.UiTokens
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.drawBitmapCenterCrop
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.drawProductImage
import com.jajanin.app.core.ui.drawSectionHeader
import com.jajanin.app.core.ui.drawStatusBadge
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.data.model.ProductRow
import com.jajanin.app.data.repository.SalesStat
import com.jajanin.app.feature.buyer.store_discovery.drawHomeStoreDiscoverySection
import com.jajanin.app.feature.developer.inboxUnreadCount
import com.jajanin.app.feature.seller.loadProductImage

private const val HEADER_H = UiTokens.HEADER_H
private const val NAV_HEIGHT = GLASS_TOP_OFFSET

internal fun JajaninView.drawHome(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val off = -scroll
    val hasCart = cart.isNotEmpty()
    val bottomClip = if (hasCart) h - NAV_HEIGHT - 68f else h - NAV_HEIGHT - 4f
    fun isVisible(top: Float, bottom: Float): Boolean = bottom >= HEADER_H && top <= bottomClip

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + 16f + off

    // 1. Sapaan Pengguna & Status Kantin Live (klik untuk Profil)
    val suspended = myAccountStatus == "suspended"
    val greetRect = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + 44f)
    if (isVisible(greetRect.top, greetRect.bottom)) {
        val rawName = myDisplayName.trim().ifBlank { "Teman Jajanin" }
        val firstName = rawName.substringBefore(' ').take(14)
        val initial = (firstName.firstOrNull() ?: 'J').uppercaseChar().toString()
        val avatar = RectF(UiTokens.SCREEN_MARGIN, y + 2f, UiTokens.SCREEN_MARGIN + 40f, y + 42f)
        val avatarUrl = myAvatarUrl.takeIf { it.startsWith("https://") }
        val avatarBmp = avatarUrl?.let { ProductImageCache.images[it] }
        if (avatarBmp != null) {
            drawBitmapCenterCrop(c, avatarBmp, avatar, 20f)
            kit.rounded(c, avatar, Color.TRANSPARENT, 20f, kit.border)
        } else {
            kit.rounded(c, avatar, kit.tint, 20f, kit.border)
            kit.centerText(c, initial, avatar, UiTokens.TEXT_CARD_TITLE, kit.blue, true)
            if (avatarUrl != null) activity()?.loadProductImage(avatarUrl)
        }

        val isDevHeader = StoreVerifiedBadge.isDevIdentity(
            view = this,
            name = rawName,
            nis = myNis,
            stallId = myStallId.orEmpty(),
        )
        val textLeft = avatar.right + 12f
        val maxGreetW = UiTokens.CONTENT_RIGHT - textLeft - 24f
        StoreVerifiedBadge.drawInlineWithStoreName(
            view = this,
            c = c,
            storeName = "Halo, $firstName",
            isVerified = isDevHeader,
            x = textLeft,
            baselineY = y + 18f,
            maxTotalWidth = maxGreetW,
            textSize = UiTokens.TEXT_CARD_TITLE,
            textColor = kit.ink,
            bold = true,
            isDev = isDevHeader,
            nis = myNis,
        )

        val dotColor = if (suspended) kit.danger else kit.success
        kit.rounded(c, RectF(textLeft, y + 29f, textLeft + 8f, y + 37f), dotColor, 4f)
        val clockPart = "${serverClockLabel()} · "
        val clockW = kit.measure(clockPart, UiTokens.TEXT_CAPTION, false)
        kit.text(c, clockPart, textLeft + 13f, y + 37f, UiTokens.TEXT_CAPTION, kit.muted)
        val rightStatus = if (suspended) "Akun ditangguhkan" else "Buka · Hari Ini & PO"
        val statusColor = if (suspended) kit.danger else kit.success
        kit.textEllipsized(
            c,
            rightStatus,
            textLeft + 13f + clockW,
            y + 37f,
            (UiTokens.CONTENT_RIGHT - (textLeft + 13f + clockW) - 20f).coerceAtLeast(60f),
            UiTokens.TEXT_CAPTION,
            statusColor,
            true,
        )
        drawIcon(c, "chevronRight", UiTokens.CONTENT_RIGHT - 8f, greetRect.centerY(), 14f, kit.muted)
        press(c, "homeProfile", greetRect, UiTokens.RADIUS_BUTTON)
    }
    bounds.putVisible("homeProfile", greetRect, topLimit = HEADER_H, bottomLimit = bottomClip)
    if (currentScreen == Screen.HOME) postInvalidateDelayed(1000)
    y += 44f + 16f

    // 2. Satu Kartu Pesanan Aktif yang Jelas (bila ada)
    val activeOrder = myOrders.firstOrNull { !isTerminalStatus(it.status) }
    if (activeOrder != null) {
        val summaryText = activeOrder.itemsSummary.ifBlank { "Pesanan kantin sedang diproses" }
        val sumLines = kit.wrap(summaryText, UiTokens.CONTENT_WIDTH - UiTokens.CARD_PAD * 2f, UiTokens.TEXT_BODY, maxLines = 2, bold = true)
        val lineStep = 19f
        val sumH = sumLines.size * lineStep
        val cardH = UiTokens.CARD_PAD + 28f + 10f + sumH + 10f + 18f + UiTokens.CARD_PAD
        val orderCard = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + cardH)
        if (isVisible(orderCard.top, orderCard.bottom)) {
            kit.card(c, orderCard, UiTokens.RADIUS_CARD)
            val innerLeft = orderCard.left + UiTokens.CARD_PAD
            val innerRight = orderCard.right - UiTokens.CARD_PAD
            val badgeRect = drawStatusBadge(
                c = c,
                kit = kit,
                status = activeOrder.status,
                anchorX = innerRight,
                top = orderCard.top + UiTokens.CARD_PAD,
                alignRight = true,
            )
            kit.textEllipsized(
                c,
                "Pesanan Aktif · #${activeOrder.pickupCode}",
                innerLeft,
                badgeRect.centerY() + 5f,
                (badgeRect.left - innerLeft - 10f).coerceAtLeast(100f),
                UiTokens.TEXT_CARD_TITLE,
                kit.blue,
                true,
            )

            val sumStartY = badgeRect.bottom + 22f
            sumLines.forEachIndexed { idx, line ->
                kit.text(c, line, innerLeft, sumStartY + idx * lineStep, UiTokens.TEXT_BODY, kit.ink, true)
            }

            val footerY = orderCard.bottom - UiTokens.CARD_PAD
            kit.text(c, "Ketuk untuk pantau pesanan", innerLeft, footerY, UiTokens.TEXT_CAPTION, kit.muted)
            drawTrailingActionWithArrow(c, "Detail", innerRight, footerY, UiTokens.TEXT_CAPTION, kit.blue)
            press(c, "orders", orderCard, UiTokens.RADIUS_CARD)
        }
        bounds.putVisible("orders", orderCard, topLimit = HEADER_H, bottomLimit = bottomClip)
        y += cardH + UiTokens.SECTION_GAP
    }

    // 3. Kolom Pencarian Menu (48f, radius 14f) + Tombol Warung Sekunder
    val search = RectF(UiTokens.SCREEN_MARGIN, y, 266f, y + UiTokens.BUTTON_H)
    val storeBtn = RectF(278f, y, UiTokens.CONTENT_RIGHT, y + UiTokens.BUTTON_H)
    val menuSearchFocused = inlineSearchActiveTarget == InlineSearchOverlay.TARGET_MENU
    if (isVisible(search.top, search.bottom)) {
        val searchActive = menuSearchFocused || query.isNotBlank()
        kit.inputBox(c, search, focused = searchActive)
        AppIcon.draw(c, "search", search.left + 18f, search.centerY(), 16f, if (searchActive) kit.blue else kit.muted)
        if (menuSearchFocused) {
            setInlineSearchFieldBounds(
                left = search.left + 38f,
                top = search.top,
                right = if (query.isNotBlank()) search.right - 38f else search.right - 12f,
                bottom = search.bottom,
                textSize = UiTokens.TEXT_BODY,
            )
        } else {
            val searchText = if (query.isBlank()) "Cari menu atau minuman..." else query
            val maxTxtW = if (query.isBlank()) search.width() - 50f else search.width() - 78f
            kit.textEllipsized(
                c,
                searchText,
                search.left + 38f,
                search.centerY() + 4.5f,
                maxTxtW,
                UiTokens.TEXT_BODY,
                if (query.isBlank()) kit.muted else kit.ink,
                query.isNotBlank(),
            )
        }
        if (query.isNotBlank()) {
            val clearRect = RectF(search.right - 38f, search.top + 4f, search.right - 2f, search.bottom - 4f)
            AppIcon.draw(c, "close", clearRect.centerX(), clearRect.centerY(), 14f, kit.muted)
            bounds.putVisible("clearSearch", clearRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        }

        // Tombol tinted sekunder (48f tinggi, radius 14f)
        kit.rounded(c, storeBtn, kit.tint, UiTokens.RADIUS_BUTTON, kit.blue)
        val storeLabelW = kit.measure("Warung", UiTokens.TEXT_BODY, true)
        val storeGroupW = 16f + 6f + storeLabelW
        val storeStartX = storeBtn.centerX() - storeGroupW * 0.5f
        AppIcon.draw(c, "store", storeStartX + 8f, storeBtn.centerY(), 16f, kit.blue)
        kit.text(c, "Warung", storeStartX + 22f, storeBtn.centerY() + 4.5f, UiTokens.TEXT_BODY, kit.blue, true)
        press(c, "openStoreSearch", storeBtn, UiTokens.RADIUS_BUTTON)
    }
    bounds.putVisible(
        "search",
        RectF(search.left, search.top, if (query.isNotBlank()) search.right - 38f else search.right, search.bottom),
        topLimit = HEADER_H,
        bottomLimit = bottomClip,
    )
    bounds.putVisible("openStoreSearch", storeBtn, topLimit = HEADER_H, bottomLimit = bottomClip)
    y += UiTokens.BUTTON_H + UiTokens.SECTION_GAP

    // 4. Jelajahi Warung (Foto warung lebih besar, kartu 18f)
    if (activeCategory == "All" && query.isBlank()) {
        y = drawHomeStoreDiscoverySection(c, y, ::isVisible, HEADER_H, bottomClip)
    }

    // 5. Paling Laris (Kartu 18f dengan foto lebih besar & tipografi minimal 11f)
    val rankedTrending = computeTrendingTop3(products, topSellingStats)
    if (rankedTrending.isNotEmpty() && activeCategory == "All" && query.isBlank()) {
        y = drawSectionHeader(
            c = c,
            title = "Paling Laris",
            top = y,
            trailing = "Penjualan terbanyak",
            trailingColor = kit.muted,
            visible = isVisible(y, y + 28f),
            topLimit = HEADER_H,
            bottomLimit = bottomClip,
        )
        y += 8f

        if (rankedTrending.size >= 2) {
            val colGap = UiTokens.CARD_GAP
            val colW = (UiTokens.CONTENT_WIDTH - colGap) / 2f
            val cardH = 248f
            val rowTop = y
            if (isVisible(rowTop, rowTop + cardH)) {
                rankedTrending.take(2).forEachIndexed { idx, (product, stat) ->
                    val left = UiTokens.SCREEN_MARGIN + idx * (colW + colGap)
                    val cardRect = RectF(left, rowTop, left + colW, rowTop + cardH)
                    kit.card(c, cardRect, UiTokens.RADIUS_CARD)

                    val imgRect = RectF(left + 12f, rowTop + 12f, left + colW - 12f, rowTop + 132f)
                    drawProductImage(c, product, imgRect, UiTokens.RADIUS_MEDIA)

                    val trendInv = catalogInventory[product.id]
                    val trendStoreOpen = product.stallId?.let { storeDirectoryById[it]?.isOpen } ?: true
                    val trendBadge = product.buyerUnavailableBadge(trendInv, trendStoreOpen)
                    if (trendBadge != null) {
                        kit.rounded(c, imgRect, Color.argb(148, 13, 17, 26), UiTokens.RADIUS_MEDIA)
                        val badgeLbl = friendlyUnavailLabel(trendBadge)
                        val bw = (kit.measure(badgeLbl, UiTokens.TEXT_BADGE, true) + 20f).coerceAtMost(imgRect.width() - 16f)
                        val bRect = RectF(imgRect.centerX() - bw * 0.5f, imgRect.centerY() - 13f, imgRect.centerX() + bw * 0.5f, imgRect.centerY() + 13f)
                        kit.pill(c, badgeLbl, bRect, kit.danger, Color.WHITE, textSize = UiTokens.TEXT_BADGE)
                    }

                    val rankRect = RectF(imgRect.left + 8f, imgRect.top + 8f, imgRect.left + 44f, imgRect.top + 32f)
                    kit.pill(c, "#${idx + 1}", rankRect, kit.blue, Color.WHITE, textSize = UiTokens.TEXT_BADGE)

                    val isFav = favoriteIds.contains(product.id)
                    val favRect = RectF(imgRect.right - 38f, imgRect.top + 6f, imgRect.right - 6f, imgRect.top + 38f)
                    kit.rounded(c, favRect, if (kit.isDark) Color.argb(200, 26, 32, 48) else Color.argb(232, 255, 255, 255), 16f)
                    drawIcon(c, if (isFav) "heartFill" else "heart", favRect.centerX(), favRect.centerY(), 15f, if (isFav) kit.danger else kit.ink)

                    val innerL = left + UiTokens.CARD_PAD
                    val innerW = colW - UiTokens.CARD_PAD * 2f
                    val nameLines = kit.wrap(product.name, innerW, UiTokens.TEXT_CARD_TITLE, maxLines = 2, bold = true)
                    nameLines.forEachIndexed { li, line ->
                        kit.text(c, line, innerL, imgRect.bottom + 24f + li * 19f, UiTokens.TEXT_CARD_TITLE, kit.ink, true)
                    }

                    val storeInfo = product.stallId?.let { storeDirectoryById[it] }
                    val metaY = imgRect.bottom + 66f
                    if (storeInfo != null) {
                        StoreVerifiedBadge.drawInlineWithStoreName(
                            view = this,
                            c = c,
                            storeName = storeInfo.name,
                            isVerified = storeInfo.isVerified,
                            x = innerL,
                            baselineY = metaY,
                            maxTotalWidth = innerW,
                            textSize = UiTokens.TEXT_CAPTION,
                            textColor = kit.muted,
                            bold = false,
                        )
                    } else {
                        kit.textEllipsized(c, "${stat.totalQty}x terjual", innerL, metaY, innerW, UiTokens.TEXT_CAPTION, kit.muted)
                    }

                    val priceY = cardRect.bottom - 16f
                    val soldTxt = "${stat.totalQty}x terjual"
                    val soldW = if (storeInfo != null) kit.measure(soldTxt, UiTokens.TEXT_BADGE, false) + 6f else 0f
                    kit.textEllipsized(
                        c,
                        formatRupiah(product.priceIdr),
                        innerL,
                        priceY,
                        (innerW - soldW).coerceAtLeast(70f),
                        UiTokens.TEXT_CARD_TITLE,
                        kit.blue,
                        true,
                    )
                    if (storeInfo != null) {
                        kit.textRight(c, soldTxt, left + colW - UiTokens.CARD_PAD, priceY, 72f, UiTokens.TEXT_BADGE, kit.muted)
                    }

                    press(c, "item:${product.id}", cardRect, UiTokens.RADIUS_CARD)
                    bounds.putVisible("item:${product.id}", cardRect, topLimit = HEADER_H, bottomLimit = bottomClip)
                    bounds.putVisible("fav:${product.id}", favRect, topLimit = HEADER_H, bottomLimit = bottomClip)
                }
            }
            y += cardH

            if (rankedTrending.size >= 3) {
                y += UiTokens.CARD_GAP
                val (thirdProduct, thirdStat) = rankedTrending[2]
                y = drawTrendingHorizontalCard(c, thirdProduct, thirdStat, rank = 3, top = y, visible = ::isVisible, bottomClip = bottomClip)
            }
        } else {
            val (firstProduct, firstStat) = rankedTrending[0]
            y = drawTrendingHorizontalCard(c, firstProduct, firstStat, rank = 1, top = y, visible = ::isVisible, bottomClip = bottomClip)
        }
        y += UiTokens.SECTION_GAP
    }

    // 6. Kategori Kantin (Chip Bulat Penuh) + Daftar Menu
    val matches = products.filter { product ->
        val categoryMatch = when (activeCategory) {
            "All" -> true
            "Favorites" -> favoriteIds.contains(product.id)
            else -> normalizeCategory(product.category) == activeCategory
        }
        val queryMatch = query.isBlank() ||
            product.name.contains(query.trim(), ignoreCase = true) ||
            product.description.contains(query.trim(), ignoreCase = true)
        categoryMatch && queryMatch
    }

    y = drawSectionHeader(
        c = c,
        title = "Menu Kantin",
        top = y,
        trailing = "${matches.size} menu",
        trailingColor = kit.muted,
        visible = isVisible(y, y + 28f),
        topLimit = HEADER_H,
        bottomLimit = bottomClip,
    )
    y += 8f

    val categorySpecs = listOf(
        "All" to "Semua",
        "Favorites" to if (favoriteIds.isNotEmpty()) "Favorit (${favoriteIds.size})" else "Favorit",
        "Food" to "Makanan",
        "Drinks" to "Minuman",
    )
    var chipX = UiTokens.SCREEN_MARGIN
    var chipRowY = y
    categorySpecs.forEach { (catKey, catLabel) ->
        val active = activeCategory == catKey
        val chipW = (kit.measure(catLabel, UiTokens.TEXT_BODY, active) + 28f).coerceAtLeast(64f)
        if (chipX > UiTokens.SCREEN_MARGIN && chipX + chipW > UiTokens.CONTENT_RIGHT) {
            chipX = UiTokens.SCREEN_MARGIN
            chipRowY += UiTokens.CHIP_H + 10f
        }
        val chipRect = RectF(chipX, chipRowY, chipX + chipW, chipRowY + UiTokens.CHIP_H)
        if (isVisible(chipRect.top, chipRect.bottom)) {
            kit.chip(c, catLabel, chipRect, selected = active, textSize = UiTokens.TEXT_BODY)
            press(c, "cat:$catKey", chipRect, UiTokens.CHIP_H * 0.5f)
        }
        bounds.putVisible("cat:$catKey", chipRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        chipX += chipW + 8f
    }
    y = chipRowY + UiTokens.CHIP_H + 16f

    // 7. Kartu Menu Kantin (Kartu 18f Berkelompok — Tanpa Daftar Hairline)
    when {
        productsLoading && products.isEmpty() -> {
            val stateCard = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + 104f)
            if (isVisible(stateCard.top, stateCard.bottom)) {
                kit.card(c, stateCard, UiTokens.RADIUS_CARD)
                kit.centerText(c, "Memuat menu kantin...", stateCard, UiTokens.TEXT_BODY, kit.muted, true)
            }
            y += 104f + UiTokens.CARD_GAP
        }
        productsError != null && products.isEmpty() -> {
            val errCard = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + 148f)
            if (isVisible(errCard.top, errCard.bottom)) {
                kit.card(c, errCard, UiTokens.RADIUS_CARD, stroke = kit.dangerBorder)
                AppIcon.draw(c, "warning", errCard.centerX(), y + 34f, 24f, kit.danger)
                kit.centerText(c, "Menu gagal dimuat", RectF(errCard.left + 16f, y + 52f, errCard.right - 16f, y + 74f), UiTokens.TEXT_CARD_TITLE, kit.danger, true)
                val retryBtn = RectF(errCard.left + 84f, y + 84f, errCard.right - 84f, y + 84f + UiTokens.BUTTON_H)
                kit.tintedButton(c, "Muat Ulang", retryBtn, kit.tint, kit.blue, radius = UiTokens.RADIUS_BUTTON)
                press(c, "buyerRefresh", retryBtn, UiTokens.RADIUS_BUTTON)
                bounds.putVisible("buyerRefresh", retryBtn, topLimit = HEADER_H, bottomLimit = bottomClip)
            }
            y += 148f + UiTokens.CARD_GAP
        }
        matches.isEmpty() -> {
            val emptyMsg = when {
                activeCategory == "Favorites" -> "Belum ada menu favorit. Ketuk ikon hati pada menu."
                query.isBlank() -> "Belum ada menu tersedia saat ini."
                else -> "Menu \"$query\" tidak ditemukan."
            }
            val emptyCard = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + 112f)
            if (isVisible(emptyCard.top, emptyCard.bottom)) {
                kit.card(c, emptyCard, UiTokens.RADIUS_CARD)
                AppIcon.draw(c, "store", emptyCard.centerX(), y + 36f, 24f, kit.muted)
                kit.textWrapped(c, emptyMsg, emptyCard.left + 24f, y + 68f, emptyCard.width() - 48f, UiTokens.TEXT_BODY, kit.muted, maxLines = 2)
            }
            y += 112f + UiTokens.CARD_GAP
        }
        else -> {
            matches.forEachIndexed { index, product ->
                y = drawHomeProductCard(c, product, y, ::isVisible, bottomClip)
                if (index < matches.lastIndex) y += UiTokens.CARD_GAP
            }
        }
    }

    c.restoreToCount(bodySave)

    contentHeight = (y - off) + (if (hasCart) 76f else 24f)

    // 8. Satu Tombol Primary Solid per Layar: Bilah Checkout Melayang (48f, 14f)
    val cartCount = cart.values.sum()
    if (cartCount > 0) {
        val totalCartIdr = cart.entries.sumOf { (cartKey, qty) ->
            val pid = com.jajanin.app.data.model.productIdFromCartKey(cartKey)
            val p = products.firstOrNull { it.id == pid }
                ?: storeProfileProducts.firstOrNull { it.id == pid }
            (p?.priceIdr ?: 0) * qty
        }
        c.save()
        c.translate(-slideX, 0f)
        val floatBottom = h - NAV_HEIGHT - 12f
        val floatBar = RectF(UiTokens.SCREEN_MARGIN, floatBottom - UiTokens.BUTTON_H, UiTokens.CONTENT_RIGHT, floatBottom)
        kit.rounded(
            c,
            RectF(floatBar.left, floatBar.top + 3f, floatBar.right, floatBar.bottom + 5f),
            Color.argb(if (kit.isDark) 90 else 44, 0, 50, 140),
            UiTokens.RADIUS_BUTTON,
        )
        kit.rounded(c, floatBar, kit.blue, UiTokens.RADIUS_BUTTON)
        val summaryStr = "$cartCount item · ${formatRupiah(totalCartIdr)}"
        kit.textEllipsized(
            c,
            summaryStr,
            floatBar.left + UiTokens.CARD_PAD,
            floatBar.centerY() + 5f,
            floatBar.width() - 128f,
            UiTokens.TEXT_CARD_TITLE,
            Color.WHITE,
            true,
        )
        drawTrailingActionWithArrow(c, "Checkout", floatBar.right - UiTokens.CARD_PAD, floatBar.centerY() + 5f, UiTokens.TEXT_CARD_TITLE, Color.WHITE)
        press(c, "cartCheckoutBar", floatBar, UiTokens.RADIUS_BUTTON)
        c.restore()
        bounds["cartCheckoutBar"] = floatBar
    }

    // 9. Header Seragam & Sederhana
    drawHomeTopHeader(c, cartCount)

    drawBottomNav(c, w, h, "Home")
}

private fun JajaninView.drawTrendingHorizontalCard(
    c: Canvas,
    product: ProductRow,
    stat: SalesStat,
    rank: Int,
    top: Float,
    visible: (Float, Float) -> Boolean,
    bottomClip: Float,
): Float {
    val cardH = 128f
    val cardRect = RectF(UiTokens.SCREEN_MARGIN, top, UiTokens.CONTENT_RIGHT, top + cardH)
    if (visible(cardRect.top, cardRect.bottom)) {
        kit.card(c, cardRect, UiTokens.RADIUS_CARD)
        val imgRect = RectF(cardRect.left + UiTokens.CARD_PAD, cardRect.top + UiTokens.CARD_PAD, cardRect.left + UiTokens.CARD_PAD + 96f, cardRect.bottom - UiTokens.CARD_PAD)
        drawProductImage(c, product, imgRect, UiTokens.RADIUS_MEDIA)

        val trendInv = catalogInventory[product.id]
        val trendStoreOpen = product.stallId?.let { storeDirectoryById[it]?.isOpen } ?: true
        val trendBadge = product.buyerUnavailableBadge(trendInv, trendStoreOpen)
        if (trendBadge != null) {
            kit.rounded(c, imgRect, Color.argb(148, 13, 17, 26), UiTokens.RADIUS_MEDIA)
            val lbl = friendlyUnavailLabel(trendBadge)
            val bw = (kit.measure(lbl, UiTokens.TEXT_BADGE, true) + 18f).coerceAtMost(imgRect.width() - 8f)
            val bRect = RectF(imgRect.centerX() - bw * 0.5f, imgRect.centerY() - 12f, imgRect.centerX() + bw * 0.5f, imgRect.centerY() + 12f)
            kit.pill(c, lbl, bRect, kit.danger, Color.WHITE, textSize = UiTokens.TEXT_BADGE)
        }

        val rankRect = RectF(imgRect.left + 6f, imgRect.top + 6f, imgRect.left + 40f, imgRect.top + 28f)
        kit.pill(c, "#$rank", rankRect, kit.blue, Color.WHITE, textSize = UiTokens.TEXT_BADGE)

        val infoLeft = imgRect.right + 14f
        val isFav = favoriteIds.contains(product.id)
        val favRect = RectF(cardRect.right - UiTokens.CARD_PAD - 34f, cardRect.top + 12f, cardRect.right - UiTokens.CARD_PAD, cardRect.top + 46f)
        kit.rounded(c, favRect, kit.surfaceSoft, 17f)
        drawIcon(c, if (isFav) "heartFill" else "heart", favRect.centerX(), favRect.centerY(), 15f, if (isFav) kit.danger else kit.muted)

        val nameLines = kit.wrap(product.name, (favRect.left - infoLeft - 8f).coerceAtLeast(100f), UiTokens.TEXT_CARD_TITLE, maxLines = 2, bold = true)
        nameLines.forEachIndexed { li, line ->
            kit.text(c, line, infoLeft, cardRect.top + 31f + li * 19f, UiTokens.TEXT_CARD_TITLE, kit.ink, true)
        }

        val storeInfo = product.stallId?.let { storeDirectoryById[it] }
        val metaBaseline = cardRect.top + 74f
        if (storeInfo != null) {
            StoreVerifiedBadge.drawInlineWithStoreName(
                view = this,
                c = c,
                storeName = storeInfo.name,
                isVerified = storeInfo.isVerified,
                x = infoLeft,
                baselineY = metaBaseline,
                maxTotalWidth = cardRect.right - UiTokens.CARD_PAD - infoLeft,
                textSize = UiTokens.TEXT_CAPTION,
                textColor = kit.muted,
                bold = false,
            )
        }

        val priceY = cardRect.bottom - 18f
        val soldStr = "${stat.totalQty}x terjual"
        val soldW = kit.measure(soldStr, UiTokens.TEXT_CAPTION, false) + 10f
        kit.textEllipsized(c, formatRupiah(product.priceIdr), infoLeft, priceY, (cardRect.right - UiTokens.CARD_PAD - infoLeft - soldW).coerceAtLeast(80f), UiTokens.TEXT_CARD_TITLE, kit.blue, true)
        kit.textRight(c, soldStr, cardRect.right - UiTokens.CARD_PAD, priceY, 96f, UiTokens.TEXT_CAPTION, kit.muted)

        press(c, "item:${product.id}", cardRect, UiTokens.RADIUS_CARD)
        bounds.putVisible("item:${product.id}", cardRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        bounds.putVisible("fav:${product.id}", favRect, topLimit = HEADER_H, bottomLimit = bottomClip)
    }
    return top + cardH
}

private fun JajaninView.drawHomeProductCard(
    c: Canvas,
    product: ProductRow,
    top: Float,
    visible: (Float, Float) -> Boolean,
    bottomClip: Float,
): Float {
    val innerLeft = UiTokens.SCREEN_MARGIN + UiTokens.CARD_PAD
    val innerRight = UiTokens.CONTENT_RIGHT - UiTokens.CARD_PAD
    val imgSize = 104f
    val infoLeft = innerLeft + imgSize + 14f
    val favSize = 36f
    val titleMaxW = (innerRight - favSize - 8f - infoLeft).coerceAtLeast(100f)
    val infoMaxW = (innerRight - infoLeft).coerceAtLeast(120f)

    val titleLines = kit.wrap(product.name, titleMaxW, UiTokens.TEXT_CARD_TITLE, maxLines = 2, bold = true)
    val storeSummary = product.stallId?.let { storeDirectoryById[it] }
    val titleHeight = titleLines.size * 19f
    var infoY = top + UiTokens.CARD_PAD + titleHeight + 6f
    if (storeSummary != null) infoY += 18f
    infoY += 18f // desc / kategori line
    val pillsTop = infoY + 4f
    val infoBottom = pillsTop + 24f

    val actionTop = maxOf(top + UiTokens.CARD_PAD + imgSize + 14f, infoBottom + 14f)
    val cardBottom = actionTop + UiTokens.BUTTON_H + UiTokens.CARD_PAD
    val cardRect = RectF(UiTokens.SCREEN_MARGIN, top, UiTokens.CONTENT_RIGHT, cardBottom)

    if (visible(cardRect.top, cardRect.bottom)) {
        kit.card(c, cardRect, UiTokens.RADIUS_CARD)

        // Registrasi hit kartu duluan supaya ikon favorit & tombol tambah di dalamnya menang
        bounds.putVisible("item:${product.id}", cardRect, topLimit = HEADER_H, bottomLimit = bottomClip)

        val imgRect = RectF(innerLeft, top + UiTokens.CARD_PAD, innerLeft + imgSize, top + UiTokens.CARD_PAD + imgSize)
        drawProductImage(c, product, imgRect, UiTokens.RADIUS_MEDIA)

        val rowInv = catalogInventory[product.id]
        val storeOpen = storeSummary?.isOpen != false
        val unavailBadge = product.buyerUnavailableBadge(rowInv, storeOpen)
        val available = unavailBadge == null
        if (unavailBadge != null) {
            kit.rounded(c, imgRect, Color.argb(148, 13, 17, 26), UiTokens.RADIUS_MEDIA)
            val badgeLbl = friendlyUnavailLabel(unavailBadge)
            val bw = (kit.measure(badgeLbl, UiTokens.TEXT_BADGE, true) + 20f).coerceAtMost(imgRect.width() - 12f)
            val bRect = RectF(imgRect.centerX() - bw * 0.5f, imgRect.centerY() - 12f, imgRect.centerX() + bw * 0.5f, imgRect.centerY() + 12f)
            kit.pill(c, badgeLbl, bRect, kit.danger, Color.WHITE, textSize = UiTokens.TEXT_BADGE)
        }

        titleLines.forEachIndexed { idx, line ->
            kit.text(c, line, infoLeft, top + UiTokens.CARD_PAD + 15f + idx * 19f, UiTokens.TEXT_CARD_TITLE, kit.ink, true)
        }

        val isFav = favoriteIds.contains(product.id)
        val favRect = RectF(innerRight - favSize, top + 10f, innerRight, top + 10f + favSize)
        kit.rounded(c, favRect, kit.surfaceSoft, favSize * 0.5f)
        drawIcon(c, if (isFav) "heartFill" else "heart", favRect.centerX(), favRect.centerY(), 16f, if (isFav) kit.danger else kit.muted)
        bounds.putVisible("fav:${product.id}", favRect, topLimit = HEADER_H, bottomLimit = bottomClip)

        var textBaseline = top + UiTokens.CARD_PAD + titleHeight + 16f
        if (storeSummary != null) {
            StoreVerifiedBadge.drawInlineWithStoreName(
                view = this,
                c = c,
                storeName = storeSummary.name,
                isVerified = storeSummary.isVerified,
                x = infoLeft,
                baselineY = textBaseline,
                maxTotalWidth = infoMaxW,
                textSize = UiTokens.TEXT_CAPTION,
                textColor = kit.muted,
                bold = false,
            )
            textBaseline += 18f
        }

        val catName = if (normalizeCategory(product.category) == "Food") "Makanan" else "Minuman"
        val liveStock = product.effectiveAvailableStock(rowInv)
        val stockInfo = when {
            unavailBadge != null -> friendlyUnavailLabel(unavailBadge)
            liveStock != null -> "Stok $liveStock"
            else -> "Tersedia"
        }
        val descLine = product.description.takeIf { it.isNotBlank() } ?: "$catName · $stockInfo"
        kit.textEllipsized(c, descLine, infoLeft, textBaseline, infoMaxW, UiTokens.TEXT_CAPTION, kit.muted)

        // Tag jadwal + varian (kapsul bundar penuh, teks >= 11f)
        val schedLabel = product.scheduleBadgeLabel
        val schedW = (kit.measure(schedLabel, UiTokens.TEXT_BADGE, true) + 18f).coerceAtMost(132f)
        val schedPill = RectF(infoLeft, pillsTop, infoLeft + schedW, pillsTop + 24f)
        val isNextOnly = product.orderSchedule == "next_day"
        kit.pill(
            c,
            schedLabel,
            schedPill,
            if (isNextOnly) kit.warnBox else kit.tint,
            if (isNextOnly) kit.warning else kit.blue,
            textSize = UiTokens.TEXT_BADGE,
        )
        if (product.hasVariants) {
            val varLabel = "${product.activeVariantSections.size} varian"
            val varLeft = schedPill.right + 6f
            val availW = innerRight - varLeft
            if (availW >= 54f) {
                val varW = (kit.measure(varLabel, UiTokens.TEXT_BADGE, true) + 16f).coerceAtMost(availW)
                val varPill = RectF(varLeft, pillsTop, varLeft + varW, pillsTop + 24f)
                kit.pill(c, varLabel, varPill, kit.surfaceSoft, kit.muted, stroke = kit.border, textSize = UiTokens.TEXT_BADGE)
            }
        }

        // Baris bawah kartu: Harga + Stok di kiri, tombol aksi 48f tinggi (radius 14f) di kanan
        val priceColor = if (available) kit.ink else kit.muted
        val actionW = 136f
        val priceMaxW = (innerRight - actionW - 12f - innerLeft).coerceAtLeast(100f)
        kit.textEllipsized(c, formatRupiah(product.priceIdr), innerLeft, actionTop + 21f, priceMaxW, UiTokens.TEXT_SECTION, priceColor, true)
        val subStock = when {
            unavailBadge != null -> friendlyUnavailLabel(unavailBadge)
            liveStock != null -> "Tersedia · $liveStock porsi"
            else -> catName
        }
        kit.textEllipsized(c, subStock, innerLeft, actionTop + 40f, priceMaxW, UiTokens.TEXT_CAPTION, kit.muted)

        val inCartQty = com.jajanin.app.data.model.totalQtyForProductInCart(cart, product.id)
        val actionRect = RectF(innerRight - actionW, actionTop, innerRight, actionTop + UiTokens.BUTTON_H)
        if (available) {
            if (product.hasVariants) {
                val label = if (inCartQty > 0) "${inCartQty}x · Pilih" else "+ Pilih"
                kit.tintedButton(
                    c,
                    label,
                    actionRect,
                    kit.tint,
                    kit.blue,
                    stroke = if (inCartQty > 0) kit.blue else null,
                    radius = UiTokens.RADIUS_BUTTON,
                    textSize = UiTokens.TEXT_BODY,
                )
                press(c, "add:${product.id}", actionRect, UiTokens.RADIUS_BUTTON)
                bounds.putVisible("add:${product.id}", actionRect, topLimit = HEADER_H, bottomLimit = bottomClip)
            } else if (inCartQty > 0) {
                kit.rounded(c, actionRect, kit.tint, UiTokens.RADIUS_BUTTON, kit.blue)
                val minusHit = RectF(actionRect.left, actionRect.top, actionRect.left + 44f, actionRect.bottom)
                val plusHit = RectF(actionRect.right - 44f, actionRect.top, actionRect.right, actionRect.bottom)
                AppIcon.draw(c, "minus", minusHit.centerX(), minusHit.centerY(), 15f, kit.blue)
                kit.centerText(c, "$inCartQty", actionRect, UiTokens.TEXT_CARD_TITLE, kit.ink, true)
                AppIcon.draw(c, "plus", plusHit.centerX(), plusHit.centerY(), 15f, kit.blue)
                press(c, "cartMinus:${product.id}", minusHit, UiTokens.RADIUS_BUTTON)
                press(c, "cartPlus:${product.id}", plusHit, UiTokens.RADIUS_BUTTON)
                bounds.putVisible("cartMinus:${product.id}", minusHit, topLimit = HEADER_H, bottomLimit = bottomClip)
                bounds.putVisible("cartPlus:${product.id}", plusHit, topLimit = HEADER_H, bottomLimit = bottomClip)
            } else {
                kit.tintedButton(
                    c,
                    "+ Tambah",
                    actionRect,
                    kit.tint,
                    kit.blue,
                    radius = UiTokens.RADIUS_BUTTON,
                    textSize = UiTokens.TEXT_BODY,
                )
                press(c, "add:${product.id}", actionRect, UiTokens.RADIUS_BUTTON)
                bounds.putVisible("add:${product.id}", actionRect, topLimit = HEADER_H, bottomLimit = bottomClip)
            }
        } else {
            val badgeTxt = friendlyUnavailLabel(unavailBadge)
            val bw = (kit.measure(badgeTxt, UiTokens.TEXT_CAPTION, true) + 24f).coerceIn(74f, actionW)
            val offPill = RectF(innerRight - bw, actionRect.centerY() - 15f, innerRight, actionRect.centerY() + 15f)
            kit.pill(c, badgeTxt, offPill, kit.dangerSoft, kit.danger, textSize = UiTokens.TEXT_CAPTION)
        }

        press(c, "item:${product.id}", cardRect, UiTokens.RADIUS_CARD)
    }
    return cardBottom
}

private fun JajaninView.drawHomeTopHeader(c: Canvas, cartCount: Int) {
    c.save()
    c.translate(-slideX, 0f)

    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bgTrans)
    kit.line(c, UiTokens.SCREEN_MARGIN, HEADER_H, UiTokens.CONTENT_RIGHT, HEADER_H, kit.divider)

    // Merek sederhana di kiri (logo + judul 22f)
    val logoBox = RectF(UiTokens.SCREEN_MARGIN, 15f, UiTokens.SCREEN_MARGIN + 34f, 49f)
    kit.rounded(c, logoBox, kit.blue, 11f)
    kit.centerText(c, "J", logoBox, 17f, Color.WHITE, true)
    kit.text(c, "Jajanin", logoBox.right + 10f, 40f, UiTokens.TEXT_TITLE, kit.ink, true)

    // Dua kontrol bersih di kanan: Tas + Notifikasi (tidak menjejali avatar/nama di header)
    val cartLabel = if (cartCount > 0) "Tas · $cartCount" else "Tas"
    val cartW = (14f + 16f + 6f + kit.measure(cartLabel, UiTokens.TEXT_BODY, true) + 14f).coerceAtLeast(76f)
    val cartBtn = RectF(UiTokens.CONTENT_RIGHT - cartW, 12f, UiTokens.CONTENT_RIGHT, 52f)
    if (cartCount > 0) {
        kit.rounded(c, cartBtn, kit.tint, UiTokens.RADIUS_BUTTON, kit.blue)
        AppIcon.draw(c, "box", cartBtn.left + 20f, cartBtn.centerY(), 16f, kit.blue)
        kit.text(c, cartLabel, cartBtn.left + 34f, cartBtn.centerY() + 4.5f, UiTokens.TEXT_BODY, kit.blue, true)
    } else {
        kit.rounded(c, cartBtn, kit.card, UiTokens.RADIUS_BUTTON, kit.border)
        AppIcon.draw(c, "box", cartBtn.left + 20f, cartBtn.centerY(), 16f, kit.ink)
        kit.text(c, cartLabel, cartBtn.left + 34f, cartBtn.centerY() + 4.5f, UiTokens.TEXT_BODY, kit.ink, true)
    }
    press(c, "cartCheckout", cartBtn, UiTokens.RADIUS_BUTTON)
    bounds["cartCheckout"] = RectF(cartBtn.left, 8f, UiTokens.CONTENT_RIGHT + 4f, 60f)

    val inboxBtn = RectF(cartBtn.left - 48f, 12f, cartBtn.left - 8f, 52f)
    kit.rounded(c, inboxBtn, kit.card, UiTokens.RADIUS_BUTTON, kit.border)
    drawIcon(c, "bell", inboxBtn.centerX(), inboxBtn.centerY(), 18f, kit.ink)
    press(c, "inbox", inboxBtn, UiTokens.RADIUS_BUTTON)
    bounds["inbox"] = RectF(inboxBtn.left - 4f, 8f, inboxBtn.right + 4f, 60f)
    val unread = inboxUnreadCount()
    if (unread > 0) {
        val dot = RectF(inboxBtn.right - 12f, inboxBtn.top + 6f, inboxBtn.right - 4f, inboxBtn.top + 14f)
        kit.rounded(c, dot, kit.danger, 4f)
    }

    c.restore()
}

private fun friendlyUnavailLabel(raw: String): String = when (raw.uppercase()) {
    "TUTUP" -> "Tutup"
    "HABIS" -> "Habis"
    "KUOTA PO HABIS" -> "PO Habis"
    else -> raw
}

private fun computeTrendingTop3(
    products: List<ProductRow>,
    stats: Map<String, SalesStat>
): List<Pair<ProductRow, SalesStat>> {
    if (products.isEmpty() || stats.isEmpty()) return emptyList()
    return products
        .mapNotNull { product ->
            val stat = stats[product.id] ?: stats[product.name.trim().lowercase()]
            if (stat == null || stat.totalQty <= 0) null else product to stat
        }
        .sortedWith(
            compareByDescending<Pair<ProductRow, SalesStat>> { it.second.totalQty }
                .thenByDescending { it.second.orderCount }
                .thenByDescending { it.first.available }
                .thenBy { it.first.name.lowercase() }
        )
        .take(3)
}

internal fun normalizeCategory(value: String): String = when (value.lowercase().trim()) {
    "food", "makanan" -> "Food"
    "drink", "drinks", "minuman" -> "Drinks"
    else -> value
}
