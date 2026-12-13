package com.jajanin.app

import com.jajanin.app.core.ui.components.showTopNotif
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.jajanin.app.core.constants.LOCATION_OPTIONS
import com.jajanin.app.core.constants.SERVICE_FEE
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.DrawKit
import com.jajanin.app.core.ui.HERO_TOP_OFFSET
import com.jajanin.app.core.ui.HitBounds
import com.jajanin.app.core.ui.NavSpec
import com.jajanin.app.core.ui.ScrollBoundsHelper
import com.jajanin.app.core.ui.components.AppIcon
import com.jajanin.app.core.ui.components.InlineSearchOverlay
import com.jajanin.app.core.ui.components.activeOrderBarInset
import com.jajanin.app.core.ui.components.drawActiveOrderFloatingBar
import com.jajanin.app.core.ui.drawAbout
import com.jajanin.app.core.ui.drawHelp
import com.jajanin.app.core.ui.drawIcon
import com.jajanin.app.core.ui.drawInfoPage
import com.jajanin.app.core.ui.statusNextAction
import com.jajanin.app.feature.buyer.store_discovery.PublicStoreDetail
import com.jajanin.app.feature.buyer.store_discovery.PublicStoreSummary
import com.jajanin.app.feature.buyer.store_discovery.StoreSearchViewModel
import com.jajanin.app.feature.buyer.store_discovery.drawStoreSearch
import com.jajanin.app.feature.buyer.store_profile.StoreProfileViewModel
import com.jajanin.app.feature.buyer.store_profile.drawStoreProfile
import com.jajanin.app.core.update.checkForOtaUpdate
import com.jajanin.app.core.update.showDevOtaPublishForm
import com.jajanin.app.core.util.formatRupiah
import com.jajanin.app.core.util.statusLabelShort
import com.jajanin.app.core.util.statusSortOrder
import com.jajanin.app.data.model.ConversationSummary
import com.jajanin.app.data.model.MenuItem
import com.jajanin.app.data.model.ProductRow
import com.jajanin.app.feature.chat.drawChatList
import com.jajanin.app.feature.chat.loadMoreConversations
import com.jajanin.app.feature.chat.openChatList
import com.jajanin.app.feature.chat.openConversationById
import com.jajanin.app.feature.chat.openOrderChat
import com.jajanin.app.feature.chat.openProductInquiryChat
import com.jajanin.app.feature.chat.openStoreChat
import com.jajanin.app.feature.chat.refreshChatList
import com.jajanin.app.data.repository.AdminOrder
import com.jajanin.app.data.repository.DevAnnouncementRow
import com.jajanin.app.data.repository.DevStats
import com.jajanin.app.data.repository.DevUser
import com.jajanin.app.data.repository.DevWarningRow
import com.jajanin.app.data.repository.OrderObserver
import com.jajanin.app.data.repository.OrderRepository
import com.jajanin.app.data.repository.sellerPoAdvanceBlockReason
import com.jajanin.app.data.repository.SalesStat
import com.jajanin.app.data.repository.PlacedOrder
import com.jajanin.app.data.repository.SellerInvite
import com.jajanin.app.data.repository.SupabaseRepository
import com.jajanin.app.feature.auth.drawLogin
import com.jajanin.app.feature.auth.drawWelcome
import com.jajanin.app.feature.auth.showDeleteAccountFlow
import com.jajanin.app.feature.buyer.*
import com.jajanin.app.feature.seller.*
import com.jajanin.app.feature.developer.*
import com.jajanin.app.feature.inbox.*
import com.jajanin.app.feature.buyer.cart.drawCheckout
import com.jajanin.app.feature.buyer.cart.drawDetail
import com.jajanin.app.feature.buyer.cart.drawPayment
import com.jajanin.app.feature.buyer.cart.drawProductDetail
import com.jajanin.app.feature.buyer.exp.ExpEntry
import com.jajanin.app.feature.buyer.exp.drawExpHistory
import com.jajanin.app.feature.buyer.explore.drawExplore
import com.jajanin.app.feature.buyer.home.drawHome
import com.jajanin.app.feature.buyer.notifications.drawNotif
import com.jajanin.app.feature.buyer.orders.drawOrders
import com.jajanin.app.feature.buyer.orders.drawReady
import com.jajanin.app.feature.buyer.profile.drawProfile
import com.jajanin.app.feature.developer.drawDeveloper
import com.jajanin.app.feature.onboarding.drawOnboard
import com.jajanin.app.feature.onboarding.drawSplash
import com.jajanin.app.feature.seller.dashboard.drawAdminDashboard
import com.jajanin.app.feature.seller.menu.drawProductForm
import com.jajanin.app.feature.seller.menu.drawSellerMenu
import com.jajanin.app.feature.seller.orders.drawAdminDetail
import kotlin.math.abs

/** Durasi transisi geser antar halaman (ms). */
private const val PAGE_SLIDE_MS = 240L

internal class JajaninView(context: Context) : View(context) {

    init {
        AppIcon.init(context)
    }

    internal val kit = DrawKit(resources) { width / 390f }

    // Append-only draw-ordered hit regions so duplicate keys never overwrite earlier hitboxes.
    internal val bounds = HitBounds()

    internal var products: List<ProductRow> = emptyList()
    internal var sellerProducts: List<ProductRow> = emptyList()
    internal var sellerInventory: Map<String, com.jajanin.app.data.model.ProductInventoryInfo> = emptyMap()
    internal var catalogInventory: Map<String, com.jajanin.app.data.model.ProductInventoryInfo> = emptyMap()
    internal var favoriteIds = linkedSetOf<String>()
    internal var topSellingStats: Map<String, SalesStat> = emptyMap()
    internal var selectedProduct: ProductRow? = null
    internal val selected: MenuItem
        get() = selectedProduct?.let { MenuItem(it.name, "Kantin Jajanin", formatRupiah(it.priceIdr), "-", 0, it.category) }
            ?: MenuItem("", "", "Rp 0", "-", 0, "")
    internal val items: List<MenuItem> get() = emptyList()
    internal var quantity = 1
    internal var query = ""
    internal var activeCategory = "All"
    internal var location = LOCATION_OPTIONS.first()
    internal var scroll = 0f
    internal var contentHeight = 0f
    internal var adminOrders: List<AdminOrder> = emptyList()
    internal var adminLoading = false
    internal var adminError: String? = null
    internal var adminFilter = "Semua"
    internal var adminScheduleFilter = "Semua"
    internal var sellerTab = "Dashboard"
    internal var sellerMenuFilter = "Semua"
    internal var adminDetailOrder: AdminOrder? = null
    internal var adminDetailId: String? = null
    internal var adminDetailLoading = false
    internal var adminDetailError: String? = null
    internal var adminNotifOpen = false
    // Key sentuh yang sedang ditekan; dipakai OrderScreens untuk highlight press.
    internal var pressedKey: String? = null
    // Tab "Pesanan" minta dashboard melompat ke daftar pesanan saat frame berikutnya.
    internal var pendingScrollToOrders = false
    internal var selectedRole = "buyer"
    internal var productsLoading = false
    internal var productsRefreshing = false
    internal var pullRefreshDragY = 0f
    internal var productsError: String? = null
    internal var scrollDummy = 0
    internal var productDescription = ""
    internal var productCategory = "Food"
    internal var productPrice = ""
    internal var productName = ""
    internal var productImageUrl = ""
    internal var productImageUrls: MutableList<String> = mutableListOf()
    internal var productImageUploading = false
    internal var productStock = ""
    internal var productIngredients = ""
    internal var productRoom = ""
    internal var productAvailable = true
    internal var productOrderSchedule = "both"
    internal var productPickupSessions = linkedSetOf("Istirahat 1", "Istirahat 2", "Pulang")
    internal var productPoDates = linkedSetOf<String>()
    internal var productPoCutoffHour = 20
    internal var productPoDailyQuota = ""
    internal var productPoRequireQris = false
    internal var productVariantSections: MutableList<com.jajanin.app.data.model.ProductVariantSection> = mutableListOf()
    internal var detailSelectedVariants: MutableMap<Int, String> = linkedMapOf()
    // Bottom sheet pemilih varian & jumlah di Detail Produk (null = tutup, "cart" = Keranjang, "buy" = Beli Sekarang).
    internal var detailSheetMode: String? = null
    internal var detailSheetScroll: Float = 0f
    internal var detailSheetMaxScroll: Float = 0f
    internal var detailSheetTopY: Float = 0f
    internal var detailPhotoIndex: Int = 0
    // Animated Bottom Sheet detail penilaian pembeli di Profil Warung.
    internal var storeRatingsSheetOpen: Boolean = false
    internal var storeRatingsSheetProgress: Float = 0f
    internal var storeRatingsSheetFrom: Float = 0f
    internal var storeRatingsSheetAnimAt: Long = 0L
    internal var storeRatingsSheetScroll: Float = 0f
    internal var storeRatingsSheetMaxScroll: Float = 0f
    internal var storeRatingsSheetTopY: Float = 0f
    internal var productEditId: String? = null
    // Status form produk (halaman): loading simpan + error inline.
    internal var productSaving = false
    internal var productError = ""
    internal var myOrders: List<AdminOrder> = emptyList()
    internal var myOrdersLoading = false
    internal var myOrdersError: String? = null
    internal var myObserver: OrderObserver? = null
    internal var myRole: String? = null
    internal var myDisplayName: String = ""
    internal var myNis: String = ""
    internal var myClass: String = ""
    internal var myIsSellerVerified = false
    internal var mySellerVerifiedEmail: String = ""
    internal var savedProductId: String? = null
    internal var isSellerProfile = false
    // --- Buyer checkout state (multi-item cart, satu warung per order) ---
    internal var cartStallId: String? = null
    internal var cartStallName: String = "Kantin Jajanin"
    // QRIS warung isi keranjang: null = belum dicek, non-blank = Midtrans / non-tunai aktif
    internal var cartStallQris: String? = "midtrans_sandbox"
    internal var cartStallIsOpen: Boolean = true
    internal var checkoutPayment: String = "cash"
    internal var checkoutOrderMode: String = "same_day"
    internal var checkoutPickupDate: String = OrderRepository.nextOpenSchoolDatesWib(1).firstOrNull()
        ?: OrderRepository.tomorrowWibDateString()
    internal var checkoutPickupSession: String = "Istirahat 1"
    internal var checkoutPoSlots: Map<String, com.jajanin.app.data.repository.PoDateSlot> = emptyMap()
    internal var placingOrder = false
    internal var lastOrderId: String? = null
    internal var lastOrderPickup: String? = null
    internal var lastOrderTotal: Int = 0
    internal var lastOrderMethod: String = "cash"
    internal var lastOrderStatus: String = "pending"
    internal var selectedBuyerOrderId: String? = null
    internal var qrisOrderId: String? = null
    internal var qrisAmount: Int = 0
    internal var qrisImageUrl: String? = null
    internal var qrisQrString: String? = null
    internal var qrisRedirectUrl: String? = null
    internal var qrisGatewayOrderId: String? = null
    internal var qrisPaymentChannel: String = "qris"
    internal var qrisEnvironment: String = "sandbox"
    internal var qrisLoading = false
    internal var qrisCheckingStatus = false
    internal var qrisSavingImage = false
    internal var qrisError: String? = null
    internal var qrisExpiresAt: String? = null
    internal var qrisProofUrl: String? = null
    internal var qrisProofUploading = false
    internal var qrisProofSubmitting = false
    internal var qrisExpiryTriggeredForId: String? = null
    // --- Seller settings state ---
    internal var myStallId: String? = null
    internal var myStallName: String = ""
    internal var myStallRoom: String = ""
    internal var recentSellerRooms: List<String> = emptyList()
    internal var myStallQris: String = ""
    internal var sellerLedgerAvailable: Int = 0
    internal var sellerLedgerPaidOut: Int = 0
    internal var sellerLedgerTxCount: Int = 0
    internal var myStallLogoUrl: String = ""
    internal var myStallBannerUrl: String = ""
    internal var myStallBio: String = ""
    internal var myStallCategory: String = "Makanan & Minuman"
    internal var myStallIsOpen: Boolean = true
    internal var myStallIsVerified: Boolean = false
    internal var myStallCompletedOrders: Int = 0
    internal var cart = linkedMapOf<String, Int>()
    // --- Buyer Store Discovery & Public Store Profile state ---
    internal var storeDirectoryById: Map<String, PublicStoreSummary> = emptyMap()
    internal var storeSearchQuery: String = ""
    internal var storeSearchCategory: String = "All"
    internal var storeSearchResults: List<PublicStoreSummary> = emptyList()
    internal var storeSearchTotal: Int = 0
    internal var storeSearchHasMore: Boolean = false
    internal var storeSearchOffset: Int = 0
    internal var storeSearchLoading: Boolean = false
    internal var storeSearchLoadingMore: Boolean = false
    internal var storeSearchLoadMoreFailed: Boolean = false
    internal var storeSearchError: String? = null
    internal var selectedStoreId: String? = null
    internal var storeProfileDetail: PublicStoreDetail? = null
    internal var storeProfileProducts: List<ProductRow> = emptyList()
    internal var storeProfileCategoryFilter: String = "All"
    internal var storeProfileLoading: Boolean = false
    internal var storeProfileError: String? = null
    // --- Inline Direct Search Input state (no popup dialog) ---
    internal var inlineSearchActiveTarget: String? = null
    private val inlineSearchRect = RectF()
    private var inlineSearchHasRect = false
    private var inlineSearchVirtualTextSize = 13f
    internal var inlineSearchBoundsListener: ((RectF?, Float, Float) -> Unit)? = null

