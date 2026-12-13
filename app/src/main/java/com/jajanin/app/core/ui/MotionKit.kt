package com.jajanin.app.core.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Compact motion engine for JajaninView's 2D Canvas.
 * Pure math/state classes are JVM-testable without Android dependencies;
 * Canvas draw helpers reuse pre-allocated Paint/RectF/Path (zero onDraw allocations).
 */
object MotionSpec {
    const val ENTER_MS = 240L
    const val EXIT_MS = 150L
    const val SHARED_REVERSE_MS = 155L
    const val REDUCED_FADE_MS = 150L
    const val STAGGER_STEP_MS = 40L
    const val STAGGER_DURATION_MS = 220L
    const val STAGGER_CAP = 8
    const val STAGGER_SLIDE_DP = 12f
    const val LAYOUT_MOVE_MS = 220L
    const val LAYOUT_EXIT_MS = 150L
    const val ROLLING_MS = 220L
    const val MORPH_MS = 180L

    fun clamp01(t: Float): Float = t.coerceIn(0f, 1f)

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun easeOutCubic(t: Float): Float {
        val c = 1f - clamp01(t)
        return 1f - c * c * c
    }

    fun easeInCubic(t: Float): Float {
        val c = clamp01(t)
        return c * c * c
    }
}

/** Damped harmonic spring that settles crisply and stops invalidation. */
class Spring1D(
    initial: Float = 0f,
    private val stiffness: Float = 380f,
    private val damping: Float = 30f,
    private val epsilon: Float = 0.001f,
    private val velocityEpsilon: Float = 0.01f,
) {
    var value: Float = initial
        private set
    var target: Float = initial
        private set
    var velocity: Float = 0f
        private set
    private var lastMs: Long = 0L

    val isSettled: Boolean
        get() = abs(target - value) <= epsilon && abs(velocity) <= velocityEpsilon

    fun snap(v: Float) {
        value = v
        target = v
        velocity = 0f
        lastMs = 0L
    }

    fun setTarget(newTarget: Float, nowMs: Long, reducedMotion: Boolean = false, initialVelocity: Float = velocity) {
        if (reducedMotion) {
            snap(newTarget)
            return
        }
        target = newTarget
        velocity = initialVelocity
        if (lastMs == 0L) lastMs = nowMs
    }

    fun impulse(fromValue: Float, toTarget: Float, nowMs: Long, reducedMotion: Boolean = false, initialVelocity: Float = 0f) {
        if (reducedMotion) {
            snap(toTarget)
            return
        }
        value = fromValue
        target = toTarget
        velocity = initialVelocity
        lastMs = nowMs
    }

    /** Advances spring to [nowMs]. Returns true while still moving. */
    fun step(nowMs: Long, reducedMotion: Boolean = false): Boolean {
        if (reducedMotion) {
            snap(target)
            return false
        }
        if (isSettled) {
            value = target
            velocity = 0f
            lastMs = 0L
            return false
        }
        if (lastMs == 0L) {
            lastMs = nowMs
            return true
        }
        val dtTotal = ((nowMs - lastMs).coerceIn(0L, 50L)) / 1000f
        lastMs = nowMs
        if (dtTotal <= 0f) return true

        val maxSubStep = 1f / 120f
        var remaining = dtTotal
        while (remaining > 0f) {
            val dt = if (remaining > maxSubStep) maxSubStep else remaining
            val force = -stiffness * (value - target)
            val damp = -damping * velocity
            velocity += (force + damp) * dt
            value += velocity * dt
            remaining -= dt
        }

        if (isSettled) {
            value = target
            velocity = 0f
            lastMs = 0L
            return false
        }
        return true
    }
}

data class OverlaySample(
    val progress: Float,
    val translateFactor: Float,
    val scrimAlpha: Float,
    val isVisible: Boolean,
    val isAnimating: Boolean,
)

/**
 * Sheet/overlay enter (240ms ease-out or damped spring) + faster exit (150ms ease-in)
 * + drag tracking + reduced motion opacity-only fade (150ms).
 */
class OverlayMotion(private val springOnOpen: Boolean = false) {
    var isOpen: Boolean = false
        private set
    var progress: Float = 0f
        private set
    private var from: Float = 0f
    private var startMs: Long = 0L
    private var dragging: Boolean = false
    private val openSpring = Spring1D(initial = 0f, stiffness = 360f, damping = 28f)

    fun setOpen(open: Boolean, nowMs: Long, reducedMotion: Boolean = false) {
        if (isOpen == open && !dragging && ((open && progress >= 0.999f) || (!open && progress <= 0.001f))) {
            return
        }
        dragging = false
        isOpen = open
        from = progress.coerceIn(0f, 1f)
        startMs = nowMs
        if (open && springOnOpen && !reducedMotion) {
            openSpring.impulse(from, 1f, nowMs, reducedMotion = false)
        } else {
            openSpring.snap(if (open) 1f else 0f)
        }
    }

