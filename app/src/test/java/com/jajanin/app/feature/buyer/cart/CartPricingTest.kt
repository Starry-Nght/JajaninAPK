package com.jajanin.app.feature.buyer.cart

import org.junit.Assert.assertEquals
import org.junit.Test

/** Unit tests for checkout subtotal and total calculation shown in summary. */
class CartPricingTest {

    @Test
    fun checkoutTotal_addsServiceFeeOnce() {
        assertEquals(11_000, checkoutTotal(10_000))
        assertEquals(1_000, checkoutTotal(0))
    }

    @Test
    fun checkoutSubtotal_multipliesPriceByQtyPerLine() {
        assertEquals(25_000, checkoutSubtotal(listOf(10_000 to 2, 5_000 to 1)))
        assertEquals(0, checkoutSubtotal(emptyList()))
    }
}
