package com.jajanin.app.feature.buyer.notifications

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.ui.DrawKit
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.drawBottomNav
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.press
import com.jajanin.app.core.ui.putVisible
import com.jajanin.app.core.ui.withPressScale
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.core.util.statusLabelShort
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.DevAnnouncementRow
import com.jajanin.app.data.repository.DevWarningRow
import com.jajanin.app.feature.seller.notifications.drawSellerNotif
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

private const val HEADER_H = 58f
private const val FILTER_BAR_TOP = 60f
private const val FILTER_BAR_BOTTOM = 104f
private const val LIST_TOP_CLIP = 108f

private val NOTIF_FILTERS = listOf("Semua", "Pesanan", "Info", "Peringatan")

internal enum class NotifType { ORDER, WARNING, ANNOUNCEMENT }

internal enum class NotifTone { BLUE, SUCCESS, WARNING, DANGER, MUTED }

internal data class BuyerNotifItem(
    val stableId: String,
    val filterCategory: String,
    val type: NotifType,
    val tone: NotifTone,
    val icon: String,
    val title: String,
    val subtitle: String,
    val actionLabel: String,
    val hitKey: String,
    val rightPrimary: String,
    val rightSecondary: String,
    val isUnread: Boolean,
    val sortKey: String,
)

/** Pure builder, filter, unread counter, and WIB timestamp formatter for buyer notifications. */
internal object BuyerNotifHelper {
    private val WIB_TZ = TimeZone.getTimeZone("Asia/Jakarta")
    private val MONTH_NAMES_ID = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "Mei", "Jun",
        "Jul", "Agu", "Sep", "Okt", "Nov", "Des",
    )

    private val isoMillisUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private val isoSecUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    private val wibOutCal = java.util.Calendar.getInstance(WIB_TZ)

    fun formatTimestamp(iso: String, fallbackTime: String = ""): String {
        val clean = iso.trim()
        if (clean.length < 10) return fallbackTime.ifBlank { "-" }
        val millis = parseIsoMillis(clean)
        if (millis != null) {
            synchronized(wibOutCal) {
                wibOutCal.timeInMillis = millis
                val d = wibOutCal.get(java.util.Calendar.DAY_OF_MONTH)
                val m = MONTH_NAMES_ID[wibOutCal.get(java.util.Calendar.MONTH).coerceIn(0, 11)]
                val y = wibOutCal.get(java.util.Calendar.YEAR)
                val hh = wibOutCal.get(java.util.Calendar.HOUR_OF_DAY)
                val mm = wibOutCal.get(java.util.Calendar.MINUTE)
                return String.format(Locale.US, "%02d %s %d, %02d:%02d", d, m, y, hh, mm)
            }
        }
        val datePart = clean.take(10)
        val parts = datePart.split('-')
        val formattedDate = if (parts.size == 3) {
            val monthIdx = (parts[1].toIntOrNull() ?: 1) - 1
            val month = MONTH_NAMES_ID.getOrElse(monthIdx.coerceIn(0, 11)) { parts[1] }
            "${parts[2]} $month ${parts[0]}"
        } else {
            datePart
        }
        val timePart = clean.substringAfter('T', "").take(5).ifBlank { fallbackTime }
        return if (timePart.isNotBlank()) "$formattedDate, $timePart" else formattedDate
    }

    private fun parseIsoMillis(iso: String): Long? {
        val normalized = iso.replace("Z", "").substringBefore('+').let { base ->
            val tIdx = base.indexOf('T')
            if (tIdx > 0) {
                val minusAfterT = base.indexOf('-', tIdx)
                if (minusAfterT > 0) base.substring(0, minusAfterT) else base
            } else {
                base
            }
        }
        return synchronized(isoMillisUtc) {
            runCatching {
                if (normalized.contains('.')) {
                    val dot = normalized.indexOf('.')
                    val ms = normalized.substring(dot + 1).take(3).padEnd(3, '0')
                    isoMillisUtc.parse(normalized.substring(0, dot + 1) + ms)?.time
                } else {
                    isoSecUtc.parse(normalized)?.time
                }
            }.getOrNull()
        }
    }

    fun buildItems(
        orders: List<AdminOrder>,
        warnings: List<DevWarningRow>,
        announcements: List<DevAnnouncementRow>,
        includeOrders: Boolean = true,
    ): List<BuyerNotifItem> {
        val out = ArrayList<BuyerNotifItem>(orders.size + warnings.size + announcements.size)
        if (includeOrders) {
            orders.take(15).forEach { order ->
                val st = order.status.lowercase()
                val tone = when {
                    st == STATUS_CANCELLED -> NotifTone.DANGER
                    st == STATUS_READY -> NotifTone.SUCCESS
                    st == STATUS_COMPLETED -> NotifTone.MUTED
                    else -> NotifTone.BLUE
                }
                val icon = when {
                    st == STATUS_CANCELLED -> "close"
                    st == STATUS_READY || st == STATUS_COMPLETED -> "checkCircle"
                    else -> "receipt"
                }
                val store = order.sellerStoreName.ifBlank { "Warung Jajanin" }
                val items = order.itemsSummary.ifBlank { "Pesanan Kantin" }
                val ts = formatTimestamp(order.createdAt, order.timeLabel)
                val statusShort = statusLabelShort(order.status)
                val sub = when {
                    st == STATUS_CANCELLED && order.cancelReason.isNotBlank() ->
                        "$ts · ${order.cancelReason}"
                    else -> "$ts · $statusShort"
                }
                out += BuyerNotifItem(
                    stableId = "order:${order.id}",
                    filterCategory = "Pesanan",
                    type = NotifType.ORDER,
                    tone = tone,
                    icon = icon,
                    title = "$store · $items",
                    subtitle = sub,
                    actionLabel = "Lihat pesanan",
                    hitKey = "buyerOrder:${order.id}",
                    rightPrimary = formatRupiah(order.totalIdr),
                    rightSecondary = "#${order.pickupCode}",
                    isUnread = !isTerminalStatus(order.status) && st == STATUS_READY,
                    sortKey = order.createdAt.ifBlank { "0000" },
                )
            }
        }
        warnings.take(25).forEach { warn ->
            val sev = warn.severity.lowercase()
            val tone = when (sev) {
                "high", "critical", "urgent" -> NotifTone.DANGER
                "medium", "warn", "warning" -> NotifTone.WARNING
                else -> NotifTone.BLUE
            }
            val ts = formatTimestamp(warn.createdAt)
            val snippet = warn.message.trim().replace('\n', ' ')
            out += BuyerNotifItem(
                stableId = "warn:${warn.id}",
                filterCategory = "Peringatan",
                type = NotifType.WARNING,
                tone = tone,
                icon = "warning",
                title = warn.title.ifBlank { "Peringatan akun" },
                subtitle = if (snippet.isNotBlank()) "$ts · $snippet" else ts,
                actionLabel = "Buka detail",
                hitKey = "notifWarn:${warn.id}",
                rightPrimary = when (sev) {
                    "high", "critical", "urgent" -> "Penting"
                    "medium", "warn", "warning" -> "Perhatian"
                    else -> "Info"
                },
                rightSecondary = if (warn.isRead) "" else "Baru",
                isUnread = !warn.isRead,
                sortKey = warn.createdAt.ifBlank { "0000" },
            )
        }
        announcements.take(15).forEach { ann ->
            val ts = formatTimestamp(ann.createdAt)
            val snippet = ann.message.trim().replace('\n', ' ')
            out += BuyerNotifItem(
                stableId = "ann:${ann.id}",
                filterCategory = "Info",
                type = NotifType.ANNOUNCEMENT,
                tone = NotifTone.BLUE,
                icon = "bell",
                title = ann.title.ifBlank { "Informasi Jajanin" },
                subtitle = if (snippet.isNotBlank()) "$ts · $snippet" else ts,
                actionLabel = "Baca info",
                hitKey = "notifAnn:${ann.id}",
                rightPrimary = "Info",
                rightSecondary = "",
                isUnread = false,
                sortKey = ann.createdAt.ifBlank { "0000" },
            )
        }
        out.sortByDescending { it.sortKey }
        return out
    }

    fun filterItems(items: List<BuyerNotifItem>, filter: String): List<BuyerNotifItem> {
        if (filter == "Semua" || filter.isBlank()) return items
        return items.filter { it.filterCategory == filter }
    }

    fun unreadWarningsCount(warnings: List<DevWarningRow>): Int =
        warnings.count { !it.isRead }
}

