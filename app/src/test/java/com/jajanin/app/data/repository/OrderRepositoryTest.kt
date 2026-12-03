package com.jajanin.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderRepositoryTest {

    @Test
    fun splitBuyerNameAndNis_extractsTagAndNormalizesWhitespace() {
        val (name1, nis1) = splitBuyerNameAndNis("  Budi   Santoso  [NIS: 11855 ]  ")
        assertEquals("Budi Santoso", name1)
        assertEquals("11855", nis1)

        val (name2, nis2) = splitBuyerNameAndNis("Siti Aminah")
        assertEquals("Siti Aminah", name2)
        assertNull(nis2)

        val (name3, nis3) = splitBuyerNameAndNis("[NIS:   ]")
        assertEquals("[NIS:   ]".trim(), name3)
        assertNull(nis3)
    }

    @Test
    fun isValidPreOrderDate_checksRangeAndIsoFormat() {
        assertFalse(OrderRepository.isValidPreOrderDate(OrderRepository.todayWibDateString()))
        assertFalse(OrderRepository.isValidPreOrderDate(OrderRepository.wibDateStringOffset(-1)))
        assertTrue(OrderRepository.isValidPreOrderDate(OrderRepository.wibDateStringOffset(1)))
        assertTrue(OrderRepository.isValidPreOrderDate(OrderRepository.wibDateStringOffset(30)))
        assertFalse(OrderRepository.isValidPreOrderDate(OrderRepository.wibDateStringOffset(31)))

        assertFalse(OrderRepository.isValidPreOrderDate(""))
        assertFalse(OrderRepository.isValidPreOrderDate("30-11-2026"))
        assertFalse(OrderRepository.isValidPreOrderDate("2026/12/01"))
        assertFalse(OrderRepository.isValidPreOrderDate("not-a-date"))
        // Strict calendar parsing must reject impossible dates instead of rolling them forward.
        assertFalse(OrderRepository.isValidPreOrderDate("2026-02-31"))
        assertFalse(OrderRepository.isValidPreOrderDate("2026-04-31"))
        assertFalse(OrderRepository.isValidPreOrderDate("2026-13-01"))
        assertFalse(OrderRepository.isValidPreOrderDate("2026-00-10"))
    }

    @Test
    fun stallInfo_extractsPhoneFromBothLegacyAndCurrentFormats() {
        val hpStall = StallInfo(id = "s1", name = "Warung A", description = "Pemilik: Budi | HP: +628123456789")
        assertEquals("+628123456789", hpStall.sellerPhone)

        val legacyTelpStall = StallInfo(id = "s2", name = "Warung B", description = "[Telp:+628129998887] Enak banget")
        assertEquals("+628129998887", legacyTelpStall.sellerPhone)
    }

    @Test
    fun sellerOrderGuards_enforcePaymentBeforeCompletionAndBlockReadyCancel() {
        val today = OrderRepository.todayWibDateString()
        val tomorrow = OrderRepository.tomorrowWibDateString()

        val unpaidCashReady = AdminOrder(
            id = "o1",
            userId = "u1",
            status = "ready",
            totalIdr = 15000,
            pickupCode = "1001",
            createdAt = "${today}T03:00:00Z",
            items = emptyList(),
            buyerName = "Siswa A",
            timeLabel = "10:00",
            paymentMethod = "cash",
            paymentStatus = "unpaid",
            pickupDate = today,
        )
        assertTrue(sellerPoAdvanceBlockReason(unpaidCashReady, "completed") != null)
        assertFalse(sellerCanCancelOrder(unpaidCashReady))

        val paidCashReady = unpaidCashReady.copy(paymentStatus = "paid")
        assertNull(sellerPoAdvanceBlockReason(paidCashReady, "completed"))
        assertFalse(sellerCanCancelOrder(paidCashReady))

        val unpaidCashPending = unpaidCashReady.copy(status = "pending")
        assertTrue(sellerCanCancelOrder(unpaidCashPending))
        assertNull(sellerPoAdvanceBlockReason(unpaidCashPending, "confirmed"))

        val unpaidQrisPending = unpaidCashPending.copy(paymentMethod = "qris")
        assertTrue(sellerPoAdvanceBlockReason(unpaidQrisPending, "confirmed") != null)
        assertTrue(sellerCanCancelOrder(unpaidQrisPending))

        val verifyingQrisPending = unpaidQrisPending.copy(paymentStatus = "waiting_verification")
        assertFalse(sellerCanCancelOrder(verifyingQrisPending))

        val futurePoPaid = paidCashReady.copy(
            status = "confirmed",
            orderMode = "pre_order",
            pickupDate = tomorrow,
        )
        assertTrue(sellerPoAdvanceBlockReason(futurePoPaid, "preparing") != null)
    }

    @Test
    fun buyerCanCancelOrder_allowsUnpaidPendingAndBlocksPaidConfirmedOrExpired() {
        val today = OrderRepository.todayWibDateString()
        val futureExp = "2099-12-31T23:59:59Z"
        val pastExp = "2020-01-01T00:00:00Z"
        val pendingCash = AdminOrder(
            id = "o1",
            userId = "u1",
            status = "pending",
            totalIdr = 12000,
            pickupCode = "2001",
            createdAt = "${today}T03:00:00Z",
            items = emptyList(),
            buyerName = "Siswa B",
            timeLabel = "10:00",
            paymentMethod = "cash",
            paymentStatus = "unpaid",
            orderMode = "same_day",
            pickupDate = today,
            expiresAt = futureExp,
        )
        assertTrue(buyerCanCancelOrder(pendingCash))
        assertTrue(buyerCanCancelOrder(pendingCash.copy(orderMode = "pre_order")))
        assertTrue(buyerCanCancelOrder(pendingCash.copy(paymentMethod = "qris", paymentStatus = "rejected")))
        assertFalse(buyerCanCancelOrder(pendingCash.copy(paymentStatus = "paid")))
        assertFalse(buyerCanCancelOrder(pendingCash.copy(status = "confirmed")))
        assertFalse(buyerCanCancelOrder(pendingCash.copy(status = "cancelled")))
        assertFalse(buyerCanCancelOrder(pendingCash.copy(expiresAt = pastExp)))
    }

    @Test
    fun buyerCanPayOrder_allowsRetryOnUnpaidOrDenyBeforeDeadlineAndBlocksExpiredOrCancelled() {
        val nowMs = parseIsoInstantMillis("2026-12-03T10:00:00Z")!!
        val beforeDeadline = "2026-12-03T10:00:05Z"
        val afterDeadline = "2026-12-03T09:59:59Z"
        val qrisOrder = AdminOrder(
            id = "o2",
            userId = "u1",
            status = "pending",
            totalIdr = 16000,
            pickupCode = "2002",
            createdAt = "2026-12-03T09:00:00Z",
            items = emptyList(),
            buyerName = "Siswa C",
            timeLabel = "16:00",
            paymentMethod = "qris",
            paymentStatus = "unpaid",
            expiresAt = beforeDeadline,
        )
        assertTrue(buyerCanPayOrder(qrisOrder, nowMs))
        // Midtrans "deny" (mapped to rejected) can retry before deadline
        assertTrue(buyerCanPayOrder(qrisOrder.copy(paymentStatus = "rejected"), nowMs))
        // Paid, cancelled, cash, or past-deadline cannot pay
        assertFalse(buyerCanPayOrder(qrisOrder.copy(paymentStatus = "paid"), nowMs))
        assertFalse(buyerCanPayOrder(qrisOrder.copy(status = "cancelled"), nowMs))
        assertFalse(buyerCanPayOrder(qrisOrder.copy(paymentMethod = "cash"), nowMs))
        assertFalse(buyerCanPayOrder(qrisOrder.copy(expiresAt = afterDeadline), nowMs))
    }

    @Test
    fun countdownAndActualPickupDateLabel_formatCleanly() {
        assertEquals("00:00", formatCountdownMmSs(0))
        assertEquals("05:09", formatCountdownMmSs(309))
        assertEquals("24:00:00", formatCountdownMmSs(24 * 3600L))

        val orderWithDate = AdminOrder(
            id = "o3",
            userId = "u1",
            status = "pending",
            totalIdr = 11000,
            pickupCode = "2003",
            createdAt = "2026-12-03T03:00:00Z",
            items = emptyList(),
            buyerName = "Siswa D",
            timeLabel = "10:00",
            orderMode = "same_day",
            pickupDate = "2026-12-03",
            pickupSession = "Istirahat 1",
        )
        assertEquals("Ambil Kam, 3 Des · Istirahat 1", orderWithDate.pickupScheduleLabel)
        assertFalse(orderWithDate.pickupScheduleLabel.contains("Hari Ini"))
    }

    @Test
    fun isWeekendWib_detectsFixedWeekendsAndWeekdays() {
        assertTrue(OrderRepository.isWeekendWib("2026-11-28")) // Saturday
        assertTrue(OrderRepository.isWeekendWib("2026-11-29")) // Sunday
        assertFalse(OrderRepository.isWeekendWib("2026-11-30")) // Monday
        assertFalse(OrderRepository.isWeekendWib("2026-11-27")) // Friday
        assertFalse(OrderRepository.isWeekendWib("invalid"))
    }

    @Test
    fun daysAheadFromTodayWib_computesRelativeDayDifference() {
        assertEquals(0, OrderRepository.daysAheadFromTodayWib(OrderRepository.todayWibDateString()))
        assertEquals(1, OrderRepository.daysAheadFromTodayWib(OrderRepository.tomorrowWibDateString()))
        assertEquals(7, OrderRepository.daysAheadFromTodayWib(OrderRepository.wibDateStringOffset(7)))
        assertEquals(-2, OrderRepository.daysAheadFromTodayWib(OrderRepository.wibDateStringOffset(-2)))
    }

    @Test
    fun isPastPoCutoffWib_holdsInvariantsWithoutAssumingWallClockHour() {
        val today = OrderRepository.todayWibDateString()
        val yesterday = OrderRepository.wibDateStringOffset(-1)
        val plusTwoDays = OrderRepository.wibDateStringOffset(2)
        val plusTenDays = OrderRepository.wibDateStringOffset(10)

        // H-1 for today or earlier fell at least yesterday at 12:00..23:00 WIB -> always past cutoff.
        assertTrue(OrderRepository.isPastPoCutoffWib(yesterday, 23))
        assertTrue(OrderRepository.isPastPoCutoffWib(today, 23))
        assertTrue(OrderRepository.isPastPoCutoffWib(today, 12))

        // H-1 for +2 days or later is tomorrow or later -> strictly in the future regardless of current hour.
        assertFalse(OrderRepository.isPastPoCutoffWib(plusTwoDays, 12))
        assertFalse(OrderRepository.isPastPoCutoffWib(plusTwoDays, 23))
        assertFalse(OrderRepository.isPastPoCutoffWib(plusTenDays, 20))

        // Invalid date string safely fails closed.
        assertTrue(OrderRepository.isPastPoCutoffWib("invalid-date", 20))

        // Monotonicity on tomorrow: earlier cutoffHour (12) implies cutoff >= later cutoffHour (23).
        val tomorrow = OrderRepository.tomorrowWibDateString()
        if (OrderRepository.isPastPoCutoffWib(tomorrow, 23)) {
            assertTrue(OrderRepository.isPastPoCutoffWib(tomorrow, 12))
        }
    }

    @Test
    fun nextOpenSchoolDatesWib_returnsSortedDatesRespectingWeekendsAndCount() {
        val weekdays = OrderRepository.nextOpenSchoolDatesWib(count = 5, cutoffHour = 20, allowWeekend = false)
        assertTrue(weekdays.size <= 5)
        assertTrue(weekdays.isNotEmpty())
        assertEquals(weekdays.sorted(), weekdays)
        assertTrue(weekdays.none { OrderRepository.isWeekendWib(it) })
        assertTrue(weekdays.all { OrderRepository.isValidPreOrderDate(it) })
        assertTrue(weekdays.none { OrderRepository.isPastPoCutoffWib(it, 20) })

        val anyDay = OrderRepository.nextOpenSchoolDatesWib(count = 7, cutoffHour = 20, allowWeekend = true)
        assertTrue(anyDay.size <= 7)
        assertEquals(anyDay.sorted(), anyDay)
        assertTrue(anyDay.all { OrderRepository.isValidPreOrderDate(it) })
    }
}
