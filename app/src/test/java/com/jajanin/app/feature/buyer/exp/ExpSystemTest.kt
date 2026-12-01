package com.jajanin.app.feature.buyer.exp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExpSystemTest {

    @Test
    fun expLevel_clampsNegativeAndMapsAllThresholdBoundaries() {
        assertEquals(1, expLevel(-500))
        assertEquals(1, expLevel(-1))
        assertEquals(1, expLevel(0))
        assertEquals(1, expLevel(99))
        assertEquals(2, expLevel(100))
        assertEquals(2, expLevel(249))
        assertEquals(3, expLevel(250))
        assertEquals(4, expLevel(500))
        assertEquals(5, expLevel(1000))
        assertEquals(6, expLevel(2000))
        assertEquals(7, expLevel(3500))
        assertEquals(8, expLevel(5500))
        assertEquals(9, expLevel(8000))
        assertEquals(9, expLevel(11999))
        assertEquals(10, expLevel(12000))
        assertEquals(10, expLevel(99999))
    }

    @Test
    fun expLevelStart_returnsStartForLevelsOneToTenAndClampsOutOfRange() {
        val expectedStarts = listOf(0, 100, 250, 500, 1000, 2000, 3500, 5500, 8000, 12000)
        for (level in 1..10) {
            assertEquals("Level $level start", expectedStarts[level - 1], expLevelStart(level))
        }
        assertEquals(0, expLevelStart(0))
        assertEquals(12000, expLevelStart(15))
    }

    @Test
    fun expNextAt_returnsNextThresholdForOneToNineAndNullAtMax() {
        val expectedNext = listOf(100, 250, 500, 1000, 2000, 3500, 5500, 8000, 12000)
        for (level in 1..9) {
            assertEquals("Level $level next", expectedNext[level - 1], expNextAt(level))
        }
        assertNull(expNextAt(10))
        assertNull(expNextAt(99))
        assertEquals(100, expNextAt(0))
    }
}
