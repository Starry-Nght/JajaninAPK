package com.jajanin.app.core.update

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jajanin.app.BuildConfig
import com.jajanin.app.MainActivity
import com.jajanin.app.core.ui.components.AppIcon
import kotlin.math.abs

/**
 * Panel pembaruan OTA yang meluncur halus dari tengah atas layar (top-centered sliding sheet),
 * mengikuti bahasa desain kartu/pil modern serta mendukung tema Terang & Gelap.
 *
 * - Untuk update opsional (`mandatory = false`), pengguna dapat menutup panel lewat tombol
 *   `×`, tombol `Nanti`, ketuk area luar, tombol Back, atau geser panel ke atas.
 * - Untuk update wajib (`mandatory = true`), tombol `Nanti`, `×`, dan geser-tutup dinonaktifkan.
 */
internal class TopOtaUpdateBanner(
    private val activity: MainActivity,
    private val host: FrameLayout,
) {
    private val d: Float get() = activity.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * d).toInt()
    private fun dpf(v: Float): Float = v * d

    private var darkMode: Boolean = activity.isDarkMode()
    private var topInsetPx: Int = 0
    private var isShown: Boolean = false
    private var currentRelease: OtaRelease? = null
    private var onLaterCallback: (() -> Unit)? = null
    private var onUpdateCallback: (() -> Unit)? = null

    private var touchStartY: Float = 0f
    private var draggingUp: Boolean = false

    private val overlayFrame: FrameLayout
    private val scrimView: View
    private val cardView: LinearLayout
    private val iconWell: FrameLayout
    private val iconView: ImageView
    private val titleView: TextView
    private val subtitleView: TextView
    private val closeBtn: FrameLayout
    private val closeIcon: TextView
    private val statusStrip: LinearLayout
    private val statusIcon: ImageView
    private val statusText: TextView
    private val notesScroll: ScrollView
    private val notesContainer: LinearLayout
    private val laterBtn: TextView
    private val updateBtn: LinearLayout
    private val updateBtnIcon: ImageView
    private val updateBtnText: TextView
    private val dragHandle: View

    init {
        scrimView = View(activity).apply {
            setBackgroundColor(Color.argb(115, 6, 10, 20))
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener {
                if (currentRelease?.mandatory != true) {
                    dismiss(triggerLater = true)
                }
            }
        }

        iconView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        iconWell = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                rightMargin = dp(12)
            }
            addView(iconView)
        }

        titleView = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleView = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(titleView)
            addView(subtitleView)
        }

        closeIcon = TextView(activity).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        closeBtn = FrameLayout(activity).apply {
            contentDescription = "Tutup"
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                gravity = Gravity.CENTER_VERTICAL
                leftMargin = dp(8)
            }
            addView(closeIcon)
            setOnClickListener {
                if (currentRelease?.mandatory != true) {
                    dismiss(triggerLater = true)
                }
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(iconWell)
            addView(titleCol)
            addView(closeBtn)
        }

        // Bilah status versi (gaya pil hijau lembut seperti referensi)
        statusIcon = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                rightMargin = dp(8)
                gravity = Gravity.CENTER_VERTICAL
            }
        }
        statusText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusStrip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            }
            addView(statusIcon)
            addView(statusText)
        }

        // Daftar poin changelog bernomor di dalam ScrollView ringkas
        notesContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        notesScroll = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxH = dp(152)
                val hMode = MeasureSpec.getMode(heightMeasureSpec)
                val hSize = MeasureSpec.getSize(heightMeasureSpec)
                val boundedSpec = if (hMode == MeasureSpec.UNSPECIFIED || hSize > maxH) {
                    MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
                } else {
                    heightMeasureSpec
                }
                super.onMeasure(widthMeasureSpec, boundedSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(14)
            }
            addView(notesContainer)
        }

        // Tombol aksi penuh (outlined "Nanti" + solid "Update Sekarang")
        laterBtn = TextView(activity).apply {
            text = "Nanti"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(46)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46),
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener {
                if (currentRelease?.mandatory != true) {
                    dismiss(triggerLater = true)
                }
            }
        }

        updateBtnIcon = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(17), dp(17)).apply {
                rightMargin = dp(8)
            }
        }
        updateBtnText = TextView(activity).apply {
            text = "Update Sekarang"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        updateBtn = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48),
            )
            addView(updateBtnIcon)
            addView(updateBtnText)
            setOnClickListener {
                val cb = onUpdateCallback
                dismiss(triggerLater = false)
                cb?.invoke()
            }
        }

        dragHandle = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(12)
            }
        }

        cardView = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(12))
            elevation = dpf(14f)
            isClickable = true
            addView(headerRow)
            addView(statusStrip)
            addView(notesScroll)
            addView(laterBtn)
            addView(updateBtn)
            addView(dragHandle)
        }

        overlayFrame = FrameLayout(activity).apply {
            visibility = View.GONE
            translationZ = dpf(72f)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            addView(scrimView)
            addView(cardView, buildCardLayoutParams())
        }

        host.addView(overlayFrame)
        setupSwipeUpDismiss()
        applyTheme(darkMode)
    }

    fun updateTopInset(topPx: Int) {
        val safeTop = topPx.coerceAtLeast(0)
        if (topInsetPx == safeTop) return
        topInsetPx = safeTop
        val lp = cardView.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.topMargin = safeTop + dp(10)
        cardView.layoutParams = lp
    }

    fun applyTheme(dark: Boolean) {
        darkMode = dark
        val bg = if (dark) Color.rgb(24, 31, 48) else Color.WHITE
        val border = if (dark) Color.argb(56, 255, 255, 255) else Color.rgb(224, 228, 236)
        val ink = if (dark) Color.rgb(235, 238, 245) else Color.rgb(27, 35, 53)
        val muted = if (dark) Color.rgb(156, 165, 184) else Color.rgb(98, 107, 126)
        val blue = if (dark) Color.rgb(80, 150, 255) else Color.rgb(0, 99, 214)
        val solidBlue = if (dark) Color.rgb(37, 99, 235) else Color.rgb(0, 99, 214)
        val softBlue = if (dark) Color.argb(46, 80, 150, 255) else Color.rgb(232, 242, 255)
        val closeBg = if (dark) Color.argb(38, 255, 255, 255) else Color.rgb(229, 231, 235)
        val okGreen = if (dark) Color.rgb(60, 190, 120) else Color.rgb(21, 128, 61)
        val okBg = if (dark) Color.rgb(20, 48, 38) else Color.rgb(236, 253, 245)
        val okBorder = if (dark) Color.rgb(42, 92, 68) else Color.rgb(187, 247, 208)
        val handleColor = if (dark) Color.argb(65, 255, 255, 255) else Color.rgb(209, 213, 219)

        cardView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(22f)
            setColor(bg)
            setStroke(dp(1).coerceAtLeast(1), border)
        }
        iconWell.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(14f)
            setColor(softBlue)
        }
        iconView.setImageDrawable(AppIcon.drawable(activity, "bell", 20f, blue))
        titleView.setTextColor(ink)
        subtitleView.setTextColor(muted)

        closeBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(closeBg)
        }
        closeIcon.setTextColor(muted)

        statusStrip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(12f)
            setColor(okBg)
            setStroke(dp(1).coerceAtLeast(1), okBorder)
        }
        statusIcon.setImageDrawable(AppIcon.drawable(activity, "check", 16f, okGreen))
        statusText.setTextColor(okGreen)

        laterBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(23f)
            setColor(Color.TRANSPARENT)
            setStroke((1.4f * d).toInt().coerceAtLeast(1), blue)
        }
        laterBtn.setTextColor(blue)

        updateBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(24f)
            setColor(solidBlue)
        }
        updateBtnIcon.setImageDrawable(AppIcon.drawable(activity, "arrowRight", 16f, Color.WHITE))

        dragHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(2f)
            setColor(handleColor)
        }

        currentRelease?.let { populateNotes(it.changelog) }
    }

    fun show(
        release: OtaRelease,
        onLater: () -> Unit,
        onUpdateNow: () -> Unit,
    ) {
        currentRelease = release
        onLaterCallback = onLater
        onUpdateCallback = onUpdateNow

        val lp = cardView.layoutParams as? FrameLayout.LayoutParams
        val targetW = computeCardWidthPx()
        val targetTop = topInsetPx + dp(10)
        if (lp == null || lp.width != targetW || lp.topMargin != targetTop) {
            cardView.layoutParams = buildCardLayoutParams()
        }

        titleView.text = "Update Tersedia · v${release.versionName}"
        val dateSuffix = release.createdAt.take(10).takeIf { it.length == 10 }.orEmpty()
        subtitleView.text = if (dateSuffix.isNotEmpty()) {
            "Pembaruan siap · Rilis $dateSuffix"
        } else {
            "Pembaruan siap dipasang langsung"
        }
        val mandatoryTag = if (release.mandatory) " · Wajib" else ""
        statusText.text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  →  v${release.versionName} (${release.versionCode})$mandatoryTag"

        populateNotes(release.changelog)

        val optional = !release.mandatory
        closeBtn.visibility = if (optional) View.VISIBLE else View.GONE
        laterBtn.visibility = if (optional) View.VISIBLE else View.GONE
        dragHandle.visibility = if (optional) View.VISIBLE else View.GONE

        applyTheme(activity.isDarkMode())

        overlayFrame.visibility = View.VISIBLE
        overlayFrame.bringToFront()
        isShown = true

        cardView.animate().cancel()
        scrimView.animate().cancel()
        val animScale = animatorScale()
        if (animScale == 0f) {
            cardView.translationY = 0f
            cardView.alpha = 1f
            scrimView.alpha = 1f
            return
        }

        cardView.alpha = 0f
        scrimView.alpha = 0f
        cardView.post {
            if (!isShown) return@post
            val slideDist = (cardView.height.takeIf { it > 0 } ?: dp(320)) + topInsetPx + dp(20)
            cardView.translationY = -slideDist.toFloat()
            cardView.alpha = 1f
            cardView.animate()
                .translationY(0f)
                .setDuration((270L * animScale).toLong().coerceAtLeast(120L))
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
            scrimView.animate()
                .alpha(1f)
                .setDuration((220L * animScale).toLong().coerceAtLeast(100L))
                .start()
        }
    }

    fun handleBackPressed(): Boolean {
        if (!isShown) return false
        if (currentRelease?.mandatory == true) return true
        dismiss(triggerLater = true)
        return true
    }

    fun dismiss(triggerLater: Boolean) {
        if (!isShown && overlayFrame.visibility != View.VISIBLE) return
        isShown = false
        val laterCb = if (triggerLater) onLaterCallback else null
        onLaterCallback = null
        onUpdateCallback = null
        laterCb?.invoke()

        cardView.animate().cancel()
        scrimView.animate().cancel()
        val animScale = animatorScale()
        if (animScale == 0f) {
            overlayFrame.visibility = View.GONE
            cardView.translationY = 0f
            return
        }
        val slideDist = (cardView.height.takeIf { it > 0 } ?: dp(320)) + topInsetPx + dp(20)
        scrimView.animate()
            .alpha(0f)
            .setDuration((170L * animScale).toLong().coerceAtLeast(80L))
            .start()
        cardView.animate()
            .translationY(-slideDist.toFloat())
            .setDuration((190L * animScale).toLong().coerceAtLeast(90L))
            .setInterpolator(AccelerateInterpolator(1.2f))
            .withEndAction {
                if (!isShown) {
                    overlayFrame.visibility = View.GONE
                    cardView.translationY = 0f
                }
            }
            .start()
    }

    fun destroy() {
        isShown = false
        cardView.animate().cancel()
        scrimView.animate().cancel()
        runCatching { (overlayFrame.parent as? ViewGroup)?.removeView(overlayFrame) }
    }

    private fun populateNotes(rawChangelog: String) {
        notesContainer.removeAllViews()
        val items = rawChangelog.lines()
            .map { it.trim().trimStart('•', '-', '*', ' ') }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("Pembaruan aplikasi siap diunduh dan dipasang langsung.") }

        val ink = if (darkMode) Color.rgb(235, 238, 245) else Color.rgb(27, 35, 53)
        val badgeBg = if (darkMode) Color.rgb(37, 99, 235) else Color.rgb(17, 24, 39)

        items.forEachIndexed { idx, line ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx < items.lastIndex) bottomMargin = dp(10)
                }
            }
            val numBadge = TextView(activity).apply {
                text = (idx + 1).toString()
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(badgeBg)
                }
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                    topMargin = dp(2)
                    rightMargin = dp(10)
                }
            }
            val bodyTv = TextView(activity).apply {
                text = line
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dpf(2f), 1f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(numBadge)
            row.addView(bodyTv)
            notesContainer.addView(row)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSwipeUpDismiss() {
        cardView.setOnTouchListener { v, ev ->
            if (currentRelease?.mandatory == true) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartY = ev.rawY
                    draggingUp = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - touchStartY
                    if (dy < -dpf(8f)) {
                        draggingUp = true
                        v.translationY = dy.coerceAtLeast(-dpf(140f))
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = ev.rawY - touchStartY
                    if (draggingUp && dy < -dpf(42f)) {
                        dismiss(triggerLater = true)
                    } else if (draggingUp) {
                        v.animate().cancel()
                        v.animate()
                            .translationY(0f)
                            .setDuration(150L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    draggingUp = false
                    true
                }
                else -> false
            }
        }
    }

    private fun buildCardLayoutParams(): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(
            computeCardWidthPx(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = topInsetPx + dp(10)
            leftMargin = dp(12)
            rightMargin = dp(12)
        }

    private fun computeCardWidthPx(): Int {
        val screenW = activity.resources.displayMetrics.widthPixels
        return (screenW - dp(24)).coerceIn(dp(280), dp(440))
    }

    private fun animatorScale(): Float = runCatching {
        val scale = if (Build.VERSION.SDK_INT >= 17) {
            Settings.Global.getFloat(
                activity.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } else 1f
        if (scale <= 0f) 0f else scale.coerceIn(0.4f, 1.5f)
    }.getOrDefault(1f)
}
