package com.jajanin.app.feature.buyer

import com.jajanin.app.core.ui.components.showTopNotif
import com.jajanin.app.MainActivity
import com.jajanin.app.feature.buyer.*
import com.jajanin.app.feature.seller.*
import com.jajanin.app.feature.developer.*
import com.jajanin.app.feature.chat.refreshChatList
import com.jajanin.app.feature.chat.refreshUnreadChats
import com.jajanin.app.feature.inbox.*

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.jajanin.app.core.constants.LOCATION_OPTIONS
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.adaptiveDialogWidthPx
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.showThemedInfo
import com.jajanin.app.core.ui.showThemedOptions
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.data.model.ProductRow
import com.jajanin.app.feature.buyer.home.normalizeCategory
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.DailyResetResult
import com.jajanin.app.data.repository.DevAnnouncementRow
import com.jajanin.app.data.repository.DevStats
import com.jajanin.app.data.repository.DevUser
import com.jajanin.app.data.repository.DevWarningRow
import com.jajanin.app.data.repository.DeveloperRepository
import com.jajanin.app.data.repository.OrderObserver
import com.jajanin.app.data.repository.OrderRepository
import com.jajanin.app.data.repository.PhoneRepository
import com.jajanin.app.data.repository.PlacedOrder
import com.jajanin.app.data.repository.ProductDraft
import com.jajanin.app.data.repository.RegisterResult
import com.jajanin.app.data.repository.SellerInvite
import com.jajanin.app.data.repository.StallInfo
import com.jajanin.app.data.repository.SupabaseRepository
import com.jajanin.app.feature.buyer.exp.EXP_MAX_LEVEL
import com.jajanin.app.feature.buyer.exp.ExpEntry
import com.jajanin.app.feature.buyer.exp.ExpRepository
import com.jajanin.app.feature.buyer.exp.expLevel
import com.jajanin.app.feature.buyer.exp.expNextAt
import com.jajanin.app.feature.buyer.store_discovery.StoreSearchViewModel
import com.jajanin.app.notifications.NotificationHelper
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.realtime.PostgresAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import com.jajanin.app.R

internal fun MainActivity.refreshMyOrders() {
    if (!SupabaseRepository.hasSession()) {
        ui.myOrders = emptyList()
        ui.myOrdersError = null
        ui.myOrdersLoading = false
        ui.invalidate()
        return
    }
    myOrdersJob?.cancel()
    ui.myOrdersLoading = ui.myOrders.isEmpty()
    ui.myOrdersError = null
    ui.invalidate()
    myOrdersJob = authScope.launch {
        try {
            OrderRepository.expireUnpaidQrisOrders()
            val fresh = withTimeout(12_000L) { OrderRepository.fetchMyOrders() }
            detectAndNotifyBuyerOrderChanges(fresh)
            ui.myOrders = fresh
            ui.myOrdersError = null
            refreshMyExp()
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: Throwable) {
            ui.myOrdersError = SupabaseRepository.errorMessage(error)
        } finally {
            ui.myOrdersLoading = false
            ui.invalidate()
        }
    }
}

private var buyerTopSellingTick = 0

/** Auto-refresh pembeli setiap 1 detik di latar belakang tanpa kedipan indikator loading. */
internal suspend fun MainActivity.silentRefreshBuyerTick() {
    if (!SupabaseRepository.isConfigured()) return
    runCatching {
        val freshProducts = OrderRepository.fetchAvailableProducts()
        val productsChanged = freshProducts != ui.products
        if (productsChanged) {
            ui.products = freshProducts
            ui.selectedProduct?.id?.let { selId ->
                freshProducts.firstOrNull { it.id == selId }?.let { ui.selectedProduct = it }
            }
            ui.productsLoading = false
        }
        val freshInv = if (productsChanged || buyerTopSellingTick % 2 == 0) {
            OrderRepository.fetchCatalogInventorySummary()
        } else {
            ui.catalogInventory
        }
        val invChanged = freshInv != ui.catalogInventory
        if (invChanged) {
            ui.catalogInventory = freshInv
        }
        if (productsChanged || invChanged) {
            ui.invalidate()
        }
    }
    if (buyerTopSellingTick++ % 5 == 0) {
        runCatching {
            val freshStats = OrderRepository.fetchTopSellingStats()
            if (freshStats != ui.topSellingStats) {
                ui.topSellingStats = freshStats
                ui.invalidate()
            }
        }
        if (SupabaseRepository.hasSession() && buyerTopSellingTick % 10 == 1) {
            StoreSearchViewModel.refreshStoreDirectory(this)
        }
    }
    if (SupabaseRepository.hasSession() && !ui.placingOrder) {
        val hasExpiredOrder = ui.myOrders.any { o ->
            o.status.equals(STATUS_PENDING, ignoreCase = true) &&
                (o.paymentStatus == "unpaid" || o.paymentStatus == "rejected") &&
                (com.jajanin.app.data.repository.remainingPaymentSeconds(o.effectiveDeadlineIso) ?: 1L) <= 0L
        }
        if (hasExpiredOrder) {
            runCatching { OrderRepository.expireUnpaidQrisOrders() }
        }
        runCatching {
            val freshOrders = OrderRepository.fetchMyOrders()
            detectAndNotifyBuyerOrderChanges(freshOrders)
            if (freshOrders != ui.myOrders) {
                ui.myOrders = freshOrders
                ui.lastOrderId?.let { id ->
                    freshOrders.firstOrNull { it.id == id }?.let { matched ->
                        ui.lastOrderStatus = matched.status
                    }
                }
                val activeQrisId = ui.qrisOrderId
                if (ui.currentScreen == Screen.QRIS && !activeQrisId.isNullOrBlank()) {
                    val paidOrder = freshOrders.firstOrNull { it.id == activeQrisId && it.paymentStatus == "paid" }
                    if (paidOrder != null) {
                        onMidtransPaymentCompleted(paidOrder.id, paidOrder.status)
                        return@runCatching
                    }
                }
                ui.myOrdersLoading = false
                ui.invalidate()
            }
        }
        runCatching {
            val status = OrderRepository.fetchOrderingStatus()
            val changed = ui.orderingBlocked != status.blocked ||
                ui.orderingBlockMessage != status.blockMessage ||
                ui.ordersToday != status.ordersToday
            ui.orderingBlocked = status.blocked
            ui.orderingBlockMessage = status.blockMessage
            ui.ordersToday = status.ordersToday
            ui.orderingStatusLoading = false
            if (changed) ui.invalidate()
        }
    }
}

internal fun MainActivity.startMyOrdersUpdates() {
    ui.myObserver?.close()
    ui.myObserver = null
    if (!SupabaseRepository.isConfigured()) return
    runCatching {
        ui.myObserver = OrderRepository.observeOrders(authScope, "buyer-orders") { action ->
            if (!SupabaseRepository.hasSession()) return@observeOrders
            if (!applyRealtimeOrderToBuyer(action)) refreshMyOrders()
        }
    }
}

private fun MainActivity.applyRealtimeOrderToBuyer(action: PostgresAction): Boolean {
    return when (action) {
        is PostgresAction.Update -> {
            val patch = OrderRepository.decodeOrderPatch(action.record) ?: return false
            val currentUid = SupabaseRepository.currentUid()
            if (patch.userId != null && currentUid != null && patch.userId != currentUid) return true
            if (ui.myOrders.none { it.id == patch.id }) return false
            ui.myOrders = ui.myOrders.map { order ->
                if (order.id == patch.id) {
                    order.copy(
                        status = patch.status ?: order.status,
                        paymentStatus = patch.paymentStatus ?: order.paymentStatus,
                        cancelReason = patch.paymentReference?.trim() ?: order.cancelReason,
                        paymentProofUrl = patch.paymentProofUrl?.trim() ?: order.paymentProofUrl,
                        expiresAt = patch.expiresAt ?: order.expiresAt,
                        paymentExpiresAt = patch.paymentExpiresAt ?: order.paymentExpiresAt,
                        needsRefund = patch.needsRefund ?: order.needsRefund,
                        stockDeducted = patch.stockDeducted ?: order.stockDeducted,
                    )
                } else {
                    order
                }
            }
            if (ui.lastOrderId == patch.id && patch.status != null) {
                ui.lastOrderStatus = patch.status
            }
            if (patch.status.equals(STATUS_CANCELLED, ignoreCase = true)) {
                refreshOrderingStatus()
            }
            detectAndNotifyBuyerOrderChanges(ui.myOrders)
            if (ui.currentScreen == Screen.QRIS && ui.qrisOrderId == patch.id && patch.paymentStatus == "paid") {
                onMidtransPaymentCompleted(patch.id, patch.status ?: ui.lastOrderStatus)
                return true
            }
            ui.invalidate()
            true
        }
        is PostgresAction.Insert -> {
            val patch = OrderRepository.decodeOrderPatch(action.record) ?: return false
            val currentUid = SupabaseRepository.currentUid()
            patch.userId != null && currentUid != null && patch.userId != currentUid
        }
        is PostgresAction.Delete -> {
            val deletedId = OrderRepository.extractRecordId(action.oldRecord) ?: return false
            if (ui.myOrders.any { it.id == deletedId }) {
                ui.myOrders = ui.myOrders.filterNot { it.id == deletedId }
                ui.invalidate()
            }
            true
        }
        else -> false
    }
}

internal fun MainActivity.refreshMyExp() {
    // EXP feature removed on buyer per user request
    ui.myExp = 0
    ui.myExpLoading = false
}

/** Buka layar riwayat EXP (halaman pertama). */
internal fun MainActivity.openExpHistory() {
    ui.expHistoryLimit = 20
    ui.expHistoryEnd = false
    ui.expHistoryError = null
    ui.go(Screen.EXP_HISTORY)
    loadExpPage()
}

