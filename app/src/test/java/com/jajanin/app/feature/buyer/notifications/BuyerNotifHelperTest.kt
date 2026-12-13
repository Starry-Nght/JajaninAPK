package com.jajanin.app.feature.buyer.notifications

import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.DevAnnouncementRow
import com.jajanin.app.data.repository.DevWarningRow
import com.jajanin.app.data.repository.OrderItemRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuyerNotifHelperTest {

    private fun sampleOrder(
        id: String,
        status: String,
        createdAt: String,
        total: Int = 25000,
    ) = AdminOrder(
        id = id,
        userId = "u1",
        status = status,
        totalIdr = total,
        pickupCode = "018",
        createdAt = createdAt,
        items = listOf(OrderItemRow(id = "i1", itemName = "Ayam Geprek", unitPriceIdr = total, quantity = 1)),
        buyerName = "Athala",
        timeLabel = "12:00",
        sellerStoreName = "Warung Mbak Sri",
    )

    @Test
    fun buildsUnifiedNewestFirstFeedFiltersCategoriesAndCountsUnread() {
        val orders = listOf(
            sampleOrder("o1", "ready", "2026-12-13T05:00:00Z", 18000),
            sampleOrder("o2", "completed", "2026-12-11T02:00:00Z", 12000),
        )
        val warnings = listOf(
            DevWarningRow(id = "w1", title = "Akun Diperiksa", message = "Cek detail", severity = "high", isRead = false, createdAt = "2026-12-13T08:30:00Z"),
            DevWarningRow(id = "w2", title = "Info Lama", message = "Sudah dibaca", severity = "info", isRead = true, createdAt = "2026-12-10T01:00:00Z"),
        )
        val anns = listOf(
            DevAnnouncementRow(id = "a1", title = "Jam Istirahat Baru", message = "Mulai Senin", createdAt = "2026-12-12T03:00:00Z"),
        )

        val all = BuyerNotifHelper.buildItems(orders, warnings, anns, includeOrders = true)
        assertEquals(listOf("warn:w1", "order:o1", "ann:a1", "order:o2", "warn:w2"), all.map { it.stableId })
        assertEquals(2, BuyerNotifHelper.filterItems(all, "Pesanan").size)
        assertEquals(1, BuyerNotifHelper.filterItems(all, "Info").size)
        assertEquals(2, BuyerNotifHelper.filterItems(all, "Peringatan").size)
        assertEquals(1, BuyerNotifHelper.unreadWarningsCount(warnings))

        val readyOrder = all.first { it.stableId == "order:o1" }
        assertTrue(readyOrder.isUnread)
        assertEquals("Lihat pesanan", readyOrder.actionLabel)
        assertEquals("Rp 18.000", readyOrder.rightPrimary)

        val devOnly = BuyerNotifHelper.buildItems(orders, warnings, anns, includeOrders = false)
        assertFalse(devOnly.any { it.type == NotifType.ORDER })
    }

    @Test
    fun formatsUtcIsoTimestampToWibLabel() {
        assertEquals("13 Des 2026, 19:31", BuyerNotifHelper.formatTimestamp("2026-12-13T12:31:00Z"))
        assertEquals("08:15", BuyerNotifHelper.formatTimestamp("", fallbackTime = "08:15"))
    }
}
