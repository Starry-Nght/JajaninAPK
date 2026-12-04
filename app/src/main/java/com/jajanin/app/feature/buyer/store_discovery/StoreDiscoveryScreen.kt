package com.jajanin.app.feature.buyer.store_discovery

import android.graphics.Canvas
import android.graphics.RectF
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.UiTokens
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.StoreAvatar
import com.jajanin.app.core.ui.components.StoreCoverImage
import com.jajanin.app.core.ui.components.StoreVerifiedBadge
import com.jajanin.app.core.ui.components.drawTrailingActionWithArrow
import com.jajanin.app.core.ui.drawSectionHeader
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.util.formatRupiah

/**
 * Reusable Store Discovery showcase section & Store Card components used on Buyer Home,
 * Explore, and Store Search screens.
 */
internal fun JajaninView.drawHomeStoreDiscoverySection(
    c: Canvas,
    top: Float,
    isVisible: (Float, Float) -> Boolean,
    topLimit: Float,
    bottomLimit: Float,
): Float {
    val stores = storeDirectoryById.values
        .sortedWith(
            compareByDescending<PublicStoreSummary> { it.isOpen }
                .thenByDescending { it.isVerified }
                .thenByDescending { it.completedOrdersCount }
                .thenBy { it.name.lowercase() }
        )
        .take(3)

    var y = drawSectionHeader(
        c = c,
        title = "Jelajahi Warung",
        top = top,
        trailing = "Cari toko",
        trailingKey = "openStoreSearch",
        trailingColor = kit.blue,
        withArrow = true,
        visible = isVisible(top, top + 28f),
        topLimit = topLimit,
        bottomLimit = bottomLimit,
    )
    y += 8f

    if (stores.isEmpty()) {
        val discoverBanner = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + 88f)
        if (isVisible(discoverBanner.top, discoverBanner.bottom)) {
            kit.card(c, discoverBanner, UiTokens.RADIUS_CARD)
            val iconWell = RectF(
                discoverBanner.left + UiTokens.CARD_PAD,
                y + 18f,
                discoverBanner.left + UiTokens.CARD_PAD + 52f,
                y + 70f,
            )
            kit.rounded(c, iconWell, kit.tint, UiTokens.RADIUS_MEDIA)
            AppIcon.draw(c, "store", iconWell.centerX(), iconWell.centerY(), 24f, kit.blue)
            kit.textEllipsized(
                c,
                "Cari & lihat profil warung di Jajanin",
                iconWell.right + 14f,
                y + 39f,
                discoverBanner.right - iconWell.right - 44f,
                UiTokens.TEXT_CARD_TITLE,
                kit.ink,
                true,
            )
            kit.textEllipsized(
                c,
                "Lihat menu lengkap, status buka, dan lencana toko",
                iconWell.right + 14f,
                y + 59f,
                discoverBanner.right - iconWell.right - 44f,
                UiTokens.TEXT_CAPTION,
                kit.muted,
            )
            AppIcon.draw(c, "chevronRight", discoverBanner.right - 22f, discoverBanner.centerY(), 16f, kit.blue)
            press(c, "openStoreSearch", discoverBanner, UiTokens.RADIUS_CARD)
        }
        bounds.putVisible("openStoreSearch", discoverBanner, topLimit = topLimit, bottomLimit = bottomLimit)
        return discoverBanner.bottom + UiTokens.SECTION_GAP
    }

    val cardH = 120f
    stores.forEachIndexed { idx, store ->
        val card = RectF(UiTokens.SCREEN_MARGIN, y, UiTokens.CONTENT_RIGHT, y + cardH)
        if (isVisible(card.top, card.bottom)) {
            kit.card(c, card, UiTokens.RADIUS_CARD)

            // Foto sampul warung berukuran lega di sisi kiri + avatar toko
            val coverRect = RectF(
                card.left + UiTokens.CARD_PAD,
                card.top + UiTokens.CARD_PAD,
                card.left + UiTokens.CARD_PAD + 116f,
                card.bottom - UiTokens.CARD_PAD,
            )
            StoreCoverImage.draw(this, c, store.bannerUrl, coverRect, cornerRadius = UiTokens.RADIUS_MEDIA)

            val avatarRect = RectF(
                coverRect.left + 8f,
                coverRect.bottom - 42f,
                coverRect.left + 42f,
                coverRect.bottom - 8f,
            )
            StoreAvatar.draw(this, c, store.name, store.logoUrl, avatarRect, cornerRadius = 11f, withCardRing = true)

            // Kolom informasi warung di sisi kanan
            val infoLeft = coverRect.right + 14f
            val infoMaxW = card.right - UiTokens.CARD_PAD - infoLeft
            StoreVerifiedBadge.drawInlineWithStoreName(
                view = this,
                c = c,
                storeName = store.name,
                isVerified = store.isVerified,
                x = infoLeft,
                baselineY = card.top + 35f,
                maxTotalWidth = infoMaxW,
                textSize = UiTokens.TEXT_CARD_TITLE,
                textColor = kit.ink,
                bold = true,
                stallId = store.id,
            )

            kit.textEllipsized(
                c,
                store.storeCategory,
                infoLeft,
                card.top + 55f,
                infoMaxW,
                UiTokens.TEXT_CAPTION,
                kit.muted,
            )

            // Baris bawah kartu: status buka/tutup (pil bundar) + rating/jumlah menu
            val stText = if (store.isOpen) "Buka" else "Tutup"
            val stBg = if (store.isOpen) kit.successSoft else kit.dangerSoft
            val stFg = if (store.isOpen) kit.success else kit.danger
            val stW = (kit.measure(stText, UiTokens.TEXT_BADGE, true) + 20f).coerceAtLeast(54f)
            val stPill = RectF(
                card.right - UiTokens.CARD_PAD - stW,
                card.bottom - UiTokens.CARD_PAD - 24f,
                card.right - UiTokens.CARD_PAD,
                card.bottom - UiTokens.CARD_PAD,
            )
            kit.pill(c, stText, stPill, stBg, stFg, textSize = UiTokens.TEXT_BADGE, bold = true)

            val metaLine = if (store.ratingCount > 0) {
                "★ ${String.format(java.util.Locale.US, "%.1f", store.avgRating)} · ${store.activeProductCount} menu"
            } else {
                "${store.completedOrdersCount} selesai · ${store.activeProductCount} menu"
            }
            kit.textEllipsized(
                c,
                metaLine,
                infoLeft,
                stPill.centerY() + 4f,
                (stPill.left - infoLeft - 8f).coerceAtLeast(48f),
                UiTokens.TEXT_CAPTION,
                kit.blue,
                true,
            )

            press(c, "openStore:${store.id}", card, UiTokens.RADIUS_CARD)
        }
        bounds.putVisible("openStore:${store.id}", card, topLimit = topLimit, bottomLimit = bottomLimit)
        y += cardH + if (idx < stores.lastIndex) UiTokens.CARD_GAP else UiTokens.SECTION_GAP
    }
    return y
}

