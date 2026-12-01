package com.jajanin.app.core.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreVerifiedBadgeTest {

    @Test
    fun isDevIdentity_rejectsSpoofedStoreOrUserNames() {
        assertFalse(StoreVerifiedBadge.isDevIdentity(name = "Warung Dev"))
        assertFalse(StoreVerifiedBadge.isDevIdentity(name = "Kantin 11855 Official"))
        assertFalse(StoreVerifiedBadge.isDevIdentity(name = "ATHALA MAHOGRA"))
        assertFalse(StoreVerifiedBadge.isDevIdentity(name = "Warung Dev 11855", nis = "99999", ownerId = "00000000-0000-0000-0000-000000000000", stallId = "11111111-1111-1111-1111-111111111111"))
    }

    @Test
    fun isDevIdentity_recognizesAuthoritativeNisUserIdAndStallId() {
        assertTrue(StoreVerifiedBadge.isDevIdentity(nis = "11855"))
        assertTrue(StoreVerifiedBadge.isDevIdentity(nis = " 11855 "))
        assertTrue(StoreVerifiedBadge.isDevIdentity(ownerId = "ba81ff64-ea62-489f-9357-f7e61c4208c6"))
        assertTrue(StoreVerifiedBadge.isDevIdentity(stallId = "a634c2cf-e0ba-42c8-b40e-4b4680fd5ac7"))
        assertTrue(StoreVerifiedBadge.isDevIdentity(stallId = "A634C2CF-E0BA-42C8-B40E-4B4680FD5AC7"))
    }
}
