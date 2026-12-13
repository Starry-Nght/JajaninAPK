package com.jajanin.app.core.ui.components

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import com.jajanin.app.JajaninView
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.DrawKit
import com.jajanin.app.core.ui.GLASS_TOP_OFFSET
import com.jajanin.app.core.ui.MotionSpec
import com.jajanin.app.core.ui.OverlayMotion
import com.jajanin.app.core.ui.Spring1D
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.press
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.formatCountdownMmSs
import com.jajanin.app.data.repository.remainingPaymentSeconds
import kotlin.math.roundToInt

internal enum class OrderBarTone { WARNING, BLUE, SUCCESS, DANGER }

internal data class ActiveOrderSelection(
    val primary: AdminOrder?,
    val activeCount: Int,
)

internal data class ActiveOrderBarModel(
    val orderId: String,
    val statusKey: String,
    val icon: String,
    val tone: OrderBarTone,
    val title: String,
    val subtitle: String,
    val rightPrimary: String,
    val rightSecondary: String,
    val isCountdown: Boolean,
    val countdownSeconds: Long,
    val activeCount: Int,
)

/**
 * Pure JVM-testable selection, layout inset, and presentation rules for the Grab-style
 * floating active-order tracker bar positioned above `JajaninGlassTabBar`.
 */
internal object ActiveOrderBarLogic {
    const val HIT_KEY = "activeOrderBar"
    const val BAR_HEIGHT = 62f
    const val BAR_MARGIN_X = 16f
    const val BAR_GAP_ABOVE_NAV = 10f
    const val BAR_RADIUS = 18f
    const val BAR_INSET_HEIGHT = 74f
    const val STATUS_MORPH_MS = 220L

    fun isEligibleScreen(screen: Screen, role: String?, isSellerProfile: Boolean): Boolean {
        if (role == "seller" || role == "developer" || isSellerProfile) return false
        return screen == Screen.HOME ||
            screen == Screen.EXPLORE ||
            screen == Screen.CHAT_LIST ||
            screen == Screen.PROFILE
    }

    fun isAwaitingQrisPayment(order: AdminOrder): Boolean {
        if (isTerminalStatus(order.status)) return false
        if (!order.paymentMethod.equals("qris", ignoreCase = true)) return false
        val pay = order.paymentStatus.lowercase()
        return pay == "unpaid" || pay == "rejected"
    }

    /** Picks the highest-urgency active order (unpaid QRIS / ready first, then preparing -> confirmed -> pending). */
    fun selectActiveOrders(orders: List<AdminOrder>): ActiveOrderSelection {
        val active = orders.filter { !isTerminalStatus(it.status) }
        if (active.isEmpty()) return ActiveOrderSelection(primary = null, activeCount = 0)
        val primary = active.minByOrNull { priorityRank(it) } ?: active.first()
        return ActiveOrderSelection(primary = primary, activeCount = active.size)
    }

    private fun priorityRank(order: AdminOrder): Int = when {
        isAwaitingQrisPayment(order) -> 0
        order.status.equals(STATUS_READY, ignoreCase = true) -> 1
        order.status.equals(STATUS_PREPARING, ignoreCase = true) ||
            order.status.equals(STATUS_PROCESSING_LEGACY, ignoreCase = true) -> 2
        order.status.equals(STATUS_CONFIRMED, ignoreCase = true) -> 3
        else -> 4
    }

    fun computeBottomInset(
        screen: Screen,
        role: String?,
        isSellerProfile: Boolean,
        orders: List<AdminOrder>,
    ): Float {
        if (!isEligibleScreen(screen, role, isSellerProfile)) return 0f
        return if (orders.any { !isTerminalStatus(it.status) }) BAR_INSET_HEIGHT else 0f
    }