    fun setDragProgress(p: Float) {
        dragging = true
        isOpen = true
        progress = p.coerceIn(0f, 1f)
        openSpring.snap(progress)
    }

    fun releaseDrag(stayOpen: Boolean, nowMs: Long, reducedMotion: Boolean = false) {
        dragging = false
        isOpen = stayOpen
        from = progress.coerceIn(0f, 1f)
        startMs = nowMs
        if (stayOpen && springOnOpen && !reducedMotion) {
            openSpring.impulse(from, 1f, nowMs, reducedMotion = false)
        }
    }

    fun snapClosed() {
        dragging = false
        isOpen = false
        progress = 0f
        from = 0f
        startMs = 0L
        openSpring.snap(0f)
    }

    fun sample(nowMs: Long, reducedMotion: Boolean): OverlaySample {
        if (dragging) {
            val p = progress.coerceIn(0f, 1f)
            return OverlaySample(
                progress = p,
                translateFactor = if (reducedMotion) 1f else p,
                scrimAlpha = p,
                isVisible = p > 0.001f,
                isAnimating = false,
            )
        }
        val target = if (isOpen) 1f else 0f
        if (startMs == 0L) {
            progress = target
            return OverlaySample(
                progress = target,
                translateFactor = if (reducedMotion) 1f else target,
                scrimAlpha = target,
                isVisible = target > 0.001f,
                isAnimating = false,
            )
        }

        if (isOpen && springOnOpen && !reducedMotion) {
            val moving = openSpring.step(nowMs, reducedMotion = false)
            progress = openSpring.value
            if (!moving) {
                progress = 1f
                startMs = 0L
            }
            return OverlaySample(
                progress = progress.coerceIn(0f, 1f),
                translateFactor = progress,
                scrimAlpha = progress.coerceIn(0f, 1f),
                isVisible = isOpen || progress > 0.001f,
                isAnimating = moving,
            )
        }

        val duration = when {
            reducedMotion -> MotionSpec.REDUCED_FADE_MS
            isOpen -> MotionSpec.ENTER_MS
            else -> MotionSpec.EXIT_MS
        }.toFloat()
        val elapsed = (nowMs - startMs).coerceAtLeast(0L).toFloat()
        val raw = MotionSpec.clamp01(elapsed / duration)
        val eased = when {
            reducedMotion -> raw
            isOpen -> MotionSpec.easeOutCubic(raw)
            else -> MotionSpec.easeInCubic(raw)
        }
        progress = MotionSpec.lerp(from, target, eased)
        val animating = raw < 1f
        if (!animating) {
            progress = target
            startMs = 0L
        }
        return OverlaySample(
            progress = progress.coerceIn(0f, 1f),
            translateFactor = if (reducedMotion) 1f else progress.coerceIn(0f, 1f),
            scrimAlpha = progress.coerceIn(0f, 1f),
            isVisible = isOpen || progress > 0.001f,
            isAnimating = animating,
        )
    }
}

data class SharedSample(
    val active: Boolean,
    val eased: Float,
    val reverse: Boolean,
    val fadeOnly: Boolean,
)

/** Shared-element rect expansion (forward 240ms ease-out, reverse 155ms ease-in). */
class SharedElementMotion {
    var kind: String = ""
        private set
    var itemId: String = ""
        private set
    var imageUrl: String? = null
        private set
    var fromLeft: Float = 0f
        private set
    var fromTop: Float = 0f
        private set
    var fromRight: Float = 0f
        private set
    var fromBottom: Float = 0f
        private set
    var fromRadius: Float = 12f
        private set
    var reverse: Boolean = false
        private set
    private var startMs: Long = 0L
    private var active: Boolean = false

    fun hasOriginFor(expectedKind: String, expectedId: String?): Boolean =
        kind == expectedKind && !expectedId.isNullOrBlank() && itemId == expectedId && fromRight > fromLeft && fromBottom > fromTop

    fun startForward(
        kind: String,
        itemId: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        nowMs: Long,
        imageUrl: String? = null,
    ) {
        this.kind = kind
        this.itemId = itemId
        this.imageUrl = imageUrl
        this.fromLeft = left
        this.fromTop = top
        this.fromRight = right
        this.fromBottom = bottom
        this.fromRadius = radius
        this.reverse = false
        this.startMs = nowMs
        this.active = right > left && bottom > top
    }

    fun startReverse(nowMs: Long): Boolean {
        if (kind.isBlank() || fromRight <= fromLeft || fromBottom <= fromTop) return false
        reverse = true
        startMs = nowMs
        active = true
        return true
    }