/** Muat ulang halaman riwayat sesuai limit saat ini. */
internal fun MainActivity.loadExpPage() {
    if (!SupabaseRepository.hasSession()) {
        ui.expHistory = emptyList()
        ui.expHistoryError = null
        ui.expHistoryLoading = false
        ui.invalidate()
        return
    }
    expJob?.cancel()
    ui.expHistoryLoading = true
    ui.expHistoryError = null
    ui.invalidate()
    expJob = authScope.launch {
        val list = runCatching { ExpRepository.myHistory(ui.expHistoryLimit.toLong()) }.getOrNull()
        ui.expHistoryLoading = false
        if (list == null) {
            ui.expHistoryError = "Gagal memuat. Periksa koneksi."
        } else {
            ui.expHistory = list
            ui.expHistoryError = null
            ui.expHistoryEnd = list.size < ui.expHistoryLimit
        }
        ui.invalidate()
    }
}

/** Tambah 20 entri riwayat (lazy loading). */
internal fun MainActivity.loadMoreExp() {
    if (ui.expHistoryLoading || ui.expHistoryEnd) return
    ui.expHistoryLimit += 20
    loadExpPage()
}

internal fun MainActivity.startProductUpdates() {
    if (!SupabaseRepository.isConfigured()) return
    runCatching {
        productObserver?.close()
        productObserver = OrderRepository.observeProducts(authScope) { action ->
            if (!applyRealtimeProduct(action)) refreshProducts()
        }
    }
}

internal fun MainActivity.pruneUnavailableCartItems(showToast: Boolean = false): Int {
    if (ui.cart.isEmpty()) return 0
    val staleKeys = ui.cart.keys.filter { key ->
        val pid = com.jajanin.app.data.model.productIdFromCartKey(key)
        val prod = resolveKnownProduct(pid)
        prod == null || !prod.available
    }
    if (staleKeys.isEmpty()) return 0
    staleKeys.forEach { ui.cart.remove(it) }
    if (ui.cart.isEmpty()) {
        ui.cartStallId = null
        ui.cartStallQris = null
        ui.cartStallIsOpen = true
    } else {
        syncCheckoutScheduleDefaults()
    }
    if (showToast) {
        this.showTopNotif("${staleKeys.size} menu yang sudah tidak tersedia dihapus dari keranjang.")
    }
    ui.invalidate()
    return staleKeys.size
}

private fun MainActivity.applyRealtimeProduct(action: PostgresAction): Boolean {
    return when (action) {
        is PostgresAction.Insert, is PostgresAction.Update -> {
            val record = if (action is PostgresAction.Insert) action.record else (action as PostgresAction.Update).record
            val product = OrderRepository.decodeProductRecord(record) ?: return false
            val visible = product.available && product.name.isNotBlank() && product.priceIdr > 0 && product.category.isNotBlank()
            ui.products = if (visible) {
                if (ui.products.any { it.id == product.id }) {
                    ui.products.map { if (it.id == product.id) product else it }
                } else {
                    listOf(product) + ui.products
                }
            } else {
                ui.products.filterNot { it.id == product.id }
            }
            if (ui.selectedProduct?.id == product.id) {
                ui.selectedProduct = product
            }
            if (!visible) pruneUnavailableCartItems(showToast = ui.currentScreen == Screen.CHECKOUT)
            ui.invalidate()
            true
        }
        is PostgresAction.Delete -> {
            val deletedId = OrderRepository.extractRecordId(action.oldRecord) ?: return false
            ui.products = ui.products.filterNot { it.id == deletedId }
            pruneUnavailableCartItems(showToast = ui.currentScreen == Screen.CHECKOUT)
            ui.invalidate()
            true
        }
        else -> false
    }
}