    fun resolveModel(
        order: AdminOrder,
        activeCount: Int,
        remainingPaySec: Long?,
    ): ActiveOrderBarModel {
        val awaitingPay = isAwaitingQrisPayment(order)
        val hasCountdown = awaitingPay && remainingPaySec != null && remainingPaySec > 0L

        val (icon, tone, title) = when {
            awaitingPay -> Triple(
                "clock",
                if (hasCountdown) OrderBarTone.DANGER else OrderBarTone.WARNING,
                "Menunggu bayar",
            )
            order.status.equals(STATUS_READY, ignoreCase = true) ->
                Triple("box", OrderBarTone.SUCCESS, "Siap diambil")
            order.status.equals(STATUS_PREPARING, ignoreCase = true) ||
                order.status.equals(STATUS_PROCESSING_LEGACY, ignoreCase = true) ->
                Triple("flame", OrderBarTone.BLUE, "Sedang disiapkan")
            order.status.equals(STATUS_CONFIRMED, ignoreCase = true) ->
                Triple("checkCircle", OrderBarTone.BLUE, "Dikonfirmasi")
            else ->
                Triple("clock", OrderBarTone.WARNING, "Menunggu konfirmasi")
        }

        val subtitle = order.itemsSummary.trim().ifBlank { "Pantau pesanan" }
        val rightPrimary = if (hasCountdown) {
            formatCountdownMmSs(remainingPaySec ?: 0L)
        } else {
            "#${order.pickupCode}"
        }
        val rightSecondary = when {
            activeCount > 1 -> "+${activeCount - 1} lainnya"
            awaitingPay -> "Batas bayar"
            order.pickupSession.isNotBlank() -> order.pickupSession
            else -> "Kode ambil"
        }

        return ActiveOrderBarModel(
            orderId = order.id,
            statusKey = "${order.id}:${order.status.lowercase()}:${order.paymentStatus.lowercase()}",
            icon = icon,
            tone = tone,
            title = title,
            subtitle = subtitle,
            rightPrimary = rightPrimary,
            rightSecondary = rightSecondary,
            isCountdown = hasCountdown,
            countdownSeconds = remainingPaySec ?: 0L,
            activeCount = activeCount,
        )
    }
}

internal data class ActiveOrderBarAnimSample(
    val visible: Boolean,
    val translateY: Float,
    val alpha: Float,
    val enterScale: Float,
    val pressScale: Float,
    val prevTone: OrderBarTone,
    val currentTone: OrderBarTone,
    val toneBlend: Float,
    val isAnimating: Boolean,
)

/**
 * Pure JVM-testable animation controller for `ActiveOrderFloatingBar`:
 * spring enter, faster 150ms ease-in exit, tactile press-scale (0.98f -> 1f),
 * smooth realtime status tone morph, and 150ms fade-only fallback under reduced motion.
 */
internal class ActiveOrderBarMotion {
    private val visibilityAnim = OverlayMotion(springOnOpen = true)
    private val pressSpring = Spring1D(initial = 1f, stiffness = 520f, damping = 32f, epsilon = 0.002f, velocityEpsilon = 0.02f)
    internal val hitRect = RectF()

    var cachedModel: ActiveOrderBarModel? = null
        private set
    private var prevTone: OrderBarTone = OrderBarTone.BLUE
    private var currentTone: OrderBarTone = OrderBarTone.BLUE
    private var lastStatusKey: String = ""
    private var statusMorphAt: Long = 0L

    fun syncPresence(model: ActiveOrderBarModel?, nowMs: Long, reducedMotion: Boolean) {
        if (model != null) {
            cachedModel = model
            if (!visibilityAnim.isOpen) {
                visibilityAnim.setOpen(true, nowMs, reducedMotion)
                prevTone = model.tone
                currentTone = model.tone
                lastStatusKey = model.statusKey
                statusMorphAt = 0L
            } else if (model.statusKey != lastStatusKey) {
                prevTone = currentTone
                currentTone = model.tone
                lastStatusKey = model.statusKey
                statusMorphAt = if (reducedMotion) 0L else nowMs
            }
        } else if (visibilityAnim.isOpen) {
            visibilityAnim.setOpen(false, nowMs, reducedMotion)
        }
    }

    fun sample(nowMs: Long, pressed: Boolean, reducedMotion: Boolean): ActiveOrderBarAnimSample {
        val ov = visibilityAnim.sample(nowMs, reducedMotion)
        if (!ov.isVisible) {
            if (!visibilityAnim.isOpen) {
                cachedModel = null
                statusMorphAt = 0L
                pressSpring.snap(1f)
            }
            return ActiveOrderBarAnimSample(
                visible = false,
                translateY = 0f,
                alpha = 0f,
                enterScale = 1f,
                pressScale = 1f,
                prevTone = currentTone,
                currentTone = currentTone,
                toneBlend = 1f,
                isAnimating = false,
            )
        }

        val targetPress = if (pressed && !reducedMotion) 0.98f else 1f
        if (kotlin.math.abs(pressSpring.target - targetPress) > 0.001f) {
            pressSpring.setTarget(targetPress, nowMs, reducedMotion)
        }
        val pressMoving = pressSpring.step(nowMs, reducedMotion)

        var toneBlend = 1f
        var morphing = false
        if (statusMorphAt != 0L && !reducedMotion) {
            val raw = MotionSpec.clamp01((nowMs - statusMorphAt).coerceAtLeast(0L) / ActiveOrderBarLogic.STATUS_MORPH_MS.toFloat())
            toneBlend = MotionSpec.easeOutCubic(raw)
            if (raw < 1f) {
                morphing = true
            } else {
                prevTone = currentTone
                statusMorphAt = 0L
            }
        } else {
            prevTone = currentTone
            statusMorphAt = 0L
        }

        val translateY = if (reducedMotion) 0f else (1f - ov.translateFactor) * (ActiveOrderBarLogic.BAR_HEIGHT + 24f)
        val enterScale = if (reducedMotion) 1f else MotionSpec.lerp(0.96f, 1f, ov.progress)
        val alpha = ov.progress.coerceIn(0f, 1f)

        return ActiveOrderBarAnimSample(
            visible = true,
            translateY = translateY,
            alpha = alpha,
            enterScale = enterScale,
            pressScale = pressSpring.value.coerceIn(0.96f, 1.02f),
            prevTone = prevTone,
            currentTone = currentTone,
            toneBlend = toneBlend,
            isAnimating = ov.isAnimating || pressMoving || morphing,
        )
    }

