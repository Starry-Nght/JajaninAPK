package com.jajanin.app.feature.seller.dashboard

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.OrderRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Perhitungan `OMZET HARI INI` pada dashboard penjual.
 *
 * Pembayaran non-tunai (Midtrans) yang sudah berstatus `paid` dan belum dibatalkan
 * langsung masuk ke omzet hari transaksi WIB-nya (termasuk pre-order) tanpa perlu
 * menunggu pesanan diselesaikan. Pembayaran tunai masuk omzet saat sudah selesai & lunas.
 */
internal object SellerRevenueCalculator {

    private val wibTz: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")
    private val utcTz: TimeZone = TimeZone.getTimeZone("UTC")
    private val offsetPattern = Regex("([+-])(\\d{2}):?(\\d{2})")

    fun computeTodayRevenueIdr(
        orders: List<AdminOrder>,
        todayWib: String = OrderRepository.todayWibDateString(),
    ): Long = orders.filter { countsTowardsTodayRevenue(it, todayWib) }
        .sumOf { it.totalIdr.toLong() }

    fun countsTowardsTodayRevenue(
        order: AdminOrder,
        todayWib: String = OrderRepository.todayWibDateString(),
    ): Boolean {
        if (order.status.equals(STATUS_CANCELLED, ignoreCase = true)) return false
        if (!order.paymentStatus.equals("paid", ignoreCase = true)) return false

        val isCash = order.paymentMethod.equals("cash", ignoreCase = true)
        if (isCash) {
            return order.status.equals(STATUS_COMPLETED, ignoreCase = true) &&
                (order.pickupDate.isBlank() || order.pickupDate == todayWib)
        }

        val createdDateWib = wibDateFromIsoTimestamp(order.createdAt)
        if (createdDateWib != null) {
            return createdDateWib == todayWib
        }
        return order.pickupDate.isBlank() || order.pickupDate == todayWib
    }

    internal fun wibDateFromIsoTimestamp(rawIso: String): String? {
        val trimmed = rawIso.trim()
        if (trimmed.length < 19) return null
        val prefix = trimmed.take(19)
        val utcFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            isLenient = false
            timeZone = utcTz
        }
        val parsedUtc = runCatching { utcFmt.parse(prefix) }.getOrNull() ?: return null
        val tzSuffix = trimmed.drop(19).dropWhile { it == '.' || it.isDigit() }
        val offsetMillis = parseOffsetMillis(tzSuffix)
        val adjusted = Date(parsedUtc.time - offsetMillis)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = wibTz
        }.format(adjusted)
    }

    private fun parseOffsetMillis(suffix: String): Long {
        if (suffix.isBlank() || suffix.equals("Z", ignoreCase = true)) return 0L
        val match = offsetPattern.matchEntire(suffix.trim()) ?: return 0L
        val sign = if (match.groupValues[1] == "-") -1L else 1L
        val hours = match.groupValues[2].toLongOrNull() ?: 0L
        val mins = match.groupValues[3].toLongOrNull() ?: 0L
        return sign * ((hours * 60L + mins) * 60_000L)
    }
}
