package com.jajanin.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChatModelsTest {

    @Test
    fun cardParsers_handleValidAndMalformedOrTruncatedPayloadsSafely() {
        val validOrder = """{"order_id":"ord-1","pickup_code":"A12B","items_summary":"2x Mie Ayam","total_idr":24000}"""
        val parsedOrder = parseOrderCardPayload(validOrder)
        assertNotNull(parsedOrder)
        assertEquals("ord-1", parsedOrder?.orderId)
        assertEquals("A12B", parsedOrder?.pickupCode)
        assertEquals(24000, parsedOrder?.totalIdr)

        val truncatedOrder = """{"order_id":"ord-1","items_summary":"2x Mie Ayam yang panj"""
        assertNull(parseOrderCardPayload(truncatedOrder))
        assertNull(parseOrderCardPayload("plain text"))

        val validProduct = """{"product_id":"p1","title":"Es Teh Manis","price_idr":5000}"""
        val parsedProduct = parseProductCardPayload(validProduct)
        assertNotNull(parsedProduct)
        assertEquals("Es Teh Manis", parsedProduct?.title)

        val truncatedProduct = """{"product_id":"p1","title":"Es Teh"""
        assertNull(parseProductCardPayload(truncatedProduct))
    }

    @Test
    fun formatChatPreviewBody_neverExposesRawBrokenJson() {
        val validOrder = """{"pickup_code":"X99","items_summary":"1x Nasi Goreng"}"""
        assertEquals("[Pesanan #X99] 1x Nasi Goreng", formatChatPreviewBody(validOrder, "order_card"))

        val brokenOrder = """{"pickup_code":"X99","items_summary":"1x Nasi"""
        assertEquals("[Rincian Pesanan]", formatChatPreviewBody(brokenOrder, "order_card"))

        val brokenProduct = """{"product_id":"p1","title":"Bakso"""
        assertEquals("[Info Produk]", formatChatPreviewBody(brokenProduct, "product_card"))

        assertEquals("Halo kak", formatChatPreviewBody("  Halo kak  ", "text"))
    }

    @Test
    fun conversationSummarySortTimestamp_ignoresMetadataUpdatedAt() {
        val convo = ConversationSummary(
            id = "c1",
            conversationType = "order",
            orderId = "o1",
            productId = null,
            stallId = "s1",
            buyerId = "b1",
            sellerId = "u1",
            createdAt = "2026-11-29T01:00:00Z",
            updatedAt = "2026-12-01T12:00:00Z",
            lastMessageAt = null,
            counterpartyId = "u1",
            rawCounterpartyName = "Penjual",
            counterpartyRole = "seller",
            stallName = "Warung A",
            unreadCount = 0,
            lastMessageId = "",
            lastMessageBody = "",
            lastMessageType = "text",
            lastMessageSenderId = "",
            lastMessageIsRead = false,
            lastMessageCreatedAt = "",
            timeLabel = "",
            productContext = null,
            orderContext = null,
        )
        assertEquals("2026-11-29T01:00:00Z", convo.sortTimestamp)

        val withMsg = convo.copy(lastMessageAt = "2026-11-30T05:00:00Z")
        assertEquals("2026-11-30T05:00:00Z", withMsg.sortTimestamp)
    }

    @Test
    fun conversationSummaryDisplayTitle_showsBuyerNameFirstForSellerAndStallForBuyer() {
        val convo = ConversationSummary(
            id = "c2",
            conversationType = "order",
            orderId = "ord-2",
            productId = null,
            stallId = "s2",
            buyerId = "b2",
            sellerId = "u2",
            createdAt = "2026-12-03T01:00:00Z",
            updatedAt = "2026-12-03T01:00:00Z",
            lastMessageAt = null,
            counterpartyId = "b2",
            rawCounterpartyName = "ATHALA MAHOGRA [Kelas: XI PPLG 3] [NIS: 11855]",
            counterpartyRole = "buyer",
            stallName = "Warung Enak",
            unreadCount = 1,
            lastMessageId = "m1",
            lastMessageBody = "Halo kak",
            lastMessageType = "text",
            lastMessageSenderId = "b2",
            lastMessageIsRead = false,
            lastMessageCreatedAt = "2026-12-03T01:01:00Z",
            timeLabel = "08:01",
            productContext = null,
            orderContext = ChatOrderContext(
                id = "ord-2",
                pickupCode = "015",
                status = "pending",
                totalIdr = 16000,
                paymentMethod = "qris",
                paymentStatus = "unpaid",
                itemsSummary = "1x Nasi Goreng",
            ),
        )
        assertEquals("ATHALA MAHOGRA", convo.displayTitle(viewerIsSeller = true))
        assertEquals("XI PPLG 3 · NIS 11855", convo.displaySubtitle(viewerIsSeller = true))
        assertEquals("Warung Enak · ATHALA MAHOGRA", convo.displayTitle(viewerIsSeller = false))
    }
}