    fun clear() {
        active = false
        reverse = false
        startMs = 0L
        kind = ""
        itemId = ""
        imageUrl = null
    }

    fun sample(nowMs: Long, reducedMotion: Boolean): SharedSample {
        if (!active || startMs == 0L) {
            return SharedSample(active = false, eased = if (reverse) 0f else 1f, reverse = reverse, fadeOnly = reducedMotion)
        }
        val duration = when {
            reducedMotion -> MotionSpec.REDUCED_FADE_MS
            reverse -> MotionSpec.SHARED_REVERSE_MS
            else -> MotionSpec.ENTER_MS
        }.toFloat()
        val raw = MotionSpec.clamp01((nowMs - startMs).coerceAtLeast(0L) / duration)
        val eased = when {
            reducedMotion -> if (reverse) 1f - raw else raw
            reverse -> 1f - MotionSpec.easeInCubic(raw)
            else -> MotionSpec.easeOutCubic(raw)
        }
        if (raw >= 1f) {
            active = false
            if (reverse) {
                kind = ""
                itemId = ""
                imageUrl = null
            }
            return SharedSample(active = false, eased = if (reverse) 0f else 1f, reverse = reverse, fadeOnly = reducedMotion)
        }
        return SharedSample(active = true, eased = eased, reverse = reverse, fadeOnly = reducedMotion)
    }

    fun interpolateRect(out: RectF, targetLeft: Float, targetTop: Float, targetRight: Float, targetBottom: Float, eased: Float) {
        out.set(
            MotionSpec.lerp(fromLeft, targetLeft, eased),
            MotionSpec.lerp(fromTop, targetTop, eased),
            MotionSpec.lerp(fromRight, targetRight, eased),
            MotionSpec.lerp(fromBottom, targetBottom, eased),
        )
    }
}

data class StaggerSample(
    val offsetY: Float,
    val alpha: Float,
    val isAnimating: Boolean,
)

/**
 * List/grid entrance stagger: 40ms step capped at first 8 items, 12dp slide + 220ms ease-out.
 * Triggered only on enter/new load (never on scroll).
 */
class StaggerMotion {
    private var startMs: Long = 0L
    var lastSignature: String = ""
        private set

    fun trigger(nowMs: Long, signature: String = "") {
        startMs = nowMs
        lastSignature = signature
    }

    fun triggerIfChanged(signature: String, nowMs: Long): Boolean {
        if (signature == lastSignature && startMs != 0L) return false
        lastSignature = signature
        startMs = nowMs
        return true
    }

    fun reset() {
        startMs = 0L
        lastSignature = ""
    }

    fun sample(index: Int, nowMs: Long, reducedMotion: Boolean): StaggerSample {
        if (startMs == 0L || index >= MotionSpec.STAGGER_CAP) {
            return StaggerSample(offsetY = 0f, alpha = 1f, isAnimating = false)
        }
        val clampedIdx = index.coerceAtLeast(0)
        val delay = if (reducedMotion) 0L else clampedIdx * MotionSpec.STAGGER_STEP_MS
        val duration = (if (reducedMotion) MotionSpec.REDUCED_FADE_MS else MotionSpec.STAGGER_DURATION_MS).toFloat()
        val elapsed = (nowMs - startMs - delay).toFloat()
        if (elapsed <= 0f) {
            return StaggerSample(
                offsetY = if (reducedMotion) 0f else MotionSpec.STAGGER_SLIDE_DP,
                alpha = 0f,
                isAnimating = true,
            )
        }
        val raw = MotionSpec.clamp01(elapsed / duration)
        if (raw >= 1f) {
            return StaggerSample(offsetY = 0f, alpha = 1f, isAnimating = false)
        }
        val eased = if (reducedMotion) raw else MotionSpec.easeOutCubic(raw)
        val dy = if (reducedMotion) 0f else MotionSpec.STAGGER_SLIDE_DP * (1f - eased)
        return StaggerSample(offsetY = dy, alpha = eased, isAnimating = true)
    }
}

data class LogicalRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

data class LayoutItemSample(
    val dx: Float,
    val dy: Float,
    val alpha: Float,
    val isAnimating: Boolean,
)

/**
 * Filter/category layout animation keyed by stable item ID.
 * Remaining items lerp prevRect -> targetRect (220ms ease-out);
 * exiting items fade out (150ms ease-in).
 */
class LayoutMotion {
    private val currentRects = LinkedHashMap<String, LogicalRect>()
    private var prevRects: Map<String, LogicalRect> = emptyMap()
    private val seenThisFrame = HashSet<String>()
    private var changeMs: Long = 0L
    private var active: Boolean = false

