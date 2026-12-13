package com.jajanin.app.feature.buyer.explore

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.activeOrderBarInset
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.drawProductImage
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.ui.withPressScale
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.feature.buyer.home.normalizeCategory

/**
 * Jelajah: khusus browsing + cari menu. Susunannya beda dari Home (yang
 * berupa daftar kartu horizontal): header kaca + cari garis-bawah + chip
 * kategori + grid foto 2 kolom. Berbagi query & kategori dengan Home
 * sehingga state pencarian tetap saat pindah tab.
 */
internal fun JajaninView.drawExplore(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)

    // Header kaca ringkas: judul + ikon keranjang. Stabil saat slide.
    c.save()
    c.translate(-slideX, 0f)
    val topBar = RectF(14f, 10f, 376f, 56f)
    kit.rounded(c, RectF(topBar.left, topBar.top + 2f, topBar.right, topBar.bottom + 3f), kit.glassShadow, 16f)
    kit.rounded(c, topBar, kit.glass, 16f, kit.glassBorder)
    kit.text(c, "Jelajah menu", 28f, 38.5f, 16.5f, Color.WHITE, true)
    val cartCount = cart.values.sum()
    val cartButton = if (cartCount > 0) {
        val countLabel = if (cartCount > 99) "99+" else cartCount.toString()
        val cartIcon = 16f
        val countW = kit.measure(countLabel, 11.5f, true)
        val cartW = countW + cartIcon + 22f
        RectF(362f - cartW, 18f, 362f, 48f).also { btn ->
            kit.glassPill(c, btn, 15f, onDark = true, accent = kit.solidBlue)
            val groupW = cartIcon + 5f + countW
            val startX = btn.centerX() - groupW / 2f
            drawIcon(c, "cart", startX + cartIcon / 2f, btn.centerY(), cartIcon, Color.WHITE)
            kit.text(c, countLabel, startX + cartIcon + 5f, btn.centerY() + 11.5f * .34f, 11.5f, Color.WHITE, true)
        }
    } else {
        RectF(330f, 18f, 362f, 48f).also { btn ->
            kit.glassPill(c, btn, 15f, onDark = true, accent = null)
            drawIcon(c, "cart", btn.centerX(), btn.centerY(), 17.5f, Color.WHITE)
        }
    }
    bounds["cartCheckout"] = cartButton
    c.restore()

    val off = -scroll
    val bodySave = c.save()
    c.clipRect(0f, 62f, w, h - 82f)

    // Cari langsung di dalam kotak input + pintasan Cari Warung (tanpa popup dialog).
    val searchBox = RectF(16f, 66f + off, 270f, 100f + off)
    val exploreSearchFocused = inlineSearchActiveTarget == InlineSearchOverlay.TARGET_MENU
    val searchActive = exploreSearchFocused || query.isNotBlank()
    kit.rounded(c, searchBox, kit.card, 8f, if (searchActive) kit.blue else kit.border)
    AppIcon.draw(c, "search", 31f, searchBox.centerY(), 14f, if (searchActive) kit.blue else kit.muted)
    if (exploreSearchFocused) {
        setInlineSearchFieldBounds(
            left = 46f,
            top = searchBox.top,
            right = if (query.isBlank()) 262f else 238f,
            bottom = searchBox.bottom,
            textSize = 12f,
        )
    } else {
        kit.textEllipsized(
            c,
            if (query.isBlank()) "Cari nama menu..." else query,
            46f,
            searchBox.top + 21.5f,
            if (query.isBlank()) 214f else 188f,
            12f,
            if (query.isBlank()) kit.muted else kit.ink,
            query.isNotBlank(),
        )
    }
    if (query.isNotBlank()) {
        val clearHit = RectF(240f, searchBox.top + 4f, 268f, searchBox.bottom - 4f)
        AppIcon.draw(c, "close", clearHit.centerX(), clearHit.centerY(), 11.5f, kit.muted)
        bounds["clearSearch"] = clearHit
    }
    val storePill = RectF(276f, 66f + off, 374f, 100f + off)
    kit.rounded(c, storePill, kit.tint, 8f, kit.blue)
    AppIcon.draw(c, "store", storePill.left + 14f, storePill.centerY(), 12.5f, kit.blue)
    kit.text(c, "Cari Warung", storePill.left + 25f, storePill.centerY() + 3.6f, 10f, kit.blue, true)
    press(c, "openStoreSearch", storePill, 8f)
    bounds["search"] = RectF(16f, searchBox.top, if (query.isNotBlank()) 238f else 270f, searchBox.bottom)
    bounds["openStoreSearch"] = storePill

    // Kategori: chip pil ringkas.
    var x = 16f
    listOf("All", "Food", "Drinks").forEach { category ->
        val label = if (category == "All") "Semua" else category
        val width = kit.measure(label, 11f, true) + 24f
        val chip = RectF(x, 108f + off, x + width, 134f + off)
        val active = activeCategory == category
        kit.glassPill(c, chip, 13f, accent = if (active) kit.solidBlue else null)
        kit.centerText(c, label, chip, 11f, if (active) Color.WHITE else kit.ink, true)
        bounds["cat:$category"] = chip
        x += width + 8f
    }

    val matches = products.filter { product ->
        val catOk = when (activeCategory) {
            "All" -> true
            "Favorites" -> favoriteIds.contains(product.id)
            else -> normalizeCategory(product.category) == activeCategory
        }
        catOk && (query.isBlank() || product.name.contains(query.trim(), ignoreCase = true))
    }
    kit.text(c, if (matches.isEmpty()) "Nggak ketemu" else "${matches.size} menu", 16f, 152f + off, 11f, kit.muted, true)
    when {
        productsLoading && products.isEmpty() -> kit.centerText(c, "Memuat menu...", RectF(20f, 184f + off, 370f, 240f + off), 13f, kit.muted)
        productsError != null && products.isEmpty() -> kit.centerText(c, "Menu gagal dimuat. Coba lagi sebentar.", RectF(20f, 184f + off, 370f, 240f + off), 13f, kit.danger)
        matches.isEmpty() -> kit.centerText(c, "Coba kata kunci atau kategori lain.", RectF(20f, 184f + off, 370f, 240f + off), 12f, kit.muted)
    }

    // Grid kartu 2 kolom ringkas ala e-commerce: lebih padat, rapi, dan nyaman dilihat.
    val nowMs = android.os.SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    val orderBarPad = activeOrderBarInset()
    val bottomLimit = h - 82f - orderBarPad
    motion.exploreStagger.triggerIfChanged(if (products.isEmpty()) "empty" else "loaded", nowMs)
    motion.exploreLayout.beginFrame()
    val sidePad = 16f
    val colGap = 8f
    val rowGap = 9f
    val tileW = (w - sidePad * 2f - colGap) / 2f
    val photoH = 92f
    val tileH = photoH + 62f
    val gridTop = 162f
    matches.forEachIndexed { index, product ->
        val col = index % 2
        val row = index / 2
        val left = sidePad + col * (tileW + colGap)
        val logicalTop = gridTop + row * (tileH + rowGap)
        val top = logicalTop + off
        val layoutSample = motion.exploreLayout.sampleItem(
            id = product.id,
            targetLeft = left,
            targetTop = logicalTop,
            targetRight = left + tileW,
            targetBottom = logicalTop + tileH,
            nowMs = nowMs,
            reducedMotion = reduced,
        )
        val staggerSample = motion.exploreStagger.sample(index, nowMs, reduced)
        motion.requestFrameIf(layoutSample.isAnimating || staggerSample.isAnimating)
        val visTop = top + layoutSample.dy + staggerSample.offsetY
        if (visTop > bottomLimit || visTop + tileH < 62f) return@forEachIndexed

        val cardRect = RectF(left, top, left + tileW, top + tileH)
        bounds.putVisible("item:${product.id}", cardRect, topLimit = 62f, bottomLimit = bottomLimit)

        val combinedAlpha = (layoutSample.alpha * staggerSample.alpha).coerceIn(0f, 1f)
        val tileSave = if (combinedAlpha < 0.995f) {
            c.saveLayerAlpha(null, (combinedAlpha * 255f).toInt().coerceIn(0, 255))
        } else {
            c.save()
        }
        if (layoutSample.dx != 0f || layoutSample.dy != 0f || staggerSample.offsetY != 0f) {
            c.translate(layoutSample.dx, layoutSample.dy + staggerSample.offsetY)
        }
        withPressScale(c, "item:${product.id}", cardRect) {
            kit.rounded(c, cardRect, kit.card, 9f, kit.border)

            val imgRect = RectF(left + 1f, top + 1f, left + tileW - 1f, top + photoH)
            drawProductImage(c, product, imgRect, 8f)
            val storeInfo = product.stallId?.let { storeDirectoryById[it] }
            val storeOpen = storeInfo?.isOpen != false
            val expInv = catalogInventory[product.id]
            val unavailBadge = product.buyerUnavailableBadge(expInv, storeOpen)
            val available = unavailBadge == null
            val liveStock = product.effectiveAvailableStock(expInv)
            if (!available) {
                val badgeLabel = unavailBadge ?: "HABIS"
                val bw = (kit.measure(badgeLabel, 8.5f, true) + 12f).coerceAtMost(tileW - 12f)
                val tagRect = RectF(left + 6f, top + 6f, left + 6f + bw, top + 23f)
                kit.rounded(c, tagRect, Color.argb(225, 220, 38, 38), 6f)
                kit.centerText(c, badgeLabel, tagRect, 8.5f, Color.WHITE, true)
            } else if (liveStock != null && liveStock in 1..3) {
                val stockLabel = "Sisa $liveStock"
                val sw = (kit.measure(stockLabel, 8.5f, true) + 12f).coerceAtMost(tileW - 12f)
                val stockRect = RectF(left + 6f, top + 6f, left + 6f + sw, top + 23f)
                kit.rounded(c, stockRect, Color.argb(200, 20, 25, 40), 6f)
                kit.centerText(c, stockLabel, stockRect, 8.5f, Color.WHITE, true)
            } else if (liveStock != null && liveStock <= 0 && product.allowsNextDay) {
                val poTag = "PO Tersedia"
                val sw = (kit.measure(poTag, 8.5f, true) + 12f).coerceAtMost(tileW - 12f)
                val stockRect = RectF(left + 6f, top + 6f, left + 6f + sw, top + 23f)
                kit.rounded(c, stockRect, Color.argb(220, 183, 116, 0), 6f)
                kit.centerText(c, poTag, stockRect, 8.5f, Color.WHITE, true)
            }
            val schedShort = product.scheduleBadgeLabel
            val schedW = (kit.measure(schedShort, 8f, true) + 10f).coerceAtMost(tileW - 12f)
            val schedRect = RectF(left + 6f, top + photoH - 20f, left + 6f + schedW, top + photoH - 5f)
            val schedBg = if (product.orderSchedule == "next_day") Color.argb(225, 183, 116, 0) else Color.argb(215, 0, 99, 214)
            kit.rounded(c, schedRect, schedBg, 4f)
            kit.centerText(c, schedShort, schedRect, 8f, Color.WHITE, true)

            val innerX = left + 8f
            val innerW = tileW - 16f
            kit.textEllipsized(c, product.name, innerX, top + photoH + 16f, innerW, 11.5f, kit.ink, true)
            if (storeInfo != null) {
                StoreVerifiedBadge.drawInlineWithStoreName(
                    view = this,
                    c = c,
                    storeName = storeInfo.name,
                    isVerified = storeInfo.isVerified,
                    x = innerX,
                    baselineY = top + photoH + 30f,
                    maxTotalWidth = innerW,
                    textSize = 9.5f,
                    textColor = kit.muted,
                    bold = false,
                    stallId = storeInfo.id,
                )
            }

            val priceY = top + photoH + 52f
            val priceText = formatRupiah(product.priceIdr)
            kit.text(c, priceText, innerX, priceY, 12f, kit.blue, true)
            if (available) {
                val inCartQty = com.jajanin.app.data.model.totalQtyForProductInCart(cart, product.id)
                val addLabel = when {
                    product.hasVariants && inCartQty > 0 -> "${inCartQty}x · Pilih"
                    product.hasVariants -> "+ Pilih"
                    inCartQty > 0 -> "+ ($inCartQty)"
                    else -> "+ Tambah"
                }
                val addW = kit.measure(addLabel, 9.5f, true) + 14f
                val addTop = top + photoH + 38f
                val add = RectF(left + tileW - 8f - addW, addTop, left + tileW - 8f, addTop + 20f)
                kit.rounded(c, add, if (inCartQty > 0) kit.solidBlue else kit.tint, 10f)
                kit.centerText(c, addLabel, add, 9.5f, if (inCartQty > 0) Color.WHITE else kit.blue, true)
                bounds.putVisible("add:${product.id}", add, topLimit = 62f, bottomLimit = bottomLimit)
            }
        }
        c.restoreToCount(tileSave)
    }
    val exitAlpha = motion.exploreLayout.exitingSlots(nowMs, motion.scratchExiting)
    if (exitAlpha > 0.01f) {
        motion.drawExitingGhosts(c, kit, off, 9f, exitAlpha)
        motion.requestFrameIf(true)
    }
    motion.requestFrameIf(motion.exploreLayout.endFrame(nowMs, reduced))
    c.restoreToCount(bodySave)
    contentHeight = gridTop + (matches.size + 1) / 2 * (tileH + rowGap) + 32f + orderBarPad
    drawBottomNav(c, w, h, "Explore")
}
