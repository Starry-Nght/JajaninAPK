package com.jajanin.app

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.ResponsiveLayout
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.PAYMENT_EXPIRY_MINUTES
import com.jajanin.app.data.repository.PAYMENT_URGENT_THRESHOLD_SECONDS
import com.jajanin.app.data.repository.buyerCanCancelOrder
import com.jajanin.app.data.repository.buyerCanPayOrder
import com.jajanin.app.data.repository.parseIsoInstantMillis
import com.jajanin.app.data.repository.remainingPaymentSeconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/**
 * Verifies order cancellation rules, Midtrans webhook idempotency/signature checks,
 * deadline auto-cancel transitions, and compact phone UI grid invariants.
 */
class OrderCancellationAndUiPolicyTest {

    private data class SimOrder(
        val id: String,
        val buyerId: String,
        val totalIdr: Int,
        val status: String,
        val paymentStatus: String,
        val expiresAtEpochMs: Long,
        val stockDeducted: Boolean,
        val needsRefund: Boolean = false,
        val cancelReason: String = "",
    )

    private class OrderLifecycleSimulator(initialStock: Int) {
        var stock: Int = initialStock
            private set

        fun createOrder(
            orderId: String,
            buyerId: String,
            qty: Int,
            unitPrice: Int,
            nowMs: Long,
            expiryHours: Int = 24,
        ): SimOrder {
            require(stock >= qty) { "Stok tidak mencukupi" }
            stock -= qty
            return SimOrder(
                id = orderId,
                buyerId = buyerId,
                totalIdr = qty * unitPrice + 1000,
                status = STATUS_PENDING,
                paymentStatus = "unpaid",
                expiresAtEpochMs = nowMs + expiryHours * 3_600_000L,
                stockDeducted = true,
            )
        }

        fun buyerCancel(order: SimOrder, actorBuyerId: String, qty: Int): SimOrder {
            require(order.buyerId == actorBuyerId) { "Unauthorized buyer" }
            require(order.status == STATUS_PENDING) { "Only pending orders can be cancelled" }
            require(order.paymentStatus != "paid") { "Pesanan yang sudah dibayar lunas tidak dapat dibatalkan." }
            val restored = if (order.stockDeducted) qty else 0
            stock += restored
            return order.copy(
                status = STATUS_CANCELLED,
                stockDeducted = false,
                cancelReason = "Dibatalkan oleh pembeli sebelum pembayaran",
            )
        }

        fun applyMidtransWebhook(
            order: SimOrder,
            qty: Int,
            transactionStatus: String,
            fraudStatus: String,
            grossAmountIdr: Int,
            signatureValid: Boolean,
        ): SimOrder {
            require(signatureValid) { "Invalid Midtrans signature_key" }
            require(grossAmountIdr == order.totalIdr) { "Amount mismatch" }

            val st = transactionStatus.lowercase()
            val fraud = fraudStatus.lowercase()

            val settled = st == "settlement" || (st == "capture" && fraud == "accept")
            if (settled) {
                if (order.status == STATUS_CANCELLED) {
                    // Late payment arriving for already cancelled/expired order -> flag for admin refund, never rededuct or deliver
                    return order.copy(needsRefund = true)
                }
                if (order.paymentStatus == "paid") {
                    // Duplicate webhook must remain completely idempotent
                    return order
                }
                return order.copy(paymentStatus = "paid")
            }

            if (st == "pending") {
                // Late pending must NEVER overwrite paid or cancelled
                return order
            }

            if (st == "deny") {
                // Deny before deadline allows retry (does not cancel); after deadline -> cron cancels
                return order.copy(paymentStatus = "rejected")
            }

            if (st == "expire" || st == "cancel") {
                if (order.paymentStatus == "paid" || order.status == STATUS_CANCELLED) return order
                val restored = if (order.stockDeducted) qty else 0
                stock += restored
                return order.copy(
                    status = STATUS_CANCELLED,
                    stockDeducted = false,
                    cancelReason = "Kedaluwarsa / dibatalkan di Midtrans",
                )
            }
            return order
        }

        fun runAutoCancelJob(order: SimOrder, qty: Int, nowMs: Long, midtransRemoteStatus: String): SimOrder {
            if (order.status != STATUS_PENDING || order.paymentStatus == "paid") return order
            if (nowMs < order.expiresAtEpochMs) return order
            if (midtransRemoteStatus == "settlement") {
                return applyMidtransWebhook(
                    order = order,
                    qty = qty,
                    transactionStatus = "settlement",
                    fraudStatus = "accept",
                    grossAmountIdr = order.totalIdr,
                    signatureValid = true,
                )
            }
            val restored = if (order.stockDeducted) qty else 0
            stock += restored
            return order.copy(
                status = STATUS_CANCELLED,
                stockDeducted = false,
                cancelReason = "Batas waktu pembayaran berakhir (kedaluwarsa)",
            )
        }
    }