    fun beginFilterChange(nowMs: Long) {
        if (currentRects.isEmpty()) return
        prevRects = HashMap(currentRects)
        changeMs = nowMs
        active = true
    }

    fun beginFrame() {
        seenThisFrame.clear()
    }

    fun sampleItem(
        id: String,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
        nowMs: Long,
        reducedMotion: Boolean,
    ): LayoutItemSample {
        seenThisFrame.add(id)
        currentRects[id] = LogicalRect(targetLeft, targetTop, targetRight, targetBottom)
        if (!active || changeMs == 0L) {
            return LayoutItemSample(0f, 0f, 1f, false)
        }
        val elapsed = (nowMs - changeMs).coerceAtLeast(0L).toFloat()
        val duration = (if (reducedMotion) MotionSpec.REDUCED_FADE_MS else MotionSpec.LAYOUT_MOVE_MS).toFloat()
        val raw = MotionSpec.clamp01(elapsed / duration)
        if (raw >= 1f) {
            return LayoutItemSample(0f, 0f, 1f, false)
        }
        val eased = if (reducedMotion) raw else MotionSpec.easeOutCubic(raw)
        val prev = prevRects[id]
        if (prev == null) {
            // Newly revealed item fades in smoothly.
            return LayoutItemSample(0f, 0f, eased, true)
        }
        if (reducedMotion) {
            return LayoutItemSample(0f, 0f, 1f, false)
        }
        val dx = (prev.left - targetLeft) * (1f - eased)
        val dy = (prev.top - targetTop) * (1f - eased)
        return LayoutItemSample(dx, dy, 1f, true)
    }

    /** Returns exiting rects still fading out, plus their current alpha (0..1). */
    fun exitingSlots(nowMs: Long, out: MutableList<LogicalRect>): Float {
        out.clear()
        if (!active || changeMs == 0L || prevRects.isEmpty()) return 0f
        val elapsed = (nowMs - changeMs).coerceAtLeast(0L).toFloat()
        val raw = MotionSpec.clamp01(elapsed / MotionSpec.LAYOUT_EXIT_MS.toFloat())
        if (raw >= 1f) return 0f
        for ((id, rect) in prevRects) {
            if (id !in seenThisFrame) out.add(rect)
        }
        return if (out.isEmpty()) 0f else (1f - MotionSpec.easeInCubic(raw))
    }

    fun endFrame(nowMs: Long, reducedMotion: Boolean): Boolean {
        // Prune removed items from currentRects so future snapshots stay accurate.
        val it = currentRects.keys.iterator()
        while (it.hasNext()) {
            if (it.next() !in seenThisFrame) it.remove()
        }
        if (!active || changeMs == 0L) return false
        val duration = if (reducedMotion) MotionSpec.REDUCED_FADE_MS else MotionSpec.LAYOUT_MOVE_MS
        if (nowMs - changeMs >= duration) {
            active = false
            prevRects = emptyMap()
            changeMs = 0L
            return false
        }
        return true
    }

    fun clear() {
        currentRects.clear()
        prevRects = emptyMap()
        seenThisFrame.clear()
        changeMs = 0L
        active = false
    }
}

enum class MorphPhase { IDLE, LOADING, SUCCESS, ERROR }

data class MorphSample(
    val phase: MorphPhase,
    val widthFactor: Float,
    val spinDeg: Float,
    val checkProgress: Float,
    val confirmAlpha: Float,
    val isAnimating: Boolean,
)

/** In-place CTA morph: full pill -> compact spinner -> kit.success checkmark + text (or morph back on error). */
class MorphCtaMotion {
    var phase: MorphPhase = MorphPhase.IDLE
        private set
    var confirmText: String = ""
        private set
    private var phaseStartMs: Long = 0L

    fun setLoading(nowMs: Long) {
        if (phase == MorphPhase.LOADING) return
        phase = MorphPhase.LOADING
        phaseStartMs = nowMs
    }

    fun setSuccess(label: String, nowMs: Long) {
        phase = MorphPhase.SUCCESS
        confirmText = label
        phaseStartMs = nowMs
    }

    fun setError(nowMs: Long) {
        phase = MorphPhase.ERROR
        phaseStartMs = nowMs
    }

    fun reset() {
        phase = MorphPhase.IDLE
        confirmText = ""
        phaseStartMs = 0L
    }

