package com.jajanin.app

import com.jajanin.app.feature.buyer.*
import com.jajanin.app.feature.seller.*
import com.jajanin.app.feature.developer.*
import com.jajanin.app.feature.inbox.*
import com.jajanin.app.feature.chat.*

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
import android.widget.FrameLayout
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
import com.jajanin.app.core.ui.LiquidGlassNavHost
import com.jajanin.app.core.ui.ProductImageCache
import com.jajanin.app.core.ui.ResponsiveLayout
import com.jajanin.app.core.ui.adaptiveDialogWidthPx
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.TopNotifBanner
import com.jajanin.app.core.ui.components.dismissTopNotif
import com.jajanin.app.core.ui.components.showTopNotif
import com.jajanin.app.core.ui.isTerminalStatus
import com.jajanin.app.core.ui.showThemedInfo
import com.jajanin.app.core.ui.showThemedOptions
import com.jajanin.app.core.update.OtaPublishDraft
import com.jajanin.app.core.update.OtaRelease
import com.jajanin.app.core.update.TopOtaUpdateBanner
import com.jajanin.app.core.update.checkForOtaUpdate
import com.jajanin.app.core.update.publishOtaApkFromUri
import com.jajanin.app.core.update.resumePendingOtaIfPermitted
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
import com.jajanin.app.data.repository.OnlinePresenceSession
import com.jajanin.app.data.repository.OrderObserver
import com.jajanin.app.data.repository.OrderRepository
import com.jajanin.app.data.repository.PhoneRepository
import com.jajanin.app.data.repository.PlacedOrder
import com.jajanin.app.data.repository.ProductDraft
import com.jajanin.app.data.repository.RegisterResult
import com.jajanin.app.data.repository.SellerInvite
import com.jajanin.app.data.repository.StallInfo
import com.jajanin.app.data.repository.SupabaseRepository
import com.jajanin.app.feature.auth.NativeLoginOverlay
import com.jajanin.app.feature.seller.menu.NativeProductFormOverlay
import com.jajanin.app.feature.buyer.exp.EXP_MAX_LEVEL
import com.jajanin.app.feature.buyer.exp.ExpEntry
import com.jajanin.app.feature.buyer.exp.ExpRepository
import com.jajanin.app.feature.buyer.exp.expLevel
import com.jajanin.app.feature.buyer.exp.expNextAt
import com.jajanin.app.notifications.NotificationHelper
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

class MainActivity : Activity() {
    internal lateinit var ui: JajaninView

    /** Akses tema gelap untuk helper dialog bertema. */
    internal fun isDarkMode(): Boolean = ui.darkMode
    internal val authScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal var inlineSearch: InlineSearchOverlay? = null
    internal var topNotifBanner: TopNotifBanner? = null
    internal var topOtaUpdateBanner: TopOtaUpdateBanner? = null
    internal lateinit var loginOverlay: NativeLoginOverlay
    internal lateinit var productFormOverlay: NativeProductFormOverlay
    private var rootFrame: FrameLayout? = null
    private var outerSafeBox: FrameLayout? = null
    private var safeCanvasFrame: FrameLayout? = null
    private var safeInsets = ResponsiveLayout.SafeInsetsPx(0, 0, 0, 0, 0)
    private var viewportCentered = false
    private val sideBorderPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    internal var pendingPasswordRecovery = false
    internal var adminObserver: OrderObserver? = null
    internal var adminRefreshJob: Job? = null
    internal var adminStatusBusy = false
    internal var productObserver: OrderObserver? = null
    internal var productRefreshJob: Job? = null
    internal var maintenanceObserver: OrderObserver? = null
    private var maintenanceOverlay: FrameLayout? = null
    private var maintenanceTitleTv: android.widget.TextView? = null
    private var maintenanceMsgTv: android.widget.TextView? = null
    private var maintenanceDevBtn: android.widget.TextView? = null
    internal var maintenanceDevLoginBypass: Boolean = false
    internal val REQUEST_PRODUCT_IMAGE = 8301
    internal val REQUEST_QRIS_IMAGE = 8302
    internal val REQUEST_OTA_APK = 8303
    internal val REQUEST_PAYMENT_PROOF = 8304
    internal val REQUEST_STORE_LOGO = 8305
    internal val REQUEST_STORE_BANNER = 8306
    internal val REQUEST_PROFILE_AVATAR = 8307
    internal val REQUEST_REPORT_EVIDENCE_1 = 8308
    internal val REQUEST_REPORT_EVIDENCE_2 = 8309
    internal var activeSellerReport: com.jajanin.app.feature.buyer.ActiveSellerReportHolder? = null
    internal var pendingOtaRelease: OtaRelease? = null
    internal var pendingOtaPublishDraft: OtaPublishDraft? = null
    internal var otaPromptedVersion: Int = -1
    internal var otaCheckJob: Job? = null
    internal var otaDownloadJob: Job? = null
    internal var autoRefreshJob: Job? = null
    internal var activeSnapDialog: com.jajanin.app.feature.buyer.cart.MidtransSnapDialog? = null
    internal var createPaymentJob: Job? = null
    internal var loggingOut: Boolean = false
    internal val inFlightOrderIds = HashSet<String>()
    internal var productImageUploadJob: Job? = null
    internal var productFormSessionId: Long = 0L
    internal val togglingProductIds = HashSet<String>()
    internal var storeOpenToggling: Boolean = false
    internal var setNewPasswordDialog: android.app.AlertDialog? = null
    internal var buyerOrdersSeeded = false
    internal val knownBuyerOrderStatuses = HashMap<String, String>()
    internal val knownBuyerPaymentStatuses = HashMap<String, String>()
    internal var sellerOrdersSeeded = false
    internal val knownSellerOrderIds = HashSet<String>()
    internal val knownSellerPaymentStatuses = HashMap<String, String>()
    internal val promptedCompletedRatingIds = HashSet<String>()

    private fun notifStatePrefs() = getSharedPreferences("jajanin_order_notif_state", MODE_PRIVATE)

    internal fun recordBuyerOrderSeed(orderId: String, status: String, paymentStatus: String) {
        val uid = SupabaseRepository.currentUid().orEmpty()
        val normStatus = status.lowercase()
        val normPay = paymentStatus.lowercase()
        knownBuyerOrderStatuses[orderId] = normStatus
        knownBuyerPaymentStatuses[orderId] = normPay
        buyerOrdersSeeded = true
        if (uid.isNotBlank()) {
            notifStatePrefs().edit()
                .putBoolean("buyer_seeded:$uid", true)
                .putString("buyer_status:$uid:$orderId", normStatus)
                .putString("buyer_pay:$uid:$orderId", normPay)
                .apply()
        }
    }

    internal fun resetOrderNotificationState() {
        buyerOrdersSeeded = false
        knownBuyerOrderStatuses.clear()
        knownBuyerPaymentStatuses.clear()
        sellerOrdersSeeded = false
        knownSellerOrderIds.clear()
        knownSellerPaymentStatuses.clear()
        promptedCompletedRatingIds.clear()
    }

