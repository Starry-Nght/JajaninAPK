package com.jajanin.app.core.ui

import com.jajanin.app.core.navigation.Screen

/**
 * Pure vertical scroll bounds and pull-to-refresh eligibility rules shared
 * between [com.jajanin.app.JajaninView] and JVM unit tests.
 */
internal object ScrollBoundsHelper {
    data class DragStepResult(
        val nextScroll: Float,
        val nextPullRefreshDragY: Float,
    )

    private val scrollableScreens = setOf(
        Screen.HOME,
        Screen.EXPLORE,
        Screen.STORE_SEARCH,
        Screen.STORE_PROFILE,
        Screen.DETAIL,
        Screen.QRIS,
        Screen.ORDERS,
        Screen.READY,
        Screen.ADMIN,
        Screen.ADMIN_DETAIL,
        Screen.PRODUCT_FORM,
        Screen.SELLER_MENU,
        Screen.DEV,
        Screen.CHECKOUT,
        Screen.NOTIF,
        Screen.EXP_HISTORY,
        Screen.PROFILE,
        Screen.CHAT_LIST,
    )

    fun isScrollableScreen(screen: Screen): Boolean = screen in scrollableScreens

    fun maxVerticalScroll(contentHeight: Float, viewportHeight: Float, navBottomPad: Float): Float {
        if (!contentHeight.isFinite() || !viewportHeight.isFinite() || viewportHeight <= 0f) return 0f
        return (contentHeight - viewportHeight + navBottomPad).coerceAtLeast(0f)
    }

    fun clampScroll(scroll: Float, maxScroll: Float): Float {
        if (!scroll.isFinite()) return 0f
        return scroll.coerceIn(0f, maxScroll.coerceAtLeast(0f))
    }

    fun canStartVerticalGesture(
        scrollable: Boolean,
        maxScroll: Float,
        currentScroll: Float,
        dy: Float,
        sheetOpen: Boolean,
        canPullRefresh: Boolean,
    ): Boolean {
        if (!scrollable) return false
        // Allow vertical recovery even when contentHeight shrank so maxScroll == 0f while scroll > 0.5f.
        if (maxScroll > 0.5f || currentScroll > 0.5f) return true
        return !sheetOpen && dy > 0f && currentScroll <= 0.5f && canPullRefresh
    }

    fun applyVerticalDrag(
        currentScroll: Float,
        currentPullRefreshDragY: Float,
        maxScroll: Float,
        deltaY: Float,
        canPullRefresh: Boolean,
    ): DragStepResult {
        val safeMax = maxScroll.coerceAtLeast(0f)
        return if (currentScroll <= 0.5f && (deltaY > 0f || currentPullRefreshDragY > 0f) && canPullRefresh) {
            DragStepResult(
                nextScroll = 0f,
                nextPullRefreshDragY = (currentPullRefreshDragY + deltaY * 0.58f).coerceIn(0f, 84f),
            )
        } else {
            DragStepResult(
                nextScroll = (currentScroll - deltaY).coerceIn(0f, safeMax),
                nextPullRefreshDragY = 0f,
            )
        }
    }
}