internal fun MainActivity.refreshProducts(manual: Boolean = false) {
    if (!SupabaseRepository.isConfigured()) return
    productRefreshJob?.cancel()
    ui.productsRefreshing = true
    ui.productsLoading = ui.products.isEmpty()
    ui.productsError = null
    ui.invalidate()
    var job: Job? = null
    job = authScope.launch {
        try {
            ui.products = OrderRepository.fetchAvailableProducts()
            ui.selectedProduct?.id?.let { selId ->
                ui.products.firstOrNull { it.id == selId }?.let { ui.selectedProduct = it }
            }
            ui.catalogInventory = OrderRepository.fetchCatalogInventorySummary()
            pruneUnavailableCartItems(showToast = false)
            ui.productsError = null
            ui.productsLoading = false
            ui.invalidate()

            StoreSearchViewModel.refreshStoreDirectory(this@refreshProducts)
            val freshStats = OrderRepository.fetchTopSellingStats()
            ui.topSellingStats = freshStats
            if (manual) {
                refreshOrderingStatus()
                this@refreshProducts.showTopNotif("Menu diperbarui")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: Throwable) {
            ui.productsError = SupabaseRepository.errorMessage(error)
            if (manual) {
                this@refreshProducts.showTopNotif(ui.productsError ?: "Gagal memuat menu")
            }
        } finally {
            if (productRefreshJob === job) {
                ui.productsLoading = false
                ui.productsRefreshing = false
                ui.invalidate()
            }
        }
    }
    productRefreshJob = job
}

private fun MainActivity.favoritesPrefKey(): String {
    val uid = SupabaseRepository.currentUid()?.takeIf { it.isNotBlank() }
    return if (uid != null) "buyer_favorite_ids:$uid" else "buyer_favorite_ids"
}

internal fun MainActivity.loadFavorites() {
    val key = favoritesPrefKey()
    val raw = appPrefs().getStringSet(key, null)
        ?: appPrefs().getStringSet("buyer_favorite_ids", emptySet())
        ?: emptySet()
    ui.favoriteIds.clear()
    ui.favoriteIds.addAll(raw)
}

internal fun MainActivity.toggleFavorite(productId: String) {
    if (productId.isBlank()) return
    val added = if (ui.favoriteIds.contains(productId)) {
        ui.favoriteIds.remove(productId)
        false
    } else {
        ui.favoriteIds.add(productId)
        true
    }
    appPrefs().edit().putStringSet(favoritesPrefKey(), HashSet(ui.favoriteIds)).apply()
    val name = resolveKnownProduct(productId)?.name ?: "Menu"
    this.showTopNotif(if (added) "$name disimpan ke Favorit" else "$name dihapus dari Favorit")
    ui.invalidate()
}

internal fun MainActivity.addProductToOrder() {
    val product = ui.selectedProduct ?: return
    if (!SupabaseRepository.hasSession()) {
        this.showTopNotif("Masuk untuk membuat pesanan.")
        showAuthForm(false)
        return
    }
    addToCart(product.id, ui.quantity)
}

internal fun MainActivity.resolveKnownProduct(productId: String): ProductRow? =
    ui.products.firstOrNull { it.id == productId }
        ?: ui.storeProfileProducts.firstOrNull { it.id == productId }
        ?: ui.sellerProducts.firstOrNull { it.id == productId }

internal fun MainActivity.cartProducts(): List<ProductRow> =
    ui.cart.keys
        .map { key -> com.jajanin.app.data.model.productIdFromCartKey(key) }
        .distinct()
        .mapNotNull { pid -> resolveKnownProduct(pid) }

internal fun MainActivity.allowedCartOrderModes(): Set<String> {
    val items = cartProducts()
    if (items.isEmpty()) return setOf("same_day", "pre_order")
    val out = LinkedHashSet<String>()
    if (items.all { it.allowsSameDay }) out.add("same_day")
    if (items.all { it.allowsNextDay }) out.add("pre_order")
    return out
}

internal fun MainActivity.allowedCartPickupSessions(): List<String> {
    val items = cartProducts()
    if (items.isEmpty()) return com.jajanin.app.data.model.DEFAULT_PICKUP_SESSIONS
    var common: Set<String>? = null
    for (p in items) {
        val set = p.parsedPickupSessions.toSet()
        common = if (common == null) set else common.intersect(set)
    }
    val ordered = com.jajanin.app.data.model.DEFAULT_PICKUP_SESSIONS.filter { common?.contains(it) == true }
    if (ordered.isNotEmpty()) return ordered
    return common?.toList()?.takeIf { it.isNotEmpty() } ?: com.jajanin.app.data.model.DEFAULT_PICKUP_SESSIONS
}

/**
 * Mengembalikan:
 * - `null`: tidak ada menu di keranjang yang membatasi tanggal PO (bebas hari sekolah).
 * - `emptyList()`: ada menu yang membatasi tanggal PO, tetapi 0 tanggal cocok/terbuka.
 * - `non-empty`: irisan tanggal PO terbuka untuk semua menu keranjang.
 */
private fun MainActivity.allowedCartPoDates(): List<String>? {
    var common: Set<String>? = null
    cartProducts().forEach { prod ->
        if (prod.poDates.isNotBlank() || prod.orderSchedule == "next_day") {
            val s = prod.openParsedPoDates.toSet()
            common = if (common == null) s else common?.intersect(s)
        }
    }
    return common?.sorted()
}

private fun MainActivity.cartMinPoCutoffHour(): Int =
    cartProducts().minOfOrNull { it.poCutoffHour }?.coerceIn(12, 23) ?: 20

private fun MainActivity.cartAllowsWeekendPo(): Boolean =
    cartProducts().isNotEmpty() && cartProducts().all { it.poAllowWeekend }

internal fun MainActivity.cartRequiresQrisForPo(pickupDate: String): Boolean {
    if (OrderRepository.daysAheadFromTodayWib(pickupDate) > 3) return true
    return cartProducts().any { it.poRequireQris }
}

private fun MainActivity.cartQrisRequiredReason(pickupDate: String): String =
    if (OrderRepository.daysAheadFromTodayWib(pickupDate) > 3) {
        "Pre-Order lebih dari 3 hari wajib pembayaran Midtrans di muka."
    } else {
        "Menu Pre-Order ini mewajibkan pembayaran Midtrans di muka."
    }

private fun MainActivity.syncCheckoutScheduleDefaults(preferPoWhenTodaySoldOut: Boolean = true) {
    val modes = allowedCartOrderModes()
    if (ui.checkoutOrderMode !in modes) {
        ui.checkoutOrderMode = when {
            "same_day" in modes -> "same_day"
            "pre_order" in modes -> "pre_order"
            else -> "same_day"
        }
    }
    if (preferPoWhenTodaySoldOut && ui.checkoutOrderMode == "same_day" && "pre_order" in modes) {
        val todayInsufficient = cartProducts().any { prod ->
            val inv = ui.catalogInventory[prod.id]
            val qtyInCart = com.jajanin.app.data.model.totalQtyForProductInCart(ui.cart, prod.id)
            val avail = prod.effectiveAvailableStock(inv)
            (prod.isTodaySoldOut(inv) || (avail != null && qtyInCart > avail)) && !prod.isPoQuotaExhausted(inv)
        }
        if (todayInsufficient) {
            ui.checkoutOrderMode = "pre_order"
        }
    }
    val sellerPoDates = allowedCartPoDates()
    val cutoff = cartMinPoCutoffHour()
    val allowWknd = cartAllowsWeekendPo()
    val defaultOpen = OrderRepository.nextOpenSchoolDatesWib(1, cutoff, allowWknd).firstOrNull()
        ?: OrderRepository.tomorrowWibDateString()

    if (sellerPoDates != null) {
        if (sellerPoDates.isNotEmpty() && ui.checkoutPickupDate !in sellerPoDates) {
            ui.checkoutPickupDate = sellerPoDates.first()
        } else if (sellerPoDates.isEmpty()) {
            ui.checkoutPickupDate = ""
        }
    } else if (
        !OrderRepository.isValidPreOrderDate(ui.checkoutPickupDate) ||
        (!allowWknd && OrderRepository.isWeekendWib(ui.checkoutPickupDate)) ||
        OrderRepository.isPastPoCutoffWib(ui.checkoutPickupDate, cutoff)
    ) {
        ui.checkoutPickupDate = defaultOpen
    }
    if (ui.checkoutOrderMode == "pre_order" && ui.checkoutPickupDate.isNotBlank() && cartRequiresQrisForPo(ui.checkoutPickupDate)) {
        ui.checkoutPayment = "qris"
    }
    val sessions = allowedCartPickupSessions()
    if (ui.checkoutPickupSession !in sessions) {
        ui.checkoutPickupSession = sessions.first()
    }
}

internal fun MainActivity.setCheckoutPickupDate(isoDate: String) {
    val clean = isoDate.trim()
    if (!OrderRepository.isValidPreOrderDate(clean)) {
        this.showTopNotif("Pilih tanggal Pre-Order antara besok sampai 30 hari ke depan.")
        return
    }
    if (!cartAllowsWeekendPo() && OrderRepository.isWeekendWib(clean)) {
        this.showTopNotif("Pre-Order hanya tersedia pada hari sekolah (Senin–Jumat).", long = true)
        return
    }
    val cutoff = cartMinPoCutoffHour()
    if (OrderRepository.isPastPoCutoffWib(clean, cutoff)) {
        this.showTopNotif("Pemesanan PO untuk ${com.jajanin.app.data.repository.formatCalendarShortChip(clean)} sudah ditutup (maks. H-1 pukul ${cutoff}:00 WIB).", long = true)
        return
    }
    val slot = ui.checkoutPoSlots[clean]
    if (slot != null && slot.closed) {
        this.showTopNotif(slot.closeReason ?: "Tanggal PO ini sudah penuh atau ditutup.", long = true)
        return
    }
    val sellerPoDates = allowedCartPoDates()
    if (sellerPoDates != null && clean !in sellerPoDates) {
        if (sellerPoDates.isEmpty()) {
            this.showTopNotif("Jadwal Pre-Order untuk menu di keranjang sedang tutup atau tidak cocok.", long = true)
        } else {
            val avail = sellerPoDates.take(4).joinToString(", ") {
                com.jajanin.app.data.repository.formatCalendarShortChip(it)
            }
            this.showTopNotif("Penjual hanya membuka PO pada: $avail", long = true)
        }
        return
    }
    ui.checkoutPickupDate = clean
    if ("pre_order" in allowedCartOrderModes()) {
        ui.checkoutOrderMode = "pre_order"
    }
    if (cartRequiresQrisForPo(clean)) {
        ui.checkoutPayment = "qris"
        this.showTopNotif(cartQrisRequiredReason(clean))
    }
    ui.invalidate()
}

internal fun MainActivity.showPreOrderDatePicker() {
    val wibTz = java.util.TimeZone.getTimeZone("Asia/Jakarta")
    val sellerPoDates = allowedCartPoDates()
    val minCal = java.util.Calendar.getInstance(wibTz).apply {
        add(java.util.Calendar.DAY_OF_YEAR, 1)
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    val maxCal = java.util.Calendar.getInstance(wibTz).apply {
        add(java.util.Calendar.DAY_OF_YEAR, 30)
        set(java.util.Calendar.HOUR_OF_DAY, 23)
        set(java.util.Calendar.MINUTE, 59)
        set(java.util.Calendar.SECOND, 59)
        set(java.util.Calendar.MILLISECOND, 999)
    }
    val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
        timeZone = wibTz
    }
    if (!sellerPoDates.isNullOrEmpty()) {
        runCatching { isoFmt.parse(sellerPoDates.first()) }.getOrNull()?.let { firstDate ->
            minCal.time = firstDate
            minCal.set(java.util.Calendar.HOUR_OF_DAY, 0)
            minCal.set(java.util.Calendar.MINUTE, 0)
            minCal.set(java.util.Calendar.SECOND, 0)
            minCal.set(java.util.Calendar.MILLISECOND, 0)
        }
        runCatching { isoFmt.parse(sellerPoDates.last()) }.getOrNull()?.let { lastDate ->
            maxCal.time = lastDate
            maxCal.set(java.util.Calendar.HOUR_OF_DAY, 23)
            maxCal.set(java.util.Calendar.MINUTE, 59)
            maxCal.set(java.util.Calendar.SECOND, 59)
            maxCal.set(java.util.Calendar.MILLISECOND, 999)
        }
    }
    val curCal = java.util.Calendar.getInstance(wibTz)
    val parsedCur = runCatching { isoFmt.parse(ui.checkoutPickupDate) }.getOrNull()
    if (parsedCur != null && parsedCur.time in minCal.timeInMillis..maxCal.timeInMillis) {
        curCal.time = parsedCur
    } else {
        curCal.timeInMillis = minCal.timeInMillis
    }

    val themeRes = if (isDarkMode()) {
        android.R.style.Theme_DeviceDefault_Dialog_Alert
    } else {
        android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
    }
    val picker = android.app.DatePickerDialog(
        this,
        themeRes,
        { _, year, month, dayOfMonth ->
            val picked = String.format(java.util.Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth)
            setCheckoutPickupDate(picked)
        },
        curCal.get(java.util.Calendar.YEAR),
        curCal.get(java.util.Calendar.MONTH),
        curCal.get(java.util.Calendar.DAY_OF_MONTH),
    )
    picker.datePicker.minDate = minCal.timeInMillis
    picker.datePicker.maxDate = maxCal.timeInMillis
    picker.setTitle("Pilih Tanggal Pengambilan PO")
    picker.show()
}

/** Tambah ke keranjang; mendukung multi-varian (mis. Rasa) & qty > 1 dari 1 warung dengan jadwal kompatibel. */
internal fun MainActivity.addToCart(
    productId: String,
    qty: Int = 1,
    variantLabel: String = "",
    onAdded: (() -> Unit)? = null,
) {
    if (ui.myAccountStatus == "suspended") {
        this.showTopNotif("Akun ditangguhkan. Kamu tidak bisa memesan.", long = true)
        return
    }
    val product = resolveKnownProduct(productId) ?: return
    if (!ui.myStallId.isNullOrBlank() && product.stallId == ui.myStallId) {
        this.showTopNotif("Kamu tidak bisa memesan dari warungmu sendiri.")
        return
    }
    val storeClosed = (!product.stallId.isNullOrBlank() && ui.storeProfileDetail?.id == product.stallId && ui.storeProfileDetail?.isOpen == false) ||
        (!product.stallId.isNullOrBlank() && ui.storeDirectoryById[product.stallId]?.isOpen == false)
    if (storeClosed) {
        this.showTopNotif("Warung sedang tutup sementara.")
        return
    }
    val inv = ui.catalogInventory[product.id]
    if (product.isSoldOut(inv)) {
        this.showTopNotif("Stok ${product.name} sedang habis.")
        return
    }
    if (product.orderSchedule == "next_day" && product.isPoQuotaExhausted(inv)) {
        this.showTopNotif("KUOTA PO HABIS untuk ${product.name}.")
        return
    }
    val addAmount = qty.coerceAtLeast(1)
    if (product.hasVariants && variantLabel.isBlank()) {
        showBuyerVariantPickerDialog(product, addAmount)
        return
    }
    if (ui.cart.isNotEmpty() && !ui.cartStallId.isNullOrBlank() && ui.cartStallId != product.stallId) {
        showThemedInfo(
            title = "Ganti warung di keranjang?",
            message = "Keranjangmu sedang berisi menu dari warung lain. Kosongkan keranjang dan ganti ke ${product.name}?",
            posLabel = "Ganti Warung",
            onPos = {
                ui.cart.clear()
                ui.cartStallId = null
                ui.cartStallQris = null
                addToCart(productId, addAmount, variantLabel, onAdded)
            },
            negLabel = "Batal",
            destructivePos = true,
        )
        return
    }
    val existing = cartProducts()
    if (existing.isNotEmpty()) {
        val candidateAll = existing + product
        val canSame = candidateAll.all { it.allowsSameDay }
        val canNext = candidateAll.all { it.allowsNextDay }
        if (!canSame && !canNext) {
            this.showTopNotif("Jadwal ${product.name} (${product.scheduleBadgeLabel}) tidak cocok dengan menu di keranjang.", long = true)
            return
        }
        if (!canSame && canNext) {
            var poIntersect: Set<String>? = null
            candidateAll.forEach { prod ->
                if (prod.poDates.isNotBlank() || prod.orderSchedule == "next_day") {
                    val s = prod.openParsedPoDates.toSet()
                    poIntersect = if (poIntersect == null) s else poIntersect?.intersect(s)
                }
            }
            if (poIntersect != null && poIntersect!!.isEmpty()) {
                this.showTopNotif("Tanggal PO ${product.name} tidak cocok dengan tanggal PO menu lain di keranjang.", long = true)
                return
            }
        }
    }
    val cartKey = com.jajanin.app.data.model.cartKeyOf(productId, variantLabel)
    val currentLineQty = ui.cart[cartKey] ?: 0
    val totalOtherQty = com.jajanin.app.data.model.totalQtyForProductInCart(ui.cart, productId) - currentLineQty
    val modeHint = when {
        product.orderSchedule == "next_day" -> "pre_order"
        product.orderSchedule == "same_day" -> "same_day"
        product.isTodaySoldOut(inv) -> "pre_order"
        else -> "any"
    }
    val maxAllowed = product.effectiveMaxOrderQty(inv, modeHint)
    val availableForLine = (maxAllowed - totalOtherQty).coerceAtLeast(0)
    if (availableForLine <= 0) {
        val msg = if (product.orderSchedule == "next_day" && product.isPoQuotaExhausted(inv)) {
            "KUOTA PO HABIS untuk ${product.name}."
        } else {
            "Stok maksimal $maxAllowed porsi untuk ${product.name} sudah di keranjang."
        }
        this.showTopNotif(msg)
        return
    }
    val nextQty = (currentLineQty + addAmount).coerceAtMost(availableForLine)
    if (currentLineQty + addAmount > availableForLine) {
        this.showTopNotif("Maksimal $maxAllowed porsi untuk ${product.name}.")
    }
    ui.cartStallId = product.stallId
    ui.cart[cartKey] = nextQty
    syncCheckoutScheduleDefaults()
    val varSuffix = if (variantLabel.isNotBlank()) " ($variantLabel)" else ""
    this.showTopNotif("${product.name}$varSuffix (${nextQty}x) di keranjang")
    ui.invalidate()
    onAdded?.invoke()
}

/** Dialog pemilih varian/rasa untuk pembeli saat ketuk + Tambah pada menu yang punya pilihan varian. */
internal fun MainActivity.showBuyerVariantPickerDialog(product: ProductRow, initialQty: Int = 1) {
    val sections = product.activeVariantSections
    if (sections.isEmpty()) {
        addToCart(product.id, initialQty)
        return
    }
    val kit = ui.kit
    val density = resources.displayMetrics.density
    fun dp(v: Int): Int = (v * density).toInt()

    val selected = linkedMapOf<Int, String>()
    sections.forEachIndexed { idx, sec ->
        sec.options.firstOrNull()?.let { selected[idx] = it }
    }
    var chosenQty = initialQty.coerceAtLeast(1)
    val maxStock = product.stock?.coerceAtMost(99) ?: 99
    val existingQty = com.jajanin.app.data.model.totalQtyForProductInCart(ui.cart, product.id)
    val maxAddable = (maxStock - existingQty).coerceAtLeast(1)
    if (chosenQty > maxAddable) chosenQty = maxAddable

    val dlg = Dialog(this)
    dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(kit.card)
            setStroke(dp(1), kit.border)
        }
        setPadding(dp(18), dp(18), dp(18), dp(16))
    }

    val titleTv = TextView(this).apply {
        text = "Pilih Varian · ${product.name}"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(kit.ink)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    val priceTv = TextView(this).apply {
        text = "${formatRupiah(product.priceIdr)}${product.stock?.let { " · Stok $it" }.orEmpty()}"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(kit.blue)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, dp(3), 0, dp(12))
    }
    root.addView(titleTv)
    root.addView(priceTv)

    val scroll = android.widget.ScrollView(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    val sectionsBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }

    val chipViewsBySec = mutableMapOf<Int, List<Pair<String, TextView>>>()
    fun styleChip(tv: TextView, active: Boolean) {
        tv.setTextColor(if (active) kit.blue else kit.ink)
        tv.typeface = if (active) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        tv.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(if (active) kit.tint else kit.bg)
            setStroke(dp(1), if (active) kit.blue else kit.border)
        }
    }

    sections.forEachIndexed { secIdx, sec ->
        val label = TextView(this).apply {
            text = "Pilih ${sec.name} (Wajib)"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(kit.ink)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, if (secIdx == 0) 0 else dp(12), 0, dp(6))
        }
        sectionsBox.addView(label)

        val pairs = mutableListOf<Pair<String, TextView>>()
        var row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(6))
        }
        var rowCount = 0
        sec.options.forEach { opt ->
            if (rowCount == 3) {
                sectionsBox.addView(row)
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 0, 0, dp(6))
                }
                rowCount = 0
            }
            val chip = TextView(this).apply {
                text = opt
                gravity = android.view.Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = if (rowCount < 2) dp(6) else 0
                }
                setOnClickListener {
                    selected[secIdx] = opt
                    chipViewsBySec[secIdx]?.forEach { (o, view) -> styleChip(view, o == opt) }
                }
            }
            styleChip(chip, selected[secIdx] == opt)
            pairs.add(opt to chip)
            row.addView(chip)
            rowCount++
        }
        if (rowCount > 0) sectionsBox.addView(row)
        chipViewsBySec[secIdx] = pairs
    }

    scroll.addView(sectionsBox)
    root.addView(scroll)

    // Quantity Row
    val qtyRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(14))
    }
    val qtyLabel = TextView(this).apply {
        text = "Jumlah"
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(kit.ink)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    val qtyValTv = TextView(this).apply {
        text = chosenQty.toString()
        gravity = android.view.Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(kit.ink)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(34))
    }
    val addBtn = TextView(this).apply {
        gravity = android.view.Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(Color.WHITE)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(kit.blue)
        }
    }
    fun syncBtnLabel() {
        qtyValTv.text = chosenQty.toString()
        addBtn.text = "Tambah ke Keranjang · ${formatRupiah(product.priceIdr * chosenQty)}"
    }
    syncBtnLabel()

    val minusBtn = TextView(this).apply {
        text = "-"
        gravity = android.view.Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(kit.blue)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(34))
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(kit.bg)
            setStroke(dp(1), kit.border)
        }
        setOnClickListener {
            if (chosenQty > 1) {
                chosenQty--
                syncBtnLabel()
            }
        }
    }
    val plusBtn = TextView(this).apply {
        text = "+"
        gravity = android.view.Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(kit.blue)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(34))
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(kit.bg)
            setStroke(dp(1), kit.border)
        }
        setOnClickListener {
            if (chosenQty < maxAddable) {
                chosenQty++
                syncBtnLabel()
            }
        }
    }
    qtyRow.addView(qtyLabel)
    qtyRow.addView(minusBtn)
    qtyRow.addView(qtyValTv)
    qtyRow.addView(plusBtn)
    root.addView(qtyRow)

    addBtn.setOnClickListener {
        val label = sections.mapIndexed { idx, sec ->
            val opt = selected[idx] ?: sec.options.firstOrNull().orEmpty()
            "${sec.name}: $opt"
        }.joinToString(" · ")
        dlg.dismiss()
        addToCart(product.id, chosenQty, label)
    }
    root.addView(addBtn)

    val cancelTv = TextView(this).apply {
        text = "Batal"
        gravity = android.view.Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(kit.muted)
        setPadding(0, dp(10), 0, dp(2))
        setOnClickListener { dlg.dismiss() }
    }
    root.addView(cancelTv)

    dlg.setContentView(root)
    dlg.window?.apply {
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        setLayout(
            adaptiveDialogWidthPx(0.90f),
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    dlg.show()
}

internal fun MainActivity.setCartQty(cartKey: String, qty: Int) {
    if (qty <= 0) {
        ui.cart.remove(cartKey)
        if (ui.cart.isEmpty()) {
            ui.cartStallId = null
            ui.cartStallQris = null
        } else {
            syncCheckoutScheduleDefaults()
        }
    } else {
        val pid = com.jajanin.app.data.model.productIdFromCartKey(cartKey)
        val product = resolveKnownProduct(pid)
        val inv = product?.let { ui.catalogInventory[it.id] }
        val modeHint = when {
            product == null -> "same_day"
            ui.currentScreen == Screen.CHECKOUT && ui.checkoutOrderMode in allowedCartOrderModes() -> ui.checkoutOrderMode
            product.orderSchedule == "next_day" -> "pre_order"
            product.orderSchedule == "same_day" -> "same_day"
            product.isTodaySoldOut(inv) -> "pre_order"
            else -> "any"
        }
        val maxAllowed = product?.effectiveMaxOrderQty(inv, modeHint) ?: 99
        val otherQty = com.jajanin.app.data.model.totalQtyForProductInCart(ui.cart, pid) - (ui.cart[cartKey] ?: 0)
        val availableForLine = (maxAllowed - otherQty).coerceAtLeast(0)
        val clamped = qty.coerceAtMost(availableForLine)
        if (qty > availableForLine) {
            val msg = if (maxAllowed <= 0) "Stok produk ini sudah habis." else "Stok maksimal $maxAllowed porsi."
            this.showTopNotif(msg)
        }
        if (clamped <= 0) {
            ui.cart.remove(cartKey)
            if (ui.cart.isEmpty()) {
                ui.cartStallId = null
                ui.cartStallQris = null
                ui.cartStallIsOpen = true
            }
        } else {
            ui.cart[cartKey] = clamped
        }
    }
    ui.invalidate()
}

internal fun MainActivity.setCheckoutOrderMode(mode: String) {
    val target = if (mode == "pre_order") "pre_order" else "same_day"
    val allowed = allowedCartOrderModes()
    if (target !in allowed) {
        val msg = if (target == "same_day") {
            "Ada menu di keranjang yang hanya tersedia untuk Pre-Order."
        } else {
            "Ada menu di keranjang yang hanya tersedia untuk Hari Ini."
        }
        this.showTopNotif(msg)
        return
    }
    ui.checkoutOrderMode = target
    if (target == "pre_order") {
        syncCheckoutScheduleDefaults()
        if (cartRequiresQrisForPo(ui.checkoutPickupDate)) {
            ui.checkoutPayment = "qris"
        }
    }
    ui.invalidate()
}

internal fun MainActivity.setCheckoutPayment(method: String) {
    if (method == "cash" && ui.checkoutOrderMode == "pre_order" && cartRequiresQrisForPo(ui.checkoutPickupDate)) {
        this.showTopNotif(cartQrisRequiredReason(ui.checkoutPickupDate), long = true)
        ui.checkoutPayment = "qris"
        ui.invalidate()
        return
    }
    ui.checkoutPayment = if (method == "cash") "cash" else "qris"
    ui.invalidate()
}

/** Buka layar checkout: pastikan login + keranjang tidak kosong + ambil info warung. */
internal fun MainActivity.openCheckout() {
    if (ui.myAccountStatus == "suspended") {
        this.showTopNotif("Akun ditangguhkan. Kamu tidak bisa memesan.", long = true)
        return
    }
    pruneUnavailableCartItems(showToast = true)
    if (ui.cart.isEmpty()) {
        this.showTopNotif("Keranjang masih kosong.")
        return
    }
    if (!SupabaseRepository.hasSession()) {
        this.showTopNotif("Masuk sebagai pembeli untuk memesan.")
        showAuthForm(false)
        return
    }
    // Pastikan cartStallId selalu terisi dari item keranjang.
    if (ui.cartStallId.isNullOrBlank()) {
        val firstPid = ui.cart.keys.firstOrNull()?.let { com.jajanin.app.data.model.productIdFromCartKey(it) }
        ui.cartStallId = firstPid?.let { pid -> resolveKnownProduct(pid)?.stallId }
    }
    // Nomor HP wajib sebelum memesan (akun lama yang belum punya).
    if (ui.myPhone.isBlank()) {
        authScope.launch {
            ui.myPhone = runCatching { PhoneRepository.myPhone() }.getOrNull().orEmpty()
            if (ui.myPhone.isBlank()) showPhoneGate { openCheckout() }
            else openCheckout()
        }
        return
    }
    ui.placingOrder = false
    ui.checkoutPayment = "cash"
    ui.cartStallQris = "midtrans_sandbox"
    ui.checkoutPoSlots = emptyMap()
    syncCheckoutScheduleDefaults()
    ui.go(Screen.CHECKOUT)
    refreshOrderingStatus()
    authScope.launch {
        val stallId = ui.cartStallId
        if (stallId.isNullOrBlank()) {
            ui.cartStallQris = "midtrans_sandbox"
            ui.invalidate()
            return@launch
        }
        val stall = withTimeoutOrNull(8_000L) {
            runCatching { OrderRepository.fetchStall(stallId) }.getOrNull()
        }
        ui.cartStallName = stall?.name ?: "Kantin Jajanin"
        ui.cartStallIsOpen = stall?.isOpen ?: true
        ui.cartStallQris = "midtrans_sandbox"
        if (!ui.cartStallIsOpen) {
            this@openCheckout.showTopNotif("${ui.cartStallName} sedang tutup.", long = true)
        }
        if (ui.checkoutOrderMode == "pre_order" && ui.checkoutPickupDate.isNotBlank() && cartRequiresQrisForPo(ui.checkoutPickupDate)) {
            ui.checkoutPayment = "qris"
        }
        val poProducts = cartProducts().filter { it.allowsNextDay }
        if (poProducts.isNotEmpty()) {
            val mergedSlots = LinkedHashMap<String, com.jajanin.app.data.repository.PoDateSlot>()
            for (poProd in poProducts) {
                val avail = withTimeoutOrNull(6_000L) {
                    OrderRepository.fetchPoSlotAvailability(poProd.id)
                } ?: continue
                for ((dateKey, slot) in avail.dates) {
                    val existing = mergedSlots[dateKey]
                    mergedSlots[dateKey] = if (existing == null) {
                        slot
                    } else {
                        val rem = when {
                            existing.remaining == null -> slot.remaining
                            slot.remaining == null -> existing.remaining
                            else -> minOf(existing.remaining, slot.remaining)
                        }
                        com.jajanin.app.data.repository.PoDateSlot(
                            used = maxOf(existing.used, slot.used),
                            quota = existing.quota ?: slot.quota,
                            remaining = rem,
                            closed = existing.closed || slot.closed,
                            closeReason = existing.closeReason ?: slot.closeReason,
                        )
                    }
                }
            }
            if (mergedSlots.isNotEmpty()) {
                ui.checkoutPoSlots = mergedSlots
            }
        }
        ui.invalidate()
    }
}

/**
 * Status pemesanan dari server (flag blackout WIB + "Pesanan hari ini: X/2").
 * Hanya cerminan untuk UX; place_order di backend selalu memeriksa ulang.
 */
internal fun MainActivity.refreshOrderingStatus() {
    if (!SupabaseRepository.hasSession()) {
        ui.orderingBlocked = false
        ui.orderingBlockMessage = null
        ui.ordersToday = 0
        ui.orderingStatusLoading = false
        ui.invalidate()
        return
    }
    orderingStatusJob?.cancel()
    ui.orderingStatusLoading = true
    ui.invalidate()
    orderingStatusJob = authScope.launch {
        runCatching { OrderRepository.fetchOrderingStatus() }
            .onSuccess { status ->
                ui.orderingBlocked = status.blocked
                ui.orderingBlockMessage = status.blockMessage
                ui.ordersToday = status.ordersToday
                applyServerTime(status.serverTime)
            }
            .onFailure {
                // Gagal probe = jangan blokir UI; backend tetap menegakkan aturan.
                ui.orderingBlocked = false
                ui.orderingBlockMessage = null
            }
        ui.orderingStatusLoading = false
        ui.invalidate()
    }
}

/**
 * Antrean aktif warung di keranjang dari server (maksimal 10).
 * Hanya cerminan untuk UX; place_order di backend selalu memeriksa ulang.
 */
internal fun MainActivity.refreshStallAvailability() {
    val stallId = ui.cartStallId
    if (!SupabaseRepository.hasSession() || stallId == null) {
        ui.stallActiveOrders = -1
        ui.stallFull = false
        ui.stallLoading = false
        ui.invalidate()
        return
    }
    stallAvailJob?.cancel()
    ui.stallLoading = true
    ui.invalidate()
    stallAvailJob = authScope.launch {
        runCatching { OrderRepository.fetchStallAvailability(stallId) }
            .onSuccess { avail ->
                ui.stallActiveOrders = avail.activeOrders
                ui.stallFull = avail.isFull
            }
            .onFailure {
                // Gagal probe = jangan blokir UI; backend tetap menegakkan aturan.
                ui.stallActiveOrders = -1
                ui.stallFull = false
            }
        ui.stallLoading = false
        ui.invalidate()
    }
}

/**
 * Sinkron jam server WIB ("yyyy-MM-dd HH:mm:ss") ke offset lokal sehingga
 * UI bisa menampilkan jam live tanpa polling tiap detik. Jam perangkat
 * tidak dipercaya untuk penegakan — hanya untuk tampilan.
 */
internal fun MainActivity.applyServerTime(serverTime: String) {
    val clean = serverTime.replace('T', ' ').take(19)
    val parsed = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Jakarta")
        }.parse(clean)?.time
    }.getOrNull() ?: return
    ui.serverBaseMillis = parsed
    ui.serverBaseElapsed = android.os.SystemClock.elapsedRealtime()
    ui.invalidate()
}

