package com.jajanin.app.feature.onboarding

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import com.jajanin.app.JajaninView
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.MotionSpec
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.drawIcon
import kotlin.math.abs
import kotlin.math.roundToInt

private data class OnboardPage(
    val icon: String,
    val title: String,
    val line1: String,
    val line2: String,
)

private val ONBOARD_PAGES = listOf(
    OnboardPage(
        "box",
        "Jajan tanpa antre",
        "Pesan makanan & minuman kantin",
        "langsung dari HP, tinggal ambil.",
    ),
    OnboardPage(
        "store",
        "Bebas pilih menu & varian",
        "Pilih warung favoritmu, atur varian,",
        "lalu kumpulkan di satu keranjang.",
    ),
    OnboardPage(
        "clock",
        "Hari Ini atau Pre-Order",
        "Pesan untuk hari ini atau jadwal PO,",
        "bayar Tunai atau Midtrans otomatis.",
    ),
    OnboardPage(
        "checkCircle",
        "Pantau live & ambil",
        "Status pesanan tampil real-time,",
        "tunjukkan kode ambil ke penjual.",
    ),
)

/** Pure math helpers for onboarding carousel drag clamping and pill-dot morphing. */
internal object OnboardingCarouselMath {
    const val EDGE_OVERSCROLL = 0.35f
    const val DOT_IDLE_W = 8f
    const val DOT_ACTIVE_W = 26f

    fun dragPosition(page: Int, dragPx: Float, pageWidth: Float, pageCount: Int): Float {
        val maxPage = (pageCount - 1).coerceAtLeast(0).toFloat()
        if (pageWidth <= 0f) return page.toFloat().coerceIn(0f, maxPage)
        return (page - dragPx / pageWidth).coerceIn(-EDGE_OVERSCROLL, maxPage + EDGE_OVERSCROLL)
    }

    fun dotWeight(index: Int, visualPos: Float): Float =
        (1f - abs(index - visualPos)).coerceIn(0f, 1f)

    fun dotWidth(index: Int, visualPos: Float): Float =
        MotionSpec.lerp(DOT_IDLE_W, DOT_ACTIVE_W, dotWeight(index, visualPos))
}

private fun blendArgb(from: Int, to: Int, t: Float): Int {
    val c = t.coerceIn(0f, 1f)
    val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * c).roundToInt()
    val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * c).roundToInt()
    val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * c).roundToInt()
    val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * c).roundToInt()
    return Color.argb(a, r, g, b)
}

/** Splash: logo + status saat session dipulihkan (tanpa login ulang bila valid). */
internal fun JajaninView.drawSplash(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val r = motion.scratchRect
    r.set(0f, h / 2f - 90f, w, h / 2f - 50f)
    kit.centerText(c, "JAJANIN", r, 30f, kit.blue, true)
    r.set(0f, h / 2f - 30f, w, h / 2f + 10f)
    kit.centerText(c, "Memuat...", r, 14f, kit.muted)
    r.set(w / 2f - 60f, h / 2f + 30f, w / 2f + 60f, h / 2f + 38f)
    kit.rounded(c, r, kit.border, 4f)
    val pulse = ((System.currentTimeMillis() / 500L) % 2L) == 0L
    if (pulse) r.set(w / 2f - 60f, h / 2f + 30f, w / 2f, h / 2f + 38f)
    else r.set(w / 2f, h / 2f + 30f, w / 2f + 60f, h / 2f + 38f)
    kit.rounded(c, r, kit.blue, 4f)
    if (currentScreen == Screen.SPLASH) postInvalidateDelayed(500)
}