    fun sample(nowMs: Long, reducedMotion: Boolean): MorphSample {
        if (phase == MorphPhase.IDLE) {
            return MorphSample(MorphPhase.IDLE, 1f, 0f, 0f, 0f, false)
        }
        val elapsed = (nowMs - phaseStartMs).coerceAtLeast(0L)
        return when (phase) {
            MorphPhase.IDLE -> MorphSample(MorphPhase.IDLE, 1f, 0f, 0f, 0f, false)
            MorphPhase.LOADING -> {
                val morphRaw = MotionSpec.clamp01(elapsed / MotionSpec.MORPH_MS.toFloat())
                val widthFactor = if (reducedMotion) 1f else 1f - MotionSpec.easeOutCubic(morphRaw)
                val spinDeg = if (reducedMotion) 0f else ((elapsed % 760L) / 760f) * 360f
                MorphSample(
                    phase = MorphPhase.LOADING,
                    widthFactor = widthFactor,
                    spinDeg = spinDeg,
                    checkProgress = 0f,
                    confirmAlpha = 0f,
                    isAnimating = !reducedMotion,
                )
            }
            MorphPhase.SUCCESS -> {
                val expandRaw = MotionSpec.clamp01(elapsed / MotionSpec.MORPH_MS.toFloat())
                val widthFactor = if (reducedMotion) 1f else MotionSpec.easeOutCubic(expandRaw)
                val checkRaw = MotionSpec.clamp01((elapsed - 40L).coerceAtLeast(0L) / 180f)
                val checkProgress = if (reducedMotion) 1f else MotionSpec.easeOutCubic(checkRaw)
                val textRaw = MotionSpec.clamp01((elapsed - 110L).coerceAtLeast(0L) / 140f)
                val confirmAlpha = if (reducedMotion) 1f else MotionSpec.easeOutCubic(textRaw)
                val animating = !reducedMotion && (expandRaw < 1f || checkRaw < 1f || textRaw < 1f)
                MorphSample(
                    phase = MorphPhase.SUCCESS,
                    widthFactor = widthFactor,
                    spinDeg = 0f,
                    checkProgress = checkProgress,
                    confirmAlpha = confirmAlpha,
                    isAnimating = animating,
                )
            }
            MorphPhase.ERROR -> {
                val revertRaw = MotionSpec.clamp01(elapsed / MotionSpec.MORPH_MS.toFloat())
                if (revertRaw >= 1f || reducedMotion) {
                    phase = MorphPhase.IDLE
                    phaseStartMs = 0L
                    MorphSample(MorphPhase.IDLE, 1f, 0f, 0f, 0f, false)
                } else {
                    MorphSample(
                        phase = MorphPhase.ERROR,
                        widthFactor = MotionSpec.easeOutCubic(revertRaw),
                        spinDeg = 0f,
                        checkProgress = 0f,
                        confirmAlpha = 0f,
                        isAnimating = true,
                    )
                }
            }
        }
    }
}

data class RollingSample(
    val prevText: String,
    val currentText: String,
    val progress: Float,
    val direction: Int,
    val isAnimating: Boolean,
)

/** Per-key vertical rolling number state (snaps immediately under reduced motion). */
class RollingNumberMotion {
    private class Entry(
        var prevValue: Long,
        var currentValue: Long,
        var prevText: String,
        var currentText: String,
        var changedAt: Long,
        var direction: Int,
    )

    private val entries = HashMap<String, Entry>()

    fun update(
        key: String,
        value: Long,
        formatted: String,
        nowMs: Long,
        reducedMotion: Boolean,
    ): RollingSample {
        val existing = entries[key]
        if (existing == null) {
            entries[key] = Entry(value, value, formatted, formatted, 0L, 1)
            return RollingSample(formatted, formatted, 1f, 1, false)
        }
        if (existing.currentText != formatted) {
            if (reducedMotion) {
                existing.prevValue = value
                existing.currentValue = value
                existing.prevText = formatted
                existing.currentText = formatted
                existing.changedAt = 0L
                return RollingSample(formatted, formatted, 1f, 1, false)
            }
            existing.direction = if (value >= existing.currentValue) 1 else -1
            existing.prevValue = existing.currentValue
            existing.currentValue = value
            existing.prevText = existing.currentText
            existing.currentText = formatted
            existing.changedAt = nowMs
        }
        if (existing.changedAt == 0L || reducedMotion) {
            existing.prevText = existing.currentText
            existing.changedAt = 0L
            return RollingSample(existing.currentText, existing.currentText, 1f, existing.direction, false)
        }
        val raw = MotionSpec.clamp01((nowMs - existing.changedAt).coerceAtLeast(0L) / MotionSpec.ROLLING_MS.toFloat())
        if (raw >= 1f) {
            existing.prevText = existing.currentText
            existing.changedAt = 0L
            return RollingSample(existing.currentText, existing.currentText, 1f, existing.direction, false)
        }
        return RollingSample(
            prevText = existing.prevText,
            currentText = existing.currentText,
            progress = MotionSpec.easeOutCubic(raw),
            direction = existing.direction,
            isAnimating = true,
        )
    }