    internal fun detectAndNotifyBuyerOrderChanges(orders: List<AdminOrder>) {
        val uid = SupabaseRepository.currentUid().orEmpty()
        val prefs = notifStatePrefs()
        val wasSeeded = buyerOrdersSeeded || (uid.isNotBlank() && prefs.getBoolean("buyer_seeded:$uid", false))
        if (!wasSeeded) {
            val editor = prefs.edit()
            if (uid.isNotBlank()) editor.putBoolean("buyer_seeded:$uid", true)
            orders.forEach { order ->
                val st = order.status.lowercase()
                val pay = order.paymentStatus.lowercase()
                knownBuyerOrderStatuses[order.id] = st
                knownBuyerPaymentStatuses[order.id] = pay
                if (uid.isNotBlank()) {
                    editor.putString("buyer_status:$uid:${order.id}", st)
                    editor.putString("buyer_pay:$uid:${order.id}", pay)
                }
            }
            editor.apply()
            buyerOrdersSeeded = true
            return
        }
        buyerOrdersSeeded = true
        val editor = prefs.edit()
        var statusChangedCount = 0
        var newlyCompletedForRating: AdminOrder? = null
        orders.forEach { order ->
            val newStatus = order.status.lowercase()
            val persistedStatus = if (uid.isNotBlank()) prefs.getString("buyer_status:$uid:${order.id}", null) else null
            val oldStatus = knownBuyerOrderStatuses[order.id] ?: persistedStatus
            knownBuyerOrderStatuses[order.id] = newStatus
            if (uid.isNotBlank()) editor.putString("buyer_status:$uid:${order.id}", newStatus)

            val newPay = order.paymentStatus.lowercase()
            val persistedPay = if (uid.isNotBlank()) prefs.getString("buyer_pay:$uid:${order.id}", null) else null
            val oldPay = knownBuyerPaymentStatuses[order.id] ?: persistedPay
            knownBuyerPaymentStatuses[order.id] = newPay
            if (uid.isNotBlank()) editor.putString("buyer_pay:$uid:${order.id}", newPay)

            if (oldStatus != null && oldStatus != newStatus) {
                statusChangedCount++
                val store = order.sellerStoreName.takeIf { it.isNotBlank() } ?: "Penjual"
                val roomSuffix = order.pickupRoom.takeIf { it.isNotBlank() }?.let { " di $it" }.orEmpty()
                val title = when (newStatus) {
                    STATUS_CONFIRMED -> "Pesanan #${order.pickupCode} Dikonfirmasi"
                    STATUS_PREPARING, "processing" -> "Pesanan #${order.pickupCode} Sedang Disiapkan"
                    STATUS_READY -> "Pesanan #${order.pickupCode} Siap Diambil!"
                    STATUS_COMPLETED -> "Pesanan #${order.pickupCode} Selesai"
                    STATUS_CANCELLED -> "Pesanan #${order.pickupCode} Dibatalkan"
                    else -> "Status Pesanan #${order.pickupCode} Diperbarui"
                }
                val body = when (newStatus) {
                    STATUS_CONFIRMED -> "$store telah menerima pesananmu (${order.itemsSummary})."
                    STATUS_PREPARING, "processing" -> "$store sedang menyiapkan pesananmu."
                    STATUS_READY -> "Pesananmu sudah siap diambil$roomSuffix. Tunjukkan kode #${order.pickupCode}."
                    STATUS_COMPLETED -> "Terima kasih! Pesanan #${order.pickupCode} telah selesai."
                    STATUS_CANCELLED -> {
                        val reasonLine = order.cancelReason.takeIf { it.isNotBlank() }?.let { " Alasan: $it." }.orEmpty()
                        "Pesanan #${order.pickupCode} dibatalkan oleh $store.$reasonLine Kuota pesananmu telah dikembalikan."
                    }
                    else -> "Status pesanan #${order.pickupCode} berubah menjadi $newStatus."
                }
                if (newStatus == STATUS_CANCELLED) {
                    refreshOrderingStatus()
                }
                if (newStatus == STATUS_COMPLETED &&
                    newlyCompletedForRating == null &&
                    !ui.myOrderRatings.containsKey(order.id) &&
                    promptedCompletedRatingIds.add(order.id)
                ) {
                    newlyCompletedForRating = order
                }
                NotificationHelper.showOrderUpdate(
                    context = this,
                    notificationKey = "order:${order.id}:status:$newStatus",
                    orderId = order.id,
                    title = title,
                    body = body,
                    targetRole = "buyer",
                )
            }

            if (oldPay != null && oldPay != newPay && (newPay == "paid" || newPay == "rejected")) {
                statusChangedCount++
                val title = if (newPay == "paid") {
                    "Pembayaran #${order.pickupCode} Lunas"
                } else {
                    "Pembayaran #${order.pickupCode} Ditolak"
                }
                val body = if (newPay == "paid") {
                    if (order.paymentMethod.equals("qris", ignoreCase = true)) {
                        "Pembayaran Midtrans untuk pesanan #${order.pickupCode} sudah terkonfirmasi lunas otomatis."
                    } else {
                        "Pembayaran tunai pesanan #${order.pickupCode} telah ditandai lunas oleh penjual."
                    }
                } else {
                    "Pembayaran pesanan #${order.pickupCode} belum berhasil. Silakan coba lagi."
                }
                NotificationHelper.showOrderUpdate(
                    context = this,
                    notificationKey = "order:${order.id}:pay:$newPay",
                    orderId = order.id,
                    title = title,
                    body = body,
                    targetRole = "buyer",
                )
            }
        }
        editor.apply()
        if (statusChangedCount > 0) {
            ui.unreadOrderNotifCount += statusChangedCount
            ui.invalidate()
        }
        val completedToRate = newlyCompletedForRating
        if (completedToRate != null &&
            ui.myRole == "buyer" &&
            !isFinishing &&
            !isDestroyed &&
            ui.currentScreen != Screen.LOGIN &&
            ui.currentScreen != Screen.PRODUCT_FORM
        ) {
            ui.post {
                if (!isFinishing && !isDestroyed && !ui.myOrderRatings.containsKey(completedToRate.id)) {
                    showOrderRatingDialog(completedToRate)
                }
            }
        }
    }

    internal fun detectAndNotifySellerOrderChanges(orders: List<AdminOrder>) {
        val uid = SupabaseRepository.currentUid().orEmpty()
        val prefs = notifStatePrefs()
        val wasSeeded = sellerOrdersSeeded || (uid.isNotBlank() && prefs.getBoolean("seller_seeded:$uid", false))
        val editor = prefs.edit()
        if (!wasSeeded) {
            orders.forEach { order ->
                knownSellerOrderIds.add(order.id)
                val newPay = order.paymentStatus.lowercase()
                knownSellerPaymentStatuses[order.id] = newPay
                if (uid.isNotBlank()) {
                    editor.putBoolean("seller_notified:$uid:${order.id}", true)
                    editor.putString("seller_pay:$uid:${order.id}", newPay)
                }
            }
            if (uid.isNotBlank()) editor.putBoolean("seller_seeded:$uid", true)
            editor.apply()
            sellerOrdersSeeded = true
            return
        }
        orders.forEach { order ->
            val notifKey = "seller_notified:$uid:${order.id}"
            val alreadyNotified = knownSellerOrderIds.contains(order.id) ||
                (uid.isNotBlank() && prefs.getBoolean(notifKey, false))
            knownSellerOrderIds.add(order.id)
            if (uid.isNotBlank()) editor.putBoolean(notifKey, true)

            val payKey = "seller_pay:$uid:${order.id}"
            val newPay = order.paymentStatus.lowercase()
            val oldPay = knownSellerPaymentStatuses[order.id]
                ?: (if (uid.isNotBlank()) prefs.getString(payKey, null) else null)
            knownSellerPaymentStatuses[order.id] = newPay
            if (uid.isNotBlank()) editor.putString(payKey, newPay)

            if (!alreadyNotified && order.status.equals(STATUS_PENDING, ignoreCase = true)) {
                val summary = order.itemsSummary.ifBlank { "${order.itemCount} item" }
                NotificationHelper.showOrderUpdate(
                    context = this,
                    notificationKey = "order:${order.id}:new",
                    orderId = order.id,
                    title = "Pesanan Baru #${order.pickupCode}",
                    body = "${order.buyerName} memesan $summary (${formatRupiah(order.totalIdr)})",
                    targetRole = "seller",
                )
            } else if (alreadyNotified && oldPay != null && oldPay != newPay && newPay == "paid" && order.paymentMethod.equals("qris", ignoreCase = true)) {
                NotificationHelper.showOrderUpdate(
                    context = this,
                    notificationKey = "order:${order.id}:midtrans_paid",
                    orderId = order.id,
                    title = "Pembayaran Midtrans #${order.pickupCode} Lunas",
                    body = "${order.buyerName} telah menyelesaikan pembayaran (${formatRupiah(order.totalIdr)}). Pesanan siap diproses.",
                    targetRole = "seller",
                )
            }
        }
        if (uid.isNotBlank()) editor.putBoolean("seller_seeded:$uid", true)
        editor.apply()
        sellerOrdersSeeded = true
    }