/** Tutorial 4 langkah untuk pengguna pertama kali (carousel pegas + swipe interaktif + indikator morph). */
internal fun JajaninView.drawOnboard(c: Canvas, w: Float, h: Float) {
    c.drawColor(kit.bg)
    val nowMs = SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    val pageCount = ONBOARD_PAGES.size
    val clampedPage = onboardPage.coerceIn(0, pageCount - 1)
    val last = clampedPage >= pageCount - 1
    val compactH = h < 620f
    val r = motion.scratchRect

    val visualPos = if (isOnboardDragging()) {
        OnboardingCarouselMath.dragPosition(clampedPage, onboardDragOffsetPx(), w, pageCount)
    } else {
        if (abs(motion.onboardSpring.target - clampedPage.toFloat()) > 0.001f) {
            motion.onboardSpring.setTarget(clampedPage.toFloat(), nowMs, reduced)
        }
        val moving = motion.onboardSpring.step(nowMs, reduced)
        motion.requestFrameIf(moving)
        motion.onboardSpring.value
    }

    val reducedAlpha = if (reduced && motion.onboardReducedFadeAt != 0L) {
        val raw = ((nowMs - motion.onboardReducedFadeAt).coerceAtLeast(0L)) /
            MotionSpec.REDUCED_FADE_MS.toFloat()
        if (raw >= 1f) {
            motion.onboardReducedFadeAt = 0L
            1f
        } else {
            motion.requestFrameIf(true)
            MotionSpec.lerp(0.25f, 1f, MotionSpec.easeOutCubic(raw))
        }
    } else {
        1f
    }

    val skipTop = if (compactH) 14f else 24f
    r.set(w - 110f, skipTop, w - 16f, skipTop + 48f)
    kit.centerText(c, "Lewati", r, 13.5f, kit.muted, true)
    bounds["obSkip"] = RectF(r)
    val skipBottom = r.bottom

    val btnBottom = h - (if (compactH) 22f else 48f)
    val btnTop = btnBottom - 54f
    val dotsY = btnTop - (if (compactH) 24f else 30f)

    // Distribusi vertikal adaptif antara tombol Lewati dan indikator halaman agar tidak pernah bertumpuk.
    val circleSize = if (compactH) 108f else 136f
    val iconSize = if (compactH) 44f else 54f
    val titleSize = if (compactH) 21f else 24f
    val blockHeight = circleSize + (if (compactH) 108f else 132f)
    val availTop = skipBottom + 8f
    val availBottom = dotsY - 16f
    val blockTop = (availTop + (availBottom - availTop - blockHeight) * 0.45f)
        .coerceAtLeast(availTop)
    val titleTop = blockTop + circleSize + (if (compactH) 18f else 28f)
    val line1Top = titleTop + (if (compactH) 40f else 48f)

    // Stage carousel horizontal: render slide aktif & tetangganya saat geser/spring.
    val stageSave = c.save()
    c.clipRect(0f, availTop - 8f, w, dotsY - 12f)
    for (index in 0 until pageCount) {
        val dist = index - visualPos
        val absDist = abs(dist)
        if (absDist > 1.15f) continue

        val page = ONBOARD_PAGES[index]
        val pageOffsetX = dist * w
        val alpha = ((1f - absDist * 0.72f).coerceIn(0f, 1f)) * reducedAlpha
        if (alpha <= 0.01f) continue

        val pageSave = if (alpha < 0.995f) {
            c.saveLayerAlpha(0f, availTop - 8f, w, dotsY - 12f, (alpha * 255f).roundToInt().coerceIn(0, 255))
        } else {
            c.save()
        }

        // Hero icon circle dengan depth parallax & scale lembut saat transisi.
        val iconScale = MotionSpec.lerp(1f, 0.84f, absDist.coerceIn(0f, 1f))
        val iconCx = w * 0.5f + pageOffsetX + dist * 22f
        val iconCy = blockTop + circleSize * 0.5f
        val halfCircle = (circleSize * 0.5f) * iconScale
        r.set(iconCx - halfCircle, iconCy - halfCircle, iconCx + halfCircle, iconCy + halfCircle)
        kit.rounded(c, r, kit.tint, halfCircle)
        drawIcon(c, page.icon, iconCx, iconCy, iconSize * iconScale, kit.blue)

        // Judul & deskripsi bergeser penuh bersama slide.
        val left = 24f + pageOffsetX
        val right = w - 24f + pageOffsetX
        val titleFitted = kit.ellipsize(page.title, w - 48f, titleSize, true)
        r.set(left, titleTop, right, titleTop + 34f)
        kit.centerText(c, titleFitted, r, titleSize, kit.ink, true)
        r.set(left, line1Top, right, line1Top + 24f)
        kit.centerText(c, kit.ellipsize(page.line1, w - 48f, 14f, false), r, 14f, kit.muted)
        r.set(left, line1Top + 24f, right, line1Top + 48f)
        kit.centerText(c, kit.ellipsize(page.line2, w - 48f, 14f, false), r, 14f, kit.muted)

        c.restoreToCount(pageSave)
    }
    c.restoreToCount(stageSave)

    // Indikator halaman dengan morph lebar pil & warna halus mengikuti visualPos.
    val dotGap = 8f
    var totalDotsW = dotGap * (pageCount - 1)
    for (index in 0 until pageCount) {
        totalDotsW += OnboardingCarouselMath.dotWidth(index, visualPos)
    }
    var dx = w * 0.5f - totalDotsW * 0.5f
    for (index in 0 until pageCount) {
        val weight = OnboardingCarouselMath.dotWeight(index, visualPos)
        val dotW = OnboardingCarouselMath.dotWidth(index, visualPos)
        val dotColor = blendArgb(kit.border, kit.blue, weight)
        r.set(dx, dotsY - 4f, dx + dotW, dotsY + 4f)
        kit.rounded(c, r, dotColor, 4f)
        bounds["obDot:$index"] = RectF(dx - 4f, dotsY - 16f, dx + dotW + 4f, dotsY + 16f)
        dx += dotW + dotGap
    }

    // Navigasi bawah: Kembali (kecuali halaman 1) + Lanjut/Mulai (tetap diam saat slide bergeser).
    if (!last) {
        if (clampedPage > 0) {
            val backRect = motion.scratchRect2
            backRect.set(20f, btnTop, 170f, btnBottom)
            val backScale = motion.currentPressScale("obBack", nowMs, reduced)
            val bs = c.save()
            if (backScale != 1f) c.scale(backScale, backScale, backRect.centerX(), backRect.centerY())
            kit.rounded(c, backRect, kit.card, 14f, kit.border)
            val labelW = kit.measure("Kembali", 15f, true)
            val totalW = 16f + 6f + labelW
            val startX = backRect.centerX() - totalW * 0.5f
            AppIcon.draw(c, "chevronLeft", startX + 8f, backRect.centerY(), 16f, kit.ink)
            kit.text(c, "Kembali", startX + 22f, backRect.centerY() + 5.2f, 15f, kit.ink, true)
            c.restoreToCount(bs)
            bounds["obBack"] = RectF(backRect)
        }
        r.set(if (clampedPage > 0) 182f else 20f, btnTop, w - 20f, btnBottom)
        val nextScale = motion.currentPressScale("obNext", nowMs, reduced)
        val ns = c.save()
        if (nextScale != 1f) c.scale(nextScale, nextScale, r.centerX(), r.centerY())
        kit.button(c, "Lanjut", r)
        c.restoreToCount(ns)
        bounds["obNext"] = RectF(r)
    } else {
        r.set(20f, btnTop, w - 20f, btnBottom)
        val startScale = motion.currentPressScale("obStart", nowMs, reduced)
        val ss = c.save()
        if (startScale != 1f) c.scale(startScale, startScale, r.centerX(), r.centerY())
        kit.button(c, "Mulai Sekarang", r)
        c.restoreToCount(ss)
        bounds["obStart"] = RectF(r)
    }
    contentHeight = 0f
}
