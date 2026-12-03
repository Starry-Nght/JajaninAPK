package com.jajanin.app.feature.buyer.home

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.components.drawOrderCardSurface
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.components.drawUnifiedStatusBadge
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.drawProductImage
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.data.model.ProductRow
import com.jajanin.app.data.repository.SalesStat
import com.jajanin.app.feature.buyer.store_discovery.drawHomeStoreDiscoverySection
import com.jajanin.app.feature.developer.inboxUnreadCount
import com.jajanin.app.feature.seller.loadProductImage

private const val HEADER_H = UiGrid.HEADER_H
private const val NAV_CLEAR = UiGrid.NAV_CLEAR

internal fun JajaninView.drawHome(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val off = -scroll
    val bottomClip = if (cart.isNotEmpty()) h - NAV_CLEAR - 56f else h - NAV_CLEAR
    fun isVisible(top: Float, bottom: Float): Boolean = bottom >= HEADER_H && top <= bottomClip

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, h)

    var y = HEADER_H + UiGrid.GAP_SM + 4f + off

    // 1. Minimal Status Bar
    val suspended = myAccountStatus == "suspended"
    if (isVisible(y, y + 20f)) {
        val dotColor = if (suspended) kit.danger else kit.success
        kit.rounded(c, RectF(UiGrid.PAD, y + 5f, UiGrid.PAD + 7f, y + 12f), dotColor, 3.5f)
        kit.text(c, "${serverClockLabel()} WIB · Buka", UiGrid.PAD + 13f, y + 13f, UiGrid.TEXT_LABEL, kit.muted, true)

        val rightText = if (suspended) "Akun ditangguhkan" else "Hari Ini & Pre-Order"
        val rightColor = if (suspended) kit.danger else kit.success
        kit.textRight(c, rightText, UiGrid.RIGHT, y + 13f, 180f, UiGrid.TEXT_LABEL, rightColor, true)
    }
    if (currentScreen == Screen.HOME) postInvalidateDelayed(1000)
    y += 24f

    // 2. Active Order Banner (Clear, readable, status-color striped)
    val activeOrder = myOrders.firstOrNull { !isTerminalStatus(it.status) }
    if (activeOrder != null) {
        val bannerRect = RectF(UiGrid.PAD, y, UiGrid.RIGHT, y + 66f)
        if (isVisible(bannerRect.top, bannerRect.bottom)) {
            drawOrderCardSurface(c, kit, bannerRect, activeOrder.status)
            val badgeRect = drawUnifiedStatusBadge(c, kit, activeOrder.status, bannerRect.right - 12f, y + 10f, height = 24f)
            val codeText = "#${activeOrder.pickupCode}"
            kit.text(c, codeText, UiGrid.PAD + 14f, y + 26f, UiGrid.TEXT_BODY, kit.blue, true)
            val codeW = kit.measure(codeText, UiGrid.TEXT_BODY, true)
            val summaryMaxW = (badgeRect.left - (UiGrid.PAD + 14f + codeW + 8f) - 8f).coerceAtLeast(90f)
            kit.textEllipsized(
                c,
                activeOrder.itemsSummary.ifBlank { "Pesanan Aktif" },
                UiGrid.PAD + 14f + codeW + 8f,
                y + 26f,
                summaryMaxW,
                UiGrid.TEXT_BODY,
                kit.ink,
                true,
            )
            val remSec = if (com.jajanin.app.data.repository.buyerCanPayOrder(activeOrder)) {
                com.jajanin.app.data.repository.remainingPaymentSeconds(activeOrder.effectiveDeadlineIso)
            } else {
                null
            }
            val subHint = if (remSec != null && remSec > 0L) {
                "Bayar dalam ${com.jajanin.app.data.repository.formatCountdownMmSs(remSec)} · Ketuk untuk detail"
            } else {
                "Ketuk untuk melihat detail & status pesanan"
            }
            kit.textEllipsized(
                c,
                subHint,
                UiGrid.PAD + 14f,
                y + 50f,
                UiGrid.WIDTH - 46f,
                UiGrid.TEXT_LABEL,
                if (remSec != null && remSec <= 120L) kit.danger else kit.muted,
                remSec != null,
            )
            drawIcon(c, "chevronRight", bannerRect.right - 18f, y + 48f, 14f, kit.blue)
            press(c, "orders", bannerRect, UiGrid.CARD_RADIUS)
        }
        bounds.putVisible("orders", bannerRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        y += 78f
    }

    // 3. Inline Search Field + Warung Shortcut
    val search = RectF(UiGrid.PAD, y, 276f, y + 48f)
    val storeBtn = RectF(284f, y, UiGrid.RIGHT, y + 48f)
    val menuSearchFocused = inlineSearchActiveTarget == InlineSearchOverlay.TARGET_MENU
    if (isVisible(search.top, search.bottom)) {
        val searchActive = menuSearchFocused || query.isNotBlank()
        kit.rounded(c, search, kit.card, UiGrid.BTN_RADIUS, if (searchActive) kit.blue else kit.border)
        AppIcon.draw(c, "search", search.left + 18f, search.centerY(), 16f, if (searchActive) kit.blue else kit.muted)
        if (menuSearchFocused) {
            setInlineSearchFieldBounds(
                left = search.left + 34f,
                top = search.top,
                right = if (query.isNotBlank()) 240f else 268f,
                bottom = search.bottom,
                textSize = UiGrid.TEXT_BODY,
            )
        } else {
            val searchText = if (query.isBlank()) "Cari menu atau minuman..." else query
            kit.textEllipsized(
                c,
                searchText,
                search.left + 36f,
                search.centerY() + 5f,
                if (query.isBlank()) 214f else 190f,
                UiGrid.TEXT_BODY,
                if (query.isBlank()) kit.muted else kit.ink,
                query.isNotBlank(),
            )
        }
        if (query.isNotBlank()) {
            val clearRect = RectF(242f, search.top + 8f, 272f, search.bottom - 8f)
            AppIcon.draw(c, "close", clearRect.centerX(), clearRect.centerY(), 13f, kit.muted)
            bounds.putVisible("clearSearch", clearRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        }

        kit.rounded(c, storeBtn, kit.tint, UiGrid.BTN_RADIUS, kit.blue)
        AppIcon.draw(c, "store", storeBtn.left + 17f, storeBtn.centerY(), 15f, kit.blue)
        kit.text(c, "Warung", storeBtn.left + 30f, storeBtn.centerY() + 4.5f, 12.5f, kit.blue, true)
        press(c, "openStoreSearch", storeBtn, UiGrid.BTN_RADIUS)
    }
    bounds.putVisible("search", RectF(UiGrid.PAD, y, if (query.isNotBlank()) 240f else 276f, y + 48f), topLimit = HEADER_H, bottomLimit = bottomClip)
    bounds.putVisible("openStoreSearch", storeBtn, topLimit = HEADER_H, bottomLimit = bottomClip)
    y += 60f

    // 3b. Store Discovery Showcase ("Jelajahi Warung")
    if (activeCategory == "All" && query.isBlank()) {
        y = drawHomeStoreDiscoverySection(c, y, ::isVisible, HEADER_H, bottomClip)
    }

    // 4. "Paling Laris · Penjualan terbanyak"
    val rankedTrending = computeTrendingTop3(products, topSellingStats)
    if (rankedTrending.isNotEmpty() && activeCategory == "All" && query.isBlank()) {
        if (isVisible(y, y + 24f)) {
            kit.text(c, "Paling Laris", UiGrid.PAD, y + 16f, 16f, kit.ink, true)
            kit.textRight(c, "Terlaris minggu ini", UiGrid.RIGHT, y + 16f, 160f, UiGrid.TEXT_LABEL, kit.muted)
        }
        y += 28f

        val tileW = (UiGrid.WIDTH - 16f) / 3f
        val imgH = 88f
        val tileH = imgH + 74f
        if (isVisible(y, y + tileH)) {
            rankedTrending.forEachIndexed { idx, (product, stat) ->
                val left = UiGrid.PAD + idx * (tileW + 8f)
                val cardRect = RectF(left, y, left + tileW, y + tileH)
                kit.rounded(c, cardRect, kit.card, UiGrid.CARD_RADIUS, kit.border)

                val imgRect = RectF(left + 4f, y + 4f, left + tileW - 4f, y + 4f + imgH)
                drawProductImage(c, product, imgRect, 8f)

                val trendInv = catalogInventory[product.id]
                val trendStoreOpen = product.stallId?.let { storeDirectoryById[it]?.isOpen } ?: true
                val trendBadge = product.buyerUnavailableBadge(trendInv, trendStoreOpen)
                if (trendBadge != null) {
                    kit.rounded(c, imgRect, Color.argb(120, 12, 16, 25), 8f)
                    val bRect = RectF(imgRect.left + 6f, imgRect.centerY() - 12f, imgRect.right - 6f, imgRect.centerY() + 12f)
                    kit.rounded(c, bRect, Color.argb(230, 214, 48, 48), 6f)
                    kit.centerText(c, if (trendBadge == "KUOTA PO HABIS") "PO Habis" else "Habis", bRect, 11f, Color.WHITE, true)
                }

                val rankRect = RectF(imgRect.left + 4f, imgRect.top + 4f, imgRect.left + 28f, imgRect.top + 22f)
                kit.rounded(c, rankRect, kit.blue, 5f)
                kit.centerText(c, "#${idx + 1}", rankRect, 10.5f, Color.WHITE, true)

                val isFav = favoriteIds.contains(product.id)
                val favRect = RectF(imgRect.right - 26f, imgRect.top + 4f, imgRect.right - 4f, imgRect.top + 26f)
                kit.rounded(c, favRect, Color.argb(220, 255, 255, 255), 6f)
                drawIcon(
                    c,
                    if (isFav) "heartFill" else "heart",
                    favRect.centerX(),
                    favRect.centerY(),
                    12f,
                    if (isFav) kit.danger else kit.ink,
                )

                val tx = left + 8f
                val tw = tileW - 16f
                kit.textEllipsized(c, product.name, tx, imgRect.bottom + 18f, tw, 12.5f, kit.ink, true)
                kit.textEllipsized(c, formatRupiah(product.priceIdr), tx, imgRect.bottom + 36f, tw, 12.5f, kit.blue, true)
                kit.textEllipsized(c, "${stat.totalQty}x terjual", tx, imgRect.bottom + 54f, tw, 11.5f, kit.muted)

                bounds.putVisible("item:${product.id}", cardRect, topLimit = HEADER_H, bottomLimit = bottomClip)
                bounds.putVisible("fav:${product.id}", favRect, topLimit = HEADER_H, bottomLimit = bottomClip)
            }
        }
        y += tileH + UiGrid.GAP_MD
    }

    // 5. Category Underline Tabs
    val categorySpecs = listOf(
        "All" to "Semua",
        "Favorites" to if (favoriteIds.isNotEmpty()) "Favorit (${favoriteIds.size})" else "Favorit",
        "Food" to "Makanan",
        "Drinks" to "Minuman",
    )
    if (isVisible(y, y + 38f)) {
        kit.line(c, UiGrid.PAD, y + 36f, UiGrid.RIGHT, y + 36f, kit.divider)
        var tx = UiGrid.PAD
        categorySpecs.forEach { (catKey, catLabel) ->
            val active = activeCategory == catKey
            val labelW = kit.measure(catLabel, UiGrid.TEXT_BODY, true)
            val tabRect = RectF(tx, y, tx + labelW + 14f, y + 38f)
            kit.text(
                c,
                catLabel,
                tx,
                y + 24f,
                UiGrid.TEXT_BODY,
                if (active) kit.blue else kit.muted,
                active,
            )
            if (active) {
                kit.rect(c, tx, y + 33.5f, tx + labelW, y + 36.5f, kit.blue)
            }
            bounds.putVisible("cat:$catKey", tabRect, topLimit = HEADER_H, bottomLimit = bottomClip)
            tx += labelW + 22f
        }
    }
    y += 48f

    // 6. Product Cards List with prominent, fully visible "+ Tambah" button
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

    when {
        productsLoading && products.isEmpty() -> {
            kit.centerText(c, "Memuat menu...", RectF(UiGrid.PAD, y + 20f, UiGrid.RIGHT, y + 80f), UiGrid.TEXT_BODY, kit.muted)
            y += 96f
        }
        productsError != null && products.isEmpty() -> {
            kit.centerText(c, "Menu gagal dimuat. Coba lagi sebentar.", RectF(UiGrid.PAD, y + 20f, UiGrid.RIGHT, y + 80f), UiGrid.TEXT_BODY, kit.danger)
            y += 96f
        }
        matches.isEmpty() -> {
            val emptyMsg = if (activeCategory == "Favorites") {
                "Belum ada menu favorit. Ketuk ikon hati pada menu."
            } else if (query.isBlank()) {
                "Belum ada menu tersedia."
            } else {
                "Menu tidak ditemukan."
            }
            kit.centerText(c, emptyMsg, RectF(UiGrid.PAD, y + 24f, UiGrid.RIGHT, y + 76f), UiGrid.TEXT_BODY, kit.muted)
            y += 88f
        }
        else -> {
            val cardH = 132f
            matches.forEach { product ->
                val rowTop = y
                val rowBottom = y + cardH
                val cardRect = RectF(UiGrid.PAD, rowTop, UiGrid.RIGHT, rowBottom)
                if (isVisible(rowTop, rowBottom)) {
                    val rowInv = catalogInventory[product.id]
                    val storeSummary = product.stallId?.let { storeDirectoryById[it] }
                    val storeOpen = storeSummary?.isOpen != false
                    val unavailBadge = product.buyerUnavailableBadge(rowInv, storeOpen)
                    val available = unavailBadge == null

                    kit.rounded(c, cardRect, kit.card, UiGrid.CARD_RADIUS, kit.border)

                    // Register card hitbox first so inline fav / add / stepper buttons win priority
                    bounds.putVisible("item:${product.id}", cardRect, topLimit = HEADER_H, bottomLimit = bottomClip)

                    val imgRect = RectF(cardRect.left + 12f, rowTop + 14f, cardRect.left + 96f, rowTop + 98f)
                    drawProductImage(c, product, imgRect, 10f)
                    if (!available) {
                        kit.rounded(c, imgRect, Color.argb(135, 12, 16, 25), 10f)
                        val bRect = RectF(imgRect.left + 6f, imgRect.centerY() - 12f, imgRect.right - 6f, imgRect.centerY() + 12f)
                        kit.rounded(c, bRect, Color.argb(230, 214, 48, 48), 6f)
                        val label = when {
                            unavailBadge == "WARUNG TUTUP" -> "Tutup"
                            unavailBadge == "KUOTA PO HABIS" -> "PO Habis"
                            else -> "Habis"
                        }
                        kit.centerText(c, label, bRect, 11f, Color.WHITE, true)
                    }

                    val textLeft = imgRect.right + 12f
                    val isFav = favoriteIds.contains(product.id)
                    val favHit = RectF(cardRect.right - 40f, rowTop + 6f, cardRect.right - 4f, rowTop + 42f)
                    kit.textEllipsized(c, product.name, textLeft, rowTop + 29f, favHit.left - textLeft - 4f, UiGrid.TEXT_BODY, kit.ink, true)
                    drawIcon(
                        c,
                        if (isFav) "heartFill" else "heart",
                        favHit.centerX(),
                        favHit.centerY(),
                        15f,
                        if (isFav) kit.danger else kit.muted,
                    )
                    bounds.putVisible("fav:${product.id}", favHit, topLimit = HEADER_H, bottomLimit = bottomClip)

                    // Store + stock metadata line (12sp)
                    val catName = if (normalizeCategory(product.category) == "Food") "Makanan" else "Minuman"
                    val liveStock = product.effectiveAvailableStock(rowInv)
                    val stockInfo = when {
                        unavailBadge != null -> unavailBadge
                        liveStock != null -> "Stok $liveStock"
                        else -> "Tersedia"
                    }
                    val metaStr = if (storeSummary != null) "${storeSummary.name} · $stockInfo" else "$catName · $stockInfo"
                    kit.textEllipsized(c, metaStr, textLeft, rowTop + 49f, cardRect.right - 14f - textLeft, UiGrid.TEXT_LABEL, kit.muted)

                    // Schedule pill (12sp)
                    val schedLabel = product.scheduleBadgeLabel
                    val schedW = (kit.measure(schedLabel, UiGrid.TEXT_LABEL, true) + 14f).coerceAtMost(156f)
                    val schedPill = RectF(textLeft, rowTop + 58f, textLeft + schedW, rowTop + 78f)
                    val isNextOnly = product.orderSchedule == "next_day"
                    kit.rounded(c, schedPill, if (isNextOnly) kit.warnBox else kit.tint, 6f)
                    kit.centerText(c, schedLabel, schedPill, 11.5f, if (isNextOnly) kit.star else kit.blue, true)

                    // Price (bottom-left) + Full "+ Tambah" CTA (bottom-right) inside card
                    kit.text(c, formatRupiah(product.priceIdr), textLeft, rowTop + 111f, 15f, kit.ink, true)

                    val inCartQty = com.jajanin.app.data.model.totalQtyForProductInCart(cart, product.id)
                    val btnTop = rowTop + 82f
                    val btnBot = rowTop + 120f
                    if (available) {
                        if (product.hasVariants) {
                            val label = if (inCartQty > 0) "${inCartQty}x · Pilih" else "+ Pilih"
                            val addBtn = RectF(cardRect.right - 114f, btnTop, cardRect.right - 12f, btnBot)
                            kit.rounded(c, addBtn, if (inCartQty > 0) kit.tint else kit.blue, UiGrid.BTN_RADIUS, if (inCartQty > 0) kit.blue else null)
                            kit.centerText(c, label, addBtn, 12.5f, if (inCartQty > 0) kit.blue else Color.WHITE, true)
                            bounds.putVisible("add:${product.id}", addBtn, topLimit = HEADER_H, bottomLimit = bottomClip)
                        } else if (inCartQty > 0) {
                            val stepper = RectF(cardRect.right - 108f, btnTop, cardRect.right - 12f, btnBot)
                            kit.rounded(c, stepper, kit.tint, UiGrid.BTN_RADIUS, kit.blue)
                            val minusHit = RectF(stepper.left, stepper.top, stepper.left + 34f, stepper.bottom)
                            val plusHit = RectF(stepper.right - 34f, stepper.top, stepper.right, stepper.bottom)
                            AppIcon.draw(c, "minus", minusHit.centerX(), minusHit.centerY(), 13f, kit.blue)
                            kit.centerText(c, "$inCartQty", stepper, 13.5f, kit.ink, true)
                            AppIcon.draw(c, "plus", plusHit.centerX(), plusHit.centerY(), 13f, kit.blue)
                            bounds.putVisible("cartMinus:${product.id}", minusHit, topLimit = HEADER_H, bottomLimit = bottomClip)
                            bounds.putVisible("cartPlus:${product.id}", plusHit, topLimit = HEADER_H, bottomLimit = bottomClip)
                        } else {
                            val addBtn = RectF(cardRect.right - 110f, btnTop, cardRect.right - 12f, btnBot)
                            kit.rounded(c, addBtn, kit.blue, UiGrid.BTN_RADIUS)
                            kit.centerText(c, "+ Tambah", addBtn, 12.5f, Color.WHITE, true)
                            press(c, "add:${product.id}", addBtn, UiGrid.BTN_RADIUS)
                            bounds.putVisible("add:${product.id}", addBtn, topLimit = HEADER_H, bottomLimit = bottomClip)
                        }
                    } else {
                        val soldOutPill = RectF(cardRect.right - 92f, btnTop + 4f, cardRect.right - 12f, btnBot - 4f)
                        kit.rounded(c, soldOutPill, kit.dangerBorder, UiGrid.PILL_RADIUS)
                        kit.centerText(c, "Habis", soldOutPill, UiGrid.TEXT_LABEL, kit.danger, true)
                    }
                }
                y += cardH + UiGrid.GAP_SM + 4f
            }
        }
    }

    c.restoreToCount(bodySave)

    contentHeight = (y - off) + NAV_CLEAR + (if (cart.isNotEmpty()) 58f else 12f)

    // 7. Floating Checkout Bar above compact Bottom Nav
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
        val floatBar = RectF(UiGrid.PAD, h - NAV_CLEAR - 44f, UiGrid.RIGHT, h - NAV_CLEAR + 4f)
        kit.rounded(c, floatBar, kit.blue, UiGrid.BTN_RADIUS)
        kit.text(
            c,
            "$cartCount item · ${formatRupiah(totalCartIdr)}",
            floatBar.left + 14f,
            floatBar.centerY() + 5f,
            UiGrid.TEXT_BODY,
            Color.WHITE,
            true,
        )
        drawTrailingActionWithArrow(c, "Checkout", floatBar.right - 14f, floatBar.centerY() + 5f, UiGrid.TEXT_BODY, Color.WHITE)
        press(c, "cartCheckoutBar", floatBar, UiGrid.BTN_RADIUS)
        c.restore()
        bounds["cartCheckoutBar"] = floatBar
    }

    // 8. Simplified Top Header (Logo + Title + Bell + Cart)
    drawCleanTopHeader(c, cartCount)

    drawBottomNav(c, w, h, "Beranda")
}

