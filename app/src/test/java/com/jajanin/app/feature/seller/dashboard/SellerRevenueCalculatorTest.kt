package com.jajanin.app.feature.seller.dashboard

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.data.repository.AdminOrder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests verifying Seller "OMZET HARI INI" rules: paid Midtrans orders enter
 * today's revenue immediately on settlement without waiting for completion.
 */
class SellerRevenueCalculatorTest {

    private fun sampleOrder(
        id: String,
        totalIdr: Int,
        status: String = STATUS_PENDING,
        paymentMethod: String? = "qris",
        paymentStatus: String = "paid",
        createdAt: String = "2026-12-05T06:00:00+00:00",
        pickupDate: String = "2026-12-05",
    ): AdminOrder = AdminOrder(
        id = id,
        userId = "buyer-1",
        status = status,
        totalIdr = totalIdr,
        pickupCode = "022",
        createdAt = createdAt,
        items = emptyList(),
        buyerName = "Athala",
        timeLabel = "13:00",
        paymentMethod = paymentMethod,
        paymentStatus = paymentStatus,
        orderMode = if (pickupDate == "2026-12-05") "same_day" else "pre_order",
        pickupDate = pickupDate,
    )

    @Test
    fun midtransPaidSameDay_countsImmediatelyEvenWhilePending() {
        val orders = listOf(
            sampleOrder(id = "o1", totalIdr = 15_000, status = STATUS_PENDING, paymentStatus = "paid"),
            sampleOrder(id = "o2", totalIdr = 25_000, status = STATUS_CONFIRMED, paymentStatus = "paid"),
            sampleOrder(id = "o3", totalIdr = 10_000, status = STATUS_PENDING, paymentStatus = "unpaid"),
        )
        assertEquals(
            40_000L,
            SellerRevenueCalculator.computeTodayRevenueIdr(orders, todayWib = "2026-12-05"),
        )
    }

    @Test
    fun midtransPaidPreOrder_createdToday_countsImmediatelyInTodayRevenue() {
        val poPaidToday = sampleOrder(
            id = "po1",
            totalIdr = 701_000,
            status = STATUS_PENDING,
            paymentMethod = "qris",
            paymentStatus = "paid",
            createdAt = "2026-12-05T13:23:11.123456+00:00",
            pickupDate = "2026-12-07",
        )
        assertEquals(
            701_000L,
            SellerRevenueCalculator.computeTodayRevenueIdr(listOf(poPaidToday), todayWib = "2026-12-05"),
        )
    }

    @Test
    fun cancelledMidtransPaidOrder_isExcludedFromRevenue() {
        val cancelledPaid = sampleOrder(
            id = "c1",
            totalIdr = 50_000,
            status = STATUS_CANCELLED,
            paymentMethod = "qris",
            paymentStatus = "paid",
        )
        assertEquals(
            0L,
            SellerRevenueCalculator.computeTodayRevenueIdr(listOf(cancelledPaid), todayWib = "2026-12-05"),
        )
    }

    @Test
    fun midtransUtcMidnightBoundary_mapsToCorrectWibCalendarDay() {
        // 2026-12-04 17:30 UTC == 2026-12-05 00:30 WIB
        val earlyMorningWib = sampleOrder(
            id = "utc1",
            totalIdr = 20_000,
            createdAt = "2026-12-04T17:30:00Z",
            pickupDate = "2026-12-05",
        )
        // Created on Dec 4 10:00 UTC == 17:00 WIB -> belongs to Dec 4, not Dec 5.
        val yesterdayWib = sampleOrder(
            id = "utc2",
            totalIdr = 99_000,
            createdAt = "2026-12-04T10:00:00+00:00",
            pickupDate = "2026-12-05",
        )
        assertEquals(
            20_000L,
            SellerRevenueCalculator.computeTodayRevenueIdr(
                listOf(earlyMorningWib, yesterdayWib),
                todayWib = "2026-12-05",
            ),
        )
        assertEquals(
            99_000L,
            SellerRevenueCalculator.computeTodayRevenueIdr(
                listOf(earlyMorningWib, yesterdayWib),
                todayWib = "2026-12-04",
            ),
        )
    }

    @Test
    fun cashOrder_stillRequiresCompletedAndPaidForToday() {
        val cashPending = sampleOrder(id = "cash1", totalIdr = 12_000, status = STATUS_PENDING, paymentMethod = "cash", paymentStatus = "unpaid")
        val cashPaidNotCompleted = sampleOrder(id = "cash2", totalIdr = 15_000, status = STATUS_CONFIRMED, paymentMethod = "cash", paymentStatus = "paid")
        val cashCompletedPaid = sampleOrder(id = "cash3", totalIdr = 18_000, status = STATUS_COMPLETED, paymentMethod = "cash", paymentStatus = "paid")
        assertEquals(
            18_000L,
            SellerRevenueCalculator.computeTodayRevenueIdr(
                listOf(cashPending, cashPaidNotCompleted, cashCompletedPaid),
                todayWib = "2026-12-05",
            ),
        )
    }
}
