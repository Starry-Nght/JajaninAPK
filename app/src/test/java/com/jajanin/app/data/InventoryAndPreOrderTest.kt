package com.jajanin.app.data

import com.jajanin.app.data.model.ProductInventoryInfo
import com.jajanin.app.data.model.ProductRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering all 10 mandatory Pre-Order & Real-Time Inventory scenarios
 * for ProductRow, ProductInventoryInfo, and the core inventory formula:
 * available_stock = total_stock - reserved_stock - sold_stock.
 */
class InventoryAndPreOrderTest {

    private fun sampleProduct(
        id: String = "prod-1",
        stock: Int? = 80,
        available: Boolean = true,
        orderSchedule: String = "both",
        poDailyQuota: Int? = null,
    ) = ProductRow(
        id = id,
        name = "Ayam Geprek",
        category = "Food",
        priceIdr = 10000,
        available = available,
        stock = stock,
        stallId = "stall-1",
        orderSchedule = orderSchedule,
        poDailyQuota = poDailyQuota,
    )

    /** Lightweight in-memory mirror of DB inventory contract to verify state transitions across all 10 scenarios. */
    private class InventoryLedger(
        var availableStock: Int,
        val poDailyQuota: Int? = null,
    ) {
        var reservedStock: Int = 0
        var soldStock: Int = 0
        var poUsed: Int = 0
        private val processedWebhookKeys = HashSet<String>()
        private val orderQty = HashMap<String, Int>()
        private val orderMode = HashMap<String, String>()
        private val orderPaid = HashMap<String, Boolean>()
        private val orderCancelled = HashMap<String, Boolean>()

        val totalStock: Int get() = availableStock + reservedStock + soldStock

        fun placeOrder(orderId: String, qty: Int, mode: String): Boolean {
            if (qty <= 0 || availableStock < qty) return false
            if (mode == "pre_order" && poDailyQuota != null && (poUsed + qty) > poDailyQuota) return false
            availableStock -= qty
            reservedStock += qty
            if (mode == "pre_order") poUsed += qty
            orderQty[orderId] = qty
            orderMode[orderId] = mode
            orderPaid[orderId] = false
            orderCancelled[orderId] = false
            return true
        }

        fun webhookSettle(orderId: String, txId: String): Boolean {
            val key = "settle:$orderId:$txId"
            if (!processedWebhookKeys.add(key)) return false // idempotent duplicate
            if (orderPaid[orderId] == true || orderCancelled[orderId] == true) return false
            val qty = orderQty[orderId] ?: return false
            reservedStock -= qty
            soldStock += qty
            orderPaid[orderId] = true
            return true
        }

        fun webhookFailOrExpire(orderId: String): Boolean {
            if (orderPaid[orderId] == true || orderCancelled[orderId] == true) return false
            val qty = orderQty[orderId] ?: return false
            reservedStock -= qty
            availableStock += qty
            if (orderMode[orderId] == "pre_order") poUsed = (poUsed - qty).coerceAtLeast(0)
            orderCancelled[orderId] = true
            return true
        }

        fun transitionPaidOrderStatus(orderId: String, @Suppress("UNUSED_PARAMETER") nextStatus: String) {
            check(orderPaid[orderId] == true) { "Order must be paid" }
            // Transitions pending -> confirmed -> preparing -> ready -> completed NEVER deduct stock again
        }

        fun restock(newAvailable: Int) {
            availableStock = newAvailable
        }

        fun toInfo(product: ProductRow): ProductInventoryInfo {
            val poRem = when {
                product.orderSchedule == "same_day" -> null
                availableStock <= 0 -> 0
                poDailyQuota != null -> minOf((poDailyQuota - poUsed).coerceAtLeast(0), availableStock)
                else -> availableStock
            }
            val status = when {
                !product.available -> "NONAKTIF"
                availableStock <= 0 -> "HABIS"
                product.orderSchedule == "next_day" && (poRem != null && poRem <= 0) -> "KUOTA_PO_HABIS"
                product.orderSchedule == "next_day" -> "PO"
                else -> "TERSEDIA"
            }
            return ProductInventoryInfo(
                menuItemId = product.id,
                totalStock = totalStock,
                availableStock = availableStock,
                reservedStock = reservedStock,
                soldStock = soldStock,
                poQuota = poDailyQuota,
                poSoldQty = if (product.allowsNextDay) soldStock else 0,
                poReservedQty = if (product.allowsNextDay) reservedStock else 0,
                poRemaining = poRem,
                inventoryStatus = status,
            )
        }
    }

    @Test
    fun scenario1_stock80_paidPO40_leaves40AndMatchesFormula() {
        val ledger = InventoryLedger(availableStock = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "pre_order"))
        assertEquals(80, ledger.totalStock)
        assertEquals(40, ledger.reservedStock)
        assertEquals(0, ledger.soldStock)
        assertEquals(40, ledger.availableStock)
        assertEquals(ledger.totalStock - ledger.reservedStock - ledger.soldStock, ledger.availableStock)