    fun clear() {
        entries.clear()
    }
}

/**
 * View-owned container holding all motion states + pre-allocated Canvas drawing objects.
 * Keeps `onDraw` allocation-free and stops `postInvalidateOnAnimation()` once settled.
 */
class MotionKit {
    val sharedElement = SharedElementMotion()
    val pullRefreshSpring = Spring1D(initial = 0f, stiffness = 320f, damping = 26f, epsilon = 0.25f, velocityEpsilon = 1f)
    val pressScaleSpring = Spring1D(initial = 1f, stiffness = 520f, damping = 32f, epsilon = 0.002f, velocityEpsilon = 0.02f)
    val onboardSpring = Spring1D(initial = 0f, stiffness = 260f, damping = 26f, epsilon = 0.002f, velocityEpsilon = 0.02f)
    var onboardReducedFadeAt: Long = 0L
    var pressScaleKey: String? = null
    val switchSprings = HashMap<String, Spring1D>()
    val expandSprings = HashMap<String, Spring1D>()

    val ratingsSheet = OverlayMotion(springOnOpen = true)
    val adminNotifSheet = OverlayMotion(springOnOpen = true)
    val variantSheet = OverlayMotion(springOnOpen = false)

    val homeStagger = StaggerMotion()
    val exploreStagger = StaggerMotion()
    val buyerOrdersStagger = StaggerMotion()
    val sellerDashboardStagger = StaggerMotion()
    val buyerNotifStagger = StaggerMotion()

    val homeLayout = LayoutMotion()
    val exploreLayout = LayoutMotion()
    val sellerLayout = LayoutMotion()
    val buyerNotifLayout = LayoutMotion()

    val checkoutMorph = MorphCtaMotion()
    val paymentMorph = MorphCtaMotion()
    val adminStatusMorph = MorphCtaMotion()

    val rolling = RollingNumberMotion()
    internal val activeOrderBar = com.jajanin.app.core.ui.components.ActiveOrderBarMotion()

    // Reusable Canvas primitives (never allocated inside onDraw)
    val scratchRect = RectF()
    val scratchRect2 = RectF()
    val scratchPath = Path()
    val scratchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val scratchTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val scratchExiting = ArrayList<LogicalRect>(16)

    // Frame animation flag set during onDraw and drained once at end of onDraw
    var needsNextFrame: Boolean = false

    fun beginFrame() {
        needsNextFrame = false
    }

    fun requestFrameIf(active: Boolean) {
        if (active) needsNextFrame = true
    }

    fun switchProgress(key: String, checked: Boolean, nowMs: Long, reducedMotion: Boolean): Float {
        val target = if (checked) 1f else 0f
        val spring = switchSprings.getOrPut(key) { Spring1D(initial = target, stiffness = 460f, damping = 30f) }
        if (abs(spring.target - target) > 0.001f) {
            spring.setTarget(target, nowMs, reducedMotion)
        }
        requestFrameIf(spring.step(nowMs, reducedMotion))
        return spring.value.coerceIn(0f, 1f)
    }

    fun expandProgress(key: String, expanded: Boolean, nowMs: Long, reducedMotion: Boolean): Float {
        val target = if (expanded) 1f else 0f
        val spring = expandSprings.getOrPut(key) { Spring1D(initial = target, stiffness = 340f, damping = 28f) }
        if (abs(spring.target - target) > 0.001f) {
            spring.setTarget(target, nowMs, reducedMotion)
        }
        requestFrameIf(spring.step(nowMs, reducedMotion))
        return spring.value.coerceIn(0f, 1.05f)
    }

    fun onPressKeyChanged(newKey: String?, nowMs: Long, reducedMotion: Boolean) {
        if (newKey != null) {
            pressScaleKey = newKey
            pressScaleSpring.setTarget(0.97f, nowMs, reducedMotion)
        } else if (pressScaleKey != null) {
            pressScaleSpring.setTarget(1f, nowMs, reducedMotion)
        }
    }

    fun currentPressScale(key: String, nowMs: Long, reducedMotion: Boolean): Float {
        if (pressScaleKey != key) return 1f
        val moving = pressScaleSpring.step(nowMs, reducedMotion)
        requestFrameIf(moving)
        if (!moving && pressScaleSpring.target >= 0.999f) {
            pressScaleKey = null
            return 1f
        }
        return pressScaleSpring.value.coerceIn(0.94f, 1.02f)
    }