/**
 * Buat order dari seluruh keranjang lewat RPC server-side.
 * Harga dihitung dari database; total client tidak dipercaya.
 */
internal fun MainActivity.placeCartOrder() {
    val self = this
    if (ui.placingOrder) return
    if (ui.cart.isEmpty()) {
        this.showTopNotif("Keranjang masih kosong.")
        return
    }
    if (!SupabaseRepository.hasSession()) {
        this.showTopNotif("Masuk sebagai pembeli untuk memesan.")
        showAuthForm(false)
        return
    }
    if (ui.myAccountStatus == "suspended") {
        this.showTopNotif("Akun ditangguhkan. Kamu tidak bisa memesan.", long = true)
        return
    }
    // Pengaman: tanpa nomor HP tidak boleh memesan.
    if (ui.myPhone.isBlank()) {
        showPhoneGate { placeCartOrder() }
        return
    }
    val removedCount = pruneUnavailableCartItems(showToast = false)
    if (removedCount > 0) {
        this.showTopNotif("Ada $removedCount menu yang sudah tidak tersedia dan dihapus dari keranjang. Periksa kembali pesananmu.", long = true)
        return
    }
    if (!ui.cartStallIsOpen) {
        this.showTopNotif("${ui.cartStallName} sedang tutup dan belum menerima pesanan.", long = true)
        return
    }
    val beforeMode = ui.checkoutOrderMode
    val beforeDate = ui.checkoutPickupDate
    val beforePayment = ui.checkoutPayment
    syncCheckoutScheduleDefaults(preferPoWhenTodaySoldOut = false)
    if (ui.checkoutOrderMode == "pre_order") {
        val restrictedDates = allowedCartPoDates()
        if (restrictedDates != null && restrictedDates.isEmpty()) {
            this.showTopNotif("Tidak ada tanggal Pre-Order yang tersedia untuk menu di keranjang.", long = true)
            ui.invalidate()
            return
        }
        if (ui.checkoutPickupDate.isBlank()) {
            this.showTopNotif("Pilih tanggal Pre-Order yang valid terlebih dahulu.", long = true)
            ui.invalidate()
            return
        }
    }
    if (ui.checkoutOrderMode != beforeMode ||
        (ui.checkoutOrderMode == "pre_order" && ui.checkoutPickupDate != beforeDate) ||
        ui.checkoutPayment != beforePayment
    ) {
        ui.invalidate()
        this.showTopNotif("Jadwal atau metode pembayaran diperbarui mengikuti batas waktu terbaru. Periksa lalu ketuk Buat Pesanan lagi.", long = true)
        return
    }
    val lines = ui.cart.entries.mapNotNull { (cartKey, qty) ->
        val pid = com.jajanin.app.data.model.productIdFromCartKey(cartKey)
        if (qty <= 0 || resolveKnownProduct(pid) == null) null
        else com.jajanin.app.data.repository.OrderLineDraft(
            menuItemId = pid,
            quantity = qty,
            variantLabel = com.jajanin.app.data.model.variantLabelFromCartKey(cartKey),
        )
    }
    if (lines.isEmpty()) {
        this.showTopNotif("Keranjang masih kosong.")
        return
    }
    // Validasi cepat Dual-Bucket di sisi klien (database place_order_v3 tetap penegak atomik akhir)
    val groupedByProd = lines.groupBy { it.menuItemId }.mapValues { (_, list) -> list.sumOf { it.quantity } }
    for ((pid, totalQty) in groupedByProd) {
        val prod = resolveKnownProduct(pid) ?: continue
        val inv = ui.catalogInventory[pid]
        if (prod.isSoldOut(inv)) {
            this.showTopNotif("Stok ${prod.name} sedang habis. Hapus dari keranjang untuk melanjutkan.", long = true)
            ui.invalidate()
            return
        }
        if (ui.checkoutOrderMode == "same_day") {
            val availStock = prod.effectiveAvailableStock(inv)
            if (prod.isTodaySoldOut(inv) || (availStock != null && totalQty > availStock)) {
                val poHint = if (prod.allowsNextDay && !prod.isPoQuotaExhausted(inv)) " Pilih Pre-Order (PO) untuk tanggal berikutnya." else ""
                this.showTopNotif("Stok hari ini ${prod.name} tersisa ${availStock ?: 0} porsi (di keranjang: $totalQty).$poHint", long = true)
                ui.invalidate()
                return
            }
        } else {
            val slot = ui.checkoutPoSlots[ui.checkoutPickupDate]
            if (slot != null && slot.closed) {
                this.showTopNotif(slot.closeReason ?: "KUOTA PO HABIS untuk tanggal ini.", long = true)
                ui.invalidate()
                return
            }
            val poRem = slot?.remaining ?: prod.effectivePoQuota
            if (slot == null && prod.isPoQuotaExhausted(inv)) {
                this.showTopNotif("KUOTA PO HABIS untuk ${prod.name}.", long = true)
                ui.invalidate()
                return
            }
            if (poRem != null && totalQty > poRem) {
                this.showTopNotif("Sisa kuota PO ${prod.name} pada tanggal ini hanya $poRem porsi.", long = true)
                ui.invalidate()
                return
            }
        }
    }
    val requestedMethod = ui.checkoutPayment
    ui.placingOrder = true
    ui.motion.checkoutMorph.setLoading(android.os.SystemClock.uptimeMillis())
    ui.invalidate()
    authScope.launch {
        try {
            val chosenMode = ui.checkoutOrderMode
            val chosenSession = ui.checkoutPickupSession
            val chosenDate = if (chosenMode == "pre_order") ui.checkoutPickupDate else null
            val qrisMandatory = chosenMode == "pre_order" && chosenDate != null && cartRequiresQrisForPo(chosenDate)
            val method = if (qrisMandatory || requestedMethod == "qris") "qris" else "cash"
            ui.checkoutPayment = method
            val placed = withTimeout(12_000L) {
                OrderRepository.placeOrder(
                    lines = lines,
                    paymentMethod = method,
                    orderMode = chosenMode,
                    pickupSession = chosenSession,
                    pickupDate = chosenDate,
                )
            }
            ui.motion.checkoutMorph.setSuccess("Pesanan dibuat!", android.os.SystemClock.uptimeMillis())
            ui.invalidate()
            if (!ui.isReducedMotion()) kotlinx.coroutines.delay(420L)
            ui.cart.clear()
            ui.cartStallId = null
            ui.cartStallQris = null
            ui.cartStallIsOpen = true
            ui.lastOrderId = placed.id
            ui.selectedBuyerOrderId = placed.id
            ui.lastOrderPickup = placed.pickupCode
            ui.lastOrderTotal = placed.totalIdr
            ui.lastOrderMethod = placed.paymentMethod
            recordBuyerOrderSeed(placed.id, placed.status, placed.paymentStatus)
            refreshUnreadChats()
            refreshChatList(silent = true)
            if (method == "qris") {
                ui.lastOrderStatus = placed.status
                refreshMyOrders()
                openMidtransPayment(
                    orderId = placed.id,
                    amountIdr = placed.totalIdr,
                    expiresAt = placed.paymentExpiresAt,
                )
            } else {
                refreshMyOrders()
                ui.lastOrderStatus = placed.status
                ui.popTransientCheckoutScreens()
                ui.go(Screen.READY)
                val schedMsg = if (placed.orderMode == "pre_order") {
                    val dateLabel = com.jajanin.app.data.repository.formatCalendarShortChip(placed.pickupDate.ifBlank { ui.checkoutPickupDate })
                    "Pre-Order $dateLabel (${placed.pickupSession}) dibuat. Bayar tunai saat ambil."
                } else {
                    "Pesanan hari ini (${placed.pickupSession}) dibuat. Bayar tunai saat ambil."
                }
                self.showTopNotif(schedMsg, long = true)
            }
            ui.motion.checkoutMorph.reset()
        } catch (error: CancellationException) {
            ui.motion.checkoutMorph.reset()
            throw error
        } catch (error: Throwable) {
            ui.motion.checkoutMorph.setError(android.os.SystemClock.uptimeMillis())
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            self.showTopNotif(msg, long = true)
        } finally {
            ui.placingOrder = false
            ui.invalidate()
            refreshOrderingStatus()
        }
    }
}

