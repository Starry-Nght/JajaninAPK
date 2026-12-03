package com.jajanin.app.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatUtilsTest {

    @Test
    fun formatRupiah_formatsZeroAndPositiveAmounts() {
        assertEquals("Rp 0", formatRupiah(0))
        assertEquals("Rp 5", formatRupiah(5))
        assertEquals("Rp 1.000", formatRupiah(1000))
        assertEquals("Rp 1.500", formatRupiah(1500))
        assertEquals("Rp 1.000.000", formatRupiah(1_000_000))
        assertEquals("Rp 2.147.483.647", formatRupiah(Int.MAX_VALUE))
    }

    @Test
    fun formatRupiah_formatsNegativeAndExtremeAmountsCleanly() {
        assertEquals("-Rp 100", formatRupiah(-100))
        assertEquals("-Rp 500", formatRupiah(-500))
        assertEquals("-Rp 1.000", formatRupiah(-1000))
        assertEquals("-Rp 15.000", formatRupiah(-15000))
        assertEquals("-Rp 1.000.000", formatRupiah(-1_000_000))
        assertEquals("-Rp 2.147.483.648", formatRupiah(Int.MIN_VALUE))
    }

    @Test
    fun formatRupiahLong_preventsOverflowAboveIntMax() {
        assertEquals("Rp 0", formatRupiahLong(0L))
        assertEquals("Rp 3.000.000.000", formatRupiahLong(3_000_000_000L))
        assertEquals("-Rp 5.000.000.000", formatRupiahLong(-5_000_000_000L))
        assertEquals("Rp 9.223.372.036.854.775.807", formatRupiahLong(Long.MAX_VALUE))
    }

    @Test
    fun statusLabelShort_mapsAllKnownCaseInsensitiveAndUnknown() {
        assertEquals("Menunggu", statusLabelShort("pending"))
        assertEquals("Menunggu", statusLabelShort("PENDING"))
        assertEquals("Dikonfirmasi", statusLabelShort("confirmed"))
        assertEquals("Dikonfirmasi", statusLabelShort("Confirmed"))
        assertEquals("Disiapkan", statusLabelShort("preparing"))
        assertEquals("Disiapkan", statusLabelShort("processing"))
        assertEquals("Disiapkan", statusLabelShort("PROCESSING"))
        assertEquals("Siap diambil", statusLabelShort("ready"))
        assertEquals("Selesai", statusLabelShort("completed"))
        assertEquals("Dibatalkan", statusLabelShort("cancelled"))
        assertEquals("custom_state", statusLabelShort("custom_state"))
        assertEquals("", statusLabelShort(""))
    }

    @Test
    fun statusSortOrder_preservesKanbanOrderingAndUnknownFallback() {
        assertEquals(0, statusSortOrder("pending"))
        assertEquals(0, statusSortOrder("PENDING"))
        assertEquals(1, statusSortOrder("confirmed"))
        assertEquals(2, statusSortOrder("preparing"))
        assertEquals(2, statusSortOrder("processing"))
        assertEquals(3, statusSortOrder("ready"))
        assertEquals(4, statusSortOrder("completed"))
        assertEquals(5, statusSortOrder("cancelled"))
        assertEquals(6, statusSortOrder("unknown"))
        assertEquals(6, statusSortOrder(""))
    }
}