    /**
     * Draws a fixed-width digit rolling number without allocating Paint/RectF.
     * Supports left or right alignment; rolls only digits that actually changed.
     */
    fun drawRollingText(
        c: Canvas,
        key: String,
        value: Long,
        formatted: String,
        x: Float,
        baselineY: Float,
        textSize: Float,
        color: Int,
        bold: Boolean,
        nowMs: Long,
        reducedMotion: Boolean,
        alignRight: Boolean = false,
    ) {
        val sample = rolling.update(key, value, formatted, nowMs, reducedMotion)
        requestFrameIf(sample.isAnimating)

        val p = scratchTextPaint
        p.reset()
        p.isAntiAlias = true
        p.color = color
        p.textSize = textSize
        p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT

        if (!sample.isAnimating || reducedMotion) {
            val drawX = if (alignRight) x - p.measureText(sample.currentText) else x
            c.drawText(sample.currentText, drawX, baselineY, p)
            return
        }

        val digitW = p.measureText("0")
        val cur = sample.currentText
        val prev = sample.prevText
        var totalW = 0f
        for (i in cur.indices) {
            totalW += if (cur[i] in '0'..'9') digitW else p.measureText(cur, i, i + 1)
        }
        val startX = if (alignRight) x - totalW else x
        val slotH = textSize * 1.25f
        val baseAlpha = Color.alpha(color)

        val save = c.save()
        scratchRect.set(startX - 4f, baselineY - textSize * 1.05f, startX + totalW + 4f, baselineY + textSize * 0.32f)
        c.clipRect(scratchRect)

        var cx = startX
        val lenCur = cur.length
        val lenPrev = prev.length
        for (i in 0 until lenCur) {
            val ch = cur[i]
            val isDigit = ch in '0'..'9'
            val cw = if (isDigit) digitW else p.measureText(cur, i, i + 1)
            val fromRight = lenCur - 1 - i
            val prevIdx = lenPrev - 1 - fromRight
            val oldCh = if (prevIdx in 0 until lenPrev) prev[prevIdx] else ' '

            if (!isDigit || oldCh == ch) {
                p.alpha = baseAlpha
                val glyphOffset = if (isDigit) (cw - p.measureText(cur, i, i + 1)) * 0.5f else 0f
                c.drawText(cur, i, i + 1, cx + glyphOffset, baselineY, p)
            } else {
                val dir = sample.direction.toFloat()
                val prog = sample.progress
                // Outgoing old digit
                if (oldCh != ' ') {
                    val oldW = p.measureText(prev, prevIdx, prevIdx + 1)
                    val oldOff = (cw - oldW) * 0.5f
                    p.alpha = (baseAlpha * (1f - prog)).roundToInt().coerceIn(0, 255)
                    c.drawText(prev, prevIdx, prevIdx + 1, cx + oldOff, baselineY - dir * slotH * prog, p)
                }
                // Incoming new digit
                val newW = p.measureText(cur, i, i + 1)
                val newOff = (cw - newW) * 0.5f
                p.alpha = (baseAlpha * prog).roundToInt().coerceIn(0, 255)
                c.drawText(cur, i, i + 1, cx + newOff, baselineY + dir * slotH * (1f - prog), p)
            }
            cx += cw
        }
        c.restoreToCount(save)
    }

