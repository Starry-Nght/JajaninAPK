package com.jajanin.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProductModelTest {

    @Test
    fun cartKeyHelpers_encodeDecodeAndSumQuantitiesAcrossVariants() {
        assertEquals("p1", cartKeyOf("p1"))
        assertEquals("p1", cartKeyOf("p1", "   "))
        assertEquals("p1||Pedas", cartKeyOf("p1", "  Pedas "))

        assertEquals("p1", productIdFromCartKey("p1"))
        assertEquals("p1", productIdFromCartKey("p1||Cokelat"))

        assertEquals("", variantLabelFromCartKey("p1"))
        assertEquals("Cokelat", variantLabelFromCartKey("p1||  Cokelat  "))

        val cart = mapOf(
            cartKeyOf("p1", "Original") to 2,
            cartKeyOf("p1", "Pedas") to 3,
            cartKeyOf("p2") to 4,
        )
        assertEquals(5, totalQtyForProductInCart(cart, "p1"))
        assertEquals(4, totalQtyForProductInCart(cart, "p2"))
        assertEquals(0, totalQtyForProductInCart(cart, "p3"))
    }

    @Test
    fun roomTagHelpers_extractStripAndPackCleanly() {
        assertEquals("", extractRoomTag("Tepung, Gula"))
        assertEquals("Lab RPL 2", extractRoomTag("[Ruang: Lab RPL 2] Tepung, Gula"))
        assertEquals("Tepung, Gula", stripRoomTag("  [Ruang: Lab RPL 2]   Tepung, Gula  "))
        assertEquals("Garam", stripRoomTag("Garam"))

        assertEquals("Garam", packRoomAndIngredients("", "Garam"))
        assertEquals("[Ruang: Kantin B]", packRoomAndIngredients("Kantin] B", "   "))
        assertEquals("[Ruang: Ruang 12] Ayam", packRoomAndIngredients(" Ruang 12 ", "[Ruang: Lama] Ayam"))
    }

    @Test
    fun productRow_allImageUrlsDedupesEnforcesHttpsLimitAndFallbacks() {
        val product = ProductRow(
            id = "p1",
            name = "Es Teh",
            category = "Drink",
            priceIdr = 5000,
            imageUrl = "https://cdn.example.com/cover.jpg",
            imageUrls = listOf(
                "http://insecure.example.com/a.jpg",
                "https://cdn.example.com/1.jpg",
                "  https://cdn.example.com/1.jpg ",
                "https://cdn.example.com/2.jpg",
                "https://cdn.example.com/3.jpg",
                "https://cdn.example.com/4.jpg",
                "https://cdn.example.com/5.jpg",
                "https://cdn.example.com/6.jpg",
            ),
            stallId = "s1",
        )
        val urls = product.allImageUrls
        assertEquals(5, urls.size)
        assertEquals("https://cdn.example.com/cover.jpg", urls.first())
        assertTrue(urls.all { it.startsWith("https://") })
        assertEquals(urls.distinct(), urls)
        assertFalse(urls.any { it.contains("insecure") })

        val onlySingleFallback = ProductRow(
            id = "p2",
            name = "Roti",
            category = "Food",
            priceIdr = 4000,
            imageUrl = " https://cdn.example.com/single.jpg ",
            imageUrls = emptyList(),
            stallId = "s1",
        )
        assertEquals(listOf("https://cdn.example.com/single.jpg"), onlySingleFallback.allImageUrls)
    }

    @Test
    fun productRow_activeVariantSectionsAndSummaryFilterAndDeduplicate() {
        val product = ProductRow(
            id = "p1",
            name = "Bento",
            category = "Food",
            priceIdr = 12000,
            stallId = "s1",
            variantSections = listOf(
                ProductVariantSection(name = "  ", options = listOf("   ", "")),
                ProductVariantSection(
                    name = " Rasa ",
                    options = listOf(" Pedas ", "Manis", "Pedas", "Keju", "BBQ", "Asin"),
                ),
                ProductVariantSection(
                    name = "Level",
                    options = listOf("Sedang", "Ekstra"),
                ),
            ),
        )
        val active = product.activeVariantSections
        assertEquals(2, active.size)
        assertEquals("Rasa", active[0].name)
        assertEquals(listOf("Pedas", "Manis", "Keju", "BBQ", "Asin"), active[0].options)
        assertEquals("Level", active[1].name)
        assertEquals("Rasa: Pedas, Manis, Keju +2 · +1 pilihan", product.variantsPreviewSummary)

        val noVariants = product.copy(variantSections = listOf(ProductVariantSection("Rasa", listOf("  "))))
        assertTrue(noVariants.activeVariantSections.isEmpty())
        assertEquals("", noVariants.variantsPreviewSummary)
    }

    @Test
    fun productRow_parsedPickupSessionsFallsBackToDefaultAndTrimsCustom() {
        val blankSessions = ProductRow(
            id = "p1",
            name = "Nasi",
            category = "Food",
            priceIdr = 10000,
            stallId = "s1",
            pickupSessions = " ,  , ",
        )
        assertEquals(DEFAULT_PICKUP_SESSIONS, blankSessions.parsedPickupSessions)

        val custom = blankSessions.copy(pickupSessions = " Istirahat 1 , Pulang , ")
        assertEquals(listOf("Istirahat 1", "Pulang"), custom.parsedPickupSessions)
    }

    @Test
    fun productRow_unavailableBadgesAndSellerStatusReflectInventoryAndStoreState() {
        val base = ProductRow(
            id = "p-inv",
            name = "Nasi Kuning",
            category = "Food",
            priceIdr = 10000,
            available = true,
            stock = 10,
            stallId = "s1",
            orderSchedule = "next_day",
            poDailyQuota = 20,
        )
        assertNull(base.buyerUnavailableBadge(storeOpen = true))
        assertEquals("PO", base.sellerStatusLabel(null))

        val sameDayBase = base.copy(orderSchedule = "same_day", poDailyQuota = null)
        val zeroSameDayInv = ProductInventoryInfo(
            menuItemId = "p-inv",
            totalStock = 10,
            availableStock = 0,
            reservedStock = 0,
            soldStock = 10,
            inventoryStatus = "HABIS",
        )
        assertEquals("HABIS", sameDayBase.buyerUnavailableBadge(zeroSameDayInv, storeOpen = true))
        assertEquals("HABIS", sameDayBase.sellerStatusLabel(zeroSameDayInv))

        val bothBase = base.copy(orderSchedule = "both", dailyStockCapacity = 10)
        val bothTodayOutPoOpenInv = zeroSameDayInv.copy(poQuota = 20, poRemaining = 5, inventoryStatus = "PO")
        assertNull(bothBase.buyerUnavailableBadge(bothTodayOutPoOpenInv, storeOpen = true))
        assertEquals("PO Saja", bothBase.sellerStatusLabel(bothTodayOutPoOpenInv))

        val poQuotaOutInv = ProductInventoryInfo(
            menuItemId = "p-inv",
            totalStock = 0,
            availableStock = 0,
            reservedStock = 0,
            soldStock = 0,
            poQuota = 20,
            poRemaining = 0,
            inventoryStatus = "KUOTA_PO_HABIS",
        )
        assertEquals("KUOTA PO HABIS", base.buyerUnavailableBadge(poQuotaOutInv, storeOpen = true))
        assertEquals("KUOTA PO HABIS", base.sellerStatusLabel(poQuotaOutInv))
        assertEquals("TUTUP", base.buyerUnavailableBadge(null, storeOpen = false))
    }
}
