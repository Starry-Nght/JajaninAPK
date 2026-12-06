package com.jajanin.app.core.ui

import com.jajanin.app.core.navigation.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying scroll clamping and vertical/pull-to-refresh gesture
 * recovery so screens like Home never deadlock when content shrinks.
 */
class ScrollBoundsHelperTest {

    @Test
    fun maxVerticalScroll_returnsZeroWhenSingleItemContentFitsViewport() {
        val max = ScrollBoundsHelper.maxVerticalScroll(
            contentHeight = 460f,
            viewportHeight = 844f,
            navBottomPad = 82f,
        )
        assertEquals(0f, max, 0.001f)
    }

    @Test
    fun clampScroll_recoversStaleOffsetWhenMaxScrollDropsToZero() {
        assertEquals(0f, ScrollBoundsHelper.clampScroll(220f, 0f), 0.001f)
        assertEquals(120f, ScrollBoundsHelper.clampScroll(220f, 120f), 0.001f)
        assertEquals(0f, ScrollBoundsHelper.clampScroll(-18f, 120f), 0.001f)
        assertEquals(0f, ScrollBoundsHelper.clampScroll(Float.NaN, 120f), 0.001f)
    }

    @Test
    fun canStartVerticalGesture_doesNotDeadlockWhenStuckAboveZeroOnShortHome() {
        // Reproduces Home having maxScroll == 0 while scroll was stranded > 0.
        assertTrue(
            ScrollBoundsHelper.canStartVerticalGesture(
                scrollable = true,
                maxScroll = 0f,
                currentScroll = 180f,
                dy = 24f,
                sheetOpen = false,
                canPullRefresh = true,
            ),
        )
        assertTrue(
            ScrollBoundsHelper.canStartVerticalGesture(
                scrollable = true,
                maxScroll = 0f,
                currentScroll = 180f,
                dy = -24f,
                sheetOpen = false,
                canPullRefresh = true,
            ),
        )
    }

    @Test
    fun canStartVerticalGesture_handlesPullRefreshAndAtTopGuards() {
        // Pull down at top on Home starts vertical pull-to-refresh gesture.
        assertTrue(
            ScrollBoundsHelper.canStartVerticalGesture(
                scrollable = true,
                maxScroll = 0f,
                currentScroll = 0f,
                dy = 20f,
                sheetOpen = false,
                canPullRefresh = true,
            ),
        )
        // Dragging up when already at top of non-overflowing page should not hijack swipe.
        assertFalse(
            ScrollBoundsHelper.canStartVerticalGesture(
                scrollable = true,
                maxScroll = 0f,
                currentScroll = 0f,
                dy = -20f,
                sheetOpen = false,
                canPullRefresh = true,
            ),
        )
        // Non-scrollable static pages never start vertical gestures.
        assertFalse(
            ScrollBoundsHelper.canStartVerticalGesture(
                scrollable = false,
                maxScroll = 200f,
                currentScroll = 50f,
                dy = 20f,
                sheetOpen = false,
                canPullRefresh = true,
            ),
        )
    }

    @Test
    fun applyVerticalDrag_recoversToZeroThenEngagesPullToRefresh() {
        val recovered = ScrollBoundsHelper.applyVerticalDrag(
            currentScroll = 180f,
            currentPullRefreshDragY = 0f,
            maxScroll = 0f,
            deltaY = 24f,
            canPullRefresh = true,
        )
        assertEquals(0f, recovered.nextScroll, 0.001f)
        assertEquals(0f, recovered.nextPullRefreshDragY, 0.001f)

        val pulling = ScrollBoundsHelper.applyVerticalDrag(
            currentScroll = recovered.nextScroll,
            currentPullRefreshDragY = recovered.nextPullRefreshDragY,
            maxScroll = 0f,
            deltaY = 50f,
            canPullRefresh = true,
        )
        assertEquals(0f, pulling.nextScroll, 0.001f)
        assertEquals(29f, pulling.nextPullRefreshDragY, 0.001f)

        val capped = ScrollBoundsHelper.applyVerticalDrag(
            currentScroll = 0f,
            currentPullRefreshDragY = 70f,
            maxScroll = 0f,
            deltaY = 100f,
            canPullRefresh = true,
        )
        assertEquals(84f, capped.nextPullRefreshDragY, 0.001f)
    }

    @Test
    fun isScrollableScreen_coversScrollableTabsAndExcludesStaticScreens() {
        assertTrue(ScrollBoundsHelper.isScrollableScreen(Screen.HOME))
        assertTrue(ScrollBoundsHelper.isScrollableScreen(Screen.EXPLORE))
        assertTrue(ScrollBoundsHelper.isScrollableScreen(Screen.CHAT_LIST))
        assertTrue(ScrollBoundsHelper.isScrollableScreen(Screen.ADMIN))
        assertTrue(ScrollBoundsHelper.isScrollableScreen(Screen.DEV))
        assertFalse(ScrollBoundsHelper.isScrollableScreen(Screen.WELCOME))
        assertFalse(ScrollBoundsHelper.isScrollableScreen(Screen.ONBOARD))
        assertFalse(ScrollBoundsHelper.isScrollableScreen(Screen.ABOUT))
        assertFalse(ScrollBoundsHelper.isScrollableScreen(Screen.INFO))
    }
}