private fun JajaninView.drawCleanTopHeader(c: Canvas, cartCount: Int) {
    c.save()
    c.translate(-slideX, 0f)

    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)
    kit.line(c, UiGrid.PAD, HEADER_H, UiGrid.RIGHT, HEADER_H, kit.divider)

    val logoBox = RectF(UiGrid.PAD, 16f, UiGrid.PAD + 28f, 44f)
    kit.rounded(c, logoBox, kit.blue, 8f)
    kit.centerText(c, "J", logoBox, 16f, Color.WHITE, true)
    kit.text(c, "Jajanin", logoBox.right + 10f, 37f, UiGrid.TEXT_TITLE, kit.ink, true)

    val cartLabel = if (cartCount > 0) "Tas ($cartCount)" else "Tas"
    val cartW = maxOf(64f, kit.measure(cartLabel, 12.5f, true) + 22f)
    val cartBtn = RectF(UiGrid.RIGHT - cartW, 13f, UiGrid.RIGHT, 47f)
    if (cartCount > 0) {
        kit.rounded(c, cartBtn, kit.blue, UiGrid.PILL_RADIUS)
        kit.centerText(c, cartLabel, cartBtn, 12.5f, Color.WHITE, true)
    } else {
        kit.rounded(c, cartBtn, kit.card, UiGrid.PILL_RADIUS, kit.border)
        kit.centerText(c, cartLabel, cartBtn, 12.5f, kit.ink, true)
    }
    press(c, "cartCheckout", cartBtn, UiGrid.PILL_RADIUS)
    bounds["cartCheckout"] = cartBtn

    val inboxBtn = RectF(cartBtn.left - 44f, 8f, cartBtn.left - 4f, 52f)
    drawIcon(c, "bell", inboxBtn.centerX(), inboxBtn.centerY(), 18f, kit.ink)
    press(c, "inbox", inboxBtn, 10f)
    bounds["inbox"] = inboxBtn
    val unread = inboxUnreadCount()
    if (unread > 0) {
        val dot = RectF(inboxBtn.right - 13f, inboxBtn.top + 9f, inboxBtn.right - 5f, inboxBtn.top + 17f)
        kit.rounded(c, dot, kit.danger, 4f)
    }

    c.restore()
}

private fun computeTrendingTop3(
    products: List<ProductRow>,
    stats: Map<String, SalesStat>,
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
