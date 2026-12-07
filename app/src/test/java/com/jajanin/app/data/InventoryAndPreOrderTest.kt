package com.jajanin.app.data

import com.jajanin.app.data.model.ProductInventoryInfo
import com.jajanin.app.data.model.ProductRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering Dual-Bucket Real-Time Inventory (Stok Harian Auto-Reset +
 * Independent Date-Based PO Quota per calendar date) across ProductRow,
 * ProductInventoryInfo, and atomic reservation/settlement/cancellation contracts.
 */
class InventoryAndPreOrderTest {

    private fun sampleProduct(
        id: String = "prod-1",
        stock: Int? = 80,
        dailyStockCapacity: Int? = stock,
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
        dailyStockCapacity = dailyStockCapacity,
        stallId = "stall-1",
        orderSchedule = orderSchedule,
        poDailyQuota = poDailyQuota,
    )

    /** Dual-Bucket (Option A) in-memory mirror of the DB inventory contract. */
    private class DualBucketLedger(
        var dailyStockCapacity: Int?,
        var poDailyQuota: Int? = dailyStockCapacity,
        var currentWibDate: String = "2026-12-07",
    ) {
        var availableStock: Int = dailyStockCapacity ?: 0
        var reservedStock: Int = 0
        var soldStock: Int = 0
        private val poUsedByDate = HashMap<String, Int>()
        private val poPaidByDate = HashMap<String, Int>()
        private val poReservedByDate = HashMap<String, Int>()
        private val processedWebhookKeys = HashSet<String>()
        private val orderQty = HashMap<String, Int>()
        private val orderMode = HashMap<String, String>()
        private val orderBucketDate = HashMap<String, String>()
        private val orderPaid = HashMap<String, Boolean>()
        private val orderCancelled = HashMap<String, Boolean>()

        val totalStock: Int get() = availableStock + reservedStock + soldStock

        fun poRemaining(date: String): Int? = poDailyQuota?.let { (it - (poUsedByDate[date] ?: 0)).coerceAtLeast(0) }

        fun placeOrder(orderId: String, qty: Int, mode: String, pickupDate: String = currentWibDate): Boolean {
            if (qty <= 0) return false
            if (mode == "same_day") {
                if (dailyStockCapacity == null || availableStock < qty) return false
                availableStock -= qty
                reservedStock += qty
            } else {
                val cap = poDailyQuota
                val used = poUsedByDate[pickupDate] ?: 0
                if (cap != null && (used + qty) > cap) return false
                poUsedByDate[pickupDate] = used + qty
                poReservedByDate[pickupDate] = (poReservedByDate[pickupDate] ?: 0) + qty
            }
            orderQty[orderId] = qty
            orderMode[orderId] = mode
            orderBucketDate[orderId] = pickupDate
            orderPaid[orderId] = false
            orderCancelled[orderId] = false
            return true
        }

        fun webhookSettle(orderId: String, txId: String): Boolean {
            val key = "settle:$orderId:$txId"
            if (!processedWebhookKeys.add(key)) return false
            if (orderPaid[orderId] == true || orderCancelled[orderId] == true) return false
            val qty = orderQty[orderId] ?: return false
            val date = orderBucketDate[orderId] ?: currentWibDate
            if (orderMode[orderId] == "same_day") {
                if (date == currentWibDate) {
                    reservedStock = (reservedStock - qty).coerceAtLeast(0)
                    soldStock += qty
                }
            } else {
                poReservedByDate[date] = ((poReservedByDate[date] ?: 0) - qty).coerceAtLeast(0)
                poPaidByDate[date] = (poPaidByDate[date] ?: 0) + qty
            }
            orderPaid[orderId] = true
            return true
        }

        fun webhookFailOrExpire(orderId: String): Boolean {
            if (orderPaid[orderId] == true || orderCancelled[orderId] == true) return false
            val qty = orderQty[orderId] ?: return false
            val date = orderBucketDate[orderId] ?: currentWibDate
            if (orderMode[orderId] == "same_day") {
                // Only restore if still in the same WIB day's bucket (yesterday orders never inflate today's reset stock)
                if (date == currentWibDate) {
                    reservedStock = (reservedStock - qty).coerceAtLeast(0)
                    availableStock += qty
                }
            } else {
                poUsedByDate[date] = ((poUsedByDate[date] ?: 0) - qty).coerceAtLeast(0)
                poReservedByDate[date] = ((poReservedByDate[date] ?: 0) - qty).coerceAtLeast(0)
            }
            orderCancelled[orderId] = true
            return true
        }

        fun transitionPaidOrderStatus(orderId: String, @Suppress("UNUSED_PARAMETER") nextStatus: String) {
            check(orderPaid[orderId] == true) { "Order must be paid" }
        }

        fun editDailyCapacityMidDay(newCapacity: Int) {
            dailyStockCapacity = newCapacity
            val usedToday = reservedStock + soldStock
            availableStock = (newCapacity - usedToday).coerceAtLeast(0)
        }

        fun advanceToNextWibDay(nextDate: String) {
            currentWibDate = nextDate
            reservedStock = 0
            soldStock = 0
            availableStock = dailyStockCapacity ?: 0
        }

        fun toInfo(product: ProductRow, nextPoDate: String = "2026-12-08"): ProductInventoryInfo {
            val poRem = if (product.orderSchedule == "same_day") null else poRemaining(nextPoDate)
            val effAvail = if (product.orderSchedule == "next_day") 0 else availableStock
            val status = when {
                !product.available -> "NONAKTIF"
                product.orderSchedule == "same_day" && availableStock <= 0 -> "HABIS"
                product.orderSchedule == "next_day" && (poRem != null && poRem <= 0) -> "KUOTA_PO_HABIS"
                product.orderSchedule == "next_day" -> "PO"
                product.orderSchedule == "both" && availableStock <= 0 ->
                    if (poRem == null || poRem > 0) "PO" else "HABIS"
                else -> "TERSEDIA"
            }
            return ProductInventoryInfo(
                menuItemId = product.id,
                totalStock = if (product.orderSchedule == "next_day") 0 else totalStock,
                availableStock = effAvail,
                reservedStock = if (product.orderSchedule == "next_day") 0 else reservedStock,
                soldStock = if (product.orderSchedule == "next_day") 0 else soldStock,
                poQuota = if (product.orderSchedule == "same_day") null else poDailyQuota,
                poSoldQty = if (product.allowsNextDay) (poPaidByDate[nextPoDate] ?: 0) else 0,
                poReservedQty = if (product.allowsNextDay) (poReservedByDate[nextPoDate] ?: 0) else 0,
                poRemaining = poRem,
                poNextDate = if (product.allowsNextDay) nextPoDate else null,
                inventoryStatus = status,
            )
        }
    }

