package com.jajanin.app.workflow

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.statusNextAction
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.OrderRepository
import com.jajanin.app.data.repository.buyerCanCancelOrder
import com.jajanin.app.data.repository.buyerCanPayOrder
import com.jajanin.app.data.repository.parseIsoInstantMillis
import com.jajanin.app.data.repository.remainingPaymentSeconds
import com.jajanin.app.data.repository.sellerCanCancelOrder
import com.jajanin.app.data.repository.sellerPoAdvanceBlockReason
import com.jajanin.app.feature.seller.dashboard.SellerRevenueCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end JVM workflow tests chaining the pure decision functions across a real
 * order's lifecycle (placement -> payment -> seller kitchen pipeline -> completion / expiry).
 */
class OrderLifecycleWorkflowTest {

    private val todayWib: String = OrderRepository.todayWibDateString()
    private val tomorrowWib: String = OrderRepository.tomorrowWibDateString()
    private val createdIso: String = "${todayWib}T06:00:00Z" // 13:00 WIB on todayWib
    private val deadlineIso: String = "${todayWib}T06:05:00Z" // +5 minutes
    private val beforeDeadlineMs: Long = parseIsoInstantMillis("${todayWib}T06:03:00Z")!!
    private val afterDeadlineMs: Long = parseIsoInstantMillis("${todayWib}T06:05:01Z")!!

    private fun baseOrder(
        paymentMethod: String = "qris",
        orderMode: String = "same_day",
        pickupDate: String = todayWib,
    ): AdminOrder = AdminOrder(
        id = "ord-wf-1",
        userId = "buyer-wf-1",
        status = STATUS_PENDING,
        totalIdr = 25_000,
        pickupCode = "101",
        createdAt = createdIso,
        items = emptyList(),
        buyerName = "Siswa Test",
        timeLabel = "13:00",
        paymentMethod = paymentMethod,
        paymentStatus = "unpaid",
        orderMode = orderMode,
        pickupDate = pickupDate,
        expiresAt = deadlineIso,
    )

    @Test
    fun midtransOrder_travelsFullPipeline_andCountsAsRevenueFromPayment() {
        var order = baseOrder(paymentMethod = "qris")

        // Step 1: Newly placed unpaid order — buyer can pay or cancel, seller blocked from confirming, not in revenue.
        assertTrue(buyerCanPayOrder(order, beforeDeadlineMs))
        assertTrue(buyerCanCancelOrder(order, beforeDeadlineMs))
        assertTrue(sellerCanCancelOrder(order))
        assertEquals(120L, remainingPaymentSeconds(order.effectiveDeadlineIso, beforeDeadlineMs))
        assertNotNull(sellerPoAdvanceBlockReason(order, STATUS_CONFIRMED))
        assertFalse(isTerminalStatus(order.status))
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(order, todayWib))

        // Step 2: Midtrans settles -> paymentStatus = paid -> immediately enters revenue, cancel blocked for both sides.
        order = order.copy(paymentStatus = "paid")
        assertFalse(buyerCanPayOrder(order, beforeDeadlineMs))
        assertFalse(buyerCanCancelOrder(order, beforeDeadlineMs))
        assertFalse(sellerCanCancelOrder(order))
        assertTrue(SellerRevenueCalculator.countsTowardsTodayRevenue(order, todayWib))

        // Step 3: Seller walks statusNextAction through the entire pipeline:
        // pending -> confirmed -> preparing -> ready -> completed.
        val expectedPipeline = listOf(STATUS_CONFIRMED, STATUS_PREPARING, STATUS_READY, STATUS_COMPLETED)
        for (expectedNext in expectedPipeline) {
            val nextPair = statusNextAction(order.status)
            assertNotNull("Expected next action from ${order.status}", nextPair)
            assertEquals(expectedNext, nextPair!!.second)
            assertNull(sellerPoAdvanceBlockReason(order, nextPair.second))

            order = order.copy(status = nextPair.second)
            assertFalse(buyerCanCancelOrder(order, beforeDeadlineMs))
            assertFalse(sellerCanCancelOrder(order))
            assertTrue(SellerRevenueCalculator.countsTowardsTodayRevenue(order, todayWib))
        }