/** Layar pembayaran Midtrans Sandbox: buat sesi QRIS dinamis / Snap + timer 5 menit + cek status otomatis. */
internal fun MainActivity.openMidtransPayment(
    orderId: String,
    amountIdr: Int,
    expiresAt: String? = null,
    forceSnap: Boolean = false,
) {
    val self = this
    ui.qrisOrderId = orderId
    ui.qrisAmount = amountIdr
    ui.qrisExpiresAt = expiresAt
    ui.qrisProofUrl = null
    ui.qrisProofUploading = false
    ui.qrisProofSubmitting = false
    ui.qrisImageUrl = null
    ui.qrisQrString = null
    ui.qrisRedirectUrl = null
    ui.qrisGatewayOrderId = null
    ui.qrisPaymentChannel = if (forceSnap) "snap" else "qris"
    ui.qrisError = null
    ui.qrisCheckingStatus = false
    ui.qrisSavingImage = false
    ui.qrisExpiryTriggeredForId = null
    ui.qrisLoading = true
    ui.go(Screen.QRIS)
    createPaymentJob?.cancel()
    createPaymentJob = authScope.launch {
        try {
            val session = withTimeout(18_000L) {
                OrderRepository.createGatewayPayment(orderId = orderId, forceSnap = forceSnap)
            }
            if (ui.qrisOrderId != orderId || ui.currentScreen != Screen.QRIS || self.isFinishing || self.isDestroyed) {
                return@launch
            }
            if (session.status.equals("paid", ignoreCase = true) ||
                session.status.equals("settlement", ignoreCase = true) ||
                session.status.equals("capture", ignoreCase = true)
            ) {
                self.onMidtransPaymentCompleted(orderId, STATUS_PENDING)
                return@launch
            }
            val fetchedQrUrl = session.qrUrl?.takeIf { it.isNotBlank() }
            ui.qrisImageUrl = fetchedQrUrl
            ui.qrisQrString = session.qrString?.takeIf { it.isNotBlank() }
            ui.qrisRedirectUrl = session.redirectUrl?.takeIf { it.isNotBlank() }
            ui.qrisGatewayOrderId = session.gatewayOrderId
            ui.qrisPaymentChannel = session.paymentChannel
            ui.qrisEnvironment = session.environment
            if (!session.expiresAt.isNullOrBlank()) ui.qrisExpiresAt = session.expiresAt
            ui.qrisLoading = false
            ui.qrisError = null
            if (fetchedQrUrl != null) loadProductImage(fetchedQrUrl)
            ui.invalidate()
            val fetchedRedirect = ui.qrisRedirectUrl
            if (!fetchedRedirect.isNullOrBlank() && ui.currentScreen == Screen.QRIS && !self.isFinishing && !self.isDestroyed) {
                runCatching { self.activeSnapDialog?.dismiss() }
                val snapDlg = com.jajanin.app.feature.buyer.cart.MidtransSnapDialog(
                    activity = self,
                    orderId = orderId,
                    snapUrl = fetchedRedirect,
                    amountIdr = ui.qrisAmount,
                    pickupCode = ui.lastOrderPickup,
                    isSandbox = session.environment.equals("sandbox", ignoreCase = true),
                )
                self.activeSnapDialog = snapDlg
                snapDlg.show()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (ui.qrisOrderId != orderId) return@launch
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            ui.qrisLoading = false
            ui.qrisError = msg
            ui.invalidate()
            self.showTopNotif(msg, long = true)
        }
    }
}

/** Muat ulang / buat ulang tagihan Midtrans apabila permintaan sebelumnya gagal. */
internal fun MainActivity.retryCreateGatewayPayment() {
    val orderId = ui.qrisOrderId ?: return
    openMidtransPayment(orderId = orderId, amountIdr = ui.qrisAmount, expiresAt = ui.qrisExpiresAt, forceSnap = false)
}

/** Buka kembali layar Midtrans untuk pesanan yang masih belum dibayar dari riwayat pesanan. */
internal fun MainActivity.openPaymentProofForOrder(orderId: String) {
    val cached = ui.myOrders.firstOrNull { it.id == orderId }
    if (cached != null) {
        if (cached.paymentStatus.equals("paid", ignoreCase = true)) {
            showTopNotif("Pesanan ini sudah lunas.")
            return
        }
        val rem = com.jajanin.app.data.repository.remainingPaymentSeconds(cached.effectiveDeadlineIso)
        if (cached.status.equals(STATUS_CANCELLED, ignoreCase = true) || (rem != null && rem <= 0L)) {
            onQrisTimerExpired(orderId)
            return
        }
        ui.lastOrderId = cached.id
        ui.selectedBuyerOrderId = cached.id
        ui.lastOrderPickup = cached.pickupCode
        ui.lastOrderTotal = cached.totalIdr
        ui.lastOrderMethod = cached.paymentMethod ?: "qris"
        ui.lastOrderStatus = cached.status
        if (cached.sellerStoreName.isNotBlank()) ui.cartStallName = cached.sellerStoreName
        openMidtransPayment(
            orderId = cached.id,
            amountIdr = cached.totalIdr,
            expiresAt = cached.effectiveDeadlineIso,
        )
        return
    }
    authScope.launch {
        val fresh = runCatching { OrderRepository.fetchOrderById(orderId) }.getOrNull() ?: return@launch
        if (fresh.paymentStatus.equals("paid", ignoreCase = true)) {
            showTopNotif("Pesanan ini sudah lunas.")
            return@launch
        }
        val rem = com.jajanin.app.data.repository.remainingPaymentSeconds(fresh.effectiveDeadlineIso)
        if (fresh.status.equals(STATUS_CANCELLED, ignoreCase = true) || (rem != null && rem <= 0L)) {
            onQrisTimerExpired(orderId)
            return@launch
        }
        ui.lastOrderId = fresh.id
        ui.selectedBuyerOrderId = fresh.id
        ui.lastOrderPickup = fresh.pickupCode
        ui.lastOrderTotal = fresh.totalIdr
        ui.lastOrderMethod = fresh.paymentMethod ?: "qris"
        ui.lastOrderStatus = fresh.status
        if (fresh.sellerStoreName.isNotBlank()) ui.cartStallName = fresh.sellerStoreName
        openMidtransPayment(
            orderId = fresh.id,
            amountIdr = fresh.totalIdr,
            expiresAt = fresh.effectiveDeadlineIso,
        )
    }
}

/** Cek status transaksi langsung ke Midtrans dan sinkronkan status pesanan secara atomik. */
internal fun MainActivity.checkGatewayPaymentStatus() {
    val self = this
    val orderId = ui.qrisOrderId ?: return
    if (ui.qrisCheckingStatus || ui.qrisLoading) return
    ui.qrisCheckingStatus = true
    ui.motion.paymentMorph.setLoading(android.os.SystemClock.uptimeMillis())
    ui.invalidate()
    authScope.launch {
        try {
            val res = withTimeout(15_000L) {
                OrderRepository.checkGatewayPaymentStatus(orderId)
            }
            ui.qrisCheckingStatus = false
            when {
                res.paymentStatus.equals("paid", ignoreCase = true) ||
                    res.status.equals("paid", ignoreCase = true) ||
                    res.status.equals("settlement", ignoreCase = true) ||
                    res.status.equals("capture", ignoreCase = true) -> {
                    ui.motion.paymentMorph.setSuccess("Pembayaran lunas!", android.os.SystemClock.uptimeMillis())
                    ui.invalidate()
                    if (!ui.isReducedMotion()) kotlinx.coroutines.delay(420L)
                    ui.motion.paymentMorph.reset()
                    self.onMidtransPaymentCompleted(orderId, STATUS_PENDING)
                }
                res.status.equals("deny", ignoreCase = true) && res.canRetry -> {
                    ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
                    ui.invalidate()
                    refreshMyOrders()
                    self.showTopNotif(
                        res.message?.takeIf { it.isNotBlank() } ?: "Pembayaran ditolak gateway. Silakan coba bayar lagi sebelum batas waktu.",
                        long = true,
                    )
                }
                res.paymentStatus.equals("expired", ignoreCase = true) ||
                    res.status.lowercase() in listOf("expired", "failed", "cancelled", "expire", "cancel", "deny") -> {
                    ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
                    onQrisTimerExpired(orderId)
                }
                else -> {
                    ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
                    res.qrUrl?.takeIf { it.isNotBlank() }?.let { qr ->
                        if (ui.qrisImageUrl.isNullOrBlank()) ui.qrisImageUrl = qr
                    }
                    ui.invalidate()
                    self.showTopNotif(res.message?.takeIf { it.isNotBlank() } ?: "Menunggu pembayaran Midtrans (${res.status}).")
                }
            }
        } catch (error: CancellationException) {
            ui.qrisCheckingStatus = false
            ui.motion.paymentMorph.reset()
            throw error
        } catch (error: Throwable) {
            ui.qrisCheckingStatus = false
            ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
            ui.invalidate()
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            self.showTopNotif(msg, long = true)
        }
    }
}

/** Dipanggil saat webhook atau check-payment-status memastikan Midtrans sudah lunas. */
internal fun MainActivity.onMidtransPaymentCompleted(orderId: String, status: String) {
    createPaymentJob?.cancel()
    runCatching { activeSnapDialog?.dismiss() }
    activeSnapDialog = null
    if (ui.currentScreen == Screen.READY && ui.selectedBuyerOrderId == orderId && ui.qrisOrderId == null) {
        return
    }
    ui.qrisOrderId = null
    ui.qrisLoading = false
    ui.qrisCheckingStatus = false
    ui.qrisError = null
    ui.lastOrderStatus = status.ifBlank { STATUS_PENDING }
    ui.selectedBuyerOrderId = orderId
    refreshMyOrders()
    refreshMyOrderRatings()
    refreshProducts()
    refreshChatList(silent = true)
    ui.popTransientCheckoutScreens()
    ui.go(Screen.READY)
    this.showTopNotif("Pembayaran Midtrans lunas otomatis. Pesanan diteruskan ke warung.", long = true)
}

/** Simpan gambar QRIS dinamis Midtrans ke galeri perangkat. */
internal fun MainActivity.saveQrisBitmapToGallery() {
    val self = this
    val qrUrl = ui.qrisImageUrl?.takeIf { it.isNotBlank() } ?: run {
        this.showTopNotif("Gambar QRIS belum siap disimpan.")
        return
    }
    if (ui.qrisSavingImage) return
    ui.qrisSavingImage = true
    ui.invalidate()
    authScope.launch(Dispatchers.IO) {
        try {
            val bmp = com.jajanin.app.core.ui.ProductImageCache.images[qrUrl] ?: run {
                val conn = java.net.URL(qrUrl).openConnection().apply {
                    connectTimeout = 10000
                    readTimeout = 10000
                }
                conn.getInputStream().use { android.graphics.BitmapFactory.decodeStream(it) }
            } ?: error("Gagal mengunduh gambar QR.")

            val fileName = "Jajanin_Midtrans_${ui.lastOrderPickup ?: System.currentTimeMillis()}.png"
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Jajanin")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = self.contentResolver
            val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Tidak bisa membuat file di galeri.")
            resolver.openOutputStream(uri)?.use { out ->
                if (!bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)) {
                    error("Gagal menyimpan gambar QR.")
                }
            } ?: error("Gagal membuka stream galeri.")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                values.clear()
                values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            launch(Dispatchers.Main) {
                ui.qrisSavingImage = false
                ui.invalidate()
                self.showTopNotif("QRIS tersimpan di Galeri (Pictures/Jajanin).", long = true)
            }
        } catch (error: Throwable) {
            launch(Dispatchers.Main) {
                ui.qrisSavingImage = false
                ui.invalidate()
                self.showTopNotif(error.message ?: "Gagal menyimpan QR ke galeri.", long = true)
            }
        }
    }
}