    @Test
    fun scenario1_sameDayStock80_paid40_leaves40AndMatchesFormula() {
        val ledger = DualBucketLedger(dailyStockCapacity = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "same_day"))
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
    }

    @Test
    fun scenario2_sameDayStock40_order50_rejected() {
        val ledger = DualBucketLedger(dailyStockCapacity = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "same_day"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-A"))

        assertFalse(ledger.placeOrder("ord-B", 50, "same_day"))
        assertEquals(40, ledger.availableStock)
    }

    @Test
    fun scenario3_stock10_concurrent7and5_onlyValidOrderSucceeds() {
        val ledger = DualBucketLedger(dailyStockCapacity = 10)
        assertTrue(ledger.placeOrder("ord-A", 7, "same_day"))
        assertFalse(ledger.placeOrder("ord-B", 5, "same_day"))
        assertEquals(3, ledger.availableStock)
        assertEquals(7, ledger.reservedStock)
        assertEquals(10, ledger.totalStock)
    }

    @Test
    fun scenario4_failedPayment_releasesReservedStock() {
        val ledger = DualBucketLedger(dailyStockCapacity = 10)
        assertTrue(ledger.placeOrder("ord-A", 7, "same_day"))
        assertEquals(3, ledger.availableStock)

        assertTrue(ledger.webhookFailOrExpire("ord-A"))
        assertEquals(10, ledger.availableStock)
        assertEquals(0, ledger.reservedStock)
        assertEquals(0, ledger.soldStock)
    }

    @Test
    fun scenario5_duplicateWebhook_deductsStockOnlyOnce() {
        val ledger = DualBucketLedger(dailyStockCapacity = 80)
        assertTrue(ledger.placeOrder("ord-A", 40, "same_day"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-dup"))
        assertFalse(ledger.webhookSettle("ord-A", "tx-dup"))
        assertEquals(40, ledger.availableStock)
        assertEquals(40, ledger.soldStock)
        assertEquals(0, ledger.reservedStock)
    }

    @Test
    fun scenario6_and_7_sameDayZeroStockAutoHabis_andMidDayCapacityEditAdjustsTodayAndTomorrow() {
        val ledger = DualBucketLedger(dailyStockCapacity = 10)
        assertTrue(ledger.placeOrder("ord-A", 10, "same_day"))
        val soldOutProduct = sampleProduct(stock = 0, dailyStockCapacity = 10, orderSchedule = "same_day")
        val soldOutInfo = ledger.toInfo(soldOutProduct)

        assertEquals("HABIS", soldOutInfo.inventoryStatus)
        assertTrue(soldOutProduct.isSoldOut(soldOutInfo))
        assertFalse(soldOutProduct.isPurchasable(soldOutInfo))
        assertEquals("HABIS", soldOutProduct.buyerUnavailableBadge(soldOutInfo))
        assertEquals("HABIS", soldOutProduct.sellerStatusLabel(soldOutInfo))

        // Seller edits daily capacity mid-day from 10 -> 15 while 10 already used today -> remaining becomes 5
        ledger.editDailyCapacityMidDay(15)
        assertEquals(5, ledger.availableStock)
        val restockedProduct = sampleProduct(stock = 5, dailyStockCapacity = 15, orderSchedule = "same_day")
        val restockedInfo = ledger.toInfo(restockedProduct)

        assertEquals("TERSEDIA", restockedInfo.inventoryStatus)
        assertFalse(restockedProduct.isSoldOut(restockedInfo))
        assertTrue(restockedProduct.isPurchasable(restockedInfo))
        assertNull(restockedProduct.buyerUnavailableBadge(restockedInfo))

        // Lowering mid-day capacity below used (15 -> 4 while 10 used) clamps remaining to 0
        ledger.editDailyCapacityMidDay(4)
        assertEquals(0, ledger.availableStock)

        // Next morning reset restores full new capacity (4)
        ledger.advanceToNextWibDay("2026-12-08")
        assertEquals(4, ledger.availableStock)
    }

    @Test
    fun scenario8_paidOrderStatusTransitions_neverDeductStockAgain() {
        val ledger = DualBucketLedger(dailyStockCapacity = 20)
        assertTrue(ledger.placeOrder("ord-A", 6, "same_day"))
        assertTrue(ledger.webhookSettle("ord-A", "tx-8"))
        assertEquals(14, ledger.availableStock)

        ledger.transitionPaidOrderStatus("ord-A", "confirmed")
        ledger.transitionPaidOrderStatus("ord-A", "preparing")
        ledger.transitionPaidOrderStatus("ord-A", "ready")
        ledger.transitionPaidOrderStatus("ord-A", "completed")

        assertEquals(14, ledger.availableStock)
        assertEquals(6, ledger.soldStock)
    }

    @Test
    fun scenario9_poOnlyProduct_withoutDailyStock_andDateBasedIndependentQuotas() {
        val poProduct = sampleProduct(
            stock = null,
            dailyStockCapacity = null,
            orderSchedule = "next_day",
            poDailyQuota = 15,
        )
        assertTrue(poProduct.hasValidSellerCapacity())
        assertNull(poProduct.effectiveAvailableStock())
        assertFalse(poProduct.isTodaySoldOut())

        val ledger = DualBucketLedger(dailyStockCapacity = null, poDailyQuota = 15)
        // Book all 15 on Dec 8 -> Dec 8 is full, Dec 9 STILL has full 15 quota
        assertTrue(ledger.placeOrder("po-d8", 15, "pre_order", "2026-12-08"))
        assertFalse(ledger.placeOrder("po-d8-extra", 1, "pre_order", "2026-12-08"))
        assertTrue(ledger.placeOrder("po-d9", 14, "pre_order", "2026-12-09"))
        assertEquals(1, ledger.poRemaining("2026-12-09"))

        val infoDec8Full = ledger.toInfo(poProduct, nextPoDate = "2026-12-08")
        assertEquals(0, infoDec8Full.poRemaining)
        assertEquals("KUOTA_PO_HABIS", infoDec8Full.inventoryStatus)
        assertTrue(poProduct.isPoQuotaExhausted(infoDec8Full))
        assertFalse(poProduct.isPurchasable(infoDec8Full))
        assertEquals("KUOTA PO HABIS", poProduct.buyerUnavailableBadge(infoDec8Full))
        assertEquals("KUOTA PO HABIS", poProduct.sellerStatusLabel(infoDec8Full))
        assertEquals(0, poProduct.effectiveMaxOrderQty(infoDec8Full, "pre_order"))
    }

    @Test
    fun scenario10_dualBucketSeparatePools_poNeverReducesTodayAndMorningResetClosesYesterday() {
        // Stok Harian = 10, Kuota PO per tanggal = 15 (Option A separate buckets)
        val ledger = DualBucketLedger(dailyStockCapacity = 10, poDailyQuota = 15, currentWibDate = "2026-12-07")

        // Buyer A orders 14 for PO Dec 9 -> succeeds against PO quota 15, and today's Ready Stock stays 10!
        assertTrue(ledger.placeOrder("ord-po-d9", 14, "pre_order", "2026-12-09"))
        assertEquals(10, ledger.availableStock)
        assertEquals(1, ledger.poRemaining("2026-12-09"))

        // Buyer B buys 9 today (`same_day`) -> today's Ready Stock leaves 1; PO Dec 9 untouched; unpaid leftover on Dec 7
        assertTrue(ledger.placeOrder("ord-sd-d7", 9, "same_day", "2026-12-07"))
        assertEquals(1, ledger.availableStock)

        // When Dec 8 arrives, yesterday's 1 leftover closes and Today Ready Stock resets to 10;
        // expiring yesterday's unpaid order MUST NOT inflate today's 10!
        ledger.advanceToNextWibDay("2026-12-08")
        assertEquals(10, ledger.availableStock)
        assertTrue(ledger.webhookFailOrExpire("ord-sd-d7"))
        assertEquals(10, ledger.availableStock)

        // Even if Today Ready Stock reaches 0 on a `both` product, PO remains purchasable while PO quota > 0
        assertTrue(ledger.placeOrder("ord-sd-d8-all", 10, "same_day", "2026-12-08"))
        val bothProd = sampleProduct(stock = 0, dailyStockCapacity = 10, orderSchedule = "both", poDailyQuota = 15)
        val infoTodayZeroPoOpen = ledger.toInfo(bothProd, nextPoDate = "2026-12-09")

        assertEquals(0, infoTodayZeroPoOpen.availableStock)
        assertEquals(1, infoTodayZeroPoOpen.poRemaining)
        assertEquals("PO", infoTodayZeroPoOpen.inventoryStatus)
        assertTrue(bothProd.isTodaySoldOut(infoTodayZeroPoOpen))
        assertFalse(bothProd.isSoldOut(infoTodayZeroPoOpen))
        assertTrue(bothProd.isPurchasable(infoTodayZeroPoOpen))
        assertNull(bothProd.buyerUnavailableBadge(infoTodayZeroPoOpen))
        assertEquals("PO Saja", bothProd.sellerStatusLabel(infoTodayZeroPoOpen))
        assertEquals(0, bothProd.effectiveMaxOrderQty(infoTodayZeroPoOpen, "same_day"))
        assertEquals(1, bothProd.effectiveMaxOrderQty(infoTodayZeroPoOpen, "pre_order"))
    }
}