    fun reset() {
        visibilityAnim.snapClosed()
        pressSpring.snap(1f)
        cachedModel = null
        lastStatusKey = ""
        statusMorphAt = 0L
    }
}

/** Bottom scroll reservation height for buyer screens showing the floating active-order bar. */
internal fun JajaninView.activeOrderBarInset(): Float =
    ActiveOrderBarLogic.computeBottomInset(currentScreen, myRole, isSellerProfile, myOrders)

/**
 * Draws the Grab-style floating active-order tracker bar above `JajaninGlassTabBar`.
 * Zero `Paint`/`RectF`/`Path` allocations during `onDraw`; registers topmost hitbox last.
 */
internal fun JajaninView.drawActiveOrderFloatingBar(c: Canvas, w: Float, h: Float) {
    val nowMs = SystemClock.uptimeMillis()
    val reduced = isReducedMotion()
    val eligible = ActiveOrderBarLogic.isEligibleScreen(currentScreen, myRole, isSellerProfile)

    val liveModel = if (eligible) {
        val sel = ActiveOrderBarLogic.selectActiveOrders(myOrders)
        sel.primary?.let { primary ->
            val remSec = if (ActiveOrderBarLogic.isAwaitingQrisPayment(primary)) {
                remainingPaymentSeconds(primary.effectiveDeadlineIso)
            } else {
                null
            }
            ActiveOrderBarLogic.resolveModel(primary, sel.activeCount, remSec)
        }
    } else {
        null
    }

    if (!eligible) {
        motion.activeOrderBar.reset()
        return
    }

    motion.activeOrderBar.syncPresence(liveModel, nowMs, reduced)
    val anim = motion.activeOrderBar.sample(
        nowMs = nowMs,
        pressed = pressedKey == ActiveOrderBarLogic.HIT_KEY,
        reducedMotion = reduced,
    )
    motion.requestFrameIf(anim.isAnimating)
    val model = liveModel ?: motion.activeOrderBar.cachedModel
    if (!anim.visible || model == null) return

    // Schedule 1-second tick only when showing an active QRIS payment countdown
    if (model.isCountdown && model.countdownSeconds > 0L) {
        postInvalidateDelayed(1000L)
    }

    val barBottom = h - GLASS_TOP_OFFSET - ActiveOrderBarLogic.BAR_GAP_ABOVE_NAV
    val barTop = barBottom - ActiveOrderBarLogic.BAR_HEIGHT
    val barLeft = ActiveOrderBarLogic.BAR_MARGIN_X
    val barRight = w - ActiveOrderBarLogic.BAR_MARGIN_X
    val barCx = (barLeft + barRight) * 0.5f
    val barCy = (barTop + barBottom) * 0.5f

    val outerSave = if (anim.alpha < 0.995f) {
        c.saveLayerAlpha(null, (anim.alpha * 255f).roundToInt().coerceIn(0, 255))
    } else {
        c.save()
    }
    // Counter-translate horizontal page slide so the floating bar stays anchored above the bottom dock
    c.translate(-slideX, anim.translateY)
    val totalScale = anim.enterScale * anim.pressScale
    if (totalScale != 1f) {
        c.scale(totalScale, totalScale, barCx, barCy)
    }

    val cardRect = motion.scratchRect
    val shadowRect = motion.scratchRect2

    // Soft layered elevation shadow (visible & clean in both Light and Dark mode)
    shadowRect.set(barLeft + 1f, barTop + 5f, barRight - 1f, barBottom + 7f)
    kit.rounded(
        c,
        shadowRect,
        if (kit.isDark) Color.argb(120, 0, 0, 0) else Color.argb(26, 15, 23, 42),
        ActiveOrderBarLogic.BAR_RADIUS + 1f,
    )
    shadowRect.set(barLeft, barTop + 2f, barRight, barBottom + 3f)
    kit.rounded(
        c,
        shadowRect,
        if (kit.isDark) Color.argb(72, 0, 0, 0) else Color.argb(16, 15, 23, 42),
        ActiveOrderBarLogic.BAR_RADIUS,
    )

    // Main floating card surface
    cardRect.set(barLeft, barTop, barRight, barBottom)
    kit.rounded(c, cardRect, kit.card, ActiveOrderBarLogic.BAR_RADIUS, kit.border)

    // Blend status colors smoothly during realtime status morph
    val badgeBg = blendColor(
        toneSoftBg(kit, anim.prevTone),
        toneSoftBg(kit, anim.currentTone),
        anim.toneBlend,
    )
    val accentColor = blendColor(
        toneAccent(kit, anim.prevTone),
        toneAccent(kit, anim.currentTone),
        anim.toneBlend,
    )

    // 1. Left Column: 38dp soft status badge + relevant vector icon
    val badgeSize = 38f
    val badgeLeft = barLeft + 12f
    val badgeTop = barCy - badgeSize * 0.5f
    val badgeRect = motion.scratchRect2
    badgeRect.set(badgeLeft, badgeTop, badgeLeft + badgeSize, badgeTop + badgeSize)
    kit.rounded(c, badgeRect, badgeBg, badgeSize * 0.5f)
    drawIcon(c, model.icon, badgeRect.centerX(), badgeRect.centerY(), 18f, accentColor)

    // 3. Right Column: key info (QRIS rolling countdown or #pickupCode) + short context label
    val rightX = barRight - 14f
    val rightTopY = barTop + 27f
    val rightBotY = barTop + 44f
    val rightPrimaryW = kit.measure(model.rightPrimary, 12.5f, true).coerceAtLeast(52f)
    val rightSecW = kit.measure(model.rightSecondary, 10f, false)
    val rightColW = maxOf(rightPrimaryW, rightSecW).coerceAtMost(108f)

    if (model.isCountdown) {
        motion.drawRollingText(
            c = c,
            key = "active_order_bar_cd:${model.orderId}",
            value = model.countdownSeconds,
            formatted = model.rightPrimary,
            x = rightX,
            baselineY = rightTopY,
            textSize = 12.5f,
            color = accentColor,
            bold = true,
            nowMs = nowMs,
            reducedMotion = reduced,
            alignRight = true,
        )
    } else {
        kit.textRight(c, model.rightPrimary, rightX, rightTopY, rightColW + 6f, 12.5f, accentColor, true)
    }
    kit.textRight(c, model.rightSecondary, rightX, rightBotY, rightColW + 10f, 10f, kit.muted, false)

    // 2. Center Column: human-friendly status title + 1-line ellipsized items summary
    val centerX = badgeLeft + badgeSize + 11f
    val centerMaxW = (rightX - rightColW - 12f - centerX).coerceAtLeast(110f)
    kit.textEllipsized(c, model.title, centerX, barTop + 27f, centerMaxW, 13f, kit.ink, true)
    kit.textEllipsized(c, model.subtitle, centerX, barTop + 44f, centerMaxW, 11f, kit.muted, false)

    // Press tint overlay (drawn inside card bounds)
    press(c, ActiveOrderBarLogic.HIT_KEY, cardRect, ActiveOrderBarLogic.BAR_RADIUS)

    c.restoreToCount(outerSave)

    // Register topmost hitbox at resting position (reusable RectF, zero onDraw allocation)
    if (liveModel != null) {
        motion.activeOrderBar.hitRect.set(barLeft, barTop, barRight, barBottom)
        bounds[ActiveOrderBarLogic.HIT_KEY] = motion.activeOrderBar.hitRect
    }
}

