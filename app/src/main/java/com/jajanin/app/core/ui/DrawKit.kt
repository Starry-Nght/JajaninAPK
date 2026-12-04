package com.jajanin.app.core.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/**
 * Token desain terpusat Jajanin (satuan kanvas virtual lebar 390f).
 * Dipakai bersama oleh layar Pembeli, Penjual, Developer, header, badge,
 * overlay native, dan dialog agar jarak, sudut, dan ukuran teks seragam.
 */
internal object UiTokens {
    // Layout & jarak (390f virtual canvas)
    const val SCREEN_MARGIN = 20f
    const val CONTENT_RIGHT = 370f
    const val CONTENT_WIDTH = 350f
    const val CARD_GAP = 12f
    const val SECTION_GAP = 24f
    const val CARD_PAD = 16f
    const val HEADER_H = 64f

    // Radius sudut
    const val RADIUS_CARD = 18f
    const val RADIUS_BUTTON = 14f
    const val RADIUS_INPUT = 14f
    const val RADIUS_MEDIA = 14f
    const val RADIUS_CHIP = 999f

    // Skala tipografi (minimal 11f, tidak boleh lebih kecil)
    const val TEXT_TITLE = 22f
    const val TEXT_SECTION = 16f
    const val TEXT_CARD_TITLE = 15f
    const val TEXT_BODY = 13.5f
    const val TEXT_CAPTION = 12f
    const val TEXT_BADGE = 11f

    // Kontrol & aksesibilitas
    const val BUTTON_H = 48f
    const val CHIP_H = 36f
    const val BADGE_H = 26f
    const val TOUCH_MIN = 48f
}

internal class DrawKit(private val res: Resources, private val canvasScale: () -> Float) {

    var isDark = false; private set

    /**
     * Pengali ukuran teks untuk kanvas. Buyer/developer tetap 1f; layar penjual
     * memakai nilai terbatas dari fontScale sistem agar aksesibilitas teks
     * dihormati tanpa merusak geometri kartu.
     */
    var textScale = 1f

    // Palet tema: Surface di semua screen WAJIB memakai kit.card / kit.bg /
    // kit.warnBox (jangan Color.WHITE langsung) agar dark mode bekerja di
    // semua role. Teks di atas tombol berwarna tetap Color.WHITE.
    var ink = Color.rgb(27, 35, 53); private set
    var blue = Color.rgb(0, 99, 214); private set
    var muted = Color.rgb(98, 107, 126); private set
    var bg = Color.rgb(247, 248, 252); private set
    var card = Color.WHITE; private set
    var surfaceSoft = Color.rgb(240, 243, 250); private set
    var divider = Color.rgb(232, 234, 240); private set
    var tint = Color.rgb(232, 242, 255); private set
    var border = Color.rgb(224, 228, 236); private set
    var star = Color.rgb(225, 151, 0); private set
    var warning = Color.rgb(194, 102, 0); private set
    var danger = Color.rgb(206, 60, 60); private set
    var dangerSoft = Color.rgb(253, 236, 236); private set
    var dangerBorder = Color.rgb(240, 214, 214); private set
    var success = Color.rgb(31, 158, 95); private set
    var successSoft = Color.rgb(230, 248, 239); private set
    var warnSoft = Color.rgb(211, 228, 251); private set
    var warnBox = Color.rgb(255, 244, 224); private set
    var pressOverlay = Color.argb(32, 15, 25, 45); private set
    // --- Kaca melayang (identitas navy Jajanin): dipakai nav bawah.
    var glass = Color.argb(231, 22, 30, 52); private set
    var glassBorder = Color.argb(46, 255, 255, 255); private set
    var glassShadow = Color.argb(42, 5, 10, 25); private set
    var bgTrans = Color.argb(242, 247, 248, 252); private set

