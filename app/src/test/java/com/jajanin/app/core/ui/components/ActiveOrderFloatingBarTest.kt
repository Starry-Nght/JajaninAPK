package com.jajanin.app.core.ui.components

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.OrderItemRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveOrderFloatingBarTest {

    private fun order(
        id: String,
        status: String,
        pickupCode: String = "042",
        paymentMethod: String = "cash",
        paymentStatus: String = "unpaid",
        itemName: String = "Biscoff latte",
    ): AdminOrder = AdminOrder(
        id = id,
        userId = "u1",
        status = status,
        totalIdr = 15000,
        pickupCode = pickupCode,
        createdAt = "2026-12-13T10:00:00Z",
        items = listOf(OrderItemRow(id = "i-$id", itemName = itemName, quantity = 1, unitPriceIdr = 15000)),
        buyerName = "Siswa",
        timeLabel = "10:00",
        paymentMethod = paymentMethod,
        paymentStatus = paymentStatus,
    )

    @Test
    fun selectsHighestPriorityActiveOrderAndIgnoresTerminal() {
        val terminalOnly = listOf(
            order("o1", STATUS_COMPLETED),
            order("o2", STATUS_CANCELLED),
        )
        val emptySel = ActiveOrderBarLogic.selectActiveOrders(terminalOnly)
        assertNull(emptySel.primary)
        assertEquals(0, emptySel.activeCount)

        val mixed = listOf(
            order("oDone", STATUS_COMPLETED),
            order("oPending", STATUS_PENDING, pickupCode = "001"),
            order("oReady", STATUS_READY, pickupCode = "002"),
            order("oPrep", STATUS_PREPARING, pickupCode = "003"),
        )
        val sel = ActiveOrderBarLogic.selectActiveOrders(mixed)
        assertEquals(3, sel.activeCount)
        assertEquals("oReady", sel.primary?.id)

        // Unpaid QRIS gets top priority so buyer sees countdown immediately
        val withUnpaidQris = mixed + order("oQris", STATUS_PENDING, pickupCode = "004", paymentMethod = "qris", paymentStatus = "unpaid")
        val qrisSel = ActiveOrderBarLogic.selectActiveOrders(withUnpaidQris)
        assertEquals(4, qrisSel.activeCount)
        assertEquals("oQris", qrisSel.primary?.id)
    }

    @Test
    fun visibilityAndInsetRestrictedToBuyerMainTabsWithActiveOrder() {
        val activeList = listOf(order("o1", STATUS_PREPARING))
        val doneList = listOf(order("o2", STATUS_COMPLETED))

        // Allowed for Buyer on HOME, EXPLORE, CHAT_LIST, PROFILE
        for (s in listOf(Screen.HOME, Screen.EXPLORE, Screen.CHAT_LIST, Screen.PROFILE)) {
            assertTrue(ActiveOrderBarLogic.isEligibleScreen(s, role = "buyer", isSellerProfile = false))
            assertEquals(
                ActiveOrderBarLogic.BAR_INSET_HEIGHT,
                ActiveOrderBarLogic.computeBottomInset(s, role = "buyer", isSellerProfile = false, orders = activeList),
                1e-4f,
            )
            assertEquals(
                0f,
                ActiveOrderBarLogic.computeBottomInset(s, role = "buyer", isSellerProfile = false, orders = doneList),
                1e-4f,
            )
        }

        // Hidden on ORDERS, READY, DETAIL, CHECKOUT, QRIS, LOGIN, ADMIN, DEV
        for (s in listOf(Screen.ORDERS, Screen.READY, Screen.DETAIL, Screen.CHECKOUT, Screen.QRIS, Screen.LOGIN, Screen.ADMIN, Screen.DEV)) {
            assertFalse(ActiveOrderBarLogic.isEligibleScreen(s, role = "buyer", isSellerProfile = false))
            assertEquals(0f, ActiveOrderBarLogic.computeBottomInset(s, role = "buyer", isSellerProfile = false, orders = activeList), 1e-4f)
        }

        // Hidden for Seller / Developer roles even on CHAT_LIST / PROFILE
        assertFalse(ActiveOrderBarLogic.isEligibleScreen(Screen.CHAT_LIST, role = "seller", isSellerProfile = false))
        assertFalse(ActiveOrderBarLogic.isEligibleScreen(Screen.PROFILE, role = "buyer", isSellerProfile = true))
        assertFalse(ActiveOrderBarLogic.isEligibleScreen(Screen.HOME, role = "developer", isSellerProfile = false))
    }

    @Test
    fun presentationShowsCountdownOrPickupCodeAndMultiOrderCount() {
        val qrisOrder = order("q1", STATUS_PENDING, pickupCode = "019", paymentMethod = "qris", paymentStatus = "unpaid")
        val qrisModel = ActiveOrderBarLogic.resolveModel(qrisOrder, activeCount = 1, remainingPaySec = 185L)
        assertEquals("Menunggu bayar", qrisModel.title)
        assertEquals("03:05", qrisModel.rightPrimary)
        assertEquals("Batas bayar", qrisModel.rightSecondary)
        assertTrue(qrisModel.isCountdown)
        assertEquals(OrderBarTone.DANGER, qrisModel.tone)

        val readyOrder = order("r1", STATUS_READY, pickupCode = "077")
        val readyModel = ActiveOrderBarLogic.resolveModel(readyOrder, activeCount = 3, remainingPaySec = null)
        assertEquals("Siap diambil", readyModel.title)
        assertEquals("#077", readyModel.rightPrimary)
        assertEquals("+2 lainnya", readyModel.rightSecondary)
        assertFalse(readyModel.isCountdown)
        assertEquals(OrderBarTone.SUCCESS, readyModel.tone)
    }

    @Test
    fun motionSupportsSpringEnterFastExitStatusMorphAndReducedMotion() {
        val ctrl = ActiveOrderBarMotion()
        val mPending = ActiveOrderBarLogic.resolveModel(order("a1", STATUS_PENDING), 1, null)
        val mReady = ActiveOrderBarLogic.resolveModel(order("a1", STATUS_READY), 1, null)

        // Spring enter -> settles cleanly
        ctrl.syncPresence(mPending, nowMs = 1000L, reducedMotion = false)
        var now = 1000L
        var sample = ctrl.sample(now, pressed = false, reducedMotion = false)
        assertTrue(sample.visible)
        var steps = 0
        while (sample.isAnimating && steps < 120) {
            now += 16L
            sample = ctrl.sample(now, pressed = false, reducedMotion = false)
            steps++
        }
        assertFalse("Enter spring must settle", sample.isAnimating)
        assertEquals(0f, sample.translateY, 0.5f)
        assertEquals(1f, sample.alpha, 0.01f)

        // Realtime status morph: WARNING -> SUCCESS
        ctrl.syncPresence(mReady, nowMs = now, reducedMotion = false)
        val morphMid = ctrl.sample(now + 100L, pressed = false, reducedMotion = false)
        assertTrue(morphMid.isAnimating)
        assertEquals(OrderBarTone.WARNING, morphMid.prevTone)
        assertEquals(OrderBarTone.SUCCESS, morphMid.currentTone)
        assertTrue(morphMid.toneBlend in 0.1f..0.99f)

        // Faster 150ms exit when last active order finishes
        ctrl.syncPresence(null, nowMs = now + 400L, reducedMotion = false)
        assertNotNull(ctrl.cachedModel)
        val exitEnd = ctrl.sample(now + 560L, pressed = false, reducedMotion = false)
        assertFalse(exitEnd.visible)
        assertFalse(exitEnd.isAnimating)

        // Reduced motion: zero translateY/scale, 150ms opacity fade only
        ctrl.syncPresence(mReady, nowMs = 5000L, reducedMotion = true)
        val reducedMid = ctrl.sample(5075L, pressed = true, reducedMotion = true)
        assertTrue(reducedMid.visible)
        assertEquals(0f, reducedMid.translateY, 1e-4f)
        assertEquals(1f, reducedMid.enterScale, 1e-4f)
        assertEquals(1f, reducedMid.pressScale, 1e-4f)
        assertEquals(0.5f, reducedMid.alpha, 0.02f)
        val reducedEnd = ctrl.sample(5160L, pressed = false, reducedMotion = true)
        assertFalse(reducedEnd.isAnimating)
        assertEquals(1f, reducedEnd.alpha, 1e-4f)
    }
}
