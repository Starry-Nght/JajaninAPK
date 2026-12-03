package com.jajanin.app.core.util

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY

/** Label Indonesia yang konsisten untuk semua status pesanan baru maupun lama. */
internal fun statusLabelShort(status: String): String = when (status.lowercase()) {
    STATUS_PENDING -> "Menunggu"
    STATUS_CONFIRMED -> "Dikonfirmasi"
    STATUS_PROCESSING_LEGACY -> "Disiapkan"
    STATUS_PREPARING -> "Disiapkan"
    STATUS_READY -> "Siap diambil"
    STATUS_COMPLETED -> "Selesai"
    STATUS_CANCELLED -> "Dibatalkan"
    else -> status
}

/** Urutan tampilan kanban order: terbaru, masih aktif, lalu selesai. */
internal fun statusSortOrder(status: String): Int = when (status.lowercase()) {
    STATUS_PENDING -> 0
    STATUS_CONFIRMED -> 1
    STATUS_PREPARING, STATUS_PROCESSING_LEGACY -> 2
    STATUS_READY -> 3
    STATUS_COMPLETED -> 4
    STATUS_CANCELLED -> 5
    else -> 6
}

internal fun formatRupiah(amount: Int): String {
    val sign = if (amount < 0) "-" else ""
    val digits = kotlin.math.abs(amount.toLong()).toString()
    return "${sign}Rp " + digits.reversed().chunked(3).joinToString(".").reversed()
}

internal fun formatRupiahLong(amount: Long): String {
    val sign = if (amount < 0L) "-" else ""
    val digits = kotlin.math.abs(amount).toString()
    return "${sign}Rp " + digits.reversed().chunked(3).joinToString(".").reversed()
}