    /** Terapkan palet terang/gelap. Berlaku untuk buyer, seller, dan developer. */
    fun applyTheme(dark: Boolean) {
        isDark = dark
        if (!dark) {
            ink = Color.rgb(27, 35, 53)
            blue = Color.rgb(0, 99, 214)
            muted = Color.rgb(98, 107, 126)
            bg = Color.rgb(247, 248, 252)
            card = Color.WHITE
            surfaceSoft = Color.rgb(240, 243, 250)
            divider = Color.rgb(232, 234, 240)
            tint = Color.rgb(232, 242, 255)
            border = Color.rgb(224, 228, 236)
            star = Color.rgb(225, 151, 0)
            warning = Color.rgb(194, 102, 0)
            danger = Color.rgb(206, 60, 60)
            dangerSoft = Color.rgb(253, 236, 236)
            dangerBorder = Color.rgb(240, 214, 214)
            success = Color.rgb(31, 158, 95)
            successSoft = Color.rgb(230, 248, 239)
            warnSoft = Color.rgb(211, 228, 251)
            warnBox = Color.rgb(255, 244, 224)
            pressOverlay = Color.argb(32, 15, 25, 45)
            glass = Color.argb(231, 22, 30, 52)
            glassBorder = Color.argb(46, 255, 255, 255)
            glassShadow = Color.argb(42, 5, 10, 25)
            bgTrans = Color.argb(242, 247, 248, 252)
        } else {
            ink = Color.rgb(235, 238, 245)
            blue = Color.rgb(80, 150, 255)
            muted = Color.rgb(156, 165, 184)
            bg = Color.rgb(13, 17, 26)
            card = Color.rgb(26, 32, 48)
            surfaceSoft = Color.rgb(20, 26, 40)
            divider = Color.rgb(48, 56, 76)
            tint = Color.rgb(30, 50, 90)
            border = Color.rgb(48, 56, 76)
            star = Color.rgb(225, 151, 0)
            warning = Color.rgb(245, 158, 11)
            danger = Color.rgb(235, 110, 110)
            dangerSoft = Color.rgb(72, 34, 40)
            dangerBorder = Color.rgb(90, 50, 50)
            success = Color.rgb(60, 190, 120)
            successSoft = Color.rgb(24, 60, 45)
            warnSoft = Color.rgb(40, 60, 100)
            warnBox = Color.rgb(64, 45, 18)
            pressOverlay = Color.argb(48, 255, 255, 255)
            glass = Color.argb(228, 24, 33, 58)
            glassBorder = Color.argb(52, 255, 255, 255)
            glassShadow = Color.argb(60, 0, 0, 0)
            bgTrans = Color.argb(240, 13, 17, 26)
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    /*
     * Hasil ukuran teks hanya bergantung pada argumennya, sehingga aman disimpan.
     * Sebelum ada cache ini, measure() mengubah state paint lalu mengukur ulang
     * label yang sama (chips kategori, "Lihat semua", ringkasan) setiap frame.
     */
    private val measureCache = HashMap<String, Float>()
    private val ellipsizeCache = HashMap<String, String>()
    private val wrapCache = HashMap<String, List<String>>()

    fun clearTextCaches() {
        measureCache.clear()
        ellipsizeCache.clear()
        wrapCache.clear()
    }

    // Dipakai ulang tiap frame; Path baru per gambar per frame menimbulkan churn GC.
    private val clipPath = Path()

    /*
     * Decoded once per resource and reused. Decoding inside onDraw (the previous
     * behaviour) allocated ~44 MB of bitmap per Home frame and recycled it
     * immediately, which is what made scrolling stutter.
     */
    private val bitmaps = HashMap<Int, Bitmap>()

    fun rounded(
        c: Canvas,
        r: RectF,
        color: Int,
        radius: Float = UiTokens.RADIUS_CARD,
        stroke: Int? = null,
        strokeWidth: Float = 1f,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawRoundRect(r, radius, radius, paint)
        if (stroke != null) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokeWidth
            paint.color = stroke
            c.drawRoundRect(r, radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
    }

    /**
     * Kartu permukaan: bayangan halus dua lapis + isi + hairline.
     * Dipakai untuk kartu konten (produk, order, menu, profil) agar terasa
     * terangkat tanpa terlihat berat. Pil/chip/tombol tetap memakai rounded
     * polos supaya tidak semua elemen berbayang.
     */
    fun card(
        c: Canvas,
        r: RectF,
        radius: Float = UiTokens.RADIUS_CARD,
        stroke: Int? = border,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(if (isDark) 36 else 14, 5, 10, 25)
        c.drawRoundRect(RectF(r.left, r.top + 2f, r.right, r.bottom + 3f), radius, radius, paint)
        paint.color = Color.argb(if (isDark) 22 else 8, 5, 10, 25)
        c.drawRoundRect(RectF(r.left, r.top + 5f, r.right, r.bottom + 7f), radius, radius, paint)
        rounded(c, r, card, radius, stroke)
    }

    /**
     * Pil kaca frosted untuk kontrol kecil (Tas, lonceng, chip kategori).
     *
     * [onDark] dipakai saat pil berada di atas permukaan navy gelap (header
     * kaca) sehingga isi/rim tetap terang di kedua tema. [accent] mengubah
     * pil menjadi kaca berwarna brand (mis. Tas berisi atau chip aktif).
     */
    fun glassPill(
        c: Canvas,
        r: RectF,
        radius: Float = 18f,
        onDark: Boolean = false,
        accent: Int? = null,
    ) {
        paint.style = Paint.Style.FILL
        paint.color = if (onDark) Color.argb(64, 0, 0, 0) else
            Color.argb(if (isDark) 80 else 24, 5, 10, 25)
        c.drawRoundRect(RectF(r.left, r.top + 1.5f, r.right, r.bottom + 3f), radius, radius, paint)

        paint.color = when {
            accent != null -> withAlpha(accent, if (isDark) 205 else 220)
            onDark -> Color.argb(38, 255, 255, 255)
            isDark -> Color.argb(32, 255, 255, 255)
            else -> Color.argb(184, 236, 243, 254)
        }
        c.drawRoundRect(r, radius, radius, paint)

        paint.shader = LinearGradient(
            r.left,
            r.top,
            r.left,
            r.bottom,
            Color.argb(if (accent != null || onDark || isDark) 46 else 120, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(r, radius, radius, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = when {
            accent != null -> Color.argb(130, 255, 255, 255)
            onDark -> Color.argb(78, 255, 255, 255)
            isDark -> Color.argb(58, 255, 255, 255)
            else -> Color.argb(150, 118, 158, 220)
        }
        c.drawRoundRect(r, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun rect(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawRect(left, top, right, bottom, paint)
    }

    fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int = ink, bold: Boolean = false) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.textSize = size * textScale
        paint.typeface = if (bold) medium else regular
        c.drawText(value, x, y, paint)
    }

    fun centerText(c: Canvas, value: String, r: RectF, size: Float, color: Int = ink, bold: Boolean = false) {
        val w = measure(value, size, bold)
        text(c, value, r.centerX() - w / 2f, r.centerY() + size * textScale * .34f, size, color, bold)
    }

    fun measure(value: String, size: Float, bold: Boolean = false): Float {
        val scaled = size * textScale
        return measureCache.getOrPut("$scaled|$bold|$value") {
            paint.textSize = scaled
            paint.typeface = if (bold) medium else regular
            paint.measureText(value)
        }
    }

    /**
     * Potong teks dengan elipsis berdasarkan lebar piksel sebenarnya.
     * Semua layar penjual memakai ini alih-alih `take(n)`: `take(n)` memotong
     * karakter, bukan lebar, sehingga nama panjang tetap meluber di layar sempit.
     */
    fun ellipsize(value: String, maxWidth: Float, size: Float, bold: Boolean = false): String {
        if (value.isEmpty() || maxWidth <= 0f) return ""
        if (measure(value, size, bold) <= maxWidth) return value
        return ellipsizeCache.getOrPut("$textScale|$size|$bold|$maxWidth|$value") {
            val dots = "…"
            val dotsW = measure(dots, size, bold)
            if (dotsW > maxWidth) return@getOrPut ""
            var end = value.length
            while (end > 0 &&
                measure(value.substring(0, end).trimEnd(), size, bold) + dotsW > maxWidth
            ) {
                end--
            }
            value.substring(0, end).trimEnd() + dots
        }
    }

    fun textEllipsized(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        color: Int = ink,
        bold: Boolean = false,
    ) {
        text(c, ellipsize(value, maxWidth, size, bold), x, y, size, color, bold)
    }

    fun textRight(
        c: Canvas,
        value: String,
        right: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        color: Int = ink,
        bold: Boolean = false,
    ) {
        val shown = ellipsize(value, maxWidth, size, bold)
        text(c, shown, right - measure(shown, size, bold), y, size, color, bold)
    }

    fun textFitted(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        maxSize: Float,
        minSize: Float,
        color: Int = ink,
        bold: Boolean = false,
    ): Float {
        var size = maxSize
        while (size > minSize && measure(value, size, bold) > maxWidth) size -= 0.5f
        text(c, value, x, y, size, color, bold)
        return size
    }

    /** Bungkus teks per kata; dipakai deskripsi form agar tidak terpotong. */
    fun wrap(value: String, maxWidth: Float, size: Float, maxLines: Int, bold: Boolean = false): List<String> {
        if (value.isBlank() || maxWidth <= 0f || maxLines <= 0) return emptyList()
        return wrapCache.getOrPut("$textScale|$size|$bold|$maxWidth|$maxLines|$value") {
            val words = value.trim().split(Regex("\\s+"))
            val lines = ArrayList<String>(maxLines)
            var index = 0
            while (index < words.size && lines.size < maxLines) {
                var line = words[index++]
                while (index < words.size) {
                    val candidate = "$line ${words[index]}"
                    if (measure(candidate, size, bold) <= maxWidth) {
                        line = candidate
                        index++
                    } else {
                        break
                    }
                }
                if (measure(line, size, bold) > maxWidth) line = ellipsize(line, maxWidth, size, bold)
                lines.add(line)
            }
            if (index < words.size && lines.isNotEmpty()) {
                val last = lines.removeAt(lines.size - 1)
                lines.add(if (last.endsWith("…")) last else ellipsize("$last …", maxWidth, size, bold))
            }
            lines
        }
    }

    fun textWrapped(
        c: Canvas,
        value: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        color: Int = ink,
        bold: Boolean = false,
        maxLines: Int = 2,
        lineHeight: Float = size * 1.35f,
    ): Float {
        val lines = wrap(value, maxWidth, size, maxLines, bold)
        val step = lineHeight * textScale
        lines.forEachIndexed { i, line -> text(c, line, x, y + i * step, size, color, bold) }
        return lines.size * step
    }

    fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int = divider) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = color
        c.drawLine(x1, y1, x2, y2, paint)
        paint.style = Paint.Style.FILL
    }

    fun button(
        c: Canvas,
        label: String,
        r: RectF,
        color: Int = blue,
        radius: Float = UiTokens.RADIUS_BUTTON,
    ) {
        primaryButton(c, label, r, color, radius)
    }

    fun primaryButton(
        c: Canvas,
        label: String,
        r: RectF,
        color: Int = blue,
        radius: Float = UiTokens.RADIUS_BUTTON,
        textSize: Float = UiTokens.TEXT_CARD_TITLE,
    ) {
        rounded(c, r, color, radius)
        val shown = ellipsize(label, (r.width() - 24f).coerceAtLeast(24f), textSize, true)
        centerText(c, shown, r, textSize, Color.WHITE, true)
    }

    fun tintedButton(
        c: Canvas,
        label: String,
        r: RectF,
        bgColor: Int = tint,
        fgColor: Int = blue,
        stroke: Int? = null,
        radius: Float = UiTokens.RADIUS_BUTTON,
        textSize: Float = UiTokens.TEXT_BODY,
    ) {
        rounded(c, r, bgColor, radius, stroke)
        val shown = ellipsize(label, (r.width() - 20f).coerceAtLeast(24f), textSize, true)
        centerText(c, shown, r, textSize, fgColor, true)
    }

    fun textButton(
        c: Canvas,
        label: String,
        r: RectF,
        fgColor: Int = blue,
        textSize: Float = UiTokens.TEXT_BODY,
    ) {
        val shown = ellipsize(label, (r.width() - 12f).coerceAtLeast(24f), textSize, true)
        centerText(c, shown, r, textSize, fgColor, true)
    }

    fun inputBox(
        c: Canvas,
        r: RectF,
        focused: Boolean = false,
        radius: Float = UiTokens.RADIUS_INPUT,
    ) {
        rounded(
            c,
            r,
            card,
            radius,
            if (focused) blue else border,
            strokeWidth = if (focused) 1.5f else 1f,
        )
    }

    /** Pil penuh (fully rounded): dipakai badge status, tag jadwal, dan lencana ringkas. */
    fun pill(
        c: Canvas,
        label: String,
        r: RectF,
        bgColor: Int,
        fgColor: Int,
        stroke: Int? = null,
        textSize: Float = UiTokens.TEXT_BADGE,
        bold: Boolean = true,
    ) {
        val pillR = minOf(r.width(), r.height()) * 0.5f
        rounded(c, r, bgColor, pillR, stroke)
        val shown = ellipsize(label, (r.width() - 12f).coerceAtLeast(16f), textSize, bold)
        centerText(c, shown, r, textSize, fgColor, bold)
    }

    /** Chip filter bundar penuh (`selected` memakai isi tint + garis biru agar tak menyaingi CTA utama). */
    fun chip(
        c: Canvas,
        label: String,
        r: RectF,
        selected: Boolean,
        textSize: Float = UiTokens.TEXT_BODY,
    ) {
        val pillR = minOf(r.width(), r.height()) * 0.5f
        rounded(
            c,
            r,
            if (selected) tint else card,
            pillR,
            if (selected) blue else border,
            strokeWidth = if (selected) 1.4f else 1f,
        )
        centerText(c, label, r, textSize, if (selected) blue else muted, selected)
    }

    fun image(c: Canvas, resId: Int, r: RectF, radius: Float = 0f) {
        val bmp = bitmap(resId) ?: return
        val scaleFactor = canvasScale().takeIf { it.isFinite() && it > 0f } ?: 1f
        val round = radius * res.displayMetrics.density / scaleFactor
        val save = c.save()
        clipPath.reset()
        clipPath.addRoundRect(r, round, round, Path.Direction.CW)
        c.clipPath(clipPath)
        val scale = maxOf(r.width() / bmp.width, r.height() / bmp.height)
        val sw = r.width() / scale
        val sh = r.height() / scale
        val src = Rect(
            ((bmp.width - sw) / 2f).toInt(),
            ((bmp.height - sh) / 2f).toInt(),
            ((bmp.width + sw) / 2f).toInt(),
            ((bmp.height + sh) / 2f).toInt()
        )
        c.drawBitmap(bmp, src, r, paint)
        c.restoreToCount(save)
    }

    private fun bitmap(resId: Int): Bitmap? {
        bitmaps[resId]?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(res, resId, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        return BitmapFactory.decodeResource(res, resId, opts)?.also { bitmaps[resId] = it }
    }

    // drawable-nodpi images are up to 876x2983; capped so a full-screen hero stays
    // sharp while keeping the whole cache under ~8 MB for the three used images.
    private fun sampleSize(width: Int, height: Int): Int {
        var size = 1
        while (maxOf(width, height) / size > MAX_BITMAP_EDGE) size *= 2
        return size
    }

    private companion object {
        const val MAX_BITMAP_EDGE = 1600
    }
}

internal object ProductImageCache {
    val images = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()
    val inFlight: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
}