    internal fun startAutoRefreshLoop() {
        autoRefreshJob?.cancel()
        autoRefreshJob = authScope.launch {
            while (true) {
                kotlinx.coroutines.delay(3_000L)
                if (!SupabaseRepository.isConfigured() || loggingOut) continue
                if (!SupabaseRepository.hasSession() || ui.myRole == null) continue
                if (ui.myRole == "seller") {
                    silentRefreshSellerTick()
                    silentRefreshChatTick()
                } else if (ui.myRole == "buyer") {
                    silentRefreshBuyerTick()
                    silentRefreshChatTick()
                }
            }
        }
    }

    // Kode akses wajib untuk memasuki role penjual & developer.
    // Cukup dimasukkan SATU KALI (saat pertama); status tersimpan permanen
    // di perangkat sehingga tidak ditanyakan lagi walau logout/restart.
    internal var sellerUnlocked: Boolean
        get() = appPrefs().getBoolean(PREF_ACCESS_SELLER, false)
        set(value) { appPrefs().edit().putBoolean(PREF_ACCESS_SELLER, value).apply() }
    internal var developerUnlocked: Boolean
        get() = appPrefs().getBoolean(PREF_ACCESS_DEVELOPER, false)
        set(value) { appPrefs().edit().putBoolean(PREF_ACCESS_DEVELOPER, value).apply() }

    /**
     * Bebas kode akses penjual bila perangkat ini sudah unlock ATAU akun
     * diundang developer (flag server seller_invited). Seller non-undangan
     * tetap wajib kode.
     */
    internal suspend fun isSellerAdmitted(): Boolean =
        sellerUnlocked || SupabaseRepository.isSellerInvited()

