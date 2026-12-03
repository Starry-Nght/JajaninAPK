package com.jajanin.app.feature.buyer.explore

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.UiGrid
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawProductImage
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.feature.buyer.home.normalizeCategory

private const val HEADER_H = UiGrid.HEADER_H
private const val NAV_CLEAR = UiGrid.NAV_CLEAR

/**
 * Jelajah Menu:
 * - Header konsisten dengan seluruh layar lainnya.
 * - Kategori sepenuhnya dalam Bahasa Indonesia ("Semua", "Makanan", "Minuman").
 * - Grid 2 kolom kartu berukuran seragam (radius 12dp), placeholder gambar ramah,
 *   dan efek redup + label "Habis" untuk menu habis.
 */
internal fun JajaninView.drawExplore(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    val off = -scroll
    val bottomClip = h - NAV_CLEAR
    fun visible(top: Float, bottom: Float): Boolean = bottom >= HEADER_H && top <= bottomClip

    val bodySave = c.save()
    c.clipRect(0f, HEADER_H, w, bottomClip)

    var y = HEADER_H + UiGrid.GAP_SM + 4f + off

    // 1. Kotak Cari & Pintasan Warung
    val searchBox = RectF(UiGrid.PAD, y, 266f, y + 48f)
    val storePill = RectF(274f, y, UiGrid.RIGHT, y + 48f)
    val exploreSearchFocused = inlineSearchActiveTarget == InlineSearchOverlay.TARGET_MENU
    if (visible(searchBox.top, searchBox.bottom)) {
        val searchActive = exploreSearchFocused || query.isNotBlank()
        kit.rounded(c, searchBox, kit.card, UiGrid.BTN_RADIUS, if (searchActive) kit.blue else kit.border)
        AppIcon.draw(c, "search", searchBox.left + 16f, searchBox.centerY(), 16f, if (searchActive) kit.blue else kit.muted)
        if (exploreSearchFocused) {
            setInlineSearchFieldBounds(
                left = searchBox.left + 32f,
                top = searchBox.top,
                right = if (query.isNotBlank()) 232f else 258f,
                bottom = searchBox.bottom,
                textSize = UiGrid.TEXT_BODY,
            )
        } else {
            kit.textEllipsized(
                c,
                if (query.isBlank()) "Cari nama menu..." else query,
                searchBox.left + 34f,
                searchBox.centerY() + 5f,
                if (query.isBlank()) 206f else 182f,
                UiGrid.TEXT_BODY,
                if (query.isBlank()) kit.muted else kit.ink,
                query.isNotBlank(),
            )
        }
        if (query.isNotBlank()) {
            val clearHit = RectF(234f, searchBox.top + 8f, 264f, searchBox.bottom - 8f)
            AppIcon.draw(c, "close", clearHit.centerX(), clearHit.centerY(), 13f, kit.muted)
            bounds.putVisible("clearSearch", clearHit, topLimit = HEADER_H, bottomLimit = bottomClip)
        }

        kit.rounded(c, storePill, kit.tint, UiGrid.BTN_RADIUS, kit.blue)
        AppIcon.draw(c, "store", storePill.left + 16f, storePill.centerY(), 14f, kit.blue)
        kit.text(c, "Warung", storePill.left + 29f, storePill.centerY() + 4.5f, 12.5f, kit.blue, true)
        press(c, "openStoreSearch", storePill, UiGrid.BTN_RADIUS)
    }
    bounds.putVisible("search", RectF(searchBox.left, searchBox.top, if (query.isNotBlank()) 232f else searchBox.right, searchBox.bottom), topLimit = HEADER_H, bottomLimit = bottomClip)
    bounds.putVisible("openStoreSearch", storePill, topLimit = HEADER_H, bottomLimit = bottomClip)
    y += 58f

    // 2. Filter Kategori dalam Bahasa Indonesia ("Semua", "Makanan", "Minuman")
    val categorySpecs = listOf(
        "All" to "Semua",
        "Food" to "Makanan",
        "Drinks" to "Minuman",
    )
    if (visible(y, y + 36f)) {
        var cx = UiGrid.PAD
        categorySpecs.forEach { (key, label) ->
            val cw = kit.measure(label, 12.5f, true) + 28f
            val chip = RectF(cx, y, cx + cw, y + 34f)
            val active = activeCategory == key
            kit.rounded(c, chip, if (active) kit.blue else kit.card, UiGrid.BTN_RADIUS, if (active) null else kit.border)
            kit.centerText(c, label, chip, 12.5f, if (active) Color.WHITE else kit.ink, true)
            bounds.putVisible("cat:$key", chip, topLimit = HEADER_H, bottomLimit = bottomClip)
            cx += cw + 8f
        }
    }
    y += 46f

    val matches = products.filter { product ->
        val catOk = when (activeCategory) {
            "All" -> true
            "Favorites" -> favoriteIds.contains(product.id)
            else -> normalizeCategory(product.category) == activeCategory
        }
        catOk && (query.isBlank() || product.name.contains(query.trim(), ignoreCase = true))
    }

    if (visible(y, y + 20f)) {
        val countLabel = if (matches.isEmpty()) "Tidak ada menu ditemukan" else "${matches.size} menu tersedia"
        kit.text(c, countLabel, UiGrid.PAD, y + 14f, UiGrid.TEXT_LABEL, kit.muted, true)
    }
    y += 26f

    when {
        productsLoading && products.isEmpty() -> {
            kit.centerText(c, "Memuat menu...", RectF(UiGrid.PAD, y + 16f, UiGrid.RIGHT, y + 76f), UiGrid.TEXT_BODY, kit.muted)
        }
        productsError != null && products.isEmpty() -> {
            kit.centerText(c, "Menu gagal dimuat. Coba lagi sebentar.", RectF(UiGrid.PAD, y + 16f, UiGrid.RIGHT, y + 76f), UiGrid.TEXT_BODY, kit.danger)
        }
        matches.isEmpty() -> {
            kit.centerText(c, "Coba kata kunci atau kategori lain.", RectF(UiGrid.PAD, y + 16f, UiGrid.RIGHT, y + 76f), UiGrid.TEXT_BODY, kit.muted)
        }
    }

    // 3. Equal-Sized 2-Column Product Cards (fixed equal height, friendly placeholder, dimmed sold-out with "Habis")
    val colGap = 12f
    val tileW = (UiGrid.WIDTH - colGap) / 2f
    val photoH = 112f
    val tileH = 236f
    val gridTop = y

    matches.forEachIndexed { index, product ->
        val col = index % 2
        val row = index / 2
        val left = UiGrid.PAD + col * (tileW + colGap)
        val top = gridTop + row * (tileH + 12f)
        if (!visible(top, top + tileH)) return@forEachIndexed

        val card = RectF(left, top, left + tileW, top + tileH)
        val storeInfo = product.stallId?.let { storeDirectoryById[it] }
        val storeOpen = storeInfo?.isOpen != false
        val expInv = catalogInventory[product.id]
        val unavailBadge = product.buyerUnavailableBadge(expInv, storeOpen)
        val available = unavailBadge == null
        val liveStock = product.effectiveAvailableStock(expInv)

        kit.rounded(c, card, kit.card, UiGrid.CARD_RADIUS, kit.border)

        val imgRect = RectF(left + 6f, top + 6f, left + tileW - 6f, top + 6f + photoH)
        drawProductImage(c, product, imgRect, 8f)

        val schedShort = product.scheduleBadgeLabel
        val schedW = (kit.measure(schedShort, 11f, true) + 14f).coerceAtMost(imgRect.width() - 12f)
        val schedRect = RectF(imgRect.left + 6f, imgRect.bottom - 26f, imgRect.left + 6f + schedW, imgRect.bottom - 6f)
        val schedBg = if (product.orderSchedule == "next_day") Color.argb(230, 217, 119, 6) else Color.argb(225, 0, 99, 214)
        kit.rounded(c, schedRect, schedBg, 6f)
        kit.centerText(c, schedShort, schedRect, 10.5f, Color.WHITE, true)

        if (available && liveStock != null && liveStock <= 3) {
            val lowRect = RectF(imgRect.left + 6f, imgRect.top + 6f, imgRect.left + 72f, imgRect.top + 28f)
            kit.rounded(c, lowRect, Color.argb(215, 18, 24, 38), 6f)
            kit.centerText(c, "Sisa $liveStock", lowRect, 11f, Color.WHITE, true)
        }

        val textX = left + 10f
        val textW = tileW - 20f
        val nameY = imgRect.bottom + 20f
        val storeY = nameY + 19f
        val priceY = storeY + 23f

        kit.textEllipsized(
            c,
            product.name,
            textX,
            nameY,
            textW,
            UiGrid.TEXT_BODY,
            if (available) kit.ink else kit.muted,
            true,
        )

        if (storeInfo != null) {
            StoreVerifiedBadge.drawInlineWithStoreName(
                view = this,
                c = c,
                storeName = storeInfo.name,
                isVerified = storeInfo.isVerified,
                x = textX,
                baselineY = storeY,
                maxTotalWidth = textW,
                textSize = UiGrid.TEXT_LABEL,
                textColor = kit.muted,
                bold = false,
                stallId = storeInfo.id,
            )
        } else {
            val fallbackCat = if (normalizeCategory(product.category) == "Food") "Makanan" else "Minuman"
            kit.textEllipsized(c, fallbackCat, textX, storeY, textW, UiGrid.TEXT_LABEL, kit.muted)
        }

        kit.text(
            c,
            formatRupiah(product.priceIdr),
            textX,
            priceY,
            UiGrid.TEXT_BODY,
            if (available) kit.ink else kit.muted,
            true,
        )

        bounds.putVisible("item:${product.id}", card, topLimit = HEADER_H, bottomLimit = bottomClip)

        val btnRect = RectF(left + 10f, top + tileH - 44f, left + tileW - 10f, top + tileH - 10f)
        if (available) {
            val inCartQty = com.jajanin.app.data.model.totalQtyForProductInCart(cart, product.id)
            val addLabel = when {
                product.hasVariants && inCartQty > 0 -> "${inCartQty}x · Pilih"
                product.hasVariants -> "+ Pilih Varian"
                inCartQty > 0 -> "+ Tambah ($inCartQty)"
                else -> "+ Tambah"
            }
            kit.rounded(c, btnRect, kit.tint, UiGrid.BTN_RADIUS, kit.blue)
            kit.centerText(c, addLabel, btnRect, 12.5f, kit.blue, true)
            press(c, "add:${product.id}", btnRect, UiGrid.BTN_RADIUS)
            bounds.putVisible("add:${product.id}", btnRect, topLimit = HEADER_H, bottomLimit = bottomClip)
        } else {
            // Dimmed overlay over sold-out card + clear "Habis" badge
            kit.rounded(c, card, Color.argb(if (darkMode) 115 else 135, 18, 22, 34), UiGrid.CARD_RADIUS)
            val badgeText = when (unavailBadge) {
                "KUOTA PO HABIS" -> "Kuota PO Habis"
                "WARUNG TUTUP" -> "Warung Tutup"
                else -> "Habis"
            }
            val bw = (kit.measure(badgeText, UiGrid.TEXT_LABEL, true) + 22f).coerceAtMost(imgRect.width() - 16f)
            val badgeRect = RectF(imgRect.centerX() - bw / 2f, imgRect.centerY() - 14f, imgRect.centerX() + bw / 2f, imgRect.centerY() + 14f)
            kit.rounded(c, badgeRect, kit.dangerBorder, UiGrid.PILL_RADIUS, kit.danger)
            kit.centerText(c, badgeText, badgeRect, UiGrid.TEXT_LABEL, kit.danger, true)

            kit.rounded(c, btnRect, kit.bg, UiGrid.BTN_RADIUS, kit.border)
            kit.centerText(c, badgeText, btnRect, UiGrid.TEXT_LABEL, kit.muted, true)
        }
    }

    c.restoreToCount(bodySave)
    val rowCount = (matches.size + 1) / 2
    contentHeight = (gridTop - off) + rowCount * (tileH + 12f) + NAV_CLEAR + 16f

    // Unified Explore Header
    c.save()
    c.translate(-slideX, 0f)
    kit.rect(c, -100f, 0f, 490f, HEADER_H, kit.bg)
    kit.text(c, "Jelajah Menu", UiGrid.PAD, 37f, UiGrid.TEXT_TITLE, kit.ink, true)
    val cartCount = cart.values.sum()
    val cartLabel = if (cartCount > 0) "Tas ($cartCount)" else "Tas"
    val cartW = maxOf(64f, kit.measure(cartLabel, 12.5f, true) + 22f)
    val cartButton = RectF(UiGrid.RIGHT - cartW, 13f, UiGrid.RIGHT, 47f)
    if (cartCount > 0) {
        kit.rounded(c, cartButton, kit.blue, UiGrid.PILL_RADIUS)
        kit.centerText(c, cartLabel, cartButton, 12.5f, Color.WHITE, true)
    } else {
        kit.rounded(c, cartButton, kit.card, UiGrid.PILL_RADIUS, kit.border)
        kit.centerText(c, cartLabel, cartButton, 12.5f, kit.ink, true)
    }
    press(c, "cartCheckout", cartButton, UiGrid.PILL_RADIUS)
    bounds["cartCheckout"] = cartButton
    kit.line(c, UiGrid.PAD, HEADER_H, UiGrid.RIGHT, HEADER_H, kit.divider)
    c.restore()

    drawBottomNav(c, w, h, "Jelajah")
}