/** Salin QR string atau URL gambar QR ke clipboard untuk ditempel di aplikasi pembayaran / simulator. */
internal fun MainActivity.copyMidtransQrCode() {
    val payload = ui.qrisQrString?.takeIf { it.isNotBlank() }
        ?: ui.qrisImageUrl?.takeIf { it.isNotBlank() }
        ?: ui.qrisGatewayOrderId?.takeIf { it.isNotBlank() }
        ?: run {
            this.showTopNotif("Kode QRIS belum tersedia.")
            return
        }
    val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("Midtrans QR", payload))
    this.showTopNotif("Kode QR Midtrans disalin ke clipboard.")
}

/** Buka halaman resmi Midtrans Snap langsung di dalam aplikasi (In-App Popup). */
internal fun MainActivity.openMidtransSnapCheckout() {
    val orderId = ui.qrisOrderId ?: return
    val existingUrl = ui.qrisRedirectUrl?.takeIf { it.isNotBlank() }
    if (existingUrl != null && !isFinishing && !isDestroyed) {
        runCatching { activeSnapDialog?.dismiss() }
        val snapDlg = com.jajanin.app.feature.buyer.cart.MidtransSnapDialog(
            activity = this,
            orderId = orderId,
            snapUrl = existingUrl,
            amountIdr = ui.qrisAmount,
            pickupCode = ui.lastOrderPickup,
            isSandbox = ui.qrisEnvironment.equals("sandbox", ignoreCase = true),
        )
        activeSnapDialog = snapDlg
        snapDlg.show()
        return
    }
    openMidtransPayment(orderId = orderId, amountIdr = ui.qrisAmount, expiresAt = ui.qrisExpiresAt, forceSnap = true)
}