private val tmpNotifRect = RectF()
private val tmpNotifRect2 = RectF()

/**
 * Halaman Notifikasi bergaya Activity History: header datar bersih,
 * bar filter chip horizontal scrollable, dan baris daftar lega tanpa card berat.
 */
internal fun JajaninView.drawNotif(c: Canvas, w: Float, h: Float) {
    if (myRole == "seller") {
        drawSellerNotif(c, w, h)
        return
    }
    c.drawColor(kit.bg)

    val nowMs = SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    val off = -scroll
    val bottomClip = if (myRole == "developer") h - 12f else h - 84f
    fun isVisible(top: Float, bottom: Float): Boolean = bottom >= LIST_TOP_CLIP && top <= bottomClip

    val includeOrders = myRole != "developer"
    val allItems = BuyerNotifHelper.buildItems(
        orders = myOrders,
        warnings = myWarnings,
        announcements = myAnnouncements,
        includeOrders = includeOrders,
    )
    val activeFilter = if (notifFilter in NOTIF_FILTERS) notifFilter else "Semua"
    val filtered = BuyerNotifHelper.filterItems(allItems, activeFilter)
    val unreadCount = BuyerNotifHelper.unreadWarningsCount(myWarnings)

    // Stagger entrance hanya saat pertama kali layar dibuka (bukan saat ganti filter).
    if (motion.buyerNotifStagger.lastSignature.isEmpty()) {
        motion.buyerNotifStagger.triggerIfChanged("enter", nowMs)
    }

    // 1. Daftar Notifikasi (tanpa kotak card berat, dipisah ruang napas & hairline divider)
    val listSave = c.save()
    c.clipRect(0f, LIST_TOP_CLIP, w, h)

    var y = LIST_TOP_CLIP + 6f + off
    motion.buyerNotifLayout.beginFrame()

    if (filtered.isEmpty()) {
        val emptyTop = LIST_TOP_CLIP + 76f
        tmpNotifRect.set(w * 0.5f - 28f, emptyTop, w * 0.5f + 28f, emptyTop + 56f)
        kit.rounded(c, tmpNotifRect, kit.tint, 28f)
        drawIcon(c, "bell", tmpNotifRect.centerX(), tmpNotifRect.centerY(), 24f, kit.blue)

        val emptyTitle = if (activeFilter == "Semua") {
            "Belum ada aktivitas"
        } else {
            "Belum ada notifikasi $activeFilter"
        }
        tmpNotifRect.set(28f, emptyTop + 70f, w - 28f, emptyTop + 94f)
        kit.centerText(c, emptyTitle, tmpNotifRect, 14.5f, kit.ink, true)

        val emptyHint = if (activeFilter == "Semua") {
            "Pembaruan pesanan dan informasi penting akan muncul di sini."
        } else {
            "Coba pilih filter Semua untuk melihat seluruh aktivitas."
        }
        kit.textWrapped(c, emptyHint, 42f, emptyTop + 110f, w - 84f, 12f, kit.muted, maxLines = 2)
        y = emptyTop + 160f - off
    } else {
        filtered.forEachIndexed { index, item ->
            val rightPrimaryW = if (item.rightPrimary.isNotBlank()) kit.measure(item.rightPrimary, 12.5f, true) else 0f
            val rightSecW = if (item.rightSecondary.isNotBlank()) kit.measure(item.rightSecondary, 10.5f, false) else 0f
            val rightColW = maxOf(rightPrimaryW, rightSecW).coerceAtMost(108f)
            val textLeft = 74f
            val textMaxW = (370f - (if (rightColW > 0f) rightColW + 14f else 0f) - textLeft).coerceAtLeast(145f)

            val titleLines = kit.wrap(item.title, textMaxW, 13.5f, maxLines = 2, bold = true)
                .ifEmpty { listOf(item.title) }
            val titleStep = 18f * kit.textScale
            val titleBlockH = titleLines.size * titleStep
            val rowH = 14f + titleBlockH + 20f + 24f + 14f

            val logicalTop = y - off
            val layoutSample = motion.buyerNotifLayout.sampleItem(
                id = item.stableId,
                targetLeft = 0f,
                targetTop = logicalTop,
                targetRight = w,
                targetBottom = logicalTop + rowH,
                nowMs = nowMs,
                reducedMotion = reduced,
            )
            val staggerSample = motion.buyerNotifStagger.sample(index, nowMs, reduced)
            motion.requestFrameIf(layoutSample.isAnimating || staggerSample.isAnimating)

            val visTop = y + layoutSample.dy + staggerSample.offsetY
            if (isVisible(visTop, visTop + rowH)) {
                val combinedAlpha = (layoutSample.alpha * staggerSample.alpha).coerceIn(0f, 1f)
                val rowSave = if (combinedAlpha < 0.995f) {
                    c.saveLayerAlpha(0f, LIST_TOP_CLIP, w, bottomClip, (combinedAlpha * 255f).roundToInt().coerceIn(0, 255))
                } else {
                    c.save()
                }
                if (layoutSample.dx != 0f || layoutSample.dy != 0f || staggerSample.offsetY != 0f) {
                    c.translate(layoutSample.dx, layoutSample.dy + staggerSample.offsetY)
                }

                tmpNotifRect.set(12f, y + 2f, w - 12f, y + rowH - 2f)
                withPressScale(c, item.hitKey, tmpNotifRect) {
                    press(c, item.hitKey, tmpNotifRect, 12f)

                    // 1. Kiri: Lingkaran badge 40dp + ikon relevan + unread dot
                    val badgeLeft = 20f
                    val badgeTop = y + 15f
                    val badgeSize = 40f
                    tmpNotifRect2.set(badgeLeft, badgeTop, badgeLeft + badgeSize, badgeTop + badgeSize)
                    kit.rounded(c, tmpNotifRect2, notifToneBg(kit, item.tone), badgeSize * 0.5f)
                    drawIcon(c, item.icon, tmpNotifRect2.centerX(), tmpNotifRect2.centerY(), 18f, notifToneFg(kit, item.tone))

                    if (item.isUnread) {
                        val dotCx = tmpNotifRect2.right - 4f
                        val dotCy = tmpNotifRect2.top + 4f
                        tmpNotifRect2.set(dotCx - 5.5f, dotCy - 5.5f, dotCx + 5.5f, dotCy + 5.5f)
                        kit.rounded(c, tmpNotifRect2, kit.bg, 5.5f)
                        tmpNotifRect2.set(dotCx - 3.8f, dotCy - 3.8f, dotCx + 3.8f, dotCy + 3.8f)
                        kit.rounded(c, tmpNotifRect2, if (item.type == NotifType.WARNING) kit.danger else kit.blue, 3.8f)
                    }

                    // 2. Kanan: Nilai kunci / status singkat sejajar baris 1
                    val titleBaseline0 = y + 29f
                    if (item.rightPrimary.isNotBlank()) {
                        val rightColor = when {
                            item.type == NotifType.ORDER -> kit.ink
                            else -> notifToneFg(kit, item.tone)
                        }
                        kit.textRight(c, item.rightPrimary, 370f, titleBaseline0, 114f, 12.5f, rightColor, true)
                    }
                    if (item.rightSecondary.isNotBlank()) {
                        val secColor = if (item.isUnread && item.type == NotifType.WARNING) kit.danger else kit.muted
                        kit.textRight(c, item.rightSecondary, 370f, titleBaseline0 + 16f, 108f, 10.5f, secColor, item.isUnread)
                    }

                    // 3. Tengah: Judul (max 2 baris) + Timestamp/info + Link aksi inline dengan ikon panah bulat
                    titleLines.forEachIndexed { lineIdx, line ->
                        kit.text(c, line, textLeft, titleBaseline0 + lineIdx * titleStep, 13.5f, kit.ink, true)
                    }
                    val subBaseline = titleBaseline0 + titleBlockH + 4f
                    kit.textEllipsized(c, item.subtitle, textLeft, subBaseline, 370f - textLeft, 11.5f, kit.muted, false)

                    val actionBaseline = subBaseline + 22f
                    kit.text(c, item.actionLabel, textLeft, actionBaseline, 12f, kit.blue, true)
                    val actionW = kit.measure(item.actionLabel, 12f, true)
                    val arrowCx = textLeft + actionW + 13f
                    val arrowCy = actionBaseline - 4f
                    tmpNotifRect2.set(arrowCx - 7.5f, arrowCy - 7.5f, arrowCx + 7.5f, arrowCy + 7.5f)
                    kit.rounded(c, tmpNotifRect2, kit.tint, 7.5f)
                    drawIcon(c, "arrowRight", arrowCx, arrowCy, 9.5f, kit.blue)

                    if (index < filtered.lastIndex) {
                        kit.line(c, textLeft, y + rowH, 370f, y + rowH, kit.divider)
                    }
                }
                c.restoreToCount(rowSave)

                bounds.putVisible(
                    item.hitKey,
                    RectF(0f, y, w, y + rowH),
                    topLimit = LIST_TOP_CLIP,
                    bottomLimit = bottomClip,
                )
            }
            y += rowH
        }

        val exitAlpha = motion.buyerNotifLayout.exitingSlots(nowMs, motion.scratchExiting)
        if (exitAlpha > 0.01f) {
            motion.drawExitingGhosts(c, kit, off, 8f, exitAlpha, fillColor = kit.tint, borderColor = null)
            motion.requestFrameIf(true)
        }
        motion.requestFrameIf(motion.buyerNotifLayout.endFrame(nowMs, reduced))
    }

    c.restoreToCount(listSave)
    contentHeight = (y - off) + 28f

    // 2. Pinned Clean Header + Horizontal Scrollable Filter Chips
    drawCleanNotifHeaderAndChips(c, w, activeFilter, unreadCount)

    if (myRole != "developer") drawBottomNav(c, w, h, "")
}