    internal fun setInlineSearchFieldBounds(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        textSize: Float = 13f,
    ) {
        inlineSearchRect.set(left, top, right, bottom)
        inlineSearchHasRect = true
        inlineSearchVirtualTextSize = textSize
    }
    // --- Developer dashboard state ---
    internal var devTab = "Overview"
    internal var devStats = DevStats()
    internal var devStatsLoading = false
    internal var devUsers: List<DevUser> = emptyList()
    internal var devUsersLoading = false
    internal var devUserFilter = "Semua"
    internal var devQuery = ""
    internal var devSelectedUserId: String? = null
    internal var devOrders: List<AdminOrder> = emptyList()
    internal var devOrdersLoading = false
    internal var devExpandedOrderId: String? = null
    internal var devOrderExpandAt: Long = 0L
    internal var devWarnings: List<DevWarningRow> = emptyList()
    internal var devWarningsLoading = false
    internal var devAnnouncements: List<DevAnnouncementRow> = emptyList()
    internal var devAnnLoading = false
    internal var devError: String? = null
    internal var devResetting = false
    internal var appMaintenance: com.jajanin.app.data.repository.AppMaintenanceState =
        com.jajanin.app.data.repository.AppMaintenanceState()
    internal var maintenanceToggling = false
    // --- Buyer/seller inbox (developer warnings + announcements + seller invites) ---
    internal var myWarnings: List<DevWarningRow> = emptyList()
    internal var myAnnouncements: List<DevAnnouncementRow> = emptyList()
    internal var myInvites: List<SellerInvite> = emptyList()
    internal var devInvites: List<SellerInvite> = emptyList()
    internal var notifFilter = "Semua"
    internal var notifChipScroll = 0f
    internal var notifChipMaxScroll = 0f
    internal var inboxObserver: OrderObserver? = null
    internal var onlineUserIds: Set<String> = emptySet()
    // --- Real-time chat & DM state ---
    internal var chatConversations: List<ConversationSummary> = emptyList()
    internal var chatListLoading = false
    internal var chatLoadingMore = false
    internal var chatHasMore = false
    internal var chatListError: String? = null
    internal var chatListFilter = "Semua"
    internal var chatQuery = ""
    internal var unreadChatTotal = 0
    internal var unreadChatByOrder: Map<String, Int> = emptyMap()
    // --- Nomor HP sendiri (wajib sebelum memesan) ---
    internal var myPhone: String = ""
    // --- Level & EXP pembeli (saldo dari server, level dihitung lokal) ---
    internal var myExp = 0
    internal var myExpLoading = false
    internal var lastExpBalance = -1
    internal var lastExpLevel = 0
    internal var expPulseAt = 0L
    internal var expHistory: List<ExpEntry> = emptyList()
    internal var expHistoryLoading = false
    internal var expHistoryError: String? = null
    internal var expHistoryLimit = 20
    internal var expHistoryEnd = false
    // --- Onboarding (tutorial pertama kali) ---
    internal var onboardPage = 0
    internal val onboardCount = 4
    // --- Status akun sendiri (banner penangguhan) ---
    internal var myAccountStatus = "active"
    internal var myAvatarUrl = ""
    internal var myOrderRatings: Map<String, com.jajanin.app.data.repository.OrderRatingRow> = emptyMap()
    internal var storeProfileRatings: List<com.jajanin.app.data.repository.StoreRecentRating> = emptyList()
    internal var devReports: List<com.jajanin.app.data.repository.DevSellerReport> = emptyList()
    internal var devReportsLoading = false
    internal var devReportFilter = "Semua"
    internal var devSelectedReportId: String? = null
    // --- Ordering restrictions (mirror server rules; enforcement is in place_order) ---
    internal var orderingBlocked = false
    internal var orderingBlockMessage: String? = null
    internal var ordersToday = 0
    internal var orderingStatusLoading = false
    // --- Antrean warung (maksimal 10 order aktif; enforcement di place_order) ---
    internal var stallActiveOrders = -1
    internal var stallFull = false
    internal var stallLoading = false
    internal var otaUpdateAvailable = false
    internal var otaLatestVersion: String? = null
    internal var otaLatestChangelog: String? = null
    internal var unreadOrderNotifCount = 0
    // --- Live server clock (WIB): offset dihitung dari ordering_status, lalu tick lokal ---
    internal var serverBaseMillis = 0L
    internal var serverBaseElapsed = 0L

    /** Jam server WIB saat ini (ms); 0 bila belum pernah sinkron. */
    internal fun serverNowMillis(): Long =
        if (serverBaseMillis == 0L) 0L
        else serverBaseMillis + (android.os.SystemClock.elapsedRealtime() - serverBaseElapsed)