private fun toneSoftBg(kit: DrawKit, tone: OrderBarTone): Int = when (tone) {
    OrderBarTone.WARNING -> kit.warnBox
    OrderBarTone.BLUE -> kit.tint
    OrderBarTone.SUCCESS -> kit.successSoft
    OrderBarTone.DANGER -> kit.dangerBorder
}

private fun toneAccent(kit: DrawKit, tone: OrderBarTone): Int = when (tone) {
    OrderBarTone.WARNING -> if (kit.isDark) Color.rgb(245, 178, 56) else Color.rgb(183, 116, 0)
    OrderBarTone.BLUE -> kit.blue
    OrderBarTone.SUCCESS -> kit.success
    OrderBarTone.DANGER -> kit.danger
}

private fun blendColor(from: Int, to: Int, t: Float): Int {
    if (t <= 0.001f) return from
    if (t >= 0.999f) return to
    return Color.argb(
        MotionSpec.lerp(Color.alpha(from).toFloat(), Color.alpha(to).toFloat(), t).roundToInt().coerceIn(0, 255),
        MotionSpec.lerp(Color.red(from).toFloat(), Color.red(to).toFloat(), t).roundToInt().coerceIn(0, 255),
        MotionSpec.lerp(Color.green(from).toFloat(), Color.green(to).toFloat(), t).roundToInt().coerceIn(0, 255),
        MotionSpec.lerp(Color.blue(from).toFloat(), Color.blue(to).toFloat(), t).roundToInt().coerceIn(0, 255),
    )
}