/** Selesaikan pembayaran Sandbox dalam 1 klik langsung di aplikasi tanpa harus copy-paste ke web simulator. */
internal fun MainActivity.openMidtransSandboxSimulator() {
    val self = this
    val orderId = ui.qrisOrderId ?: return
    if (ui.qrisCheckingStatus || ui.qrisLoading) return
    ui.qrisCheckingStatus = true
    ui.motion.paymentMorph.setLoading(android.os.SystemClock.uptimeMillis())
    ui.invalidate()
    authScope.launch {
        try {
            val res = withTimeout(15_000L) {
                OrderRepository.checkGatewayPaymentStatus(orderId = orderId, simulatePay = true)
            }
            ui.qrisCheckingStatus = false
            if (res.paymentStatus.equals("paid", ignoreCase = true) ||
                res.status.equals("paid", ignoreCase = true) ||
                res.status.equals("settlement", ignoreCase = true) ||
                res.status.equals("capture", ignoreCase = true)
            ) {
                ui.motion.paymentMorph.setSuccess("Pembayaran lunas!", android.os.SystemClock.uptimeMillis())
                ui.invalidate()
                if (!ui.isReducedMotion()) kotlinx.coroutines.delay(420L)
                ui.motion.paymentMorph.reset()
                self.onMidtransPaymentCompleted(orderId, STATUS_PENDING)
            } else {
                ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
                ui.invalidate()
                self.showTopNotif(res.message ?: "Menunggu konfirmasi Midtrans.")
            }
        } catch (error: CancellationException) {
            ui.qrisCheckingStatus = false
            ui.motion.paymentMorph.reset()
            throw error
        } catch (error: Throwable) {
            ui.qrisCheckingStatus = false
            ui.motion.paymentMorph.setError(android.os.SystemClock.uptimeMillis())
            ui.invalidate()
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            self.showTopNotif(msg, long = true)
        }
    }
}