/**
 * Full-width rich Store Discovery card used inside `StoreSearchScreen`.
 */
internal fun JajaninView.drawStoreSearchCard(
    c: Canvas,
    store: PublicStoreSummary,
    top: Float,
    topLimit: Float,
    bottomLimit: Float,
): Float {
    val cardH = 144f
    val card = RectF(20f, top, 370f, top + cardH)
    if (card.bottom >= topLimit && card.top <= bottomLimit) {
        kit.rounded(c, card, kit.card, 12f, kit.border)

        val bannerRect = RectF(21f, top + 1f, 369f, top + 58f)
        StoreCoverImage.draw(this, c, store.bannerUrl, bannerRect, cornerRadius = 11f)

        // Open / Closed badge on top-right of banner
        val openLabel = if (store.isOpen) "Buka" else "Tutup"
        val openBg = if (store.isOpen) kit.successSoft else kit.dangerBorder
        val openFg = if (store.isOpen) kit.success else kit.danger
        val openW = kit.measure(openLabel, 9.5f, true) + 16f
        val openPill = RectF(358f - openW, top + 10f, 358f, top + 30f)
        kit.rounded(c, openPill, openBg, 6f)
        kit.centerText(c, openLabel, openPill, 9.5f, openFg, true)

        val avatarRect = RectF(32f, top + 32f, 80f, top + 80f)
        StoreAvatar.draw(this, c, store.name, store.logoUrl, avatarRect, cornerRadius = 11f, withCardRing = true)

        // Store Name + Reusable StoreVerifiedBadge
        StoreVerifiedBadge.drawInlineWithStoreName(
            view = this,
            c = c,
            storeName = store.name,
            isVerified = store.isVerified,
            x = 92f,
            baselineY = top + 76f,
            maxTotalWidth = 264f,
            textSize = 15f,
            textColor = kit.ink,
            bold = true,
            stallId = store.id,
        )

        val catAndSeller = buildList {
            add(store.storeCategory)
            if (store.sellerName.isNotBlank()) add(store.sellerName)
        }.joinToString(" · ")
        kit.textEllipsized(c, catAndSeller, 32f, top + 99f, 324f, 11f, kit.muted)

        val bioOrStats = store.bio.takeIf { it.isNotBlank() }
            ?: if (store.location.isNotBlank()) "Lokasi ambil: ${store.location}" else "Ketuk untuk melihat menu & profil warung"
        kit.textEllipsized(c, bioOrStats, 32f, top + 116f, 232f, 10.5f, kit.muted)

        kit.line(c, 32f, top + 123f, 358f, top + 123f, kit.divider)
        val statsLine = buildList {
            if (store.ratingCount > 0) {
                add("★ ${String.format(java.util.Locale.US, "%.1f", store.avgRating)} (${store.ratingCount})")
            }
            add("${store.completedOrdersCount} selesai")
            add("${store.activeProductCount} menu aktif")
            store.minPriceIdr?.let { add("mulai ${formatRupiah(it)}") }
        }.joinToString(" · ")
        kit.textEllipsized(c, statsLine, 32f, top + 137f, 260f, 10f, kit.blue, true)
        drawTrailingActionWithArrow(c, "Kunjungi", 358f, top + 137f, 10.5f, kit.blue)

        press(c, "openStore:${store.id}", card, 12f)
        bounds.putVisible("openStore:${store.id}", card, topLimit = topLimit, bottomLimit = bottomLimit)
    }
    return top + cardH
}