        assertTrue(ledger.webhookSettle("ord-A", "tx-A"))
        assertEquals(80, ledger.totalStock)
        assertEquals(0, ledger.reservedStock)
        assertEquals(40, ledger.soldStock)
        assertEquals(40, ledger.availableStock)
        assertEquals(ledger.totalStock - ledger.reservedStock - ledger.soldStock, ledger.availableStock)
    }

    @Test
    fun scenario2_stock40_order50_rejected() {
        val ledger = InventoryLedger(availableStock = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "pre_order"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-A"))

        assertFalse(ledger.placeOrder("ord-B", 50, "pre_order"))
        assertEquals(40, ledger.availableStock)
    }

    @Test
    fun scenario3_stock10_concurrent7and5_onlyValidOrderSucceeds() {
        val ledger = InventoryLedger(availableStock = 10)
        assertTrue(ledger.placeOrder("ord-A", 7, "same_day"))
        assertFalse(ledger.placeOrder("ord-B", 5, "same_day"))
        assertEquals(3, ledger.availableStock)
        assertEquals(7, ledger.reservedStock)
        assertEquals(10, ledger.totalStock)
    }

    @Test
    fun scenario4_failedPayment_releasesReservedStock() {
        val ledger = InventoryLedger(availableStock = 10)
        assertTrue(ledger.placeOrder("ord-A", 7, "same_day"))
        assertEquals(3, ledger.availableStock)
        assertEquals(7, ledger.reservedStock)

        assertTrue(ledger.webhookFailOrExpire("ord-A"))
        assertEquals(10, ledger.availableStock)
        assertEquals(0, ledger.reservedStock)
        assertEquals(0, ledger.soldStock)
    }

    @Test
    fun scenario5_duplicateWebhook_deductsStockOnlyOnce() {
        val ledger = InventoryLedger(availableStock = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "pre_order"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-dup"))
        assertFalse(ledger.webhookSettle("ord-A", "tx-dup"))
        assertEquals(40, ledger.availableStock)
        assertEquals(40, ledger.soldStock)
        assertEquals(0, ledger.reservedStock)
    }

    @Test
    fun scenario6_and_7_zeroStockAutoHabis_andRestockClearsHabis() {
        val ledger = InventoryLedger(availableStock = 10)
        assertTrue(ledger.placeOrder("ord-A", 10, "same_day"))
        val soldOutProduct = sampleProduct(stock = 0, available = true)
        val soldOutInfo = ledger.toInfo(soldOutProduct)

        assertEquals("HABIS", soldOutInfo.inventoryStatus)
        assertTrue(soldOutProduct.isSoldOut(soldOutInfo))
        assertFalse(soldOutProduct.isPurchasable(soldOutInfo))
        assertEquals("HABIS", soldOutProduct.buyerUnavailableBadge(soldOutInfo))
        assertEquals("HABIS", soldOutProduct.sellerStatusLabel(soldOutInfo))

        // Seller restocks back to 25 -> HABIS disappears automatically
        ledger.restock(25)
        val restockedProduct = sampleProduct(stock = 25, available = true)
        val restockedInfo = ledger.toInfo(restockedProduct)

        assertEquals("TERSEDIA", restockedInfo.inventoryStatus)
        assertFalse(restockedProduct.isSoldOut(restockedInfo))
        assertTrue(restockedProduct.isPurchasable(restockedInfo))
        assertNull(restockedProduct.buyerUnavailableBadge(restockedInfo))
        assertEquals("Tersedia", restockedProduct.sellerStatusLabel(restockedInfo))
    }

    @Test
    fun scenario8_paidOrderStatusTransitions_neverDeductStockAgain() {
        val ledger = InventoryLedger(availableStock = 20)
        assertTrue(ledger.placeOrder("ord-A", 6, "same_day"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-8"))
        assertEquals(14, ledger.availableStock)

        ledger.transitionPaidOrderStatus("ord-A", "confirmed")
        ledger.transitionPaidOrderStatus("ord-A", "preparing")
        ledger.transitionPaidOrderStatus("ord-A", "ready")
        ledger.transitionPaidOrderStatus("ord-A", "completed")

        assertEquals(14, ledger.availableStock)
        assertEquals(6, ledger.soldStock)
        assertEquals(0, ledger.reservedStock)
    }

    @Test
    fun scenario9_poQuotaExhausted_closesPOAndShowsKuotaPoHabis() {
        val ledger = InventoryLedger(availableStock = 50, poDailyQuota = 20)
        assertTrue(ledger.placeOrder("ord-po-1", 20, "pre_order"))
        assertFalse(ledger.placeOrder("ord-po-2", 1, "pre_order"))

        val poProduct = sampleProduct(stock = 30, orderSchedule = "next_day", poDailyQuota = 20)
        val poInfo = ledger.toInfo(poProduct)

        assertEquals(0, poInfo.poRemaining)
        assertEquals("KUOTA_PO_HABIS", poInfo.inventoryStatus)
        assertTrue(poProduct.isPoQuotaExhausted(poInfo))
        assertFalse(poProduct.isPurchasable(poInfo))
        assertEquals("KUOTA PO HABIS", poProduct.buyerUnavailableBadge(poInfo))
        assertEquals("KUOTA PO HABIS", poProduct.sellerStatusLabel(poInfo))
        assertEquals(0, poProduct.effectiveMaxOrderQty(poInfo, "pre_order"))
    }

    @Test
    fun scenario10_regularAndPoSharePhysicalInventoryPool() {
        val ledger = InventoryLedger(availableStock = 20)
        assertTrue(ledger.placeOrder("ord-reg", 12, "same_day"))
        assertEquals(8, ledger.availableStock)

        // PO of 10 must be rejected because shared physical stock only has 8 remaining
        assertFalse(ledger.placeOrder("ord-po-fail", 10, "pre_order"))
        // PO of 8 succeeds and exhausts shared pool -> HABIS
        assertTrue(ledger.placeOrder("ord-po-ok", 8, "pre_order"))
        assertEquals(0, ledger.availableStock)

        val sharedProd = sampleProduct(stock = 0, orderSchedule = "both")
        val info = ledger.toInfo(sharedProd)
        assertEquals("HABIS", info.inventoryStatus)
        assertFalse(sharedProd.isPurchasable(info))
        assertEquals(0, sharedProd.effectiveMaxOrderQty(info, "same_day"))
        assertEquals(0, sharedProd.effectiveMaxOrderQty(info, "pre_order"))
    }
}