private fun JajaninView.drawCleanNotifHeaderAndChips(
    c: Canvas,
    w: Float,
    activeFilter: String,
    unreadCount: Int,
) {
    c.save()
    c.translate(-slideX, 0f)

    // Solid clean backdrop covering scrolled content under header & filter strip
    kit.rect(c, -100f, 0f, w + 100f, LIST_TOP_CLIP, kit.bg)

    // Back arrow (44x44 touch target)
    AppIcon.draw(c, "chevronLeft", 28f, 30f, 20f, kit.ink)
    bounds["headerBack"] = RectF(4f, 6f, 56f, 54f)

    // Title
    kit.text(c, "Notifikasi", 54f, 36.5f, 19f, kit.ink, true)

    // Secondary action: "Tandai dibaca" when unread warnings exist
    if (unreadCount > 0) {
        val markLabel = "Tandai dibaca"
        val labelW = kit.measure(markLabel, 12f, true)
        val markLeft = (w - 20f - labelW - 14f).coerceAtLeast(180f)
        tmpNotifRect.set(markLeft, 13f, w - 16f, 47f)
        press(c, "notifMarkAllRead", tmpNotifRect, 10f)
        kit.textRight(c, markLabel, w - 20f, 34f, 140f, 12f, kit.blue, true)
        bounds["notifMarkAllRead"] = RectF(markLeft - 4f, 8f, w - 8f, 52f)
    }

    // Horizontal Filter Chips (pill shaped, scrollable if overflowing)
    val chipStartX = 20f
    val chipGap = 8f
    var totalChipsW = 0f
    NOTIF_FILTERS.forEachIndexed { idx, label ->
        val cw = kit.measure(label, 12.5f, activeFilter == label) + 28f
        totalChipsW += cw + (if (idx < NOTIF_FILTERS.lastIndex) chipGap else 0f)
    }
    val maxOverflow = (totalChipsW - (w - chipStartX * 2f)).coerceAtLeast(0f)
    notifChipMaxScroll = maxOverflow
    if (notifChipScroll > maxOverflow) notifChipScroll = maxOverflow

    val chipSave = c.save()
    c.clipRect(0f, FILTER_BAR_TOP, w, FILTER_BAR_BOTTOM)
    var cx = chipStartX - notifChipScroll
    val chipTop = FILTER_BAR_TOP + 6f
    val chipBottom = chipTop + 32f
    NOTIF_FILTERS.forEach { label ->
        val active = activeFilter == label
        val cw = kit.measure(label, 12.5f, active) + 28f
        tmpNotifRect.set(cx, chipTop, cx + cw, chipBottom)
        if (tmpNotifRect.right >= 0f && tmpNotifRect.left <= w) {
            val fill = when {
                active && kit.isDark -> kit.solidBlue
                active -> kit.ink
                kit.isDark -> kit.card
                else -> kit.tint
            }
            val border = if (!active && kit.isDark) kit.border else null
            val fg = when {
                active -> Color.WHITE
                else -> kit.ink
            }
            kit.rounded(c, tmpNotifRect, fill, 16f, border)
            kit.centerText(c, label, tmpNotifRect, 12.5f, fg, active)
            val hitLeft = tmpNotifRect.left.coerceAtLeast(0f)
            val hitRight = tmpNotifRect.right.coerceAtMost(w)
            if (hitRight > hitLeft) {
                bounds["notifFilter:$label"] = RectF(hitLeft, chipTop - 6f, hitRight, chipBottom + 6f)
            }
        }
        cx += cw + chipGap
    }
    c.restoreToCount(chipSave)

    kit.line(c, 0f, LIST_TOP_CLIP - 1f, w, LIST_TOP_CLIP - 1f, kit.divider)
    c.restore()
}

private fun notifToneBg(kit: DrawKit, tone: NotifTone): Int = when (tone) {
    NotifTone.BLUE -> kit.tint
    NotifTone.SUCCESS -> kit.successSoft
    NotifTone.WARNING -> kit.warnBox
    NotifTone.DANGER -> kit.dangerBorder
    NotifTone.MUTED -> if (kit.isDark) kit.card else Color.rgb(236, 239, 246)
}

private fun notifToneFg(kit: DrawKit, tone: NotifTone): Int = when (tone) {
    NotifTone.BLUE -> kit.blue
    NotifTone.SUCCESS -> kit.success
    NotifTone.WARNING -> if (kit.isDark) Color.rgb(245, 178, 56) else Color.rgb(183, 116, 0)
    NotifTone.DANGER -> kit.danger
    NotifTone.MUTED -> kit.muted
}