    /**
     * Gerbang kode akses role istimewa. Sekali benar di perangkat ini,
     * tidak diminta lagi selamanya (tidak reset saat logout).
     */
    internal fun requirePrivilegedAccess(role: String, onGranted: () -> Unit) {
        if (role == "seller" && sellerUnlocked) { onGranted(); return }
        if (role == "developer" && developerUnlocked) { onGranted(); return }
        val label = if (role == "seller") "Penjual" else "Developer"
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val input = EditText(this).apply {
            hint = "Kode akses $label"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setSingleLine(true)
        }
        container.addView(input)
        android.app.AlertDialog.Builder(this).setTitle("Kode akses $label")
            .setMessage("Masukkan kode akses untuk memasuki role $label.")
            .setView(container)
            .setPositiveButton("Masuk") { _, _ ->
                val expected = if (role == "seller") SELLER_ACCESS_CODE else DEVELOPER_ACCESS_CODE
                if (input.text.toString().trim() == expected) {
                    if (role == "seller") sellerUnlocked = true else developerUnlocked = true
                    onGranted()
                } else {
                    this.showTopNotif("Kode akses salah.")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
        input.requestFocus()
        input.post {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    @Serializable
    internal data class SellerStallId(val id: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppIcon.init(this)
        ui = JajaninView(this)
        loadFavorites()
        ui.setDarkMode(resolveTheme())
        ui.themeLabel = themeModeLabel()
        ui.reduceMotionPref = isReduceMotionEnabled()
        ui.lowPerfPref = isLowPerfModeEnabled()

        // Root edge-to-edge dengan warna latar tema agar area status bar, notch/cutout,
        // navigation bar, dan margin tablet selalu menyatu mulus tanpa bar hitam/putih.
        val root = FrameLayout(this).apply {
            setBackgroundColor(ui.kit.bg)
            clipChildren = false
            clipToPadding = false
        }
        rootFrame = root

        // Lapisan safe-area untuk kanvas utama + LiquidGlassNavHost + InlineSearchOverlay:
        // menyerap inset status bar, gesture/3-button nav (bawah & samping landscape),
        // serta display cutout (notch / punch-hole) agar konten tidak pernah tertutup.
        val safeOuter = object : FrameLayout(this) {
            override fun dispatchApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
                runCatching {
                    safeInsets = ResponsiveLayout.extractSafeInsets(insets)
                    applyAdaptiveCanvasLayout()
                }
                // Jangan teruskan inset sistem ke canvasFrame agar LiquidGlassNavHost tidak double-pad,
                // namun kembalikan insets mentah ke root agar sibling overlay (Login & Form Produk)
                // tetap menerima WindowInsets penuh termasuk IME keyboard di API 24-35+.
                return insets
            }

            override fun dispatchDraw(canvas: android.graphics.Canvas) {
                super.dispatchDraw(canvas)
                val inner = safeCanvasFrame
                if (viewportCentered && inner != null && inner.width > 0) {
                    sideBorderPaint.color = ui.kit.divider
                    sideBorderPaint.strokeWidth = (1f * resources.displayMetrics.density).coerceAtLeast(1f)
                    val topY = paddingTop.toFloat()
                    val botY = (height - paddingBottom).toFloat()
                    canvas.drawLine(inner.left.toFloat(), topY, inner.left.toFloat(), botY, sideBorderPaint)
                    canvas.drawLine(inner.right.toFloat(), topY, inner.right.toFloat(), botY, sideBorderPaint)
                }
            }
        }.apply {
            setBackgroundColor(ui.kit.bg)
            clipChildren = false
            clipToPadding = false
        }
        outerSafeBox = safeOuter

        val canvasFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        safeCanvasFrame = canvasFrame
        canvasFrame.addView(
            ui,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        // Kanvas tetap menjadi konten utama; dock Liquid Glass asli hidup
        // sebagai sibling di atasnya agar bisa merefraksi halaman di belakang.
        LiquidGlassNavHost(this, canvasFrame, ui)
        val searchOverlay = InlineSearchOverlay(this, canvasFrame)
        inlineSearch = searchOverlay
        searchOverlay.applyTheme()
        ui.inlineSearchBoundsListener = { rect, scale, textSize ->
            inlineSearch?.syncCanvasBounds(rect, scale, textSize)
        }

        safeOuter.addView(
            canvasFrame,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                android.view.Gravity.CENTER_HORIZONTAL,
            ),
        )
        root.addView(
            safeOuter,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        safeOuter.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                safeOuter.post { applyAdaptiveCanvasLayout() }
            }
        }

        // Overlay native full-screen menerima WindowInsets mentah (termasuk IME keyboard)
        // langsung dari root tanpa double-padding.
        loginOverlay = NativeLoginOverlay(this, root)
        productFormOverlay = NativeProductFormOverlay(this, root)
        topNotifBanner = TopNotifBanner(this, root)
        topOtaUpdateBanner = TopOtaUpdateBanner(this, root)
        ui.screenChangedListener = { screen ->
            inlineSearch?.dismiss()
            val isLogin = screen == Screen.LOGIN
            val isProductForm = screen == Screen.PRODUCT_FORM
            if (isLogin) {
                dismissTopNotif(immediate = true)
            }
            loginOverlay.setVisible(isLogin)
            productFormOverlay.setVisible(isProductForm)
            ResponsiveLayout.configureSystemBars(window, ui.darkMode, ui.kit.bg)
        }
        ui.loginThemeListener = { dark ->
            root.setBackgroundColor(ui.kit.bg)
            safeOuter.setBackgroundColor(ui.kit.bg)
            ResponsiveLayout.configureSystemBars(window, dark, ui.kit.bg)
            loginOverlay.applyTheme(dark)
            productFormOverlay.applyTheme(dark)
            topNotifBanner?.applyTheme(dark)
            topOtaUpdateBanner?.applyTheme(dark)
            safeOuter.invalidate()
        }
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(root)
        // Wajib setelah setContentView agar DecorView & WindowInsetsController sudah siap.
        ResponsiveLayout.configureSystemBars(window, ui.darkMode, ui.kit.bg)
        root.post {
            if (!isFinishing && !isDestroyed) {
                ResponsiveLayout.configureSystemBars(window, ui.darkMode, ui.kit.bg)
                runCatching { root.requestApplyInsets() }
            }
        }
        NotificationHelper.ensureChannel(this)
        requestNotificationPermission()
        startProductUpdates()
        startMyOrdersUpdates()
        refreshProducts()
        refreshMyOrders()
        checkForOtaUpdate(silent = true)
        handleAuthLink(intent)
        restoreSessionIfNeeded()
        handleOrderNotification(intent)
        refreshMaintenanceStatus()
        startMaintenanceObserver()
    }

    /** Menyesuaikan padding safe-area & lebar kanvas adaptif untuk ponsel, tablet, dan landscape. */
    private fun applyAdaptiveCanvasLayout() {
        runCatching {
            topNotifBanner?.updateDefaultTopInset(safeInsets.top)
            topOtaUpdateBanner?.updateTopInset(safeInsets.top)
            val outer = outerSafeBox ?: return
            val inner = safeCanvasFrame ?: return
            if (outer.paddingLeft != safeInsets.left ||
                outer.paddingTop != safeInsets.top ||
                outer.paddingRight != safeInsets.right ||
                outer.paddingBottom != safeInsets.bottom
            ) {
                outer.setPadding(safeInsets.left, safeInsets.top, safeInsets.right, safeInsets.bottom)
            }
            val availW = (outer.width - safeInsets.left - safeInsets.right).coerceAtLeast(0)
            val availH = (outer.height - safeInsets.top - safeInsets.bottom).coerceAtLeast(0)
            if (availW <= 0 || availH <= 0) return

            val vp = ResponsiveLayout.computeAdaptiveViewport(
                safeWidthPx = availW,
                safeHeightPx = availH,
                density = resources.displayMetrics.density,
            )
            viewportCentered = vp.isCenteredColumn
            val lp = inner.layoutParams as? FrameLayout.LayoutParams ?: return
            val targetW = if (vp.isCenteredColumn) vp.hostWidthPx else FrameLayout.LayoutParams.MATCH_PARENT
            if (lp.width != targetW || lp.gravity != android.view.Gravity.CENTER_HORIZONTAL) {
                val updateLp = {
                    runCatching {
                        val cur = inner.layoutParams as? FrameLayout.LayoutParams ?: return@runCatching
                        if (cur.width != targetW || cur.gravity != android.view.Gravity.CENTER_HORIZONTAL) {
                            cur.width = targetW
                            cur.gravity = android.view.Gravity.CENTER_HORIZONTAL
                            inner.layoutParams = cur
                        }
                    }
                }
                if (outer.isInLayout || inner.isInLayout) {
                    outer.post { updateLp() }
                } else {
                    updateLp()
                }
            }
            outer.invalidate()
        }
    }

    /** Izin notifikasi runtime (Android 13+); diamkan bila ditolak — pipeline order tidak terganggu. */
    internal fun requestNotificationPermission() {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 4411)
            }
        }
    }

    /**
     * Memulihkan session dari penyimpanan sebelum menentukan layar awal.
     *
     * Alur startup: SPLASH → session valid? dashboard : onboarding (pertama
     * kali) / welcome. Tidak pernah meminta login ulang bila session masih
     * valid; Supabase me-refresh token kedaluwarsa secara otomatis.
     */
    internal fun restoreSessionIfNeeded() {
        authScope.launch {
            if (SupabaseRepository.restoreSession()) {
                if (pendingPasswordRecovery) showSetNewPasswordDialog() else routeSignedInUser()
            } else if (pendingPasswordRecovery) {
                // Deep link recovery sedang memproses sesi lewat importDeepLinkSession.
            } else if (!isOnboarded()) ui.showOnboard()
            else ui.showWelcome()
        }
    }

    internal fun appPrefs() = getSharedPreferences(PREFS_THEME, MODE_PRIVATE)

    internal fun isOnboarded(): Boolean = appPrefs().getBoolean(PREF_ONBOARDED, false)

    /** Tutorial selesai/dilewati: tandai agar tidak muncul lagi. */
    fun finishOnboarding() {
        appPrefs().edit().putBoolean(PREF_ONBOARDED, true).apply()
        ui.showWelcome()
    }

    internal suspend fun routeSignedInUser() {
        val lookup = SupabaseRepository.fetchMyAccountProfileResult()
        if (lookup is SupabaseRepository.AccountProfileLookup.NetworkError) {
            this.showTopNotif("Koneksi lambat/offline. Memuat dengan sesi tersimpan...")
            if (ui.myRole == null) {
                ui.myRole = "buyer"
                ui.showHome()
            }
            loadFavorites()
            return
        }
        val prof = (lookup as? SupabaseRepository.AccountProfileLookup.Found)?.profile
        val role = prof?.role?.takeIf { it.isNotBlank() } ?: SupabaseRepository.currentRole()
        if (prof == null && role == null) {
            // Sesi lokal menunjuk ke akun yang sudah dihapus di server -> bersihkan dan kembali ke Login NIS.
            runCatching { SupabaseRepository.logout() }
            ui.myRole = null
            ui.showLogin()
            return
        }
        refreshMyStatus()
        loadFavorites()
        ui.myIsSellerVerified = prof?.isSellerVerified == true || role == "seller"
        ui.mySellerVerifiedEmail = prof?.sellerVerifiedEmail.orEmpty()
        prof?.stallId?.takeIf { it.isNotBlank() }?.let { ui.myStallId = it }
        prof?.stallName?.takeIf { it.isNotBlank() }?.let { ui.myStallName = it }

        val rawDisplay = prof?.displayName?.takeIf { it.isNotBlank() } ?: SupabaseRepository.myRawDisplayName().orEmpty()
        val displayName = SupabaseRepository.extractCleanName(rawDisplay)
        val nis = prof?.nis?.takeIf { it.isNotBlank() } ?: SupabaseRepository.extractNis(rawDisplay)
        val kelas = SupabaseRepository.extractClass(rawDisplay)
        ui.myDisplayName = displayName
        ui.myNis = nis
        ui.myClass = kelas
        refreshMyAvatarUrl()
        refreshMyOrderRatings()
        if (role == "developer") {
            registerMyDevice()
            if (!developerUnlocked) {
                ui.myRole = "buyer"
                ui.showHome()
                startProductUpdates()
                startMyOrdersUpdates()
                refreshProducts()
                refreshMyOrders()
                refreshOrderingStatus()
                startInboxObserver()
                startChatObserver()
                ensureOnlinePresence("buyer")
                requirePrivilegedAccess("developer") { enterDeveloper() }
                return
            }
            ui.myRole = "developer"
            maintenanceDevLoginBypass = false
            syncMaintenanceOverlay()
            ui.showDev()
            startDeveloper()
            refreshInbox()
            consumePendingPushNavigation()
            return
        }
        // Semua akun non-developer default masuk sebagai Pembeli (Mode Buyer);
        // penjual terverifikasi bisa bebas switch Mode Pembeli <-> Mode Penjual dari Profil.
        ui.myRole = "buyer"
        maintenanceDevLoginBypass = false
        syncMaintenanceOverlay()
        ui.isSellerProfile = false
        ui.showHome()
        startProductUpdates()
        startMyOrdersUpdates()
        refreshProducts()
        refreshMyOrders()
        refreshInbox()
        refreshOrderingStatus()
        registerMyDevice()
        startInboxObserver()
        startChatObserver()
        ensureOnlinePresence("buyer")
        consumePendingPushNavigation()
    }

    /** Status akun sendiri (mis. suspended) untuk banner + blokir client-side. */
    internal suspend fun refreshMyStatus() {
        SupabaseRepository.myAccountStatus()?.let { ui.myAccountStatus = it }
        runCatching { PhoneRepository.myPhone() }.getOrNull()?.let { ui.myPhone = it }
        ui.invalidate()
    }

    override fun onStart() {
        super.onStart()
        // Segarkan akun + katalog pembeli tiap kembali ke aplikasi agar menu tidak tertinggal.
        authScope.launch {
            if (SupabaseRepository.hasSession()) {
                refreshMyStatus()
                ensureOnlinePresence()
                registerMyDevice()
            }
        }
        refreshMaintenanceStatus()
        if (ui.myRole == "buyer") {
            refreshProducts()
            startProductUpdates()
        }
        startAutoRefreshLoop()
    }

    override fun onStop() {
        NotificationHelper.isAppInForeground = false
        inlineSearch?.dismiss()
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        stopOnlinePresence()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::ui.isInitialized) {
            ResponsiveLayout.configureSystemBars(window, ui.darkMode, ui.kit.bg)
        }
        NotificationHelper.attachActivity(this)
        NotificationHelper.isAppInForeground = true
        resumePendingOtaIfPermitted()
    }

    override fun onPause() {
        NotificationHelper.isAppInForeground = false
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4411 &&
            grantResults.isNotEmpty() &&
            grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            NotificationHelper.ensureChannel(this)
            registerMyDevice()
        }
    }

    /** Mendaftarkan token FCM perangkat ini (semua role). Gagal = diam. */
    internal fun registerMyDevice() {
        if (!SupabaseRepository.hasSession()) return
        authScope.launch {
            runCatching {
                val (_, uid) = SupabaseRepository.requireFreshSessionAuth()
                val token = NotificationHelper.currentFcmToken(this@MainActivity) ?: return@runCatching
                OrderRepository.registerDevice(
                    userId = uid,
                    fcmToken = token,
                    deviceLabel = NotificationHelper.deviceLabel(),
                )
            }
        }
    }

    internal var myOrdersJob: Job? = null

    /** Riwayat order pembeli sendiri (status terkini sinkron dari database). */
    internal var expJob: Job? = null

    /**
     * Muat saldo EXP + beri tahu kenaikan (toast) dan animasi badge bila naik
     * level. Aman dari koneksi lambat: refresh berurutan, saldo dari server.
     */
    @Deprecated("Legacy activity result used for the document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_PRODUCT_IMAGE -> {
                val uris = buildList {
                    val clip = data?.clipData
                    if (clip != null && clip.itemCount > 0) {
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i)?.uri?.let { add(it) }
                        }
                    } else {
                        data?.data?.let { add(it) }
                    }
                }
                if (uris.isEmpty()) return
                uris.forEach { uri ->
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                }
                uploadProductImages(uris)
            }
            REQUEST_OTA_APK -> {
                val uri = data?.data ?: return
                publishOtaApkFromUri(uri)
            }
            REQUEST_STORE_LOGO -> {
                val uri = data?.data ?: return
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                uploadSellerStoreImage(uri, isBanner = false)
            }
            REQUEST_STORE_BANNER -> {
                val uri = data?.data ?: return
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                uploadSellerStoreImage(uri, isBanner = true)
            }
            REQUEST_PROFILE_AVATAR -> {
                val uri = data?.data ?: return
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                uploadBuyerAvatar(uri)
            }
            REQUEST_REPORT_EVIDENCE_1 -> {
                val uri = data?.data ?: return
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                onReportEvidencePicked(1, uri)
            }
            REQUEST_REPORT_EVIDENCE_2 -> {
                val uri = data?.data ?: return
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                onReportEvidencePicked(2, uri)
            }
        }
    }

    /** Simpan dari halaman form (dialog selalu null; param dipertahankan kompat). */
    internal var orderingStatusJob: Job? = null

    internal var stallAvailJob: Job? = null

    /** Kembali ke pola aplikasi: seller tetap di dashboard, developer di dasbornya, pembeli pulang ke beranda. */
    internal var devObserver: OrderObserver? = null
    internal var devRefreshJob: Job? = null
    internal var inboxRefreshJob: Job? = null
    internal var chatObserver: OrderObserver? = null
    internal var chatListJob: Job? = null
    internal var activeChatDialog: ChatRoomDialog? = null
    internal var pendingChatConversationId: String? = null
    internal var onlinePresenceSession: OnlinePresenceSession? = null
    internal var onlinePresenceCleanupJob: Job? = null

    /** Nyalakan/pertahankan pelacak kehadiran live selama user login dan aplikasi terbuka. */
    internal fun ensureOnlinePresence(roleOverride: String? = null) {
        val uid = SupabaseRepository.currentUid() ?: return
        val role = roleOverride ?: ui.myRole ?: return
        val cur = onlinePresenceSession
        if (cur != null && !cur.isClosed() && cur.userId == uid) {
            cur.updateRole(role)
            return
        }
        stopOnlinePresence()
        onlinePresenceSession = DeveloperRepository.startOnlinePresence(
            scope = authScope,
            userId = uid,
            role = role,
            previousCleanup = onlinePresenceCleanupJob,
        ) { ids ->
            ui.onlineUserIds = ids
            activeChatDialog?.refreshPresenceIndicator()
            ui.invalidate()
        }
    }

    internal fun stopOnlinePresence() {
        val cur = onlinePresenceSession ?: return
        onlinePresenceSession = null
        onlinePresenceCleanupJob = cur.close()
    }

    /** Dasbor developer wajib kode akses + login DAN ber-role developer di database. */
    internal var pendingOrderNotificationId: String? = null
    internal var pendingPushTargetRole: String? = null
    internal var pendingPushTargetScreen: String? = null
    internal var pendingPushStallId: String? = null

    override fun onDestroy() {
        NotificationHelper.isAppInForeground = false
        NotificationHelper.detachActivity(this)
        autoRefreshJob?.cancel()
        otaCheckJob?.cancel()
        otaDownloadJob?.cancel()
        createPaymentJob?.cancel()
        productImageUploadJob?.cancel()
        chatListJob?.cancel()
        runCatching { activeSnapDialog?.dismiss() }
        activeSnapDialog = null
        topNotifBanner?.destroy()
        topNotifBanner = null
        topOtaUpdateBanner?.destroy()
        topOtaUpdateBanner = null
        runCatching { activeChatDialog?.dismiss() }
        activeChatDialog = null
        runCatching { setNewPasswordDialog?.dismiss() }
        setNewPasswordDialog = null
        stopChatObserver()
        stopOnlinePresence()
        adminObserver?.close()
        productObserver?.close()
        ui.myObserver?.close()
        devObserver?.close()
        maintenanceObserver?.close()
        maintenanceObserver = null
        inboxObserverClose()
        authScope.cancel()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthLink(intent)
        handleOrderNotification(intent)
    }

    internal fun handleAuthLink(authIntent: Intent?) {
        val data = authIntent?.data ?: return
        if (data.scheme != "jajanin") return
        val isRecoveryLink = pendingPasswordRecovery ||
            data.toString().contains("type=recovery", ignoreCase = true) ||
            data.fragment?.contains("type=recovery", ignoreCase = true) == true
        if (isRecoveryLink) pendingPasswordRecovery = true

        SupabaseRepository.importDeepLinkSession(authIntent) {
            authScope.launch {
                if (pendingPasswordRecovery) {
                    showSetNewPasswordDialog()
                } else if (SupabaseRepository.hasSession()) {
                    routeSignedInUser()
                    this@MainActivity.showTopNotif("Berhasil masuk")
                }
            }
        }
    }

    /**
     * Alur Lupa Kata Sandi (2 jalur otomatis):
     * - Jalur 1: Kirim email reset dari Supabase Auth (berisi link `jajanin://auth-callback` + OTP).
     *   Jika user menekan link di email, app terbuka kembali & langsung minta kata sandi baru.
     * - Jalur 2: Jika email berisi kode verifikasi/OTP (6 digit), user bisa langsung masukkan
     *   kode + kata sandi baru di dalam dialog tanpa keluar aplikasi.
     */
    fun showForgotPasswordDialog(prefillEmail: String = "") {
        val self = this
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val emailInput = EditText(this).apply {
            hint = "Email akun terdaftar"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setSingleLine(true)
            if (prefillEmail.isNotBlank()) setText(prefillEmail.trim())
        }
        val otpInput = EditText(this).apply {
            hint = "Kode OTP dari email (6-8 digit)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            visibility = View.GONE
        }
        val newPassInput = EditText(this).apply {
            hint = "Kata sandi baru (minimal 6 karakter)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            visibility = View.GONE
        }
        val confirmPassInput = EditText(this).apply {
            hint = "Ulangi kata sandi baru"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            visibility = View.GONE
        }
        val hintText = TextView(this).apply {
            text = "Kami akan mengirim tautan & kode reset kata sandi ke emailmu."
            textSize = 12.5f
            setPadding(0, 14, 0, 8)
        }
        val toggleOtpLink = TextView(this).apply {
            text = "Sudah punya kode OTP reset?"
            textSize = 12.5f
            setTextColor(Color.rgb(0, 99, 214))
            setPadding(0, 12, 0, 4)
        }
        root.addView(emailInput)
        root.addView(otpInput)
        root.addView(newPassInput)
        root.addView(confirmPassInput)
        root.addView(hintText)
        root.addView(toggleOtpLink)

        var otpMode = false
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Lupa Kata Sandi")
            .setView(root)
            .setPositiveButton("Kirim Email Reset", null)
            .setNegativeButton("Batal") { _, _ -> pendingPasswordRecovery = false }
            .setOnCancelListener { pendingPasswordRecovery = false }
            .show()

        fun applyOtpMode(enable: Boolean) {
            otpMode = enable
            otpInput.visibility = if (enable) View.VISIBLE else View.GONE
            newPassInput.visibility = if (enable) View.VISIBLE else View.GONE
            confirmPassInput.visibility = if (enable) View.VISIBLE else View.GONE
            emailInput.isEnabled = !enable
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).text =
                if (enable) "Simpan Sandi Baru" else "Kirim Email Reset"
            toggleOtpLink.text =
                if (enable) "Kirim ulang ke email lain" else "Sudah punya kode OTP reset?"
            hintText.text = if (enable) {
                "Masukkan kode reset dari email (atau cukup klik tautan Reset di email untuk otomatis membuka aplikasi)."
            } else {
                "Kami akan mengirim tautan & kode reset kata sandi ke emailmu."
            }
            if (enable) otpInput.requestFocus() else emailInput.requestFocus()
        }

        toggleOtpLink.setOnClickListener { applyOtpMode(!otpMode) }

        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val emailVal = emailInput.text.toString().trim()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(emailVal).matches()) {
                self.showTopNotif("Masukkan email yang valid.")
                return@setOnClickListener
            }
            if (!SupabaseRepository.isConfigured()) {
                self.showTopNotif("Supabase belum dikonfigurasi.", long = true)
                return@setOnClickListener
            }
            val btn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            if (!otpMode) {
                btn.isEnabled = false
                btn.text = "Mengirim..."
                authScope.launch {
                    try {
                        pendingPasswordRecovery = true
                        SupabaseRepository.sendPasswordReset(emailVal)
                        self.showTopNotif("Email reset dikirim ke $emailVal. Cek inbox atau folder Spam.", long = true)
                        applyOtpMode(true)
                        btn.isEnabled = true
                    } catch (e: Throwable) {
                        pendingPasswordRecovery = false
                        btn.isEnabled = true
                        btn.text = "Kirim Email Reset"
                        self.showTopNotif(SupabaseRepository.errorMessage(e), long = true)
                    }
                }
            } else {
                val otpVal = otpInput.text.toString().trim()
                val newPass = newPassInput.text.toString()
                val confirmPass = confirmPassInput.text.toString()
                if (otpVal.length < 6) {
                    self.showTopNotif("Masukkan kode reset minimal 6 digit.")
                    return@setOnClickListener
                }
                if (newPass.length < 6) {
                    self.showTopNotif("Kata sandi baru minimal 6 karakter.")
                    return@setOnClickListener
                }
                if (newPass != confirmPass) {
                    self.showTopNotif("Konfirmasi kata sandi tidak cocok.")
                    return@setOnClickListener
                }
                btn.isEnabled = false
                btn.text = "Memproses..."
                authScope.launch {
                    try {
                        SupabaseRepository.verifyRecoveryOtpAndSetPassword(emailVal, otpVal, newPass)
                        pendingPasswordRecovery = false
                        dialog.dismiss()
                        self.showTopNotif("Kata sandi berhasil diperbarui!", long = true)
                        routeSignedInUser()
                    } catch (e: Throwable) {
                        btn.isEnabled = true
                        btn.text = "Simpan Sandi Baru"
                        self.showTopNotif(SupabaseRepository.errorMessage(e), long = true)
                    }
                }
            }
        }
        emailInput.requestFocus()
    }

    /** Dialog setelah user membuka link Reset Password dari email (`jajanin://auth-callback`). */
    internal fun showSetNewPasswordDialog() {
        if (isFinishing || isDestroyed) return
        if (setNewPasswordDialog?.isShowing == true) return
        val self = this
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        val newPass = EditText(this).apply {
            hint = "Kata sandi baru (min. 6 karakter)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val confirmPass = EditText(this).apply {
            hint = "Ulangi kata sandi baru"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        container.addView(newPass)
        container.addView(confirmPass)

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Buat Kata Sandi Baru")
            .setMessage("Masukkan kata sandi baru untuk akunmu.")
            .setView(container)
            .setPositiveButton("Simpan Sandi", null)
            .setNegativeButton("Batal") { _, _ ->
                pendingPasswordRecovery = false
                setNewPasswordDialog = null
                if (ui.currentScreen == Screen.SPLASH) {
                    if (SupabaseRepository.hasSession()) {
                        authScope.launch { routeSignedInUser() }
                    } else {
                        ui.showLogin()
                    }
                }
            }
            .show()
        setNewPasswordDialog = dialog
        dialog.setOnDismissListener { if (setNewPasswordDialog === dialog) setNewPasswordDialog = null }
        dialog.setCancelable(false)
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val p1 = newPass.text.toString()
            val p2 = confirmPass.text.toString()
            if (p1.length < 6) {
                self.showTopNotif("Kata sandi minimal 6 karakter.")
                return@setOnClickListener
            }
            if (p1 != p2) {
                self.showTopNotif("Konfirmasi kata sandi tidak cocok.")
                return@setOnClickListener
            }
            val btn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            btn.isEnabled = false
            authScope.launch {
                try {
                    SupabaseRepository.updatePassword(p1)
                    pendingPasswordRecovery = false
                    dialog.dismiss()
                    self.showTopNotif("Kata sandi baru berhasil disimpan!", long = true)
                    routeSignedInUser()
                } catch (e: Throwable) {
                    btn.isEnabled = true
                    self.showTopNotif(SupabaseRepository.errorMessage(e), long = true)
                }
            }
        }
        newPass.requestFocus()
    }

    fun showAuthForm(focusPassword: Boolean, signup: Boolean = false) {
        if (ui.currentScreen != Screen.LOGIN) ui.go(Screen.LOGIN)
        loginOverlay.openMode(emailMode = signup, focusPassword = focusPassword)
    }

    internal var searchDialog: Dialog? = null

    fun showSearchForm() {
        inlineSearch?.open(InlineSearchOverlay.TARGET_MENU)
    }

    internal fun submitSearch(dialog: Dialog, input: EditText) {
        ui.applyQuery(input.text.toString().trim())
        dialog.dismiss()
    }

    internal var locationDialog: Dialog? = null

    companion object {
        private const val PREFS_THEME = "jajanin_prefs"
        private const val PREF_DARK_THEME = "dark_theme"
        private const val PREF_THEME_MODE = "theme_mode"
        private const val PREF_REDUCE_MOTION = "reduce_motion"
        private const val PREF_LOW_PERF = "low_perf_mode"
        private const val PREF_ONBOARDED = "onboarded"
        private const val PREF_ACCESS_SELLER = "access_verified_seller"
        private const val PREF_ACCESS_DEVELOPER = "access_verified_developer"
        private const val SELLER_ACCESS_CODE = "0910261916"
        private const val DEVELOPER_ACCESS_CODE = "0000000010"
    }

    internal fun themePrefs() = getSharedPreferences(PREFS_THEME, MODE_PRIVATE)

    /** Mode tema tersimpan: "light" | "dark" | "system" (default dark). */
    internal fun themeMode(): String {
        val stored = themePrefs().getString(PREF_THEME_MODE, null)
        if (stored == "light" || stored == "dark" || stored == "system") return stored
        // Migrasi dari saklar lama (default dark untuk instalasi baru).
        return if (themePrefs().contains(PREF_DARK_THEME) && !themePrefs().getBoolean(PREF_DARK_THEME, true)) "light" else "dark"
    }

    internal fun systemInDark(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** Selesaikan mode menjadi boolean untuk kanvas. */
    internal fun resolveTheme(): Boolean = when (themeMode()) {
        "dark" -> true
        "system" -> systemInDark()
        else -> false
    }

    internal fun themeModeLabel(): String = when (themeMode()) {
        "dark" -> "Gelap"
        "system" -> "Sistem"
        else -> "Terang"
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::ui.isInitialized) return
        if (themeMode() == "system") ui.setDarkMode(systemInDark())
        ResponsiveLayout.configureSystemBars(window, ui.darkMode, ui.kit.bg)
        ui.onResponsiveConfigChanged()
        runCatching { rootFrame?.requestApplyInsets() }
        outerSafeBox?.post { applyAdaptiveCanvasLayout() }
        if (::loginOverlay.isInitialized) loginOverlay.onConfigChanged()
        if (::productFormOverlay.isInitialized) productFormOverlay.onConfigChanged()
    }

    /** Dialog pilih tema bertema (Terang/Gelap/Sistem); tersimpan permanen. */
    fun showThemePicker() {
        val options = listOf("Terang", "Gelap (Recommended)", "Ikuti sistem")
        val checked = when (themeMode()) {
            "dark" -> 1
            "system" -> 2
            else -> 0
        }
        showThemedOptions("Tema aplikasi", options, checked) { which ->
            val mode = when (which) {
                1 -> "dark"
                2 -> "system"
                else -> "light"
            }
            themePrefs().edit().putString(PREF_THEME_MODE, mode).apply()
            ui.setDarkMode(resolveTheme())
            ui.themeLabel = themeModeLabel()
            this.showTopNotif("Tema ${options[which].lowercase()} aktif.")
        }
    }

    /** Preferensi in-app "Kurangi gerakan" (di luar pengaturan skala animator sistem). */
    internal fun isReduceMotionEnabled(): Boolean =
        themePrefs().getBoolean(PREF_REDUCE_MOTION, false)

    fun toggleReduceMotion() {
        val next = !isReduceMotionEnabled()
        themePrefs().edit().putBoolean(PREF_REDUCE_MOTION, next).apply()
        ui.reduceMotionPref = next
        ui.invalidate()
        this.showTopNotif(
            if (next) "Kurangi gerakan aktif." else "Animasi penuh aktif.",
            tone = com.jajanin.app.core.ui.components.TopNotifTone.INFO,
        )
    }

    internal fun isLowPerfModeEnabled(): Boolean =
        themePrefs().getBoolean(PREF_LOW_PERF, false)

    fun toggleLowPerfMode() {
        val next = !isLowPerfModeEnabled()
        themePrefs().edit().putBoolean(PREF_LOW_PERF, next).apply()
        ui.lowPerfPref = next
        ui.perfModeChangedListener?.invoke()
        ui.invalidate()
        this.showTopNotif(
            if (next) "Mode Hemat Performa aktif." else "Efek kaca standar aktif.",
            tone = com.jajanin.app.core.ui.components.TopNotifTone.INFO,
        )
    }

    /** Terapkan + simpan tema boolean (kompat); berlaku untuk semua role. */
    fun setTheme(dark: Boolean) {
        themePrefs().edit().putString(PREF_THEME_MODE, if (dark) "dark" else "light").apply()
        ui.setDarkMode(dark)
        this.showTopNotif(if (dark) "Tema gelap aktif." else "Tema terang aktif.")
    }

    fun showLocationForm() {
        val open = locationDialog
        if (open != null && open.isShowing) return
        val dialog = Dialog(this).apply {
            setContentView(R.layout.dialog_location)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            setOnDismissListener { locationDialog = null }
        }
        locationDialog = dialog
        val container = dialog.findViewById<LinearLayout>(R.id.locationOptions)
        val density = resources.displayMetrics.density
        val padH = (16 * density).toInt()
        val padV = (13 * density).toInt()

        LOCATION_OPTIONS.forEach { option ->
            val selected = option == ui.location
            val row = TextView(this).apply {
                text = option
                setTextColor(if (selected) Color.rgb(0, 99, 214) else Color.rgb(27, 35, 53))
                textSize = 15f
                setPadding(padH, padV, padH, padV)
                if (selected) {
                    val checkIcon = AppIcon.drawable(this@MainActivity, "check", 16f, Color.rgb(0, 99, 214))
                    setCompoundDrawables(checkIcon, null, null, null)
                    compoundDrawablePadding = (10 * density).toInt()
                }
                isClickable = true
                setBackgroundResource(R.drawable.bg_option)
            }
            row.setOnClickListener {
                ui.applyLocation(option)
                dialog.dismiss()
            }
            container.addView(row)
        }

        dialog.show()
        dialog.window?.setLayout(adaptiveDialogWidthPx(0.92f), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Keluar: selalu minta konfirmasi agar tidak tersentuh tanpa sengaja. */
    fun logout() {
        android.app.AlertDialog.Builder(this).setTitle("Keluar dari akun?")
            .setMessage("Session di perangkat ini akan dihapus dan kamu harus masuk lagi.")
            .setPositiveButton("Keluar") { _, _ -> doLogout() }
            .setNegativeButton("Batal", null)
            .show()
    }

    internal fun doLogout() {
        if (loggingOut) return
        loggingOut = true
        authScope.launch {
            try {
                // Hentikan loop & job aktif sebelum membersihkan sesi agar tidak menulis balik data akun lama.
                autoRefreshJob?.cancel()
                createPaymentJob?.cancel()
                productImageUploadJob?.cancel()
                adminRefreshJob?.cancel()
                productRefreshJob?.cancel()
                chatListJob?.cancel()
                inFlightOrderIds.clear()
                togglingProductIds.clear()
                storeOpenToggling = false

                runCatching { activeSnapDialog?.dismiss() }
                activeSnapDialog = null
                runCatching { activeChatDialog?.dismiss() }
                activeChatDialog = null
                stopChatObserver()
                stopOnlinePresence()

                runCatching {
                    val (_, uid) = SupabaseRepository.requireFreshSessionAuth()
                    val token = NotificationHelper.currentFcmToken(this@MainActivity)
                    if (token != null) OrderRepository.removeDevice(uid, token)
                }
                SupabaseRepository.logout()
            } catch (e: Throwable) {
                this@MainActivity.showTopNotif(SupabaseRepository.errorMessage(e), long = true)
            } finally {
                ChatDraftStore.clearAll()
                adminObserver?.close()
                adminObserver = null
                ui.myObserver?.close()
                ui.myObserver = null
                devObserver?.close()
                devObserver = null
                inboxObserverClose()
                resetOrderNotificationState()
                pendingOrderNotificationId = null
                pendingChatConversationId = null
                pendingPushTargetRole = null
                pendingPushTargetScreen = null
                pendingPushStallId = null
                appPrefs().edit()
                    .remove(PREF_ACCESS_SELLER)
                    .remove(PREF_ACCESS_DEVELOPER)
                    .remove("muted_conversations")
                    .apply()
                runCatching {
                    (getSystemService(NOTIFICATION_SERVICE) as? android.app.NotificationManager)?.cancelAll()
                }
                loginOverlay.resetFields()
                ui.resetUserState()
                maintenanceDevLoginBypass = false
                ui.showLogin()
                syncMaintenanceOverlay()
                loggingOut = false
                this@MainActivity.showTopNotif("Berhasil keluar")
            }
        }
    }

    internal fun refreshMaintenanceStatus() {
        if (!SupabaseRepository.isConfigured()) return
        authScope.launch {
            val state = DeveloperRepository.fetchAppMaintenance()
            ui.appMaintenance = state
            ui.invalidate()
            syncMaintenanceOverlay()
        }
    }

    internal fun startMaintenanceObserver() {
        maintenanceObserver?.close()
        maintenanceObserver = null
        if (!SupabaseRepository.isConfigured()) return
        runCatching {
            maintenanceObserver = DeveloperRepository.observeMaintenance(authScope) {
                refreshMaintenanceStatus()
            }
        }
    }

    internal fun syncMaintenanceOverlay() {
        val state = ui.appMaintenance
        val shouldBlock = state.isActive && ui.myRole != "developer" && !maintenanceDevLoginBypass
        if (!shouldBlock) {
            maintenanceOverlay?.visibility = View.GONE
            return
        }
        val parent = rootFrame ?: return
        if (maintenanceOverlay == null) {
            val d = resources.displayMetrics.density
            fun dp(v: Int): Int = (v * d).toInt()
            val bg = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                isClickable = true
                isFocusable = true
                setBackgroundColor(android.graphics.Color.rgb(15, 23, 42))
            }
            val box = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding(dp(28), dp(32), dp(28), dp(32))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER,
                )
            }
            val badge = android.widget.TextView(this).apply {
                text = "MAINTENANCE"
                textSize = 11f
                setTextColor(android.graphics.Color.rgb(254, 202, 202))
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 20f * d
                    setColor(android.graphics.Color.argb(60, 239, 68, 68))
                    setStroke(dp(1), android.graphics.Color.rgb(239, 68, 68))
                }
            }
            val titleTv = android.widget.TextView(this).apply {
                textSize = 22f
                setTextColor(android.graphics.Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(18), 0, dp(10))
            }
            val msgTv = android.widget.TextView(this).apply {
                textSize = 14.5f
                setTextColor(android.graphics.Color.rgb(203, 213, 225))
                gravity = android.view.Gravity.CENTER
                setLineSpacing(dp(4).toFloat(), 1f)
                setPadding(dp(8), 0, dp(8), dp(26))
            }
            val retryBtn = android.widget.TextView(this).apply {
                text = "Cek Ulang Status Server"
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(22), dp(13), dp(22), dp(13))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 12f * d
                    setColor(android.graphics.Color.rgb(37, 99, 235))
                }
                setOnClickListener {
                    this@MainActivity.showTopNotif("Memeriksa status server...")
                    refreshMaintenanceStatus()
                }
            }
            val devBtn = android.widget.TextView(this).apply {
                textSize = 12.5f
                setTextColor(android.graphics.Color.rgb(148, 163, 184))
                gravity = android.view.Gravity.CENTER
                setPadding(dp(16), dp(16), dp(16), dp(8))
                setOnClickListener {
                    if (SupabaseRepository.hasSession()) {
                        doLogout()
                    } else {
                        maintenanceDevLoginBypass = true
                        syncMaintenanceOverlay()
                        ui.showLogin()
                    }
                }
            }
            box.addView(badge)
            box.addView(titleTv)
            box.addView(msgTv)
            box.addView(retryBtn)
            box.addView(devBtn)
            bg.addView(box)
            parent.addView(bg)
            maintenanceOverlay = bg
            maintenanceTitleTv = titleTv
            maintenanceMsgTv = msgTv
            maintenanceDevBtn = devBtn
        }
        maintenanceTitleTv?.text = state.title.ifBlank { "Aplikasi Sedang Pemeliharaan" }
        maintenanceMsgTv?.text = state.message.ifBlank { "Maaf, aplikasi sedang dalam pemeliharaan. Silakan coba lagi beberapa saat lagi." }
        maintenanceDevBtn?.text = if (SupabaseRepository.hasSession()) "Keluar Akun" else "Masuk sebagai Developer"
        maintenanceOverlay?.visibility = View.VISIBLE
        maintenanceOverlay?.bringToFront()
    }

    override fun onBackPressed() {
        if (maintenanceOverlay?.visibility == View.VISIBLE) {
            return
        }
        if (topOtaUpdateBanner?.handleBackPressed() == true) {
            return
        }
        if (inlineSearch?.isActive() == true) {
            inlineSearch?.dismiss()
            return
        }
        if (ui.currentScreen == Screen.LOGIN && loginOverlay.handleBack()) return
        if (ui.currentScreen == Screen.PRODUCT_FORM && productFormOverlay.handleBack()) return
        if (ui.currentScreen == Screen.ADMIN && ui.adminNotifOpen) {
            ui.animateAdminNotifSheet(false)
            return
        }
        if (ui.currentScreen == Screen.DETAIL && ui.detailSheetMode != null) {
            ui.animateDetailSheet(null)
            return
        }
        if (ui.currentScreen == Screen.STORE_PROFILE && ui.storeRatingsSheetOpen) {
            ui.animateStoreRatingsSheet(false)
            return
        }
        if (ui.currentScreen == Screen.DETAIL && ui.detailSheetMode != null) {
            ui.detailSheetMode = null
            ui.detailSheetScroll = 0f
            ui.invalidate()
            return
        }
        if (ui.currentScreen == Screen.STORE_PROFILE && ui.storeRatingsSheetOpen) {
            ui.animateStoreRatingsSheet(false)
            return
        }
        if (!ui.goBack()) super.onBackPressed()
    }
}
