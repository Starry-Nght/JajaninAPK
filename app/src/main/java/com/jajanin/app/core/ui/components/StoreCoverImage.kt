package com.jajanin.app.core.ui.components

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import com.jajanin.app.JajaninView
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.drawBitmapCenterCrop
import com.jajanin.app.feature.seller.loadProductImage

/**
 * Reusable Store Cover / Banner Image component.
 *
 * Renders the seller's uploaded cover photo center-cropped with a subtle bottom scrim, or a clean
 * architectural geometric gradient surface consistent with Jajanin's Light & Dark themes.
 */
internal object StoreCoverImage {

    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val clipPath = Path()
    private val shaderMatrix = Matrix()
    private val scrimShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(
            Color.argb(68, 10, 15, 28),
            Color.argb(18, 10, 15, 28),
            Color.argb(110, 10, 15, 28),
        ),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val fallbackDarkShader = LinearGradient(
        0f, 0f, 1f, 1f,
        Color.rgb(20, 34, 64),
        Color.rgb(15, 22, 38),
        Shader.TileMode.CLAMP,
    )
    private val fallbackLightShader = LinearGradient(
        0f, 0f, 1f, 1f,
        Color.rgb(18, 68, 148),
        Color.rgb(0, 99, 214),
        Shader.TileMode.CLAMP,
    )

    fun draw(
        view: JajaninView,
        c: Canvas,
        bannerUrl: String?,
        rect: RectF,
        cornerRadius: Float = 0f,
    ) {
        val kit = view.kit
        val validUrl = bannerUrl?.trim()?.takeIf { it.startsWith("https://") }
        val bmp = validUrl?.let { ProductImageCache.images[it] }
        if (bmp != null) {
            drawBitmapCenterCrop(c, bmp, rect, cornerRadius)
            // Subtle bottom gradient scrim so overlaid avatar / back button remain readable
            shaderMatrix.setScale(1f, rect.height().coerceAtLeast(1f))
            shaderMatrix.postTranslate(0f, rect.top)
            scrimShader.setLocalMatrix(shaderMatrix)
            gradPaint.shader = scrimShader
            if (cornerRadius > 0f) {
                clipPath.reset()
                clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
                val save = c.save()
                c.clipPath(clipPath)
                c.drawRect(rect, gradPaint)
                c.restoreToCount(save)
            } else {
                c.drawRect(rect, gradPaint)
            }
            gradPaint.shader = null
            return
        }

        if (validUrl != null) {
            view.activity()?.loadProductImage(validUrl)
        }

        // Clean architectural gradient cover fallback (Light & Dark aware)
        val fallbackShader = if (kit.isDark) fallbackDarkShader else fallbackLightShader
        shaderMatrix.setScale(rect.width().coerceAtLeast(1f), rect.height().coerceAtLeast(1f))
        shaderMatrix.postTranslate(rect.left, rect.top)
        fallbackShader.setLocalMatrix(shaderMatrix)
        gradPaint.shader = fallbackShader
        val save = c.save()
        if (cornerRadius > 0f) {
            clipPath.reset()
            clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
            c.clipPath(clipPath)
        } else {
            c.clipRect(rect)
        }
        c.drawRect(rect, gradPaint)
        gradPaint.shader = null

        // Subtle architectural diagonal grid lines (lightweight, zero bitmap allocation)
        accentLinePaint.color = Color.argb(26, 255, 255, 255)
        var gx = rect.left - rect.height()
        while (gx < rect.right + rect.height()) {
            c.drawLine(gx, rect.bottom, gx + rect.height() * 0.75f, rect.top, accentLinePaint)
            gx += 28f
        }
        AppIcon.draw(
            c,
            "store",
            rect.right - 36f,
            rect.centerY(),
            36f,
            Color.argb(40, 255, 255, 255),
        )
        c.restoreToCount(save)
    }
}