private fun MainActivity.launchCustomTabUrl(url: String) {
    runCatching {
        val customTabs = androidx.browser.customtabs.CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        customTabs.launchUrl(this, android.net.Uri.parse(url))
    }.onFailure {
        runCatching {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        }.onFailure {
            this.showTopNotif("Tidak ada browser untuk membuka halaman pembayaran.")
        }
    }
}

/** Tampilkan foto bukti transfer lama (jika ada pada riwayat transaksi lama). */
internal fun MainActivity.showPaymentProofPreview(url: String, title: String = "Bukti Transfer") {
    val self = this
    val cached = com.jajanin.app.core.ui.ProductImageCache.images[url]
    if (cached != null) {
        val view = android.widget.ImageView(self).apply {
            setImageBitmap(cached)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(24, 24, 24, 16)
        }
        android.app.AlertDialog.Builder(self)
            .setTitle(title)
            .setView(view)
            .setPositiveButton("Tutup", null)
            .show()
        return
    }
    self.showTopNotif("Memuat foto bukti bayar...")
    authScope.launch(Dispatchers.IO) {
        val bmp = runCatching {
            val conn = java.net.URL(url).openConnection().apply { connectTimeout = 10000; readTimeout = 10000 }
            conn.getInputStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        launch(Dispatchers.Main) {
            if (bmp != null) {
                com.jajanin.app.core.ui.ProductImageCache.images[url] = bmp
                val view = android.widget.ImageView(self).apply {
                    setImageBitmap(bmp)
                    adjustViewBounds = true
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    setPadding(24, 24, 24, 16)
                }
                android.app.AlertDialog.Builder(self)
                    .setTitle(title)
                    .setView(view)
                    .setPositiveButton("Tutup", null)
                    .show()
            } else {
                self.showTopNotif("Foto bukti tidak bisa dimuat.")
            }
        }
    }
}

/** Dipanggil otomatis saat timer pembayaran Midtrans (5 menit) habis di layar pembeli. */
internal fun MainActivity.onQrisTimerExpired(orderId: String) {
    if (ui.qrisExpiryTriggeredForId == orderId) return
    ui.qrisExpiryTriggeredForId = orderId
    createPaymentJob?.cancel()
    runCatching { activeSnapDialog?.dismiss() }
    activeSnapDialog = null
    val self = this
    authScope.launch {
        runCatching { OrderRepository.expireUnpaidQrisOrders() }
        refreshMyOrders()
        refreshProducts()
        self.showTopNotif("Batas waktu pembayaran Midtrans habis. Pesanan otomatis dibatalkan.", long = true)
        if (ui.currentScreen == Screen.QRIS && ui.qrisOrderId == orderId) {
            ui.popTransientCheckoutScreens()
            ui.go(Screen.ORDERS)
        }
    }
}

/** Pembeli membatalkan pesanan miliknya sendiri selama belum lunas & masih berstatus 'pending'. */
internal fun MainActivity.cancelBuyerOrder(orderId: String) {
    val self = this
    val order = ui.myOrders.firstOrNull { it.id == orderId }
    if (order == null) {
        this.showTopNotif("Memuat detail pesanan... Coba sebentar lagi.")
        refreshMyOrders()
        return
    }
    if (!com.jajanin.app.data.repository.buyerCanCancelOrder(order)) {
        val rem = com.jajanin.app.data.repository.remainingPaymentSeconds(order.effectiveDeadlineIso)
        val msg = when {
            order.paymentStatus.equals("paid", ignoreCase = true) ->
                "Pesanan yang sudah lunas tidak dapat dibatalkan."
            order.paymentStatus.equals("waiting_verification", ignoreCase = true) || order.paymentProofUrl.isNotBlank() ->
                "Pembayaran sedang diverifikasi dan tidak dapat dibatalkan."
            rem != null && rem <= 0L ->
                "Batas waktu pembayaran sudah habis, pesanan otomatis dibatalkan."
            else ->
                "Pesanan sudah dikonfirmasi penjual dan tidak bisa dibatalkan."
        }
        this.showTopNotif(msg, long = true)
        return
    }
    val codeLabel = order.pickupCode.ifBlank { ui.lastOrderPickup ?: orderId.take(6).uppercase() }
    android.app.AlertDialog.Builder(this)
        .setTitle("Batalkan pesanan #$codeLabel?")
        .setMessage("Pesanan yang dibatalkan tidak dapat dibayar lagi dan harus membuat pesanan baru.")
        .setPositiveButton("Batalkan Pesanan") { _, _ ->
            val previousOrders = ui.myOrders
            ui.myOrders = previousOrders.filterNot { it.id == orderId }
            if (ui.currentScreen == Screen.READY && (ui.selectedBuyerOrderId == orderId || ui.lastOrderId == orderId)) {
                ui.go(Screen.ORDERS)
            } else {
                ui.invalidate()
            }
            authScope.launch {
                try {
                    OrderRepository.cancelBuyerPendingOrder(orderId)
                    recordBuyerOrderSeed(orderId, STATUS_CANCELLED, order?.paymentStatus ?: "unpaid")
                    refreshMyOrders()
                    refreshOrderingStatus()
                    refreshProducts()
                    self.showTopNotif("Pesanan #$codeLabel berhasil dibatalkan & kuota dikembalikan.")
                } catch (error: Throwable) {
                    ui.myOrders = previousOrders
                    ui.invalidate()
                    refreshMyOrders()
                    self.showTopNotif(SupabaseRepository.errorMessage(error), long = true)
                }
            }
        }
        .setNegativeButton("Kembali", null)
        .show()
}

/** Penjual menandai lunas (tunai saat ambil / verifikasi QRIS). */
internal fun MainActivity.showPhoneEditor(onSaved: (() -> Unit)? = null) {
    val self = this
    val input = EditText(this).apply {
        hint = "cth. 0812xxxxxxx"
        inputType = android.text.InputType.TYPE_CLASS_PHONE
        setSingleLine(true)
        setText(ui.myPhone)
        setSelection(ui.myPhone.length)
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 0)
    }
    container.addView(input)
    android.app.AlertDialog.Builder(this).setTitle("Nomor HP")
        .setMessage("Dipakai untuk koordinasi ambil pesanan dan info order penting.")
        .setView(container)
        .setPositiveButton("Simpan", null)
        .setNegativeButton("Batal", null)
        .show()
        .also { dialog ->
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString().trim()
                if (PhoneRepository.normalizePhone(raw) == null) {
                    this.showTopNotif("Nomor HP tidak valid. Gunakan 08... atau +62...")
                    return@setOnClickListener
                }
                val saveBtn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                saveBtn.isEnabled = false
                authScope.launch {
                    try {
                        val saved = runCatching { PhoneRepository.setMyPhone(raw) }
                            .getOrElse { PhoneRepository.normalizePhone(raw) ?: raw }
                        ui.myPhone = saved
                        ui.myStallId?.let { stallId ->
                            OrderRepository.syncStallContactMetadata(stallId, ui.myDisplayName, saved)
                        }
                        ui.invalidate()
                        dialog.dismiss()
                        self.showTopNotif("Nomor HP disimpan.")
                        onSaved?.invoke()
                    } catch (error: Throwable) {
                        saveBtn.isEnabled = true
                        self.showTopNotif(SupabaseRepository.errorMessage(error), long = true)
                    }
                }
            }
        }
    input.requestFocus()
}

/** Gerbang wajib-HP sebelum memesan (akun lama tanpa nomor). */
internal fun MainActivity.showPhoneGate(onReady: () -> Unit) {
    android.app.AlertDialog.Builder(this).setTitle("Lengkapi nomor HP")
        .setMessage("Nomor HP wajib diisi sebelum memesan, untuk koordinasi pengambilan pesanan.")
        .setPositiveButton("Isi nomor") { _, _ -> showPhoneEditor { onReady() } }
        .setNegativeButton("Nanti", null)
        .show()
}