    private val clockFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).apply {
        timeZone = java.util.TimeZone.getTimeZone("Asia/Jakarta")
    }
    private val clockDate = java.util.Date()
    private val headerBackHit = RectF(16f, 12f, 76f, 68f)
    private var clockTickPosted = false
    private val clockTickRunnable = Runnable {
        clockTickPosted = false
        if (screen == Screen.HOME || screen == Screen.CHECKOUT) invalidate()
    }
    private var countdownTickPosted = false
    private val countdownTickRunnable = Runnable {
        countdownTickPosted = false
        invalidate()
    }

    /** Jadwalkan refresh jam HH:mm tanpa menumpuk callback saat scroll. */
    internal fun scheduleClockTick(delayMs: Long = 30_000L) {
        if (!clockTickPosted) {
            clockTickPosted = true
            postDelayed(clockTickRunnable, delayMs)
        }
    }

    /** Jadwalkan tick 1 detik hanya untuk countdown aktif tanpa menumpuk callback. */
    internal fun scheduleCountdownTick() {
        if (!countdownTickPosted) {
            countdownTickPosted = true
            postDelayed(countdownTickRunnable, 1000L)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(clockTickRunnable)
        removeCallbacks(countdownTickRunnable)
        clockTickPosted = false
        countdownTickPosted = false
        super.onDetachedFromWindow()
    }

    /** Label jam server "HH:mm WIB" tanpa alokasi formatter di tiap frame. */
    internal fun serverClockLabel(): String {
        val now = serverNowMillis()
        if (now == 0L) return "--:--"
        clockDate.time = now
        return clockFormat.format(clockDate) + " WIB"
    }

    private var screen = Screen.SPLASH
    private val history = ArrayDeque<Screen>()
    internal var tab = "Home"
    // Posisi scroll per halaman tab agar tidak reset saat pindah tab.
    private val pageScroll = HashMap<String, Float>()
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var previousX = 0f
    private var previousY = 0f
    private var touchDownAt = 0L
    private var moved = false
    private var swipeMode = 0 // 0 = undecided, 1 = vertical scroll, 2 = horizontal tab swipe, 3 = notif chip scroll
    private var swipeDragX = 0f
    private var downHitKey: String? = null

    // Dikonsumsi drawBottomNav di BottomNav.kt: tab yang ditekan + waktu mulai animasi indikator.
    internal var pressedTab: String? = null
    internal var navAnimAt = 0L
    // State dock kaca eksternal: diisi tiap frame oleh drawFloatingNav dan
    // diteruskan ke host (LiquidGlassTabBar di MainActivity).
    internal var navSpec: NavSpec? = null
    internal var navBadgeIndex = -1
    internal var navBadgeCount = 0
    internal var navPresenter: ((NavSpec?) -> Unit)? = null
    internal var navContentInvalidator: (() -> Unit)? = null
    private var lastPresentedNavSpec: NavSpec? = null
    // Tema aplikasi (dibaca dari SharedPreferences saat MainActivity.onCreate).
    internal var darkMode = false
    // Label mode tema aktif untuk baris Profil ("Terang"/"Gelap"/"Sistem").
    internal var themeLabel = "Gelap"
    internal val motion = com.jajanin.app.core.ui.MotionKit()
    internal var reduceMotionPref = false
    internal var lowPerfPref = false
    internal var perfModeChangedListener: (() -> Unit)? = null
    private val systemLowTier: Boolean by lazy {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        (am?.isLowRamDevice == true) || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S
    }

    internal fun isSystemLowTierDevice(): Boolean = systemLowTier

    /** Aktif di HP low-RAM, Android < 12, atau saat toggle Mode Hemat Performa dinyalakan. */
    internal fun isLowPerfMode(): Boolean = lowPerfPref || systemLowTier
    internal var detailSheetLastMode: String? = null
    private var reducedFadeAt = 0L
    private var sheetDragMode = 0 // 0 none, 1 ratingsSheet, 2 adminNotifSheet
    private var sheetDragStartProgress = 1f
    // Offset geser halaman saat ini (untuk chrome yang stabil: header/nav
    // menggambar dengan counter-translate sehingga tetap diam).
    internal var slideX = 0f
    // Transisi geser antar halaman: arah (+1 dari kanan, -1 dari kiri, 0 mati)
    // + waktu mulai. Digambar di onDraw selama ~240ms, lalu berhenti sendiri.
    private var pageSlideDir = 0f
    private var pageSlideOffset = 0f
    private var pageSlideAt = 0L

    /** Cek apakah sistem Android masih mengaktifkan animator (scale != 0). */
    internal fun systemMotionEnabled(): Boolean = runCatching {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
        ) != 0f
    }.getOrDefault(true)

    /** Hormati preferensi reduced-motion Android & toggle in-app "Kurangi gerakan". */
    internal fun motionEnabled(): Boolean = !reduceMotionPref && systemMotionEnabled()

    internal fun isReducedMotion(): Boolean = !motionEnabled()

    /** Mulai transisi geser halaman ke arah [dir] (atau fade 150ms saat reduced motion). */
    internal fun beginSlide(dir: Float) {
        if (dir == 0f) {
            pageSlideDir = 0f
            pageSlideOffset = 0f
            return
        }
        if (isReducedMotion()) {
            pageSlideDir = 0f
            pageSlideOffset = 0f
            reducedFadeAt = SystemClock.uptimeMillis()
            invalidate()
            return
        }
        pageSlideDir = dir
        pageSlideOffset = dir * 56f
        pageSlideAt = SystemClock.uptimeMillis()
        invalidate()
    }

    internal fun isOnboardDragging(): Boolean = screen == Screen.ONBOARD && swipeMode == 2

    internal fun onboardDragOffsetPx(): Float = if (isOnboardDragging()) swipeDragX else 0f

    internal fun setOnboardPage(target: Int, fromDragPx: Float = 0f): Boolean {
        val clamped = target.coerceIn(0, onboardCount - 1)
        val nowMs = SystemClock.uptimeMillis()
        val reduced = isReducedMotion()
        val startPos = if (abs(fromDragPx) > 0.5f) {
            com.jajanin.app.feature.onboarding.OnboardingCarouselMath.dragPosition(
                onboardPage, fromDragPx, 390f, onboardCount,
            )
        } else {
            motion.onboardSpring.value
        }
        if (clamped == onboardPage) {
            if (abs(fromDragPx) > 0.5f) {
                motion.onboardSpring.impulse(startPos, onboardPage.toFloat(), nowMs, reduced)
                invalidate()
            }
            return false
        }
        onboardPage = clamped
        if (reduced) {
            motion.onboardSpring.snap(clamped.toFloat())
            motion.onboardReducedFadeAt = nowMs
        } else {
            motion.onboardSpring.impulse(startPos, clamped.toFloat(), nowMs, false)
        }
        invalidate()
        return true
    }

    /** Memantulkan halaman kembali ke posisi semula jika geser horizontal belum melewati ambang batas. */
    private fun snapSlideBack(fromOffset: Float) {
        if (screen == Screen.ONBOARD) {
            setOnboardPage(onboardPage, fromOffset)
            return
        }
        if (abs(fromOffset) < 1f || !motionEnabled()) {
            pageSlideDir = 0f
            pageSlideOffset = 0f
            slideX = 0f
            invalidate()
            return
        }
        pageSlideDir = if (fromOffset > 0f) 1f else -1f
        pageSlideOffset = fromOffset
        pageSlideAt = SystemClock.uptimeMillis()
        invalidate()
    }

    private fun swipeableTabSpec(): Pair<String, List<String>>? = when {
        navSpec?.prefix == "tab:" -> "tab:" to listOf("Home", "Explore", "Chat", "Orders", "Profile")
        navSpec?.prefix == "stab:" -> "stab:" to listOf("Dashboard", "Pesanan", "Chat", "Notifikasi", "Profil")
        navSpec?.prefix == "dtab:" -> "dtab:" to listOf("Overview", "Users", "Sellers", "Orders", "Laporan", "Warn", "Info")
        else -> null
    }

    private fun canSwipeHorizontal(): Boolean =
        screen == Screen.ONBOARD || swipeableTabSpec() != null

    private fun currentHorizontalBounds(): Pair<Int, Int>? {
        if (screen == Screen.ONBOARD) return onboardPage to (onboardCount - 1)
        val (prefix, order) = swipeableTabSpec() ?: return null
        val currentLabel = when (prefix) {
            "stab:" -> when (screen) {
                Screen.CHAT_LIST -> "Chat"
                Screen.NOTIF -> "Notifikasi"
                Screen.PROFILE -> if (isSellerProfile) "Profil" else sellerTab
                else -> sellerTab
            }
            "dtab:" -> devTab
            else -> if (screen == Screen.CHAT_LIST) "Chat" else (navSpec?.active ?: tab)
        }
        val idx = order.indexOf(currentLabel)
        return if (idx >= 0) idx to (order.size - 1) else null
    }

    private fun stepHorizontalPage(delta: Int, fromDragPx: Float = 0f): Boolean {
        if (screen == Screen.ONBOARD) {
            return setOnboardPage(onboardPage + delta, fromDragPx)
        }
        val (prefix, order) = swipeableTabSpec() ?: return false
        val (idx, maxIdx) = currentHorizontalBounds() ?: return false
        val next = (idx + delta).coerceIn(0, maxIdx)
        if (next == idx) return false
        selectNavTab(prefix, order[next])
        return true
    }

    /** Dibaca host dock kaca untuk menyelaraskan latar belakang & warna aksen. */
    internal var themeChangedListener: (() -> Unit)? = null

    /** Listener tema khusus overlay native (mis. NativeLoginOverlay). */
    internal var loginThemeListener: ((Boolean) -> Unit)? = null

    /** Listener perpindahan layar untuk menampilkan/menyembunyikan overlay native. */
    internal var screenChangedListener: ((Screen) -> Unit)? = null

    /** Ganti tema terang/gelap; berlaku untuk buyer, seller, dan developer. */
    fun setDarkMode(dark: Boolean) {
        darkMode = dark
        kit.applyTheme(dark)
        invalidate()
        themeChangedListener?.invoke()
        loginThemeListener?.invoke(dark)
        activity()?.inlineSearch?.applyTheme()
    }

    internal fun canGoBack(): Boolean = history.isNotEmpty()

    internal fun animateStoreRatingsSheet(open: Boolean) {
        storeRatingsSheetOpen = open
        if (open) storeRatingsSheetScroll = 0f
        motion.ratingsSheet.setOpen(open, SystemClock.uptimeMillis(), isReducedMotion())
        invalidate()
    }

    internal fun currentStoreRatingsProgress(): Float {
        val sample = motion.ratingsSheet.sample(SystemClock.uptimeMillis(), isReducedMotion())
        storeRatingsSheetProgress = sample.progress
        motion.requestFrameIf(sample.isAnimating)
        return sample.progress
    }

    internal fun animateAdminNotifSheet(open: Boolean) {
        adminNotifOpen = open
        motion.adminNotifSheet.setOpen(open, SystemClock.uptimeMillis(), isReducedMotion())
        invalidate()
    }

    internal fun animateDetailSheet(mode: String?) {
        val now = SystemClock.uptimeMillis()
        if (mode != null) {
            detailSheetLastMode = mode
            detailSheetMode = mode
            detailSheetScroll = 0f
            motion.variantSheet.setOpen(true, now, isReducedMotion())
        } else {
            detailSheetMode = null
            detailSheetScroll = 0f
            motion.variantSheet.setOpen(false, now, isReducedMotion())
        }
        invalidate()
    }

    internal fun resetUserState() {
        cart.clear()
        cartStallId = null
        cartStallName = "Kantin Jajanin"
        cartStallQris = "midtrans_sandbox"
        cartStallIsOpen = true
        checkoutPayment = "cash"
        checkoutOrderMode = "same_day"
        checkoutPickupSession = "Istirahat 1"
        checkoutPoSlots = emptyMap()
        placingOrder = false
        lastOrderId = null
        lastOrderPickup = null
        lastOrderTotal = 0
        lastOrderMethod = "cash"
        lastOrderStatus = "pending"
        selectedBuyerOrderId = null
        qrisOrderId = null
        qrisAmount = 0
        qrisImageUrl = null
        qrisQrString = null
        qrisRedirectUrl = null
        qrisGatewayOrderId = null
        qrisLoading = false
        qrisCheckingStatus = false
        qrisSavingImage = false
        qrisError = null
        qrisExpiresAt = null
        qrisProofUrl = null
        qrisProofUploading = false
        qrisProofSubmitting = false
        qrisExpiryTriggeredForId = null
        selectedProduct = null
        quantity = 1
        query = ""
        activeCategory = "All"
        favoriteIds.clear()
        myOrders = emptyList()
        myOrdersLoading = false
        myOrdersError = null
        myOrderRatings = emptyMap()
        storeProfileRatings = emptyList()
        myAvatarUrl = ""
        myAccountStatus = "active"
        orderingBlocked = false
        orderingBlockMessage = null
        ordersToday = 0
        unreadOrderNotifCount = 0
        onlineUserIds = emptySet()
        chatConversations = emptyList()
        chatListLoading = false
        chatLoadingMore = false
        chatHasMore = false
        chatListError = null
        chatQuery = ""
        unreadChatTotal = 0
        unreadChatByOrder = emptyMap()
        adminNotifOpen = false
        isSellerProfile = false
        sellerProducts = emptyList()
        adminOrders = emptyList()
        adminDetailOrder = null
        adminDetailId = null
        adminError = null
        adminDetailError = null
        sellerTab = "Dashboard"
        myRole = null
        myDisplayName = ""
        myNis = ""
        myClass = ""
        myIsSellerVerified = false
        mySellerVerifiedEmail = ""
        myStallId = null
        myStallName = ""
        myStallRoom = ""
        recentSellerRooms = emptyList()
        myStallQris = ""
        sellerLedgerAvailable = 0
        sellerLedgerPaidOut = 0
        sellerLedgerTxCount = 0
        myStallLogoUrl = ""
        myStallBannerUrl = ""
        myStallBio = ""
        myStallCategory = "Makanan & Minuman"
        myStallIsOpen = true
        myStallIsVerified = false
        myStallCompletedOrders = 0
        storeDirectoryById = emptyMap()
        storeSearchQuery = ""
        storeSearchCategory = "All"
        storeSearchResults = emptyList()
        storeSearchHasMore = false
        storeSearchOffset = 0
        storeSearchLoading = false
        storeSearchLoadingMore = false
        storeSearchLoadMoreFailed = false
        storeSearchError = null
        selectedStoreId = null
        storeProfileDetail = null
        storeProfileProducts = emptyList()
        selectedRole = "buyer"
        devUsers = emptyList()
        devOrders = emptyList()
        devWarnings = emptyList()
        devAnnouncements = emptyList()
        devReports = emptyList()
        devStats = DevStats()
        devSelectedUserId = null
        devExpandedOrderId = null
        devSelectedReportId = null
        devQuery = ""
        myWarnings = emptyList()
        myAnnouncements = emptyList()
        myInvites = emptyList()
        devInvites = emptyList()
        myPhone = ""
        myExp = 0
        lastExpBalance = -1
        lastExpLevel = 0
        expHistory = emptyList()
        expHistoryError = null
        expHistoryLimit = 20
        expHistoryEnd = false
        stallActiveOrders = -1
        stallFull = false
        productEditId = null
        productName = ""
        productPrice = ""
        productStock = ""
        productDescription = ""
        productImageUrl = ""
        productImageUrls.clear()
        productImageUploading = false
        productSaving = false
        productError = ""
        history.clear()
        pageScroll.clear()
        scroll = 0f
        pullRefreshDragY = 0f
        swipeMode = 0
        swipeDragX = 0f
        tab = "Home"
        detailSheetLastMode = null
        motion.resetTransient()
    }

    internal fun popTransientCheckoutScreens() {
        while (history.isNotEmpty() && (history.last() == Screen.QRIS || history.last() == Screen.CHECKOUT)) {
            history.removeLast()
        }
    }

    internal fun triggerScreenStagger(target: Screen) {
        val now = SystemClock.uptimeMillis()
        when (target) {
            Screen.HOME -> motion.homeStagger.trigger(now, "enter:${products.size}:$activeCategory")
            Screen.EXPLORE -> motion.exploreStagger.trigger(now, "enter:${products.size}:$activeCategory")
            Screen.ORDERS -> motion.buyerOrdersStagger.trigger(now, "enter:${myOrders.size}")
            Screen.ADMIN -> motion.sellerDashboardStagger.trigger(now, "enter:$sellerTab:${adminOrders.size}")
            Screen.NOTIF -> motion.buyerNotifStagger.trigger(now, "enter:${myOrders.size}:${myWarnings.size}:${myAnnouncements.size}")
            else -> Unit
        }
    }

    internal fun go(next: Screen, skipSlide: Boolean = false) {
        if (screen == next) return
        // Panel notifikasi hanya hidup di dashboard; kalau tidak dibersihkan,
        // scroll di layar lain ikut terkunci (gerakan gulir mengecek flag ini).
        if (next != Screen.ADMIN) {
            adminNotifOpen = false
            motion.adminNotifSheet.snapClosed()
        }
        detailSheetMode = null
        detailSheetLastMode = null
        detailSheetScroll = 0f
        motion.variantSheet.snapClosed()
        storeRatingsSheetOpen = false
        storeRatingsSheetProgress = 0f
        storeRatingsSheetScroll = 0f
        motion.ratingsSheet.snapClosed()
        history.addLast(screen)
        screen = next
        scroll = 0f
        if (next == Screen.CHECKOUT) motion.checkoutMorph.reset()
        if (next == Screen.QRIS) motion.paymentMorph.reset()
        if (next == Screen.ADMIN_DETAIL) motion.adminStatusMorph.reset()
        triggerScreenStagger(next)
        if (!skipSlide) beginSlide(1f)
        invalidate()
        screenChangedListener?.invoke(screen)
    }

    internal fun goBack(): Boolean {
        if (history.isEmpty()) return false
        val leaving = screen
        val target = history.removeLast()
        val now = SystemClock.uptimeMillis()
        val reverseShared = when {
            leaving == Screen.DETAIL && motion.sharedElement.hasOriginFor("product", selectedProduct?.id) ->
                motion.sharedElement.startReverse(now)
            leaving == Screen.READY && motion.sharedElement.hasOriginFor("order", selectedBuyerOrderId) ->
                motion.sharedElement.startReverse(now)
            leaving == Screen.ADMIN_DETAIL && motion.sharedElement.hasOriginFor("order", adminDetailId) ->
                motion.sharedElement.startReverse(now)
            else -> false
        }
        if (target != Screen.ADMIN) {
            adminNotifOpen = false
            motion.adminNotifSheet.snapClosed()
        }
        detailSheetMode = null
        detailSheetLastMode = null
        detailSheetScroll = 0f
        motion.variantSheet.snapClosed()
        storeRatingsSheetOpen = false
        storeRatingsSheetProgress = 0f
        storeRatingsSheetScroll = 0f
        motion.ratingsSheet.snapClosed()
        screen = target
        when (target) {
            Screen.HOME -> tab = "Home"
            Screen.EXPLORE -> tab = "Explore"
            Screen.ORDERS -> tab = "Orders"
            Screen.CHAT_LIST -> {
                if (myRole == "seller") sellerTab = "Chat" else tab = "Chat"
            }
            Screen.PROFILE -> {
                if (myRole == "seller") {
                    isSellerProfile = true
                    sellerTab = "Profile"
                } else {
                    isSellerProfile = false
                    tab = "Profile"
                }
            }
            Screen.ADMIN -> sellerTab = "Dashboard"
            Screen.SELLER_MENU -> sellerTab = "Menu"
            else -> {}
        }
        scroll = 0f
        if (!reverseShared) beginSlide(-1f) else if (isReducedMotion()) reducedFadeAt = now
        invalidate()
        screenChangedListener?.invoke(screen)
        return true
    }

    internal val currentScreen: Screen get() = screen

    /**
     * Pintu masuk tunggal untuk pilihan tab dari dock kaca. Prefix menjaga
     * kontrak lama: "tab:" = pembeli, "stab:" = penjual.
     */
    internal fun selectNavTab(prefix: String, label: String) {
        activity()?.inlineSearch?.dismiss()
        when (prefix) {
            "stab:" -> selectSellerTab(label)
            "dtab:" -> selectDevTab(label)
            else -> selectBuyerTab(label)
        }
    }

    internal fun selectDevTab(nextTab: String) {
        val tabOrder = listOf("Overview", "Users", "Sellers", "Orders", "Laporan", "Warn", "Info")
        val dir = when {
            tabOrder.indexOf(nextTab) > tabOrder.indexOf(devTab) -> 1f
            tabOrder.indexOf(nextTab) < tabOrder.indexOf(devTab) -> -1f
            else -> 0f
        }
        pageScroll["d:$devTab"] = scroll
        devTab = nextTab
        devSelectedUserId = null
        devExpandedOrderId = null
        if (nextTab == "Sellers" && (devUserFilter == "Buyer" || devUserFilter == "Seller")) {
            devUserFilter = "Semua"
        }
        scroll = pageScroll["d:$nextTab"] ?: 0f
        if (dir != 0f) beginSlide(dir)
        invalidate()
    }

    /** Logika tab pembeli (dulu hidup di dalam onTouchEvent). */
    internal fun selectBuyerTab(nextTab: String) {
        navAnimAt = SystemClock.uptimeMillis()
        // Arah geser mengikuti urutan tab (kiri/kanan).
        val tabOrder = listOf("Home", "Explore", "Chat", "Orders", "Profile")
        val beforeTabScreen = screen
        val beforeTabScroll = scroll
        val beforeTabKey = "$screen:$tab"
        val tabDir = when {
            tabOrder.indexOf(nextTab) > tabOrder.indexOf(tab) -> 1f
            tabOrder.indexOf(nextTab) < tabOrder.indexOf(tab) -> -1f
            else -> 0f
        }
        when (nextTab) {
            "Home" -> {
                isSellerProfile = false
                if (myRole == "seller") activity()?.backToSellerHome()
                else {
                    tab = "Home"
                    if (screen != Screen.HOME) go(Screen.HOME)
                    activity()?.refreshProducts()
                    activity()?.refreshOrderingStatus()
                }
            }
            "Explore" -> {
                tab = "Explore"
                isSellerProfile = false
                if (screen != Screen.EXPLORE) go(Screen.EXPLORE)
                activity()?.refreshProducts()
            }
            "Chat" -> {
                isSellerProfile = false
                if (SupabaseRepository.hasSession()) {
                    tab = "Chat"
                    activity()?.openChatList()
                } else {
                    context.showTopNotif("Masuk dulu untuk membuka chat.")
                    activity()?.showAuthForm(false)
                }
            }
            "Orders" -> { tab = "Orders"; go(Screen.ORDERS); activity()?.refreshMyOrders() }
            "Profile" -> {
                tab = "Profile"
                isSellerProfile = false
                if (SupabaseRepository.hasSession()) go(Screen.PROFILE)
                else {
                    context.showTopNotif("Masuk dulu untuk membuka profil.")
                    activity()?.showAuthForm(false)
                }
            }
        }
        // go() selalu menggeser dari kanan; timpa dengan arah
        // tab yang benar bila layar memang berpindah.
        if (tabDir != 0f && screen != beforeTabScreen) beginSlide(tabDir)
        // Pertahankan posisi scroll tiap tab.
        if (screen != beforeTabScreen) {
            pageScroll[beforeTabKey] = beforeTabScroll
            scroll = pageScroll["$screen:$tab"] ?: 0f
        }
        invalidate()
    }

    /** Logika tab penjual dengan halaman Dashboard & Pesanan terpisah + transisi geser. */
    internal fun selectSellerTab(label: String) {
        val tabOrder = listOf("Dashboard", "Pesanan", "Produk", "Chat", "Notifikasi", "Profil")
        val currentLabel = when {
            screen == Screen.ADMIN -> sellerTab
            screen == Screen.PRODUCT_FORM -> "Produk"
            screen == Screen.CHAT_LIST -> "Chat"
            screen == Screen.NOTIF -> "Notifikasi"
            screen == Screen.PROFILE && isSellerProfile -> "Profil"
            else -> sellerTab
        }
        val tabDir = when {
            tabOrder.indexOf(label) > tabOrder.indexOf(currentLabel) -> 1f
            tabOrder.indexOf(label) < tabOrder.indexOf(currentLabel) -> -1f
            else -> 0f
        }
        val beforeKey = "s:$screen:$currentLabel"
        pageScroll[beforeKey] = scroll

        when (label) {
            "Dashboard" -> {
                sellerTab = "Dashboard"
                if (screen != Screen.ADMIN) go(Screen.ADMIN)
                scroll = pageScroll["s:${Screen.ADMIN}:Dashboard"] ?: 0f
                if (tabDir != 0f) beginSlide(tabDir)
                activity()?.refreshAdminOrders()
            }
            "Pesanan" -> {
                sellerTab = "Pesanan"
                if (screen != Screen.ADMIN) go(Screen.ADMIN)
                scroll = pageScroll["s:${Screen.ADMIN}:Pesanan"] ?: 0f
                if (tabDir != 0f) beginSlide(tabDir)
                activity()?.refreshAdminOrders()
            }
            "Produk" -> activity()?.showProductForm()
            "Chat" -> {
                activity()?.openChatList()
                if (tabDir != 0f) beginSlide(tabDir)
            }
            "Notifikasi" -> {
                activity()?.openNotif()
                if (tabDir != 0f) beginSlide(tabDir)
            }
            "Profil" -> {
                isSellerProfile = true
                if (SupabaseRepository.hasSession()) {
                    go(Screen.PROFILE)
                    if (tabDir != 0f) beginSlide(tabDir)
                    activity()?.refreshSellerSettings()
                    activity()?.refreshSellerProducts()
                } else {
                    context.showTopNotif("Masuk dulu untuk membuka profil.")
                    activity()?.showAuthForm(false)
                }
            }
        }
        invalidate()
    }

    fun showHome() {
        screen = Screen.HOME
        tab = "Home"
        history.clear()
        scroll = 0f
        pullRefreshDragY = 0f
        motion.pullRefreshSpring.snap(0f)
        swipeMode = 0
        swipeDragX = 0f
        triggerScreenStagger(Screen.HOME)
        invalidate()
        screenChangedListener?.invoke(screen)
    }

    fun showSplash() { screen = Screen.SPLASH; history.clear(); invalidate(); screenChangedListener?.invoke(screen) }

    fun showOnboard() {
        screen = Screen.ONBOARD
        history.clear()
        onboardPage = 0
        scroll = 0f
        swipeMode = 0
        swipeDragX = 0f
        pageSlideDir = 0f
        pageSlideOffset = 0f
        motion.onboardSpring.snap(0f)
        motion.onboardReducedFadeAt = 0L
        invalidate()
        screenChangedListener?.invoke(screen)
    }

    fun showWelcome() { screen = Screen.WELCOME; history.clear(); scroll = 0f; invalidate(); screenChangedListener?.invoke(screen) }

    fun showAdmin() { screen = Screen.ADMIN; history.clear(); triggerScreenStagger(Screen.ADMIN); invalidate(); screenChangedListener?.invoke(screen) }

    fun showDev() { screen = Screen.DEV; history.clear(); devTab = "Overview"; scroll = 0f; invalidate(); screenChangedListener?.invoke(screen) }

    fun showLogin() { screen = Screen.LOGIN; history.clear(); invalidate(); screenChangedListener?.invoke(screen) }

    internal fun applyQuery(value: String) {
        query = value
        scroll = 0f
        invalidate()
    }

    internal fun applyLocation(value: String) {
        location = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val s = width / 390f
        if (!s.isFinite() || s <= 0f) return
        val nowMs = SystemClock.uptimeMillis()
        val reduced = isReducedMotion()
        motion.beginFrame()

        // Step pull-to-refresh spring bounce-back when not actively dragging
        if (swipeMode != 1 && !motion.pullRefreshSpring.isSettled) {
            val moving = motion.pullRefreshSpring.step(nowMs, reduced)
            pullRefreshDragY = motion.pullRefreshSpring.value.coerceAtLeast(0f)
            motion.requestFrameIf(moving)
        }

        // Reduced-motion 150ms crossfade on screen transitions
        val fadeSave = if (reduced && reducedFadeAt != 0L) {
            val raw = ((nowMs - reducedFadeAt).coerceAtLeast(0L)) / com.jajanin.app.core.ui.MotionSpec.REDUCED_FADE_MS.toFloat()
            if (raw >= 1f) {
                reducedFadeAt = 0L
                -1
            } else {
                motion.requestFrameIf(true)
                canvas.saveLayerAlpha(null, (raw * 255f).toInt().coerceIn(20, 255))
            }
        } else {
            -1
        }

        canvas.save()
        canvas.scale(s, s)
        // Geser halaman interaktif dengan jari atau animasi decelerate (~240ms).
        // Screen.ONBOARD menangani carousel pegas sendiri di drawOnboard agar tombol & dots tetap diam.
        if (screen != Screen.ONBOARD && swipeMode == 2 && abs(swipeDragX) > 0.5f) {
            slideX = swipeDragX
            canvas.translate(slideX, 0f)
        } else if (screen != Screen.ONBOARD && pageSlideDir != 0f) {
            val elapsed = nowMs - pageSlideAt
            if (elapsed >= PAGE_SLIDE_MS) {
                pageSlideDir = 0f
                pageSlideOffset = 0f
                slideX = 0f
            } else {
                val t = elapsed / PAGE_SLIDE_MS.toFloat()
                val eased = 1f - (1f - t) * (1f - t)
                slideX = (1f - eased) * pageSlideOffset
                canvas.translate(slideX, 0f)
                motion.requestFrameIf(true)
            }
        } else {
            slideX = 0f
        }
        bounds.clear()
        inlineSearchHasRect = false
        // Layar yang tidak memanggil drawFloatingNav otomatis tidak punya dock.
        navSpec = null
        navBadgeIndex = -1
        navBadgeCount = 0
        // Aksesibilitas: seluruh layar (Buyer, Seller, Developer) menghormati
        // fontScale dari pengaturan Android secara konsisten dengan batas aman.
        kit.textScale = com.jajanin.app.core.ui.ResponsiveLayout.adaptiveTextScale(resources.configuration.fontScale)
        when (screen) {
            // --- Fondasi: splash, onboarding, autentikasi ---
            Screen.SPLASH -> drawSplash(canvas, 390f, height / s)
            Screen.ONBOARD -> drawOnboard(canvas, 390f, height / s)
            Screen.WELCOME -> drawWelcome(canvas, 390f, height / s)
            Screen.LOGIN -> drawLogin(canvas, 390f, height / s)

            // --- Pembeli (buyer) ---
            Screen.HOME -> drawHome(canvas, 390f, height / s)
            Screen.EXPLORE -> drawExplore(canvas, 390f, height / s)
            Screen.STORE_SEARCH -> drawStoreSearch(canvas, 390f, height / s)
            Screen.STORE_PROFILE -> drawStoreProfile(canvas, 390f, height / s)
            Screen.DETAIL -> drawProductDetail(canvas, 390f, height / s)
            Screen.CHECKOUT -> drawCheckout(canvas, 390f, height / s)
            Screen.QRIS -> drawPayment(canvas, 390f, height / s)
            Screen.READY -> drawReady(canvas, 390f, height / s)
            Screen.ORDERS -> drawOrders(canvas, 390f, height / s)
            Screen.PROFILE -> drawProfile(canvas, 390f, height / s)
            Screen.EXP_HISTORY -> drawExpHistory(canvas, 390f, height / s)

            // --- Penjual (seller) ---
            Screen.ADMIN -> drawAdminDashboard(canvas, 390f, height / s)
            Screen.ADMIN_DETAIL -> drawAdminDetail(canvas, 390f, height / s)
            Screen.PRODUCT_FORM -> drawProductForm(canvas, 390f, height / s)
            Screen.SELLER_MENU -> drawSellerMenu(canvas, 390f, height / s)

            // --- Developer ---
            Screen.DEV -> drawDeveloper(canvas, 390f, height / s)

            // --- Notifikasi, chat & informasi (semua peran) ---
            Screen.CHAT_LIST -> drawChatList(canvas, 390f, height / s)
            Screen.NOTIF -> drawNotif(canvas, 390f, height / s)
            Screen.HELP -> drawHelp(canvas, 390f, height / s)
            Screen.ABOUT -> drawAbout(canvas, 390f, height / s)
            Screen.INFO -> drawInfoPage(canvas, 390f, height / s)
        }
        val detailSheetOpenDraw = screen == Screen.DETAIL && detailSheetMode != null
        val storeSheetOpenDraw = screen == Screen.STORE_PROFILE && storeRatingsSheetOpen
        if (s > 0f && height > 0 && !detailSheetOpenDraw && !storeSheetOpenDraw && ScrollBoundsHelper.isScrollableScreen(screen)) {
            val maxDrawScroll = ScrollBoundsHelper.maxVerticalScroll(contentHeight, height / s, navScrollPad())
            val clampedScroll = ScrollBoundsHelper.clampScroll(scroll, maxDrawScroll)
            if (clampedScroll != scroll) {
                val movedSignificantly = abs(clampedScroll - scroll) > 0.5f
                scroll = clampedScroll
                if (movedSignificantly) {
                    postInvalidateOnAnimation()
                }
            }
        }
        drawActiveOrderFloatingBar(canvas, 390f, height / s)
        drawReverseSharedElementOverlay(canvas, 390f, height / s, nowMs, reduced)
        drawPullRefreshBanner(canvas)
        canvas.restore()
        if (fadeSave >= 0) canvas.restoreToCount(fadeSave)
        if (motion.needsNextFrame) postInvalidateOnAnimation()
        inlineSearchBoundsListener?.invoke(
            if (inlineSearchHasRect) inlineSearchRect else null,
            s,
            inlineSearchVirtualTextSize,
        )
        val spec = navSpec?.copy(badgeIndex = navBadgeIndex, badgeCount = navBadgeCount)
        if (spec != lastPresentedNavSpec) {
            lastPresentedNavSpec = spec
            navPresenter?.invoke(spec)
        }
        // Dock kaca perlu menangkap ulang konten kanvas setiap kali kanvas
        // berubah (scroll/animasi/ganti layar). Host merender lensa on-demand
        // agar tidak ada shader yang berjalan terus saat layar diam.
        navContentInvalidator?.invoke()
    }

    private fun navScrollPad(): Float = if (screen == Screen.DETAIL) 0f else 82f

    private fun canPullRefresh(): Boolean =
        screen == Screen.HOME || screen == Screen.EXPLORE || screen == Screen.STORE_SEARCH ||
            screen == Screen.STORE_PROFILE || screen == Screen.ORDERS ||
            screen == Screen.READY || screen == Screen.ADMIN || screen == Screen.ADMIN_DETAIL ||
            screen == Screen.SELLER_MENU || screen == Screen.CHAT_LIST

    private fun drawReverseSharedElementOverlay(c: Canvas, w: Float, h: Float, nowMs: Long, reduced: Boolean) {
        if (!motion.sharedElement.reverse) return
        val sample = motion.sharedElement.sample(nowMs, reduced)
        if (!sample.active) return
        motion.requestFrameIf(true)
        if (sample.fadeOnly) return
        val eased = sample.eased
        val kind = motion.sharedElement.kind
        val targetRect = motion.scratchRect
        if (kind == "product") {
            val heroH = minOf(h * 0.44f, 345f)
            motion.sharedElement.interpolateRect(targetRect, 0f, 0f, w, heroH, eased)
            val radius = com.jajanin.app.core.ui.MotionSpec.lerp(motion.sharedElement.fromRadius, 0f, eased)
            val alpha = (eased.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            val save = c.saveLayerAlpha(null, alpha)
            val bmp = motion.sharedElement.imageUrl?.let { com.jajanin.app.core.ui.ProductImageCache.images[it] }
            if (bmp != null) {
                com.jajanin.app.core.ui.drawBitmapCenterCrop(c, bmp, targetRect, radius)
            } else {
                kit.rounded(c, targetRect, kit.tint, radius, kit.border)
            }
            c.restoreToCount(save)
        } else if (kind == "order") {
            motion.sharedElement.interpolateRect(targetRect, 20f, 84f, w - 20f, 198f, eased)
            val radius = com.jajanin.app.core.ui.MotionSpec.lerp(motion.sharedElement.fromRadius, 14f, eased)
            val alpha = (eased.coerceIn(0f, 1f) * 235f).toInt().coerceIn(0, 255)
            val save = c.saveLayerAlpha(null, alpha)
            kit.rounded(c, targetRect, kit.card, radius, kit.blue)
            c.restoreToCount(save)
        }
    }

    private fun drawPullRefreshBanner(c: Canvas) {
        if (!canPullRefresh()) return
        val activePull = pullRefreshDragY > 6f
        val showRefreshing = productsRefreshing && (screen == Screen.HOME || screen == Screen.EXPLORE)
        if (!activePull && !showRefreshing) return
        val offset = if (activePull) (pullRefreshDragY * 0.45f).coerceAtMost(34f) else 18f
        val top = 56f + offset
        val pill = motion.scratchRect
        pill.set(118f, top, 272f, top + 30f)
        val ready = pullRefreshDragY >= 44f || showRefreshing
        kit.rounded(c, pill, kit.card, 15f, if (ready) kit.blue else kit.border)
        drawIcon(c, "refresh", pill.left + 18f, pill.centerY(), 13f, if (ready) kit.blue else kit.muted)
        val label = when {
            showRefreshing && !activePull -> "Menyegarkan..."
            ready -> "Lepas untuk refresh"
            else -> "Tarik untuk refresh"
        }
        kit.text(c, label, pill.left + 32f, pill.centerY() + 4f, 10.5f, if (ready) kit.blue else kit.ink, true)
    }

    private fun triggerPullRefresh() {
        val act = activity() ?: return
        when (screen) {
            Screen.HOME, Screen.EXPLORE -> {
                act.refreshProducts(manual = true)
                act.refreshMyOrders()
            }
            Screen.STORE_SEARCH -> {
                StoreSearchViewModel.triggerSearch(act, immediate = true)
                context.showTopNotif("Daftar warung diperbarui")
            }
            Screen.STORE_PROFILE -> {
                StoreProfileViewModel.loadStoreProfile(act)
                context.showTopNotif("Profil warung diperbarui")
            }
            Screen.ORDERS, Screen.READY -> {
                act.refreshMyOrders()
                act.refreshProducts()
                context.showTopNotif("Pesanan diperbarui")
            }
            Screen.ADMIN -> {
                act.refreshAdminOrders()
                act.refreshSellerProducts()
                context.showTopNotif("Antrean diperbarui")
            }
            Screen.ADMIN_DETAIL -> {
                adminDetailId?.let { act.loadAdminOrderDetail(it) }
            }
            Screen.SELLER_MENU -> {
                act.refreshSellerProducts()
                context.showTopNotif("Menu dagangan diperbarui")
            }
            Screen.CHAT_LIST -> {
                act.refreshChatList(silent = false)
                context.showTopNotif("Daftar chat diperbarui")
            }
            else -> {}
        }
    }

    /** Layar yang memakai tipografi penjual (termasuk profil & notifikasi seller). */
    private fun isSellerScreen(): Boolean =
        screen == Screen.ADMIN || screen == Screen.ADMIN_DETAIL || screen == Screen.PRODUCT_FORM ||
            screen == Screen.SELLER_MENU ||
            (screen == Screen.PROFILE && isSellerProfile) ||
            (screen == Screen.NOTIF && myRole == "seller") ||
            (screen == Screen.CHAT_LIST && myRole == "seller")

    /**
     * Dukungan font scaling Android untuk kanvas penjual. Perubahan dibatasi
     * 1.0–1.18 agar teks lebih besar tetap muat di kartu yang sudah dihitung;
     * semua teks penjual juga memakai ellipsis berbasis lebar, bukan `take(n)`.
     */
    private fun sellerTextScale(): Float {
        val fontScale = resources.configuration.fontScale
        return (1f + (fontScale - 1f) * 0.5f).coerceIn(1f, 1.18f)
    }

    internal fun onResponsiveConfigChanged() {
        kit.clearTextCaches()
        invalidate()
    }

    /**
     * Toolbar kaca melayang halaman dalam: terlepas dari tepi layar, tombol
     * kembali + judul putih di atas kaca navy. Konten tiap layar mulai di
     * y >= 88 sehingga tidak tertutup. Stabil saat slide (counter-translate).
     */
    internal fun header(c: Canvas, title: String) {
        c.save()
        c.translate(-slideX, 0f)
        val bar = motion.scratchRect
        val shadow = motion.scratchRect2
        bar.set(16f, 12f, 374f, 68f)
        shadow.set(bar.left, bar.top + 2f, bar.right, bar.bottom + 3f)
        kit.rounded(c, shadow, kit.glassShadow, 20f)
        kit.rounded(c, bar, kit.glass, 20f, kit.glassBorder)
        shadow.set(28f, 22f, 64f, 58f)
        kit.rounded(c, shadow, kit.tint, 18f)
        drawIcon(c, "chevronLeft", shadow.centerX(), shadow.centerY(), 19f, kit.blue)
        kit.textEllipsized(c, title, 78f, 46f, 282f, 18f, android.graphics.Color.WHITE, true)
        c.restore()
        bounds["headerBack"] = headerBackHit
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val s = (width / 390f).takeIf { it > 0f } ?: return false
        val x = event.x / s
        val y = event.y / s
        val hVirtual = height / s
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = x; touchStartY = y; previousX = x; previousY = y
                touchDownAt = SystemClock.uptimeMillis()
                moved = false
                swipeMode = 0
                swipeDragX = 0f
                sheetDragMode = 0
                pullRefreshDragY = 0f
                motion.pullRefreshSpring.snap(0f)
                // Scan terbalik (topmost-first) agar highlight menunjuk kontrol
                // paling atas saat area tumpang tindih.
                val hitKey = bounds.hitTest(x, y)
                downHitKey = hitKey
                if (inlineSearchActiveTarget != null &&
                    hitKey != "search" &&
                    hitKey != "clearSearch" &&
                    hitKey != "storeSearchInput" &&
                    hitKey != "storeSearchClear" &&
                    hitKey != "devSearch" &&
                    hitKey != "devSearchClear" &&
                    hitKey != "chatSearch" &&
                    hitKey != "chatSearchClear"
                ) {
                    activity()?.inlineSearch?.dismiss()
                }
                pressedKey = hitKey
                motion.onPressKeyChanged(hitKey, touchDownAt, isReducedMotion())
                pressedTab = hitKey?.takeIf { it.startsWith("tab:") }
                if (pressedKey != null) invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val scrollable = ScrollBoundsHelper.isScrollableScreen(screen)
                val detailSheetOpen = screen == Screen.DETAIL && detailSheetMode != null
                val storeSheetOpen = screen == Screen.STORE_PROFILE && storeRatingsSheetOpen
                val sheetOpen = detailSheetOpen || storeSheetOpen
                val maxScroll = when {
                    detailSheetOpen -> detailSheetMaxScroll.coerceAtLeast(0f)
                    storeSheetOpen -> storeRatingsSheetMaxScroll.coerceAtLeast(0f)
                    else -> ScrollBoundsHelper.maxVerticalScroll(contentHeight, hVirtual, navScrollPad())
                }
                val touchInPinnedHeader = !sheetOpen && touchStartY <= 68f
                val activeBarH = activeOrderBarInset()
                val touchInStickyFooter = when {
                    detailSheetOpen -> touchStartY < detailSheetTopY || touchStartY >= hVirtual - 76f
                    storeSheetOpen -> touchStartY < storeRatingsSheetTopY
                    else -> (screen == Screen.DETAIL && touchStartY >= hVirtual - 64f) ||
                        ((screen == Screen.QRIS || screen == Screen.CHECKOUT) && touchStartY >= hVirtual - 84f) ||
                        (activeBarH > 0f && touchStartY >= hVirtual - com.jajanin.app.core.ui.GLASS_TOP_OFFSET - activeBarH)
                }
                val dx = x - touchStartX
                val dy = y - touchStartY
                val absDx = abs(dx)
                val absDy = abs(dy)
                // Interactive downward drag for storeRatingsSheet (at top) and adminNotifOpen panel
                if (sheetDragMode == 0 && swipeMode == 0 && absDy > 10f && absDy > absDx) {
                    if (storeSheetOpen && dy > 0f && (storeRatingsSheetScroll <= 0.5f || touchStartY <= storeRatingsSheetTopY + 54f)) {
                        sheetDragMode = 1
                        sheetDragStartProgress = motion.ratingsSheet.progress.coerceIn(0.2f, 1f)
                        moved = true
                        downHitKey = null
                    } else if (screen == Screen.ADMIN && adminNotifOpen && dy > 0f) {
                        sheetDragMode = 2
                        sheetDragStartProgress = motion.adminNotifSheet.progress.coerceIn(0.2f, 1f)
                        moved = true
                        downHitKey = null
                    }
                }
                if (sheetDragMode != 0) {
                    val dragSpan = if (sheetDragMode == 1) (hVirtual - storeRatingsSheetTopY).coerceAtLeast(220f) else 280f
                    val nextProg = (sheetDragStartProgress - dy / dragSpan).coerceIn(0f, 1f)
                    if (sheetDragMode == 1) {
                        motion.ratingsSheet.setDragProgress(nextProg)
                    } else {
                        motion.adminNotifSheet.setDragProgress(nextProg)
                    }
                    if (pressedKey != null) {
                        pressedKey = null
                        motion.onPressKeyChanged(null, SystemClock.uptimeMillis(), isReducedMotion())
                    }
                    previousY = y
                    invalidate()
                    return true
                }
                if (swipeMode == 0 && !adminNotifOpen && !touchInPinnedHeader && !touchInStickyFooter) {
                    val canScrollVert = ScrollBoundsHelper.canStartVerticalGesture(
                        scrollable = scrollable,
                        maxScroll = maxScroll,
                        currentScroll = scroll,
                        dy = dy,
                        sheetOpen = sheetOpen,
                        canPullRefresh = canPullRefresh(),
                    )
                    if (!sheetOpen && screen == Screen.NOTIF && myRole != "seller" &&
                        touchStartY in 58f..106f && notifChipMaxScroll > 0.5f &&
                        absDx > 10f && absDx >= absDy
                    ) {
                        swipeMode = 3
                        moved = true
                        downHitKey = null
                    } else if (!sheetOpen && canSwipeHorizontal() && absDx > 12f && absDx >= absDy * 1.1f) {
                        swipeMode = 2
                        moved = true
                        downHitKey = null
                    } else if (canScrollVert && absDy > 12f && absDy > absDx) {
                        swipeMode = 1
                        moved = true
                        downHitKey = null
                    } else if ((sheetOpen || !canSwipeHorizontal()) && canScrollVert && absDy > 12f) {
                        swipeMode = 1
                        moved = true
                        downHitKey = null
                    }
                    if (swipeMode != 0 && (pressedTab != null || pressedKey != null || inlineSearchActiveTarget != null)) {
                        if (inlineSearchActiveTarget != null) {
                            activity()?.inlineSearch?.dismiss()
                        }
                        pressedTab = null
                        pressedKey = null
                        motion.onPressKeyChanged(null, SystemClock.uptimeMillis(), isReducedMotion())
                        invalidate()
                    }
                }
                if (swipeMode == 0 && (absDx > 22f || absDy > 22f)) {
                    if (pressedTab != null || pressedKey != null || downHitKey != null) {
                        pressedTab = null
                        pressedKey = null
                        motion.onPressKeyChanged(null, SystemClock.uptimeMillis(), isReducedMotion())
                        downHitKey = null
                        invalidate()
                    }
                }
                when (swipeMode) {
                    3 -> {
                        notifChipScroll = (notifChipScroll - (x - previousX)).coerceIn(0f, notifChipMaxScroll)
                        previousX = x
                        invalidate()
                    }
                    2 -> {
                        val range = currentHorizontalBounds()
                        val atLeftEdge = range != null && range.first == 0 && dx > 0f
                        val atRightEdge = range != null && range.first == range.second && dx < 0f
                        if (screen == Screen.ONBOARD) {
                            val factor = if (atLeftEdge || atRightEdge) 0.28f else 0.92f
                            swipeDragX = (dx * factor).coerceIn(-340f, 340f)
                        } else {
                            val factor = if (atLeftEdge || atRightEdge) 0.24f else 0.72f
                            swipeDragX = (dx * factor).coerceIn(-160f, 160f)
                        }
                        invalidate()
                    }
                    1 -> {
                        if (detailSheetOpen) {
                            detailSheetScroll = (detailSheetScroll + previousY - y).coerceIn(0f, maxScroll)
                        } else if (storeSheetOpen) {
                            storeRatingsSheetScroll = (storeRatingsSheetScroll + previousY - y).coerceIn(0f, maxScroll)
                        } else {
                            val dragStep = ScrollBoundsHelper.applyVerticalDrag(
                                currentScroll = scroll,
                                currentPullRefreshDragY = pullRefreshDragY,
                                maxScroll = maxScroll,
                                deltaY = y - previousY,
                                canPullRefresh = canPullRefresh(),
                            )
                            scroll = dragStep.nextScroll
                            pullRefreshDragY = dragStep.nextPullRefreshDragY
                            motion.pullRefreshSpring.snap(pullRefreshDragY)
                        }
                        previousY = y
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val nowMs = SystemClock.uptimeMillis()
                val wasHorizontal = swipeMode == 2
                val offset = swipeDragX
                swipeMode = 0
                swipeDragX = 0f
                if (sheetDragMode == 1) {
                    sheetDragMode = 0
                    motion.ratingsSheet.releaseDrag(true, nowMs, isReducedMotion())
                } else if (sheetDragMode == 2) {
                    sheetDragMode = 0
                    motion.adminNotifSheet.releaseDrag(true, nowMs, isReducedMotion())
                }
                if (pullRefreshDragY > 0f) {
                    motion.pullRefreshSpring.impulse(pullRefreshDragY, 0f, nowMs, isReducedMotion())
                    if (isReducedMotion()) pullRefreshDragY = 0f
                }
                downHitKey = null
                pressedTab = null
                pressedKey = null
                motion.onPressKeyChanged(null, nowMs, isReducedMotion())
                if (wasHorizontal) snapSlideBack(offset) else invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val nowMs = SystemClock.uptimeMillis()
                val fallbackHit = downHitKey
                downHitKey = null
                if (pressedTab != null || pressedKey != null) {
                    pressedTab = null
                    pressedKey = null
                    motion.onPressKeyChanged(null, nowMs, isReducedMotion())
                    invalidate()
                }
                if (sheetDragMode != 0) {
                    val mode = sheetDragMode
                    sheetDragMode = 0
                    if (mode == 1) {
                        val stayOpen = motion.ratingsSheet.progress > 0.72f
                        storeRatingsSheetOpen = stayOpen
                        motion.ratingsSheet.releaseDrag(stayOpen, nowMs, isReducedMotion())
                    } else {
                        val stayOpen = motion.adminNotifSheet.progress > 0.72f
                        adminNotifOpen = stayOpen
                        motion.adminNotifSheet.releaseDrag(stayOpen, nowMs, isReducedMotion())
                    }
                    invalidate()
                    return true
                }
                if (pullRefreshDragY >= 44f) {
                    motion.pullRefreshSpring.impulse(pullRefreshDragY, 0f, nowMs, isReducedMotion())
                    if (isReducedMotion()) pullRefreshDragY = 0f
                    swipeMode = 0
                    swipeDragX = 0f
                    invalidate()
                    triggerPullRefresh()
                    return true
                }
                if (pullRefreshDragY > 0f) {
                    motion.pullRefreshSpring.impulse(pullRefreshDragY, 0f, nowMs, isReducedMotion())
                    if (isReducedMotion()) pullRefreshDragY = 0f
                    invalidate()
                }
                val elapsed = SystemClock.uptimeMillis() - touchDownAt
                if (swipeMode == 3) {
                    swipeMode = 0
                    invalidate()
                    return true
                }
                if (swipeMode == 2) {
                    val drag = swipeDragX
                    swipeMode = 0
                    swipeDragX = 0f
                    val passed = abs(drag) >= 48f || (elapsed < 260L && abs(drag) >= 22f)
                    val switched = if (passed) stepHorizontalPage(if (drag < 0f) 1 else -1, drag) else false
                    if (!switched) snapSlideBack(drag)
                    return true
                }
                val upDx = x - touchStartX
                val upDy = y - touchStartY
                val sheetOpenUp = (screen == Screen.DETAIL && detailSheetMode != null) ||
                    (screen == Screen.STORE_PROFILE && storeRatingsSheetOpen)
                val touchInPinnedHeader = !sheetOpenUp && touchStartY <= 68f
                val activeBarHUp = activeOrderBarInset()
                val touchInStickyFooter =
                    (screen == Screen.DETAIL && touchStartY >= hVirtual - 64f) ||
                        ((screen == Screen.QRIS || screen == Screen.CHECKOUT) && touchStartY >= hVirtual - 84f) ||
                        (activeBarHUp > 0f && touchStartY >= hVirtual - com.jajanin.app.core.ui.GLASS_TOP_OFFSET - activeBarHUp)
                if (!sheetOpenUp && swipeMode == 0 && !moved && !adminNotifOpen && !touchInPinnedHeader && !touchInStickyFooter &&
                    canSwipeHorizontal() && elapsed < 280L && abs(upDx) >= 32f && abs(upDx) >= abs(upDy) * 1.15f
                ) {
                    stepHorizontalPage(if (upDx < 0f) 1 else -1)
                    return true
                }
                swipeMode = 0
                swipeDragX = 0f
                if (moved || abs(upDx) > 22f || abs(upDy) > 22f) return true
                val hit = bounds.hitTest(x, y) ?: fallbackHit ?: return true
                when {
                    // --- Fondasi: onboarding, pilihan role, autentikasi ---
                    hit == "welcome" -> go(Screen.LOGIN)
                    hit == "obSkip" || hit == "obStart" -> activity()?.finishOnboarding()
                    hit == "obNext" -> {
                        if (onboardPage >= onboardCount - 1) activity()?.finishOnboarding()
                        else setOnboardPage(onboardPage + 1)
                    }
                    hit == "obBack" -> {
                        if (onboardPage > 0) setOnboardPage(onboardPage - 1)
                    }
                    hit.startsWith("obDot:") -> {
                        hit.removePrefix("obDot:").toIntOrNull()?.let { setOnboardPage(it) }
                    }
                    // --- Pembeli (buyer): pencarian, katalog, toko, keranjang, checkout ---
                    hit == "search" -> activity()?.inlineSearch?.open(InlineSearchOverlay.TARGET_MENU)
                    hit == "clearSearch" -> {
                        if (inlineSearchActiveTarget == InlineSearchOverlay.TARGET_MENU) {
                            activity()?.inlineSearch?.clearText()
                        } else {
                            applyQuery("")
                        }
                    }
                    hit == "openStoreSearch" -> activity()?.let { StoreSearchViewModel.openStoreDiscovery(it) }
                    hit == "storeSearchInput" -> activity()?.inlineSearch?.open(InlineSearchOverlay.TARGET_STORE)
                    hit == "storeSearchClear" -> {
                        if (inlineSearchActiveTarget == InlineSearchOverlay.TARGET_STORE) {
                            activity()?.inlineSearch?.clearText()
                        } else {
                            activity()?.let { StoreSearchViewModel.onQueryChanged(it, "", immediate = true) }
                        }
                    }
                    hit == "storeSearchReset" -> {
                        storeSearchCategory = "All"
                        activity()?.let { StoreSearchViewModel.onQueryChanged(it, "", immediate = true) }
                    }
                    hit == "storeSearchRetry" -> activity()?.let { StoreSearchViewModel.triggerSearch(it, immediate = true) }
                    hit == "storeSearchMore" -> activity()?.let { StoreSearchViewModel.loadNextPage(it) }
                    hit.startsWith("storeSearchCat:") ->
                        activity()?.let { StoreSearchViewModel.onCategorySelected(it, hit.substringAfter(':')) }
                    hit.startsWith("openStore:") ->
                        activity()?.let { StoreProfileViewModel.openStoreProfile(it, hit.substringAfter(':')) }
                    hit == "storeProfRetry" -> activity()?.let { StoreProfileViewModel.loadStoreProfile(it) }
                    hit == "storeOpenRatings" -> animateStoreRatingsSheet(true)
                    hit == "storeCloseRatings" -> animateStoreRatingsSheet(false)
                    hit == "storeRatingsNoop" -> Unit
                    hit.startsWith("storeProfCat:") ->
                        activity()?.let { StoreProfileViewModel.selectCategoryFilter(it, hit.substringAfter(':')) }
                    hit == "buyerRefresh" -> activity()?.refreshProducts(manual = true)
                    hit == "homeProfile" -> selectBuyerTab("Profile")
                    hit.startsWith("fav:") -> activity()?.toggleFavorite(hit.substringAfter(':'))
                    hit == "cartCheckout" || hit == "cartCheckoutBar" -> {
                        if (cart.isEmpty()) {
                            context.showTopNotif("Keranjang masih kosong.")
                        } else {
                            activity()?.openCheckout()
                        }
                    }
                    hit == "location" -> activity()?.showLocationForm()
                    hit.startsWith("cat:") -> {
                        val nextCat = hit.removePrefix("cat:").let { if (it == "Semua") "All" else it }
                        if (nextCat != activeCategory) {
                            if (screen == Screen.HOME) motion.homeLayout.beginFilterChange(nowMs)
                            if (screen == Screen.EXPLORE) motion.exploreLayout.beginFilterChange(nowMs)
                        }
                        activeCategory = nextCat
                        scroll = 0f
                        invalidate()
                    }
                    hit.startsWith("item") -> {
                        val id = hit.removePrefix("item:")
                        val originRect = bounds.findRect(hit)
                        selectedProduct = products.firstOrNull { it.id == id }
                            ?: storeProfileProducts.firstOrNull { it.id == id }
                            ?: sellerProducts.firstOrNull { it.id == id }
                        quantity = 1
                        detailSheetMode = null
                        detailSheetLastMode = null
                        detailSheetScroll = 0f
                        detailPhotoIndex = 0
                        detailSelectedVariants.clear()
                        selectedProduct?.activeVariantSections?.forEachIndexed { idx, sec ->
                            sec.options.firstOrNull()?.let { firstOpt ->
                                detailSelectedVariants[idx] = firstOpt
                            }
                        }
                        if (selectedProduct != null) {
                            val hasShared = originRect != null
                            if (originRect != null) {
                                motion.sharedElement.startForward(
                                    kind = "product",
                                    itemId = id,
                                    left = originRect.left,
                                    top = originRect.top,
                                    right = originRect.right,
                                    bottom = originRect.bottom,
                                    radius = 12f,
                                    nowMs = nowMs,
                                    imageUrl = selectedProduct?.allImageUrls?.firstOrNull(),
                                )
                            } else {
                                motion.sharedElement.clear()
                            }
                            go(Screen.DETAIL, skipSlide = hasShared)
                        }
                    }
                    hit == "detailSheetNoop" -> Unit
                    hit.startsWith("detailPhoto:") -> {
                        val idx = hit.substringAfter(':').toIntOrNull()
                        val count = selectedProduct?.allImageUrls?.size ?: 0
                        if (idx != null && count > 0) {
                            detailPhotoIndex = idx.coerceIn(0, count - 1)
                            invalidate()
                        }
                    }
                    hit == "detailPhotoPrev" -> {
                        val count = selectedProduct?.allImageUrls?.size ?: 0
                        if (count > 1) {
                            detailPhotoIndex = (detailPhotoIndex - 1 + count) % count
                            invalidate()
                        }
                    }
                    hit == "detailPhotoNext" -> {
                        val count = selectedProduct?.allImageUrls?.size ?: 0
                        if (count > 1) {
                            detailPhotoIndex = (detailPhotoIndex + 1) % count
                            invalidate()
                        }
                    }
                    hit == "detailSheetClose" -> {
                        animateDetailSheet(null)
                    }
                    hit.startsWith("detailOpenSheet:") -> {
                        val prod = selectedProduct
                        val inv = prod?.let { catalogInventory[it.id] }
                        val storeOpen = prod?.stallId?.let { sid -> storeDirectoryById[sid]?.isOpen } ?: true
                        if (prod != null && !prod.isPurchasable(inv, storeOpen)) {
                            val badge = prod.buyerUnavailableBadge(inv, storeOpen) ?: "HABIS"
                            context.showTopNotif("$badge: ${prod.name} tidak dapat dipesan saat ini.")
                        } else {
                            val mode = hit.substringAfter(':')
                            animateDetailSheet(if (mode == "buy") "buy" else "cart")
                        }
                    }
                    hit.startsWith("detailSheetConfirm:") -> {
                        val mode = hit.substringAfter(':')
                        selectedProduct?.let { product ->
                            val sections = product.activeVariantSections
                            val variantLabel = if (sections.isEmpty()) {
                                ""
                            } else {
                                sections.mapIndexed { idx, sec ->
                                    val chosen = detailSelectedVariants[idx] ?: sec.options.firstOrNull().orEmpty()
                                    "${sec.name}: $chosen"
                                }.joinToString(" · ")
                            }
                            animateDetailSheet(null)
                            if (mode == "buy") {
                                activity()?.addToCart(product.id, quantity, variantLabel) {
                                    activity()?.openCheckout()
                                }
                            } else {
                                activity()?.addToCart(product.id, quantity, variantLabel)
                            }
                        }
                    }
                    hit.startsWith("detailVar:") -> {
                        val parts = hit.removePrefix("detailVar:").split(":")
                        val secIdx = parts.getOrNull(0)?.toIntOrNull()
                        val optIdx = parts.getOrNull(1)?.toIntOrNull()
                        val prod = selectedProduct
                        if (secIdx != null && optIdx != null && prod != null) {
                            val opt = prod.activeVariantSections.getOrNull(secIdx)?.options?.getOrNull(optIdx)
                            if (opt != null) {
                                detailSelectedVariants[secIdx] = opt
                                invalidate()
                            }
                        }
                    }
                    hit.startsWith("add:") -> {
                        activity()?.addToCart(hit.substringAfter(':'))
                    }
                    hit == "detailAdd" -> {
                        selectedProduct?.let { product ->
                            val sections = product.activeVariantSections
                            val variantLabel = if (sections.isEmpty()) {
                                ""
                            } else {
                                sections.mapIndexed { idx, sec ->
                                    val chosen = detailSelectedVariants[idx] ?: sec.options.firstOrNull().orEmpty()
                                    "${sec.name}: $chosen"
                                }.joinToString(" · ")
                            }
                            activity()?.addToCart(product.id, quantity, variantLabel)
                        }
                        goBack()
                    }
                    hit.startsWith("askSeller:") -> {
                        activity()?.openProductInquiryChat(hit.substringAfter(':'))
                    }
                    hit.startsWith("chatStore:") -> {
                        activity()?.openStoreChat(hit.substringAfter(':'))
                    }
                    hit.startsWith("chatOrder:") -> {
                        activity()?.openOrderChat(hit.substringAfter(':'))
                    }
                    hit.startsWith("chatConvo:") -> {
                        activity()?.openConversationById(hit.substringAfter(':'))
                    }
                    hit == "chatSearch" -> {
                        activity()?.inlineSearch?.open(InlineSearchOverlay.TARGET_CHAT)
                    }
                    hit == "chatSearchClear" -> {
                        if (inlineSearchActiveTarget == InlineSearchOverlay.TARGET_CHAT) {
                            activity()?.inlineSearch?.clearText()
                        } else {
                            chatQuery = ""
                            scroll = 0f
                            invalidate()
                        }
                    }
                    hit.startsWith("chatFilter:") -> {
                        chatListFilter = hit.substringAfter(':')
                        scroll = 0f
                        invalidate()
                    }
                    hit == "chatRefresh" || hit == "chatRetry" -> {
                        activity()?.refreshChatList(silent = false)
                    }
                    hit == "chatLoadMore" -> {
                        activity()?.loadMoreConversations()
                    }
                    hit.startsWith("cartPlus:") -> activity()?.setCartQty(hit.substringAfter(':'), (cart[hit.substringAfter(':')] ?: 0) + 1)
                    hit.startsWith("cartMinus:") -> activity()?.setCartQty(hit.substringAfter(':'), (cart[hit.substringAfter(':')] ?: 0) - 1)
                    hit.startsWith("cartRemove:") -> activity()?.setCartQty(hit.substringAfter(':'), 0)
                    hit.startsWith("payMethod:") -> activity()?.setCheckoutPayment(hit.substringAfter(':'))
                    hit.startsWith("orderMode:") -> activity()?.setCheckoutOrderMode(hit.substringAfter(':'))
                    hit == "pickPoDate" || hit == "pickPoDateCard" || hit == "pickPoDateMore" -> activity()?.showPreOrderDatePicker()
                    hit.startsWith("poQuickDate:") -> activity()?.setCheckoutPickupDate(hit.substringAfter(':'))
                    hit.startsWith("pickupSession:") -> {
                        checkoutPickupSession = hit.substringAfter(':')
                        invalidate()
                    }
                    hit == "deleteAccount" -> activity()?.showDeleteAccountFlow(fromSellerProfile = false)
                    hit == "deleteSellerAccount" -> activity()?.showDeleteAccountFlow(fromSellerProfile = true)
                    hit == "switchToSeller" -> activity()?.switchToSellerMode()
                    hit == "switchToBuyer" -> activity()?.switchToBuyerMode()
                    hit == "activateSeller" -> activity()?.showSellerOtpActivationDialog()
                    hit == "openSellerMenu" -> {
                        sellerMenuFilter = "Semua"
                        go(Screen.SELLER_MENU)
                        activity()?.refreshSellerProducts()
                    }
                    hit.startsWith("sellerMenuFilter:") -> {
                        sellerMenuFilter = hit.substringAfter(':')
                        scroll = 0f
                        invalidate()
                    }
                    hit.startsWith("pfSchedule:") -> {
                        productOrderSchedule = hit.substringAfter(':')
                        invalidate()
                    }
                    hit == "pfPickPoDate" -> activity()?.showSellerProductPoDatePicker()
                    hit == "pfClearPoDates" -> {
                        productPoDates.clear()
                        invalidate()
                    }
                    hit.startsWith("pfTogglePoDate:") -> {
                        val iso = hit.substringAfter(':')
                        if (iso in productPoDates) {
                            productPoDates.remove(iso)
                        } else if (productPoDates.size < 14) {
                            productPoDates.add(iso)
                        }
                        invalidate()
                    }
                    hit.startsWith("pfRemovePoDate:") -> {
                        productPoDates.remove(hit.substringAfter(':'))
                        invalidate()
                    }
                    hit.startsWith("pfCutoff:") -> {
                        productPoCutoffHour = hit.substringAfter(':').toIntOrNull()?.coerceIn(12, 23) ?: 20
                        invalidate()
                    }
                    hit == "pfPoQuota" -> activity()?.showProductTextField("po_quota")
                    hit == "pfPoRequireQris" -> {
                        productPoRequireQris = !productPoRequireQris
                        invalidate()
                    }
                    hit.startsWith("pfSession:") -> {
                        val s = hit.substringAfter(':')
                        if (s in productPickupSessions) {
                            if (productPickupSessions.size > 1) productPickupSessions.remove(s)
                        } else {
                            productPickupSessions.add(s)
                        }
                        invalidate()
                    }
                    hit.startsWith("adminSchedule:") -> {
                        val nextSched = hit.substringAfter(':')
                        if (nextSched != adminScheduleFilter) {
                            motion.sellerLayout.beginFilterChange(nowMs)
                        }
                        adminScheduleFilter = nextSched
                        scroll = 0f
                        invalidate()
                    }
                    hit == "placeOrder" -> if (!placingOrder) activity()?.placeCartOrder()
                    hit == "midtransSaveQr" -> activity()?.saveQrisBitmapToGallery()
                    hit == "midtransCopyQr" -> activity()?.copyMidtransQrCode()
                    hit == "midtransCheckStatus" -> activity()?.checkGatewayPaymentStatus()
                    hit == "midtransOpenSnap" -> activity()?.openMidtransSnapCheckout()
                    hit == "midtransOpenSimulator" -> activity()?.openMidtransSandboxSimulator()
                    hit == "midtransRetryCreate" -> activity()?.retryCreateGatewayPayment()
                    hit.startsWith("viewProof:") -> {
                        val targetOrderId = hit.substringAfter(':')
                        val url = adminDetailOrder?.takeIf { it.id == targetOrderId }?.paymentProofUrl
                            ?: myOrders.firstOrNull { it.id == targetOrderId }?.paymentProofUrl
                            ?: adminOrders.firstOrNull { it.id == targetOrderId }?.paymentProofUrl
                        if (!url.isNullOrBlank()) {
                            activity()?.showPaymentProofPreview(url, "Bukti Transfer")
                        }
                    }
                    hit.startsWith("myOrderPaid:") -> activity()?.openPaymentProofForOrder(hit.substringAfter(':'))
                    hit.startsWith("buyerCancel:") -> activity()?.cancelBuyerOrder(hit.substringAfter(':'))
                    hit.startsWith("rateOrder:") -> activity()?.showOrderRatingDialogById(hit.substringAfter(':'))
                    hit.startsWith("reportOrder:") -> activity()?.showReportSellerFromOrder(hit.substringAfter(':'))
                    hit.startsWith("reportStore:") -> activity()?.showReportSellerFromStore(hit.substringAfter(':'))
                    hit.startsWith("buyerOrder:") -> {
                        val orderId = hit.substringAfter(':')
                        val originRect = bounds.findRect(hit)
                        selectedBuyerOrderId = orderId
                        if (originRect != null) {
                            motion.sharedElement.startForward(
                                kind = "order",
                                itemId = orderId,
                                left = originRect.left,
                                top = originRect.top,
                                right = originRect.right,
                                bottom = originRect.bottom,
                                radius = 14f,
                                nowMs = nowMs,
                            )
                        } else {
                            motion.sharedElement.clear()
                        }
                        go(Screen.READY, skipSlide = originRect != null)
                    }
                    // --- Profil, EXP, dan pengaturan warung ---
                    hit == "profileAvatar" -> activity()?.showBuyerAvatarOptions()
                    hit == "profilePhone" -> activity()?.showPhoneEditor()
                    hit == "profileStallRoom" -> activity()?.showStallRoomEdit()
                    hit.startsWith("copyPhone:") -> activity()?.copyPhoneToClipboard(hit.substringAfter(':'))
                    hit.startsWith("dialPhone:") -> activity()?.openDialer(hit.substringAfter(':'))
                    hit == "expHistory" -> activity()?.openExpHistory()
                    hit == "expMore" -> activity()?.loadMoreExp()
                    hit == "expRetry" -> activity()?.loadExpPage()
                    hit == "profileMidtrans" -> activity()?.showSellerMidtransInfo()
                    hit == "profileStallName" -> activity()?.showStallNameEdit()
                    hit == "profileStorePublic" -> {
                        val sid = myStallId?.takeIf { it.isNotBlank() }
                        if (sid != null) {
                            activity()?.let { StoreProfileViewModel.openStoreProfile(it, sid) }
                        } else {
                            context.showTopNotif("Lengkapi nama warung terlebih dahulu.")
                        }
                    }
                    hit == "profileStoreOpenToggle" -> activity()?.toggleMyStoreOpenStatus()
                    hit == "profileStoreBio" -> activity()?.showSellerStoreBioEdit()
                    hit == "profileStoreCategory" -> activity()?.showSellerStoreCategoryPicker()
                    hit == "profileStoreLogo" -> activity()?.showSellerStoreImageOptions(isBanner = false)
                    hit == "profileStoreBanner" -> activity()?.showSellerStoreImageOptions(isBanner = true)
                    hit.startsWith("tab:") -> selectBuyerTab(hit.removePrefix("tab:"))
                    // --- Sesi bersama ---
                    hit == "logout" -> activity()?.logout()
                    hit == "devBell" -> activity()?.openNotif()
                    // --- Penjual (seller): dashboard, pesanan, produk ---
                    hit == "adminRefresh" -> activity()?.refreshAdminOrders()
                    hit.startsWith("stab:") -> selectSellerTab(hit.removePrefix("stab:"))
                    hit.startsWith("productEdit:") -> activity()?.showProductEditForm(hit.substringAfter(':'))
                    hit.startsWith("productDelete:") -> activity()?.confirmDeleteProduct(hit.substringAfter(':'))
                    hit == "adminBell" -> activity()?.openNotif()
                    hit == "adminNotifClose" || hit == "adminNotifCloseBtn" -> animateAdminNotifSheet(false)
                    hit == "adminProfile" -> {
                        if (SupabaseRepository.hasSession()) {
                            isSellerProfile = true
                            go(Screen.PROFILE)
                            activity()?.refreshSellerSettings()
                    activity()?.refreshSellerProducts()
                        } else {
                            context.showTopNotif("Masuk dulu untuk membuka profil.")
                            activity()?.showAuthForm(false)
                        }
                    }
                    hit.startsWith("adminFilter:") -> {
                        val nextFilter = hit.substringAfter(':')
                        if (nextFilter != adminFilter) {
                            motion.sellerLayout.beginFilterChange(nowMs)
                        }
                        adminFilter = nextFilter
                        scroll = 0f
                        invalidate()
                    }
                    hit.startsWith("sellerPipeline:") -> {
                        adminFilter = hit.substringAfter(':')
                        sellerTab = "Pesanan"
                        scroll = 0f
                        beginSlide(1f)
                        invalidate()
                    }
                    hit.startsWith("adminOrder:") || hit.startsWith("adminNotifOrder:") -> {
                        val orderId = hit.substringAfter(':')
                        val originRect = bounds.findRect(hit)
                        adminDetailOrder = adminOrders.firstOrNull { it.id == orderId }
                        adminDetailId = orderId
                        adminDetailError = null
                        adminDetailLoading = adminDetailOrder == null
                        animateAdminNotifSheet(false)
                        if (originRect != null) {
                            motion.sharedElement.startForward(
                                kind = "order",
                                itemId = orderId,
                                left = originRect.left,
                                top = originRect.top,
                                right = originRect.right,
                                bottom = originRect.bottom,
                                radius = 12f,
                                nowMs = nowMs,
                            )
                        } else {
                            motion.sharedElement.clear()
                        }
                        go(Screen.ADMIN_DETAIL, skipSlide = originRect != null)
                        activity()?.loadAdminOrderDetail(orderId)
                    }
                    hit == "adminBack" -> goBack()
                    hit == "adminRetry" -> adminDetailId?.let { activity()?.loadAdminOrderDetail(it) }
                    hit.startsWith("adminSet:") -> {
                        val status = hit.substringAfter(':')
                        val detail = adminDetailOrder
                        if (detail != null) {
                            val lockMsg = sellerPoAdvanceBlockReason(detail, status)
                            if (lockMsg != null) {
                                context.showTopNotif(lockMsg, long = true)
                            } else {
                                activity()?.setAdminOrderStatus(detail.id, status)
                            }
                        }
                    }
                    hit.startsWith("adminStatus:") -> {
                        val orderId = hit.substringAfter(':')
                        val current = adminOrders.firstOrNull { it.id == orderId }
                        val next = current?.let { statusNextAction(it.status)?.second }
                        if (current != null && next != null) {
                            val lockMsg = sellerPoAdvanceBlockReason(current, next)
                            if (lockMsg != null) {
                                context.showTopNotif(lockMsg, long = true)
                                if (lockMsg.contains("QRIS", ignoreCase = true)) {
                                    activity()?.openOrderDetail(orderId)
                                }
                            } else {
                                activity()?.setAdminOrderStatus(orderId, next)
                            }
                        }
                    }
                    hit.startsWith("adminCancel:") -> activity()?.cancelAdminOrder(hit.substringAfter(':'))
                    hit.startsWith("payPaid:") -> activity()?.markOrderPaid(hit.substringAfter(':'))
                    hit.startsWith("payReject:") -> activity()?.rejectOrderPayment(hit.substringAfter(':'))
                    hit == "productAdd" || hit == "productAddHeader" -> activity()?.showProductForm()
                    hit.startsWith("productToggle:") -> activity()?.toggleProductAvailability(hit.substringAfter(':'))
                    hit == "productSave" -> activity()?.saveProduct()
                    hit == "pfName" -> activity()?.showProductTextField("nama")
                    hit == "pfPrice" -> activity()?.showProductTextField("harga")
                    hit == "pfStock" -> activity()?.showProductTextField("stok")
                    hit == "pfDesc" -> activity()?.showProductTextField("deskripsi")
                    hit == "pfIngredients" -> activity()?.showProductTextField("bahan")
                    hit == "pfAddVarSec" || hit == "pfAddVarSecBottom" -> activity()?.showAddVariantSectionDialog()
                    hit.startsWith("pfEditVarSecName:") -> {
                        hit.substringAfter(':').toIntOrNull()?.let { activity()?.showRenameVariantSectionDialog(it) }
                    }
                    hit.startsWith("pfRemoveVarSec:") -> {
                        hit.substringAfter(':').toIntOrNull()?.let { activity()?.removeVariantSection(it) }
                    }
                    hit.startsWith("pfAddVarOpt:") -> {
                        hit.substringAfter(':').toIntOrNull()?.let { activity()?.showAddVariantOptionDialog(it) }
                    }
                    hit.startsWith("pfRemoveVarOpt:") -> {
                        val parts = hit.substringAfter(':').split(':')
                        val secIdx = parts.getOrNull(0)?.toIntOrNull()
                        val optIdx = parts.getOrNull(1)?.toIntOrNull()
                        if (secIdx != null && optIdx != null) {
                            activity()?.removeVariantOption(secIdx, optIdx)
                        }
                    }
                    hit == "pfCategory" -> activity()?.showProductCategoryPicker()
                    hit == "pfRoom" -> activity()?.showProductTextField("ruangan")
                    hit.startsWith("pfRoomChip:") -> {
                        productRoom = hit.substringAfter(':')
                        productError = ""
                        invalidate()
                    }
                    hit.startsWith("pfCat:") -> {
                        productCategory = hit.substringAfter(':')
                        invalidate()
                    }
                    hit == "pfImage" -> activity()?.pickProductImage()
                    hit == "pfAvailable" -> activity()?.toggleProductFormAvailable()
                    hit == "pfSave" -> activity()?.saveProductForm()
                    hit == "pfDelete" -> {
                        productEditId?.let { activity()?.confirmDeleteProduct(it) }
                    }
                    hit == "productImage" -> activity()?.pickProductImage()
                    hit.startsWith("productCategory:") -> { productCategory = hit.substringAfter(':'); invalidate() }
                    hit == "back" || hit == "headerBack" -> goBack()
                    hit == "inbox" -> activity()?.openNotif()
                    hit == "help" -> go(Screen.HELP)
                    hit == "about" -> go(Screen.ABOUT)
                    hit == "infoPage" -> go(Screen.INFO)
                    hit == "checkOta" -> activity()?.checkForOtaUpdate(silent = false)
                    hit == "devPublishOta" -> activity()?.showDevOtaPublishForm()
                    hit.startsWith("notifWarn:") -> activity()?.showNotifWarning(hit.substringAfter(':'))
                    hit.startsWith("notifAnn:") -> activity()?.showNotifAnn(hit.substringAfter(':'))
                    hit == "notifMarkAllRead" -> activity()?.markAllNotifsRead()
                    hit.startsWith("notifFilter:") -> {
                        val nextFilter = hit.removePrefix("notifFilter:")
                        if (nextFilter != notifFilter) {
                            motion.buyerNotifLayout.beginFilterChange(nowMs)
                            notifFilter = nextFilter
                            scroll = 0f
                            invalidate()
                        }
                    }
                    hit.startsWith("notifOrder:") -> {
                        val orderId = hit.substringAfter(':')
                        adminDetailOrder = adminOrders.firstOrNull { it.id == orderId }
                        adminDetailId = orderId
                        adminDetailError = null
                        adminDetailLoading = adminDetailOrder == null
                        go(Screen.ADMIN_DETAIL)
                        activity()?.loadAdminOrderDetail(orderId)
                    }
                    // --- Pengaturan bersama ---
                    hit == "theme" -> activity()?.showThemePicker()
                    hit == "reduceMotion" -> activity()?.toggleReduceMotion()
                    hit == "lowPerfMode" -> activity()?.toggleLowPerfMode()

                    // --- Developer / super admin ---
                    hit == "devSearch" -> activity()?.inlineSearch?.open(InlineSearchOverlay.TARGET_DEV)
                    hit == "devSearchClear" -> {
                        if (inlineSearchActiveTarget == InlineSearchOverlay.TARGET_DEV) {
                            activity()?.inlineSearch?.clearText()
                        } else {
                            devQuery = ""
                            scroll = 0f
                            invalidate()
                        }
                    }
                    hit == "devReset" -> activity()?.confirmDailyReset()
                    hit == "devResetQuotas" -> activity()?.confirmResetAllQuotas()
                    hit.startsWith("devResetUserQuota:") -> activity()?.confirmResetUserQuota(hit.substringAfter(':'))
                    hit == "devLogout" -> activity()?.logout()
                    hit == "devRefresh" -> activity()?.refreshDeveloper()
                    hit == "devBell" -> activity()?.openNotif()
                    hit == "devTheme" -> activity()?.showThemePicker()
                    hit == "devUserClose" -> { devSelectedUserId = null; invalidate() }
                    hit == "devWarnNew" -> activity()?.showWarnPicker()
                    hit == "devAnnNew" -> activity()?.showAnnouncementForm()
                    hit.startsWith("devTab:") -> selectDevTab(hit.substringAfter(':'))
                    hit.startsWith("devFilter:") -> {
                        devUserFilter = hit.substringAfter(':')
                        devSelectedUserId = null
                        scroll = 0f
                        invalidate()
                    }
                    hit.startsWith("devUser:") -> {
                        val id = hit.substringAfter(':')
                        devSelectedUserId = if (devSelectedUserId == id) null else id
                        invalidate()
                    }
                    hit.startsWith("devWarn:") -> activity()?.showWarningForm(hit.substringAfter(':'))
                    hit.startsWith("devActive:") -> activity()?.setDevUserStatus(hit.substringAfter(':'), "active")
                    hit.startsWith("devSuspend:") -> activity()?.setDevUserStatus(hit.substringAfter(':'), "suspended")
                    hit.startsWith("devResetPwd:") -> activity()?.showDevResetPasswordDialog(hit.substringAfter(':'))
                    hit == "devResetPwdByNis" -> activity()?.showDevResetPasswordDialog(null)
                    hit == "devMaintenance" -> activity()?.showDevMaintenanceDialog()
                    hit.startsWith("devStall:") -> {
                        val parts = hit.substringAfter(':').split(':')
                        if (parts.size == 2) activity()?.toggleDevStall(parts[0], parts[1].toBoolean())
                    }
                    hit.startsWith("devVerifyStall:") -> {
                        val parts = hit.substringAfter(':').split(':')
                        if (parts.size == 2) activity()?.showDevStallVerificationDialog(parts[0], parts[1].toBoolean())
                    }
                    hit.startsWith("devOrder:") -> {
                        val id = hit.substringAfter(':')
                        val opening = devExpandedOrderId != id
                        devExpandedOrderId = if (opening) id else null
                        devOrderExpandAt = if (opening && motionEnabled()) android.os.SystemClock.uptimeMillis() else 0L
                        invalidate()
                    }
                    hit.startsWith("devReportFilter:") -> {
                        devReportFilter = hit.substringAfter(':')
                        devSelectedReportId = null
                        scroll = 0f
                        invalidate()
                    }
                    hit.startsWith("devReportRow:") -> {
                        val id = hit.substringAfter(':')
                        devSelectedReportId = if (devSelectedReportId == id) null else id
                        invalidate()
                    }
                    hit.startsWith("devReportImg:") -> {
                        val parts = hit.removePrefix("devReportImg:").split(":", limit = 2)
                        val title = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Bukti Laporan"
                        val url = parts.getOrNull(1).orEmpty()
                        if (url.startsWith("https://")) {
                            activity()?.showPaymentProofPreview(url, title)
                        }
                    }
                    hit.startsWith("devReportStatus:") -> {
                        val parts = hit.removePrefix("devReportStatus:").split(":")
                        val reportId = parts.getOrNull(0).orEmpty()
                        val nextStatus = parts.getOrNull(1).orEmpty()
                        if (reportId.isNotBlank() && nextStatus.isNotBlank()) {
                            activity()?.updateDevSellerReportStatus(reportId, nextStatus)
                        }
                    }
                    hit == "plus" -> {
                        val live = selectedProduct?.let { sel ->
                            products.firstOrNull { it.id == sel.id }
                                ?: storeProfileProducts.firstOrNull { it.id == sel.id }
                                ?: sel
                        }
                        val inv = live?.let { catalogInventory[it.id] }
                        val mode = when {
                            live?.orderSchedule == "next_day" -> "pre_order"
                            live?.orderSchedule == "same_day" -> "same_day"
                            live?.isTodaySoldOut(inv) == true -> "pre_order"
                            else -> "any"
                        }
                        val stockCap = live?.effectiveMaxOrderQty(inv, mode) ?: 99
                        val inCart = live?.let { com.jajanin.app.data.model.totalQtyForProductInCart(cart, it.id) } ?: 0
                        val remaining = (stockCap - inCart).coerceAtLeast(0)
                        if (remaining <= 0) {
                            val msg = if (live != null && live.isPoQuotaExhausted(inv) && live.orderSchedule == "next_day") {
                                "KUOTA PO HABIS untuk produk ini."
                            } else {
                                "Stok produk ini habis atau sudah penuh di keranjang."
                            }
                            context.showTopNotif(msg)
                        } else if (quantity < remaining) {
                            quantity++
                            invalidate()
                        } else {
                            context.showTopNotif("Maksimal $remaining porsi lagi yang tersedia.")
                        }
                    }
                    hit == "minus" -> { quantity = (quantity - 1).coerceAtLeast(1); invalidate() }
                    hit == "checkout" -> activity()?.openCheckout()
                    hit == "pay" -> if (!placingOrder) activity()?.placeCartOrder()
                    hit == com.jajanin.app.core.ui.components.ActiveOrderBarLogic.HIT_KEY -> {
                        val sel = com.jajanin.app.core.ui.components.ActiveOrderBarLogic.selectActiveOrders(myOrders)
                        if (sel.activeCount > 1) {
                            tab = "Orders"
                            go(Screen.ORDERS)
                            activity()?.refreshMyOrders()
                        } else if (sel.primary != null) {
                            val originRect = bounds.findRect(hit)
                            selectedBuyerOrderId = sel.primary.id
                            if (originRect != null) {
                                motion.sharedElement.startForward(
                                    kind = "order",
                                    itemId = sel.primary.id,
                                    left = originRect.left,
                                    top = originRect.top,
                                    right = originRect.right,
                                    bottom = originRect.bottom,
                                    radius = com.jajanin.app.core.ui.components.ActiveOrderBarLogic.BAR_RADIUS,
                                    nowMs = nowMs,
                                )
                            } else {
                                motion.sharedElement.clear()
                            }
                            go(Screen.READY, skipSlide = originRect != null)
                        }
                    }
                    hit == "orders" -> { go(Screen.ORDERS); activity()?.refreshMyOrders() }
                    hit == "myOrdersRetry" -> activity()?.refreshMyOrders()
                }
                return true
            }
        }
        return true
    }

    internal fun activity() = context as? MainActivity

    internal fun resolveOrderItemProduct(menuItemId: String?, itemName: String): ProductRow? {
        if (!menuItemId.isNullOrBlank()) {
            sellerProducts.firstOrNull { it.id == menuItemId }?.let { return it }
            products.firstOrNull { it.id == menuItemId }?.let { return it }
            storeProfileProducts.firstOrNull { it.id == menuItemId }?.let { return it }
        }
        val clean = itemName.trim()
        if (clean.isNotEmpty()) {
            sellerProducts.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
            products.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
        }
        return null
    }
}