    /**
     * Draws an in-place morphing CTA pill:
     * IDLE -> full pill; LOADING -> compact pill with rotating arc;
     * SUCCESS -> kit.success pill with animated checkmark + confirmation text;
     * ERROR -> smoothly morphs back to full pill.
     */
    internal fun drawMorphCta(
        c: Canvas,
        kit: DrawKit,
        targetRect: RectF,
        idleLabel: String,
        idleFill: Int,
        state: MorphCtaMotion,
        nowMs: Long,
        reducedMotion: Boolean,
        cornerRadius: Float = 14f,
        textSize: Float = 14f,
        idleTextColor: Int = Color.WHITE,
        loadingLabel: String = "Memproses...",
    ) {
        val sample = state.sample(nowMs, reducedMotion)
        requestFrameIf(sample.isAnimating)

        val fullW = targetRect.width()
        val h = targetRect.height()
        val compactW = max(h, 48f)
        val drawW = MotionSpec.lerp(compactW, fullW, sample.widthFactor)
        val cx = targetRect.centerX()
        val cy = targetRect.centerY()
        scratchRect.set(cx - drawW * 0.5f, targetRect.top, cx + drawW * 0.5f, targetRect.bottom)
        val radius = MotionSpec.lerp(h * 0.5f, cornerRadius, sample.widthFactor)

        val fill = when (sample.phase) {
            MorphPhase.SUCCESS -> kit.success
            MorphPhase.LOADING -> idleFill
            MorphPhase.IDLE, MorphPhase.ERROR -> idleFill
        }
        kit.rounded(c, scratchRect, fill, radius)

        when (sample.phase) {
            MorphPhase.IDLE, MorphPhase.ERROR -> {
                if (sample.widthFactor > 0.55f) {
                    val alpha = (((sample.widthFactor - 0.55f) / 0.45f).coerceIn(0f, 1f) * 255f).roundToInt()
                    val color = Color.argb(alpha, Color.red(idleTextColor), Color.green(idleTextColor), Color.blue(idleTextColor))
                    kit.centerText(c, idleLabel, scratchRect, textSize, color, true)
                }
            }
            MorphPhase.LOADING -> {
                if (reducedMotion) {
                    kit.centerText(c, loadingLabel, scratchRect, textSize, idleTextColor, true)
                } else {
                    val r = (h * 0.23f).coerceIn(8f, 12f)
                    scratchRect2.set(cx - r, cy - r, cx + r, cy + r)
                    val p = scratchPaint
                    p.reset()
                    p.isAntiAlias = true
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 2.6f
                    p.strokeCap = Paint.Cap.ROUND
                    p.color = Color.argb(72, Color.red(idleTextColor), Color.green(idleTextColor), Color.blue(idleTextColor))
                    c.drawArc(scratchRect2, 0f, 360f, false, p)
                    p.color = idleTextColor
                    c.drawArc(scratchRect2, sample.spinDeg, 108f, false, p)
                }
            }
            MorphPhase.SUCCESS -> {
                val msg = state.confirmText.ifBlank { "Berhasil" }
                val textW = kit.measure(msg, textSize, true)
                val iconW = 18f
                val gap = 7f
                val contentLeft = cx - (iconW + gap + textW) * 0.5f

                // Animated checkmark
                val ix = contentLeft + iconW * 0.5f
                val prog = sample.checkProgress
                val p = scratchPaint
                p.reset()
                p.isAntiAlias = true
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2.6f
                p.strokeCap = Paint.Cap.ROUND
                p.strokeJoin = Paint.Join.ROUND
                p.color = Color.WHITE

                val x1 = ix - 6.5f
                val y1 = cy + 0.5f
                val x2 = ix - 1.5f
                val y2 = cy + 5.5f
                val x3 = ix + 7.5f
                val y3 = cy - 5.5f
                scratchPath.reset()
                scratchPath.moveTo(x1, y1)
                if (prog <= 0.45f) {
                    val seg = (prog / 0.45f).coerceIn(0f, 1f)
                    scratchPath.lineTo(MotionSpec.lerp(x1, x2, seg), MotionSpec.lerp(y1, y2, seg))
                } else {
                    scratchPath.lineTo(x2, y2)
                    val seg = ((prog - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    scratchPath.lineTo(MotionSpec.lerp(x2, x3, seg), MotionSpec.lerp(y2, y3, seg))
                }
                c.drawPath(scratchPath, p)

                val textAlpha = (sample.confirmAlpha * 255f).roundToInt().coerceIn(0, 255)
                if (textAlpha > 4) {
                    val tc = Color.argb(textAlpha, 255, 255, 255)
                    kit.text(c, msg, contentLeft + iconW + gap, cy + textSize * 0.35f, textSize, tc, true)
                }
            }
        }
    }

    /** Draws a fading ghost card shell for items exiting during a layout filter change. */
    internal fun drawExitingGhosts(
        c: Canvas,
        kit: DrawKit,
        scrollOffsetY: Float,
        radius: Float,
        alpha: Float,
        fillColor: Int = kit.card,
        borderColor: Int? = kit.border,
    ) {
        if (alpha <= 0.01f || scratchExiting.isEmpty()) return
        val a = (alpha * 255f).roundToInt().coerceIn(0, 255)
        val save = c.saveLayerAlpha(null, a)
        for (i in 0 until scratchExiting.size) {
            val r = scratchExiting[i]
            scratchRect.set(r.left, r.top + scrollOffsetY, r.right, r.bottom + scrollOffsetY)
            kit.rounded(c, scratchRect, fillColor, radius, borderColor)
        }
        c.restoreToCount(save)
    }

    /** Clears transient screen states on logout / user switch. */
    fun resetTransient() {
        sharedElement.clear()
        ratingsSheet.snapClosed()
        adminNotifSheet.snapClosed()
        variantSheet.snapClosed()
        homeStagger.reset()
        exploreStagger.reset()
        buyerOrdersStagger.reset()
        sellerDashboardStagger.reset()
        buyerNotifStagger.reset()
        homeLayout.clear()
        exploreLayout.clear()
        sellerLayout.clear()
        buyerNotifLayout.clear()
        checkoutMorph.reset()
        paymentMorph.reset()
        adminStatusMorph.reset()
        rolling.clear()
        activeOrderBar.reset()
        pressScaleKey = null
        pressScaleSpring.snap(1f)
        pullRefreshSpring.snap(0f)
        onboardSpring.snap(0f)
        onboardReducedFadeAt = 0L
    }
}