        // Step 4: Completed state is terminal with no next action.
        assertEquals(STATUS_COMPLETED, order.status)
        assertNull(statusNextAction(order.status))
        assertTrue(isTerminalStatus(order.status))
        assertTrue(SellerRevenueCalculator.countsTowardsTodayRevenue(order, todayWib))
    }

    @Test
    fun unpaidOrder_expiresAfterFiveMinutes_andNeverCountsAsRevenue() {
        val unpaid = baseOrder(paymentMethod = "qris")

        assertTrue(buyerCanPayOrder(unpaid, beforeDeadlineMs))
        assertEquals(120L, remainingPaymentSeconds(unpaid.effectiveDeadlineIso, beforeDeadlineMs))

        // Past the 5-minute deadline: countdown <= 0, payment & buyer cancel refused.
        assertTrue((remainingPaymentSeconds(unpaid.effectiveDeadlineIso, afterDeadlineMs) ?: 1L) <= 0L)
        assertFalse(buyerCanPayOrder(unpaid, afterDeadlineMs))
        assertFalse(buyerCanCancelOrder(unpaid, afterDeadlineMs))
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(unpaid, todayWib))

        // Server cron transitions order to cancelled -> terminal, no next action, excluded from revenue.
        val cancelled = unpaid.copy(status = STATUS_CANCELLED)
        assertTrue(isTerminalStatus(cancelled.status))
        assertNull(statusNextAction(cancelled.status))
        assertFalse(sellerCanCancelOrder(cancelled))
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(cancelled, todayWib))
    }

    @Test
    fun futurePreOrder_blocksSellerAdvanceUntilPickupDay() {
        var futurePo = baseOrder(
            paymentMethod = "qris",
            orderMode = "pre_order",
            pickupDate = tomorrowWib,
        ).copy(paymentStatus = "paid")

        // Paid pre-order created today counts towards today's Midtrans revenue immediately.
        assertTrue(SellerRevenueCalculator.countsTowardsTodayRevenue(futurePo, todayWib))

        // Seller can confirm a paid future pre-order, but cannot prepare/ready/complete before pickupDate.
        assertNull(sellerPoAdvanceBlockReason(futurePo, STATUS_CONFIRMED))
        futurePo = futurePo.copy(status = STATUS_CONFIRMED)
        assertNotNull(sellerPoAdvanceBlockReason(futurePo, STATUS_PREPARING))
        assertNotNull(sellerPoAdvanceBlockReason(futurePo, STATUS_READY))
        assertNotNull(sellerPoAdvanceBlockReason(futurePo, STATUS_COMPLETED))

        // On pickup day (simulated by checking with todayWib), preparing -> ready -> completed are unlocked.
        val onPickupDay = futurePo.copy(pickupDate = todayWib)
        assertNull(sellerPoAdvanceBlockReason(onPickupDay, STATUS_PREPARING))
        val preparing = onPickupDay.copy(status = STATUS_PREPARING)
        assertNull(sellerPoAdvanceBlockReason(preparing, STATUS_READY))
        val ready = preparing.copy(status = STATUS_READY)
        assertNull(sellerPoAdvanceBlockReason(ready, STATUS_COMPLETED))
    }

    @Test
    fun cashOrder_countsOnlyWhenCompletedAndPaid() {
        var cash = baseOrder(paymentMethod = "cash")

        // Pending unpaid cash: buyer & seller can cancel; completing is blocked; not in revenue.
        assertTrue(buyerCanCancelOrder(cash, beforeDeadlineMs))
        assertTrue(sellerCanCancelOrder(cash))
        assertFalse(buyerCanPayOrder(cash, beforeDeadlineMs)) // cash does not use Midtrans pay
        assertNotNull(sellerPoAdvanceBlockReason(cash, STATUS_COMPLETED))
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(cash, todayWib))

        // Cash confirmed/preparing/ready stays excluded from revenue even if paid early, until completed.
        cash = cash.copy(status = STATUS_CONFIRMED, paymentStatus = "paid")
        assertFalse(sellerCanCancelOrder(cash))
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(cash, todayWib))

        cash = cash.copy(status = STATUS_PREPARING)
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(cash, todayWib))

        cash = cash.copy(status = STATUS_READY)
        assertFalse(SellerRevenueCalculator.countsTowardsTodayRevenue(cash, todayWib))
        assertNull(sellerPoAdvanceBlockReason(cash, STATUS_COMPLETED))

        // Completed & paid cash enters today's revenue and becomes terminal.
        cash = cash.copy(status = STATUS_COMPLETED)
        assertTrue(isTerminalStatus(cash.status))
        assertTrue(SellerRevenueCalculator.countsTowardsTodayRevenue(cash, todayWib))
    }
}