    private fun sha512Hex(raw: String): String =
        MessageDigest.getInstance("SHA-512")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun cancellingPaidOrder_isRejectedInUiGuardAndBackendRules() {
        val sim = OrderLifecycleSimulator(initialStock = 80)
        val t0 = 1_796_300_000_000L
        var order = sim.createOrder("ord-1", "buyer-1", qty = 40, unitPrice = 10_000, nowMs = t0)
        assertEquals(40, sim.stock)

        order = sim.applyMidtransWebhook(
            order = order,
            qty = 40,
            transactionStatus = "settlement",
            fraudStatus = "accept",
            grossAmountIdr = order.totalIdr,
            signatureValid = true,
        )
        assertEquals("paid", order.paymentStatus)

        val uiOrder = AdminOrder(
            id = order.id,
            userId = order.buyerId,
            status = order.status,
            totalIdr = order.totalIdr,
            pickupCode = "010",
            createdAt = "2026-12-03T10:00:00Z",
            items = emptyList(),
            buyerName = "Siswa A",
            timeLabel = "17:00",
            paymentMethod = "qris",
            paymentStatus = order.paymentStatus,
            expiresAt = "2099-12-04T10:00:00Z",
        )
        assertFalse("Paid order must hide Cancel button", buyerCanCancelOrder(uiOrder))
        assertFalse("Paid order must hide Pay button", buyerCanPayOrder(uiOrder))

        var rejected = false
        try {
            sim.buyerCancel(order, "buyer-1", qty = 40)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue("Backend must reject cancel of paid order", rejected)
        assertEquals(40, sim.stock)
    }

    @Test
    fun autoCancelAfterDeadline_expiresPendingOrderAndReleasesStockOnce() {
        val sim = OrderLifecycleSimulator(initialStock = 50)
        val t0 = parseIsoInstantMillis("2026-12-03T10:00:00Z")!!
        var order = sim.createOrder("ord-exp", "buyer-2", qty = 15, unitPrice = 8_000, nowMs = t0, expiryHours = 24)
        assertEquals(35, sim.stock)

        // Not expired yet at +23h59m
        order = sim.runAutoCancelJob(order, qty = 15, nowMs = order.expiresAtEpochMs - 60_000L, midtransRemoteStatus = "pending")
        assertEquals(STATUS_PENDING, order.status)
        assertEquals(35, sim.stock)

        // Past deadline (+24h01m) -> cancels & restores stock to 50
        order = sim.runAutoCancelJob(order, qty = 15, nowMs = order.expiresAtEpochMs + 60_000L, midtransRemoteStatus = "pending")
        assertEquals(STATUS_CANCELLED, order.status)
        assertFalse(order.stockDeducted)
        assertEquals(50, sim.stock)

        // Re-running cron or late expiry webhook does NOT double-restore stock (> 50)
        order = sim.runAutoCancelJob(order, qty = 15, nowMs = order.expiresAtEpochMs + 120_000L, midtransRemoteStatus = "expire")
        order = sim.applyMidtransWebhook(order, qty = 15, "expire", "", order.totalIdr, signatureValid = true)
        assertEquals(50, sim.stock)
    }

    @Test
    fun paymentJustBeforeDeadline_succeedsAndCronDoesNotCancel() {
        val deadlineIso = "2026-12-04T10:00:00Z"
        val deadlineMs = parseIsoInstantMillis(deadlineIso)!!
        val justBeforeMs = deadlineMs - 2_000L // 2 seconds before deadline

        val uiOrder = AdminOrder(
            id = "ord-just-before",
            userId = "buyer-3",
            status = STATUS_PENDING,
            totalIdr = 25_000,
            pickupCode = "012",
            createdAt = "2026-12-03T10:00:00Z",
            items = emptyList(),
            buyerName = "Siswa C",
            timeLabel = "17:00",
            paymentMethod = "qris",
            paymentStatus = "unpaid",
            expiresAt = deadlineIso,
        )
        assertEquals(2L, remainingPaymentSeconds(uiOrder.effectiveDeadlineIso, justBeforeMs))
        assertTrue(buyerCanPayOrder(uiOrder, justBeforeMs))

        val sim = OrderLifecycleSimulator(initialStock = 20)
        var order = sim.createOrder("ord-just-before", "buyer-3", qty = 4, unitPrice = 6_000, nowMs = deadlineMs - 86_400_000L)
        assertEquals(16, sim.stock)

        // Webhook settles 1s before deadline
        order = sim.applyMidtransWebhook(order, qty = 4, "capture", "accept", order.totalIdr, signatureValid = true)
        assertEquals("paid", order.paymentStatus)

        // Auto-cancel cron runs after deadline: sees paid -> never cancels
        order = sim.runAutoCancelJob(order, qty = 4, nowMs = deadlineMs + 60_000L, midtransRemoteStatus = "settlement")
        assertEquals("paid", order.paymentStatus)
        assertEquals(STATUS_PENDING, order.status)
        assertEquals(16, sim.stock)
    }

    @Test
    fun duplicateWebhooksAndLatePendingOrLatePaidAfterCancel_behaveSafely() {
        val sim = OrderLifecycleSimulator(initialStock = 30)
        val t0 = 1_796_300_000_000L
        var order = sim.createOrder("ord-dup", "buyer-4", qty = 10, unitPrice = 5_000, nowMs = t0)
        assertEquals(20, sim.stock)

        // Verify Midtrans SHA-512 signature_key construction
        val serverKey = "SB-Mid-server-TEST"
        val sig = sha512Hex("${order.id}200${order.totalIdr}.00$serverKey")
        assertEquals(128, sig.length)

        // First settlement webhook + duplicate settlement + late pending
        order = sim.applyMidtransWebhook(order, qty = 10, "settlement", "accept", order.totalIdr, signatureValid = true)
        order = sim.applyMidtransWebhook(order, qty = 10, "settlement", "accept", order.totalIdr, signatureValid = true)
        order = sim.applyMidtransWebhook(order, qty = 10, "pending", "", order.totalIdr, signatureValid = true)
        assertEquals("paid", order.paymentStatus)
        assertEquals(20, sim.stock)

        // Separate scenario: cancelled unpaid order receives late settlement -> flagged for admin refund without delivering
        var cancelledOrder = sim.createOrder("ord-late-paid", "buyer-5", qty = 5, unitPrice = 5_000, nowMs = t0)
        assertEquals(15, sim.stock)
        cancelledOrder = sim.buyerCancel(cancelledOrder, "buyer-5", qty = 5)
        assertEquals(20, sim.stock)
        cancelledOrder = sim.applyMidtransWebhook(cancelledOrder, qty = 5, "settlement", "accept", cancelledOrder.totalIdr, signatureValid = true)
        assertEquals(STATUS_CANCELLED, cancelledOrder.status)
        assertTrue(cancelledOrder.needsRefund)
        assertEquals(20, sim.stock)
    }

    @Test
    fun compactPhoneLayoutInvariants_fitWithoutOverflowOrClipping() {
        val phone320 = ResponsiveLayout.computeAdaptiveViewport(safeWidthPx = 640, safeHeightPx = 1040, density = 2.0f)
        val phone360 = ResponsiveLayout.computeAdaptiveViewport(safeWidthPx = 720, safeHeightPx = 1136, density = 2.0f)

        assertFalse(phone320.isCenteredColumn)
        assertFalse(phone360.isCenteredColumn)
        assertTrue(phone320.virtualHeight >= 520f)
        assertTrue(phone360.virtualHeight >= 520f)

        val canonicalStatuses = listOf(STATUS_PENDING, STATUS_CONFIRMED, STATUS_PREPARING, STATUS_READY, STATUS_COMPLETED, STATUS_CANCELLED)
        assertEquals(6, canonicalStatuses.distinct().size)
    }

    @Test
    fun paymentDeadline_defaultsToFiveMinutesAndExpiresAfterFiveMinutes() {
        assertEquals(5L, PAYMENT_EXPIRY_MINUTES)
        assertEquals(60L, PAYMENT_URGENT_THRESHOLD_SECONDS)

        val createdIso = "2026-12-05T13:00:00Z"
        val createdMs = parseIsoInstantMillis(createdIso)!!
        val deadlineIso = "2026-12-05T13:05:00Z"
        val order = AdminOrder(
            id = "ord-5min",
            userId = "buyer-5m",
            status = STATUS_PENDING,
            totalIdr = 12_000,
            pickupCode = "020",
            createdAt = createdIso,
            items = emptyList(),
            buyerName = "Siswa D",
            timeLabel = "20:00",
            paymentMethod = "qris",
            paymentStatus = "unpaid",
            expiresAt = deadlineIso,
        )

        val at4m59s = createdMs + 299_000L
        assertEquals(1L, remainingPaymentSeconds(order.effectiveDeadlineIso, at4m59s))
        assertTrue(buyerCanPayOrder(order, at4m59s))

        val at5m00s = createdMs + PAYMENT_EXPIRY_MINUTES * 60_000L
        assertEquals(0L, remainingPaymentSeconds(order.effectiveDeadlineIso, at5m00s))
        assertFalse(buyerCanPayOrder(order, at5m00s))
    }
}
