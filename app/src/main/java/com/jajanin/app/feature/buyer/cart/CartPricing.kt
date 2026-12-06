package com.jajanin.app.feature.buyer.cart

import com.jajanin.app.core.constants.SERVICE_FEE

/** Checkout line pricing helpers extracted for unit verification. */
internal fun checkoutSubtotal(lineTotals: List<Pair<Int, Int>>): Int =
    lineTotals.sumOf { (unitPriceIdr, qty) -> unitPriceIdr * qty }

internal fun checkoutTotal(subtotal: Int): Int = subtotal + SERVICE_FEE
