package com.jajanin.app.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionKitTest {

    @Test
    fun easingCurvesRespectBoundariesAndMonotonicity() {
        assertEquals(0f, MotionSpec.easeOutCubic(-0.2f), 1e-4f)
        assertEquals(1f, MotionSpec.easeOutCubic(1.5f), 1e-4f)
        assertTrue(MotionSpec.easeOutCubic(0.5f) > 0.5f)
        assertTrue(MotionSpec.easeInCubic(0.5f) < 0.5f)
        assertEquals(15f, MotionSpec.lerp(10f, 20f, 0.5f), 1e-4f)
    }

    @Test
    fun springSettlesCleanlyAndSnapsUnderReducedMotion() {
        val spring = Spring1D(initial = 0f, stiffness = 380f, damping = 30f)
        spring.setTarget(1f, nowMs = 1000L, reducedMotion = false)
        assertFalse(spring.isSettled)

        var now = 1000L
        var moving = true
        var steps = 0
        while (moving && steps < 120) {
            now += 16L
            moving = spring.step(now, reducedMotion = false)
            steps++
        }
        assertFalse("Spring must stop animating once settled", moving)
        assertTrue(spring.isSettled)
        assertEquals(1f, spring.value, 1e-3f)

        // Reduced motion snaps immediately with zero frames
        spring.setTarget(0f, nowMs = now, reducedMotion = true)
        assertTrue(spring.isSettled)
        assertEquals(0f, spring.value, 1e-4f)
        assertFalse(spring.step(now + 16L, reducedMotion = true))
    }

    @Test
    fun staggerCapsAtFirstEightItemsAndRespectsReducedMotion() {
        val stagger = StaggerMotion()
        stagger.trigger(nowMs = 1000L, signature = "load")

        // Item 0 starts immediately; item 7 waits 7 * 40 = 280ms
        val item0Mid = stagger.sample(index = 0, nowMs = 1110L, reducedMotion = false)
        assertTrue(item0Mid.isAnimating)
        assertTrue(item0Mid.alpha in 0.5f..0.95f)
        assertTrue(item0Mid.offsetY in 0.5f..11.5f)

        val item7BeforeDelay = stagger.sample(index = 7, nowMs = 1200L, reducedMotion = false)
        assertTrue(item7BeforeDelay.isAnimating)
        assertEquals(0f, item7BeforeDelay.alpha, 1e-4f)
        assertEquals(MotionSpec.STAGGER_SLIDE_DP, item7BeforeDelay.offsetY, 1e-4f)

        // Item 8 (>= STAGGER_CAP) does not stagger or keep animating
        val item8 = stagger.sample(index = 8, nowMs = 1010L, reducedMotion = false)
        assertFalse(item8.isAnimating)
        assertEquals(1f, item8.alpha, 1e-4f)
        assertEquals(0f, item8.offsetY, 1e-4f)

        // Under reduced motion: zero spatial offset and 150ms opacity fade
        val reducedMid = stagger.sample(index = 3, nowMs = 1075L, reducedMotion = true)
        assertEquals(0f, reducedMid.offsetY, 1e-4f)
        assertEquals(0.5f, reducedMid.alpha, 0.02f)
        val reducedEnd = stagger.sample(index = 3, nowMs = 1160L, reducedMotion = true)
        assertFalse(reducedEnd.isAnimating)
        assertEquals(1f, reducedEnd.alpha, 1e-4f)
    }

    @Test
    fun layoutMotionInterpolatesRemainingAndFadesExiting() {
        val layout = LayoutMotion()
        layout.beginFrame()
        layout.sampleItem("a", 0f, 0f, 100f, 80f, nowMs = 1000L, reducedMotion = false)
        layout.sampleItem("b", 0f, 90f, 100f, 170f, nowMs = 1000L, reducedMotion = false)
        layout.endFrame(1000L, reducedMotion = false)

        // Filter removes "a", so "b" shifts up from y=90 -> y=0
        layout.beginFilterChange(nowMs = 2000L)
        layout.beginFrame()
        val midB = layout.sampleItem("b", 0f, 0f, 100f, 80f, nowMs = 2110L, reducedMotion = false)
        assertTrue(midB.isAnimating)
        assertTrue("Item b should interpolate downward from old y=90 toward target y=0", midB.dy > 0f && midB.dy < 90f)

        val exiting = ArrayList<LogicalRect>()
        val exitAlphaMid = layout.exitingSlots(nowMs = 2075L, out = exiting)
        assertEquals(1, exiting.size)
        assertTrue(exitAlphaMid in 0.1f..0.99f)

        // Exiting fades completely at 150ms, layout move settles at 220ms
        assertEquals(0f, layout.exitingSlots(nowMs = 2160L, out = exiting), 1e-4f)
        val endB = layout.sampleItem("b", 0f, 0f, 100f, 80f, nowMs = 2230L, reducedMotion = false)
        assertFalse(endB.isAnimating)
        assertEquals(0f, endB.dy, 1e-4f)
        assertFalse(layout.endFrame(2230L, reducedMotion = false))

        // Reduced motion skips spatial dx/dy lerp
        layout.beginFilterChange(nowMs = 3000L)
        layout.beginFrame()
        val reducedB = layout.sampleItem("b", 0f, 50f, 100f, 130f, nowMs = 3050L, reducedMotion = true)
        assertEquals(0f, reducedB.dy, 1e-4f)
    }

    @Test
    fun overlayExitsFasterThanEnterAndReducedMotionDisablesSlide() {
        val overlay = OverlayMotion(springOnOpen = false)
        overlay.setOpen(true, nowMs = 1000L, reducedMotion = false)
        assertTrue(overlay.sample(1120L, reducedMotion = false).isAnimating)
        val opened = overlay.sample(1250L, reducedMotion = false)
        assertFalse(opened.isAnimating)
        assertEquals(1f, opened.progress, 1e-4f)

        // Exit completes in 150ms (< 240ms enter)
        overlay.setOpen(false, nowMs = 2000L, reducedMotion = false)
        assertTrue(overlay.sample(2075L, reducedMotion = false).isAnimating)
        val closed = overlay.sample(2155L, reducedMotion = false)
        assertFalse(closed.isAnimating)
        assertFalse(closed.isVisible)
        assertEquals(0f, closed.scrimAlpha, 1e-4f)

        // Under reduced motion, translateFactor stays 1f (opacity fade only)
        overlay.setOpen(true, nowMs = 3000L, reducedMotion = true)
        val reducedSample = overlay.sample(3075L, reducedMotion = true)
        assertEquals(1f, reducedSample.translateFactor, 1e-4f)
        assertEquals(0.5f, reducedSample.scrimAlpha, 0.02f)
    }

    @Test
    fun sharedElementMorphAndRollingRespectReducedMotion() {
        // Shared element reverse completes in 155ms (150-160ms)
        val shared = SharedElementMotion()
        shared.startForward("product", "p1", 10f, 20f, 180f, 160f, 12f, nowMs = 1000L)
        assertTrue(shared.sample(1120L, reducedMotion = false).active)
        assertFalse(shared.sample(1250L, reducedMotion = false).active)
        assertTrue(shared.startReverse(nowMs = 2000L))
        assertTrue(shared.sample(2080L, reducedMotion = false).active)
        assertFalse(shared.sample(2160L, reducedMotion = false).active)

        // Morph CTA transitions: LOADING -> SUCCESS -> ERROR -> IDLE
        val morph = MorphCtaMotion()
        morph.setLoading(nowMs = 1000L)
        assertEquals(MorphPhase.LOADING, morph.sample(1100L, false).phase)
        morph.setSuccess("Berhasil", nowMs = 1200L)
        val succEnd = morph.sample(1500L, false)
        assertEquals(MorphPhase.SUCCESS, succEnd.phase)
        assertEquals(1f, succEnd.checkProgress, 1e-4f)
        assertFalse(succEnd.isAnimating)
        morph.setError(nowMs = 2000L)
        assertEquals(MorphPhase.IDLE, morph.sample(2200L, false).phase)

        // Rolling numbers animate normally and snap immediately under reduced motion
        val rolling = RollingNumberMotion()
        rolling.update("price", 10000L, "Rp 10.000", nowMs = 1000L, reducedMotion = false)
        val mid = rolling.update("price", 20000L, "Rp 20.000", nowMs = 1050L, reducedMotion = false)
        assertTrue(mid.isAnimating)
        assertEquals(1, mid.direction)
        val reduced = rolling.update("price", 30000L, "Rp 30.000", nowMs = 1100L, reducedMotion = true)
        assertFalse(reduced.isAnimating)
        assertEquals("Rp 30.000", reduced.currentText)
    }

    @Test
    fun onboardingCarouselMathClampsOverscrollAndMorphsDots() {
        val math = com.jajanin.app.feature.onboarding.OnboardingCarouselMath
        // Dragging left (negative dx) moves forward toward next slide; edges clamp to +/-0.35
        assertEquals(0.5f, math.dragPosition(page = 0, dragPx = -195f, pageWidth = 390f, pageCount = 4), 1e-3f)
        assertEquals(-math.EDGE_OVERSCROLL, math.dragPosition(page = 0, dragPx = 300f, pageWidth = 390f, pageCount = 4), 1e-3f)
        assertEquals(3f + math.EDGE_OVERSCROLL, math.dragPosition(page = 3, dragPx = -300f, pageWidth = 390f, pageCount = 4), 1e-3f)

        // Halfway between page 1 and 2, both adjacent dots share 0.5 weight & midpoint width
        assertEquals(0.5f, math.dotWeight(1, 1.5f), 1e-4f)
        assertEquals(0.5f, math.dotWeight(2, 1.5f), 1e-4f)
        assertEquals(0f, math.dotWeight(0, 1.5f), 1e-4f)
        val midW = (math.DOT_IDLE_W + math.DOT_ACTIVE_W) * 0.5f
        assertEquals(midW, math.dotWidth(1, 1.5f), 1e-3f)
        assertEquals(math.DOT_ACTIVE_W, math.dotWidth(2, 2f), 1e-3f)
    }
}
