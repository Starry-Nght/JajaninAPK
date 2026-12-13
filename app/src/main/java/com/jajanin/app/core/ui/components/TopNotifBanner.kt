package com.jajanin.app.core.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jajanin.app.MainActivity
import com.jajanin.app.notifications.NotificationHelper
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Pop-up notifikasi melayang ringan di bagian atas layar sebagai pengganti Android Toast.
 *
 * Fitur utama:
 * - Muncul di atas layar (di bawah status bar / cutout) sehingga tidak pernah menimpa keyboard
 *   atau tombol aksi bawah.
 * - Anti-spam: tidak pernah menumpuk antrean; pesan sama berturut-turut ditahan, pesan baru
 *   langsung menggantikan banner aktif secara halus.
 * - Mendukung tap atau geser ke atas untuk menutup seketika.
 * - Mendukung reparenting otomatis ke dialog layar penuh (MidtransSnapDialog, ChatRoomDialog)
 *   agar tetap terlihat jelas di atas dialog tanpa risiko WindowLeaked.
 */
internal class TopNotifBanner(
    private val activity: MainActivity,
    private val defaultHost: FrameLayout,
) {
    private data class HostEntry(
        val ref: WeakReference<FrameLayout>,
        val topInsetProvider: () -> Int,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val deduplicator = TopNotifDeduplicator()
    private val modalHosts = ArrayList<HostEntry>()

    private var defaultTopInsetPx: Int = 0
    private var darkMode: Boolean = activity.isDarkMode()
    private var currentTone: TopNotifTone = TopNotifTone.INFO
    private var isVisible: Boolean = false
    private var hideGeneration: Long = 0L

    private val d: Float get() = activity.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * d).toInt()
    private fun dpf(v: Float): Float = v * d

    private val autoDismissRunnable = Runnable {
        dismiss(immediate = false)
    }

    // Root kartu pop-up melayang
    private val cardView: LinearLayout
    private val indicatorHalo: FrameLayout
    private val indicatorDot: View
    private val titleView: TextView
    private val bodyView: TextView
    private val closeView: TextView

    private var touchStartY: Float = 0f
    private var draggingUp: Boolean = false

    init {
        indicatorDot = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(dp(8), dp(8), Gravity.CENTER)
        }
        indicatorHalo = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                gravity = Gravity.CENTER_VERTICAL
                rightMargin = dp(10)
            }
            addView(indicatorDot)
        }

        titleView = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }

        bodyView = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dpf(2f), 1f)
        }

        val textCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            addView(titleView)
            addView(bodyView)
        }

        closeView = TextView(activity).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(2), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
        }

        cardView = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(11), dp(12), dp(11))
            elevation = dpf(10f)
            translationZ = dpf(64f)
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            visibility = View.GONE
            alpha = 0f
            addView(indicatorHalo)
            addView(textCol)
            addView(closeView)
        }

        setupTouchDismiss()
        attachToActiveHost()
        applyVisualStyle(TopNotifTone.INFO)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchDismiss() {
        cardView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartY = ev.rawY
                    draggingUp = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - touchStartY
                    if (dy < -dpf(6f)) {
                        draggingUp = true
                        v.translationY = dy.coerceAtLeast(-dpf(64f))
                        v.alpha = (1f - (abs(dy) / dpf(72f))).coerceIn(0.25f, 1f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = ev.rawY - touchStartY
                    if (!draggingUp || dy < -dpf(18f)) {
                        // Tap singkat atau swipe ke atas -> langsung tutup
                        dismiss(immediate = false)
                    } else {
                        // Batal swipe -> kembalikan ke posisi semula
                        v.animate().cancel()
                        v.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(130L)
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

    fun updateDefaultTopInset(topInsetPx: Int) {
        val clean = topInsetPx.coerceAtLeast(0)
        if (defaultTopInsetPx == clean) return
        defaultTopInsetPx = clean
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyHostLayoutParams()
        } else {
            mainHandler.post { applyHostLayoutParams() }
        }
    }

    fun applyTheme(dark: Boolean) {
        darkMode = dark
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyVisualStyle(currentTone)
        } else {
            mainHandler.post { applyVisualStyle(currentTone) }
        }
    }

    /**
     * Daftarkan container FrameLayout milik dialog layar penuh (mis. MidtransSnapDialog / ChatRoomDialog)
     * sebagai host sementara agar pop-up tetap tampil di atas dialog.
     */
    fun pushHost(container: FrameLayout, topInsetProvider: () -> Int = { 0 }) {
        runOnUi {
            pruneModalHosts()
            modalHosts.removeAll { it.ref.get() === container }
            modalHosts.add(HostEntry(WeakReference(container), topInsetProvider))
            container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    popHost(container)
                }
            })
            attachToActiveHost()
        }
    }

    fun popHost(container: FrameLayout) {
        runOnUi {
            modalHosts.removeAll { it.ref.get() == null || it.ref.get() === container }
            attachToActiveHost()
        }
    }

    fun show(
        rawMessage: CharSequence,
        long: Boolean = false,
        tone: TopNotifTone? = null,
    ) {
        val text = rawMessage.toString().trim()
        if (text.isEmpty()) return
        runOnUi {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUi
            val parsed = TopNotifClassifier.parseContent(text)
            if (parsed.body.isEmpty()) return@runOnUi

            val now = SystemClock.elapsedRealtime()
            val eval = deduplicator.evaluate(
                message = text,
                isLong = long,
                hasTitle = parsed.title != null,
                nowMs = now,
            )
            if (eval.decision == TopNotifDeduplicator.Decision.IGNORE_EMPTY ||
                eval.decision == TopNotifDeduplicator.Decision.IGNORE_DUPLICATE
            ) {
                return@runOnUi
            }

            darkMode = activity.isDarkMode()
            currentTone = tone ?: TopNotifClassifier.inferTone(text)

            if (parsed.title != null) {
                titleView.text = parsed.title
                titleView.visibility = View.VISIBLE
                bodyView.text = parsed.body
                bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                bodyView.maxLines = 2
            } else {
                titleView.visibility = View.GONE
                bodyView.text = parsed.body
                bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                bodyView.maxLines = 3
            }

            attachToActiveHost()
            applyVisualStyle(currentTone)

            mainHandler.removeCallbacks(autoDismissRunnable)
            hideGeneration++
            cardView.animate().cancel()
            cardView.bringToFront()

            val reduced = activity.ui.isReducedMotion()
            if (eval.decision == TopNotifDeduplicator.Decision.REPLACE_IN_PLACE &&
                isVisible &&
                cardView.visibility == View.VISIBLE
            ) {
                // Pergantian di tempat tanpa tumpukan/antrean
                cardView.translationY = 0f
                cardView.alpha = 1f
                if (reduced) {
                    cardView.scaleX = 1f
                    cardView.scaleY = 1f
                } else {
                    cardView.scaleX = 0.985f
                    cardView.scaleY = 0.985f
                    cardView.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(140L)
                        .setInterpolator(DecelerateInterpolator(2f))
                        .start()
                }
            } else {
                isVisible = true
                cardView.visibility = View.VISIBLE
                cardView.alpha = 0f
                if (reduced) {
                    cardView.translationY = 0f
                    cardView.scaleX = 1f
                    cardView.scaleY = 1f
                    cardView.animate()
                        .alpha(1f)
                        .setDuration(com.jajanin.app.core.ui.MotionSpec.REDUCED_FADE_MS)
                        .start()
                } else {
                    cardView.translationY = -dpf(24f)
                    cardView.scaleX = 0.96f
                    cardView.scaleY = 0.96f
                    cardView.animate()
                        .translationY(0f)
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(com.jajanin.app.core.ui.MotionSpec.ENTER_MS)
                        .setInterpolator(DecelerateInterpolator(2f))
                        .start()
                }
            }

            mainHandler.postDelayed(autoDismissRunnable, eval.durationMs)
        }
    }

    fun dismiss(immediate: Boolean = false) {
        runOnUi {
            mainHandler.removeCallbacks(autoDismissRunnable)
            deduplicator.onDismissed()
            if (!isVisible && cardView.visibility != View.VISIBLE) return@runOnUi
            isVisible = false
            val gen = ++hideGeneration
            cardView.animate().cancel()
            if (immediate) {
                cardView.visibility = View.GONE
                cardView.alpha = 0f
                cardView.translationY = 0f
                return@runOnUi
            }
            val reduced = activity.ui.isReducedMotion()
            val anim = cardView.animate()
                .alpha(0f)
                .setDuration(if (reduced) com.jajanin.app.core.ui.MotionSpec.REDUCED_FADE_MS else com.jajanin.app.core.ui.MotionSpec.EXIT_MS)
            if (!reduced) {
                anim.translationY(-dpf(22f)).setInterpolator(AccelerateInterpolator(1.8f))
            }
            anim.withEndAction {
                if (gen == hideGeneration && !isVisible) {
                    cardView.visibility = View.GONE
                    cardView.translationY = 0f
                }
            }.start()
        }
    }

    fun destroy() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        modalHosts.clear()
        deduplicator.onDismissed()
        runCatching {
            (cardView.parent as? ViewGroup)?.removeView(cardView)
        }
    }

    private fun pruneModalHosts() {
        modalHosts.removeAll { entry ->
            entry.ref.get() == null
        }
    }

    private fun activeHostAndInset(): Pair<FrameLayout, Int> {
        pruneModalHosts()
        val modal = modalHosts.lastOrNull()
        val modalView = modal?.ref?.get()
        if (modalView != null) {
            return modalView to modal.topInsetProvider().coerceAtLeast(0)
        }
        return defaultHost to defaultTopInsetPx
    }

    private fun attachToActiveHost() {
        val (targetHost, topInset) = activeHostAndInset()
        if (cardView.parent !== targetHost) {
            (cardView.parent as? ViewGroup)?.removeView(cardView)
            targetHost.addView(cardView, buildLayoutParams(topInset))
        } else {
            applyHostLayoutParams()
        }
        cardView.bringToFront()
    }

    private fun applyHostLayoutParams() {
        val (_, topInset) = activeHostAndInset()
        val targetWidth = computeBannerWidthPx()
        val targetTopMargin = topInset + dp(10)
        val lp = (cardView.layoutParams as? FrameLayout.LayoutParams) ?: buildLayoutParams(topInset)
        if (lp.width != targetWidth || lp.topMargin != targetTopMargin) {
            lp.width = targetWidth
            lp.topMargin = targetTopMargin
            cardView.layoutParams = lp
        }
    }

    private fun buildLayoutParams(topInset: Int): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(
            computeBannerWidthPx(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply {
            topMargin = topInset + dp(10)
            leftMargin = dp(14)
            rightMargin = dp(14)
        }

    private fun computeBannerWidthPx(): Int {
        val screenW = activity.resources.displayMetrics.widthPixels
        val maxW = dp(420)
        val sidePad = dp(28)
        return (screenW - sidePad).coerceIn(dp(220), maxW)
    }

    private fun applyVisualStyle(tone: TopNotifTone) {
        val accent = when (tone) {
            TopNotifTone.SUCCESS -> if (darkMode) Color.rgb(52, 211, 153) else Color.rgb(22, 163, 74)
            TopNotifTone.ERROR -> if (darkMode) Color.rgb(248, 113, 113) else Color.rgb(220, 38, 38)
            TopNotifTone.WARNING -> if (darkMode) Color.rgb(251, 191, 36) else Color.rgb(217, 119, 6)
            TopNotifTone.INFO -> if (darkMode) Color.rgb(96, 165, 250) else Color.rgb(0, 99, 214)
        }
        val haloBg = Color.argb(
            if (darkMode) 42 else 30,
            Color.red(accent),
            Color.green(accent),
            Color.blue(accent),
        )
        val surfaceBg = if (darkMode) Color.rgb(24, 31, 48) else Color.WHITE
        val borderColor = if (darkMode) {
            Color.argb(56, Color.red(accent), Color.green(accent), Color.blue(accent))
        } else {
            Color.argb(72, Color.red(accent), Color.green(accent), Color.blue(accent))
        }
        val primaryInk = if (darkMode) Color.rgb(241, 245, 249) else Color.rgb(23, 31, 48)
        val mutedInk = if (darkMode) Color.rgb(168, 179, 198) else Color.rgb(92, 102, 122)

        cardView.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpf(16f)
            setColor(surfaceBg)
            setStroke(dp(1).coerceAtLeast(1), borderColor)
        }
        indicatorHalo.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(haloBg)
        }
        indicatorDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(accent)
        }
        titleView.setTextColor(primaryInk)
        bodyView.setTextColor(if (titleView.visibility == View.VISIBLE) mutedInk else primaryInk)
        closeView.setTextColor(mutedInk)
    }

    private fun runOnUi(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}

/** Tampilkan pop-up notifikasi atas anti-spam di MainActivity. */
internal fun MainActivity.showTopNotif(
    message: CharSequence,
    long: Boolean = false,
    tone: TopNotifTone? = null,
) {
    topNotifBanner?.show(message, long = long, tone = tone)
}

/** Tutup pop-up notifikasi atas yang sedang tampil. */
internal fun MainActivity.dismissTopNotif(immediate: Boolean = false) {
    topNotifBanner?.dismiss(immediate = immediate)
}

/** Helper Context-level agar View/Dialog/Helper dapat menampilkan pop-up atas yang sama. */
internal fun Context.showTopNotif(
    message: CharSequence,
    long: Boolean = false,
    tone: TopNotifTone? = null,
) {
    val act = findMainActivity() ?: NotificationHelper.activeActivityOrNull()
    act?.showTopNotif(message, long = long, tone = tone)
}

private tailrec fun Context.findMainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext?.findMainActivity()
    else -> null
}
