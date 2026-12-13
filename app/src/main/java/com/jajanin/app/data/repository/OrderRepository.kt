package com.jajanin.app.data.repository

import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_PROCESSING_LEGACY
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.data.model.ProductRow
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Satu baris order dengan item yang di-embed PostgREST lewat relasi `order_items`. */
@Serializable
internal data class OrderRow(
    val id: String,
    @SerialName("user_id") val userId: String,
    @SerialName("stall_id") val stallId: String? = null,
    val status: String,
    @SerialName("total_idr") val totalIdr: Int,
    @SerialName("pickup_code") val pickupCode: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("payment_method") val paymentMethod: String? = null,
    @SerialName("payment_status") val paymentStatus: String = "unpaid",
    @SerialName("payment_reference") val paymentReference: String? = null,
    @SerialName("payment_proof_url") val paymentProofUrl: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("payment_expires_at") val paymentExpiresAt: String? = null,
    @SerialName("needs_refund") val needsRefund: Boolean = false,
    @SerialName("stock_deducted") val stockDeducted: Boolean = true,
    @SerialName("order_mode") val orderMode: String = "same_day",
    @SerialName("pickup_date") val pickupDate: String = "",
    @SerialName("pickup_session") val pickupSession: String = "Istirahat 1",
    @SerialName("order_items") val items: List<OrderItemRow> = emptyList(),
)

@Serializable
internal data class OrderItemRow(
    val id: String,
    @SerialName("order_id") val orderId: String = "",
    @SerialName("menu_item_id") val menuItemId: String? = null,
    @SerialName("item_name") val itemName: String,
    @SerialName("variant_label") val variantLabel: String = "",
    @SerialName("unit_price_idr") val unitPriceIdr: Int,
    val quantity: Int,
) {
    /** Label varian/rasa yang dipilih (fallback parsing dari item_name untuk order lama). */
    val resolvedVariantLabel: String
        get() {
            if (variantLabel.isNotBlank()) return variantLabel.trim()
            val trimmed = itemName.trim()
            val open = trimmed.lastIndexOf(" (")
            if (open > 0 && trimmed.endsWith(")")) {
                val inside = trimmed.substring(open + 2, trimmed.length - 1).trim()
                if (inside.contains(':')) return inside
            }
            return ""
        }

    /** Nama produk bersih tanpa akhiran " (Rasa: ...)" agar nama & varian bisa dirender rapi terpisah. */
    val displayBaseName: String
        get() {
            val trimmed = itemName.trim()
            val variant = resolvedVariantLabel
            if (variant.isBlank()) return trimmed
            val suffix = " ($variant)"
            return if (trimmed.endsWith(suffix)) trimmed.removeSuffix(suffix).trim() else trimmed
        }
}

private val BUYER_NIS_TAG_REGEX = Regex("\\s*\\[NIS:([^\\]]+)\\]\\s*")

/** Pisahkan nama tampilan pembeli dari tag internal `[NIS:xxxxx]` agar tidak terpotong jelek `[NI...`. */
internal fun splitBuyerNameAndNis(raw: String): Pair<String, String?> {
    val match = BUYER_NIS_TAG_REGEX.find(raw)
    val nis = match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    val clean = raw.replace(BUYER_NIS_TAG_REGEX, " ").replace(Regex("\\s+"), " ").trim()
    return (clean.ifBlank { raw.trim() }) to nis
}

@Serializable
internal data class ProfileRow(
    val id: String,
    @SerialName("display_name") val displayName: String? = null,
    val email: String? = null,
)

@Serializable
internal data class TopSellingRow(
    @SerialName("menu_item_id") val menuItemId: String? = null,
    @SerialName("norm_name") val normName: String = "",
    @SerialName("total_qty") val totalQty: Int = 0,
    @SerialName("order_count") val orderCount: Int = 0,
)

internal data class SalesStat(
    val totalQty: Int = 0,
    val orderCount: Int = 0,
)

@Serializable
internal data class RealtimeOrderPatch(
    val id: String,
    @SerialName("user_id") val userId: String? = null,
    @SerialName("stall_id") val stallId: String? = null,
    val status: String? = null,
    @SerialName("payment_status") val paymentStatus: String? = null,
    @SerialName("payment_reference") val paymentReference: String? = null,
    @SerialName("payment_proof_url") val paymentProofUrl: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("payment_expires_at") val paymentExpiresAt: String? = null,
    @SerialName("needs_refund") val needsRefund: Boolean? = null,
    @SerialName("stock_deducted") val stockDeducted: Boolean? = null,
)

/** Model siap-tampil untuk layar admin & pembeli: nama pembeli, jam, ruangan ambil, dan kontak penjual sudah diresolusi saat fetch. */
internal data class AdminOrder(
    val id: String,
    val userId: String,
    val status: String,
    val totalIdr: Int,
    val pickupCode: String,
    val createdAt: String,
    val items: List<OrderItemRow>,
    val buyerName: String,
    val timeLabel: String,
    val paymentMethod: String? = null,
    val paymentStatus: String = "unpaid",
    val buyerPhone: String = "",
    val pickupRoom: String = "",
    val sellerPhone: String = "",
    val sellerStoreName: String = "",
    val sellerOwnerName: String = "",
    val cancelReason: String = "",
    val orderMode: String = "same_day",
    val pickupDate: String = "",
    val pickupSession: String = "Istirahat 1",
    val stallId: String = "",
    val paymentProofUrl: String = "",
    val expiresAt: String? = null,
    val paymentExpiresAt: String? = null,
    val needsRefund: Boolean = false,
    val stockDeducted: Boolean = true,
) {
    val itemCount: Int
        get() = items.sumOf { it.quantity }

    val itemsSummary: String
        get() = items.joinToString("  ·  ") { "${it.quantity}× ${it.itemName}" }

    val isPreOrder: Boolean
        get() = orderMode.equals("pre_order", ignoreCase = true)

    /** Deadline pembayaran efektif (prioritas expires_at, fallback payment_expires_at). */
    val effectiveDeadlineIso: String?
        get() = expiresAt?.takeIf { it.isNotBlank() } ?: paymentExpiresAt?.takeIf { it.isNotBlank() }

    /** Label ringkas jadwal ambil dengan tanggal aktual, mis. "Ambil Kam, 3 Des · Istirahat 1" atau "PO Jum, 4 Des · Istirahat 2". */
    val pickupScheduleLabel: String
        get() {
            val dateTag = when {
                pickupDate.isNotBlank() -> formatCalendarShortChip(pickupDate)
                isPreOrder -> "PO Terjadwal"
                else -> formatCalendarShortChip(OrderRepository.todayWibDateString())
            }
            val prefix = if (isPreOrder) "PO $dateTag" else "Ambil $dateTag"
            val sess = pickupSession.trim()
            return if (sess.isNotBlank()) "$prefix · $sess" else prefix
        }
}

/** Penanda bahwa aliran Realtime untuk order admin sedang aktif; tutup saat logout. */
internal class OrderObserver internal constructor(
    private val channel: RealtimeChannel,
    private val job: Job,
    private val scope: CoroutineScope,
    private val topicKey: String? = null,
) {
    fun close() {
        job.cancel()
        val cleanupJob = scope.launch { runCatching { SupabaseRepository.client.realtime.removeChannel(channel) } }
        if (!topicKey.isNullOrBlank()) {
            OrderRepository.registerChannelCleanup(topicKey, cleanupJob)
        }
    }
}

@Serializable
private data class StatusPatch(val status: String)

@Serializable
private data class CancelPatch(
    val status: String,
    @SerialName("payment_reference") val paymentReference: String,
)

@Serializable
private data class PaymentPatch(@SerialName("payment_status") val paymentStatus: String)

@Serializable
private data class PaymentProofPatch(
    @SerialName("payment_status") val paymentStatus: String,
    @SerialName("payment_proof_url") val paymentProofUrl: String,
)

@Serializable
internal data class PlacedOrder(
    val id: String,
    @SerialName("pickup_code") val pickupCode: String,
    @SerialName("total_idr") val totalIdr: Int,
    @SerialName("payment_method") val paymentMethod: String = "",
    @SerialName("payment_status") val paymentStatus: String = "unpaid",
    val status: String = "pending",
    @SerialName("order_mode") val orderMode: String = "same_day",
    @SerialName("pickup_date") val pickupDate: String = "",
    @SerialName("pickup_session") val pickupSession: String = "Istirahat 1",
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("payment_expires_at") val paymentExpiresAt: String? = null,
    @SerialName("stock_deducted") val stockDeducted: Boolean = true,
)

@Serializable
internal data class StallInfo(
    val id: String,
    val name: String,
    val location: String = "",
    val description: String = "",
    @SerialName("owner_id") val ownerId: String? = null,
    @SerialName("qris_image_url") val qrisImageUrl: String? = null,
    @SerialName("is_open") val isOpen: Boolean = true,
    @SerialName("logo_url") val logoUrl: String? = null,
    @SerialName("banner_url") val bannerUrl: String? = null,
    @SerialName("store_category") val storeCategory: String = "Makanan & Minuman",
    @SerialName("public_bio") val publicBio: String = "",
    @SerialName("is_verified") val isVerified: Boolean = false,
    @SerialName("completed_orders_count") val completedOrdersCount: Int = 0,
) {
    val sellerPhone: String
        get() = Regex("(?:HP:|\\[Telp:)\\s*([+0-9]+)").find(description)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    val ownerRealName: String
        get() = Regex("Pemilik:\\s*([^|]+)").find(description)?.groupValues?.getOrNull(1)?.trim().orEmpty()
}

@Serializable
private data class MenuRoomLookupRow(
    val id: String,
    @SerialName("stall_id") val stallId: String,
    val ingredients: String = "",
)

/** Hasil probe stall_availability: antrean aktif warung (maksimal 10). */
@Serializable
internal data class StallAvailabilityRow(
    @SerialName("stall_id") val stallId: String = "",
    @SerialName("active_orders") val activeOrders: Int = 0,
    val capacity: Int = 10,
    @SerialName("is_full") val isFull: Boolean = false,
)

/** Hasil probe ordering_status: flag blackout (waktu server) + hitungan order hari ini. */
@Serializable
internal data class OrderingStatusRow(
    val blocked: Boolean = false,
    @SerialName("block_message") val blockMessage: String? = null,
    @SerialName("orders_today") val ordersToday: Int = 0,
    val remaining: Int = 2,
    @SerialName("server_time") val serverTime: String = "",
)

@Serializable
private data class IdRow(val id: String)

internal data class ProductDraft(
    val name: String,
    val description: String,
    val category: String,
    val priceIdr: Int,
    val imageUrl: String?,
    val imageUrls: List<String> = emptyList(),
    val stock: Int?,
    val ingredients: String = "",
    val available: Boolean = true,
    val orderSchedule: String = "both",
    val pickupSessions: String = "Istirahat 1,Istirahat 2,Pulang",
    val poDates: String = "",
    val poCutoffHour: Int = 20,
    val poDailyQuota: Int? = null,
    val poRequireQris: Boolean = false,
    val poAllowWeekend: Boolean = false,
    val variantSections: List<com.jajanin.app.data.model.ProductVariantSection> = emptyList(),
)

internal data class OrderLineDraft(
    val menuItemId: String,
    val quantity: Int,
    val variantLabel: String = "",
)

@Serializable
internal data class PoDateSlot(
    val used: Int = 0,
    @SerialName("paid_qty") val paidQty: Int = 0,
    @SerialName("reserved_qty") val reservedQty: Int = 0,
    val quota: Int? = null,
    val remaining: Int? = null,
    val closed: Boolean = false,
    @SerialName("close_reason") val closeReason: String? = null,
)

@Serializable
internal data class PoAvailabilityResponse(
    val stock: Int? = null,
    @SerialName("daily_stock_capacity") val dailyStockCapacity: Int? = null,
    @SerialName("cutoff_hour") val cutoffHour: Int = 20,
    @SerialName("daily_quota") val dailyQuota: Int? = null,
    @SerialName("require_qris") val requireQris: Boolean = false,
    @SerialName("allow_weekend") val allowWeekend: Boolean = false,
    @SerialName("po_start_date") val poStartDate: String? = null,
    @SerialName("po_end_date") val poEndDate: String? = null,
    @SerialName("pickup_sessions") val pickupSessions: String? = null,
    val dates: Map<String, PoDateSlot> = emptyMap(),
)

@Serializable
internal data class GatewayPaymentSession(
    @SerialName("order_id") val orderId: String = "",
    @SerialName("gateway_order_id") val gatewayOrderId: String = "",
    @SerialName("gateway_transaction_id") val gatewayTransactionId: String? = null,
    @SerialName("payment_channel") val paymentChannel: String = "qris",
    val environment: String = "sandbox",
    val status: String = "pending",
    @SerialName("gross_amount") val grossAmount: Int = 0,
    @SerialName("qr_url") val qrUrl: String? = null,
    @SerialName("qr_string") val qrString: String? = null,
    @SerialName("redirect_url") val redirectUrl: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val error: String? = null,
)

@Serializable
internal data class GatewayStatusResult(
    @SerialName("order_id") val orderId: String = "",
    @SerialName("gateway_order_id") val gatewayOrderId: String = "",
    val status: String = "pending",
    @SerialName("payment_status") val paymentStatus: String = "unpaid",
    @SerialName("qr_url") val qrUrl: String? = null,
    @SerialName("redirect_url") val redirectUrl: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("can_retry") val canRetry: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

@Serializable
internal data class SellerLedgerSummary(
    @SerialName("available_idr") val availableIdr: Int = 0,
    @SerialName("paid_out_idr") val paidOutIdr: Int = 0,
    @SerialName("total_idr") val totalIdr: Int = 0,
    @SerialName("tx_count") val txCount: Int = 0,
)

@Serializable
private data class NewDevice(
    @SerialName("user_id") val userId: String,
    @SerialName("fcm_token") val fcmToken: String,
)

/**
 * Satu-satunya tempat aplikasi membaca/menulis tabel order, order_items,
 * profiles (untuk nama pembeli) dan admin_devices.
 *
 * Semua akses order melewati RLS: buyer hanya melihat order miliknya, admin
 * (profiles.role = 'seller') melihat semuanya lewat policy `is_admin()`.
 */
internal object OrderRepository {
    private val client get() = SupabaseRepository.client

    // Kolom eksplisit + embed order_items: respons tidak pernah membawa kolom
    // tak dikenal dan daftar order tidak memicu N+1 query per item.
    private val orderColumns = Columns.raw(
        "id,user_id,stall_id,status,total_idr,pickup_code,created_at,payment_method,payment_status,payment_reference," +
            "payment_proof_url,expires_at,payment_expires_at,needs_refund,stock_deducted," +
            "order_mode,pickup_date,pickup_session," +
            "order_items(id,menu_item_id,item_name,variant_label,unit_price_idr,quantity)"
    )

    private val productColumns = Columns.raw(
        "id,name,description,category,price_idr,image_url,image_urls,is_available,stock,daily_stock_capacity,stall_id,ingredients,order_schedule,pickup_sessions,po_dates,po_cutoff_hour,po_daily_quota,po_require_qris,po_allow_weekend,po_start_date,po_end_date,variant_sections"
    )

    private val realtimeJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    internal fun decodeProductRecord(record: JsonObject): ProductRow? = runCatching {
        realtimeJson.decodeFromJsonElement<ProductRow>(record)
    }.getOrNull()

    internal fun decodeOrderPatch(record: JsonObject): RealtimeOrderPatch? = runCatching {
        realtimeJson.decodeFromJsonElement<RealtimeOrderPatch>(record)
    }.getOrNull()

    internal fun extractRecordId(record: JsonObject): String? =
        record["id"]?.jsonPrimitive?.contentOrNull

    fun observeProducts(scope: CoroutineScope, onAction: (PostgresAction) -> Unit): OrderObserver {
        val channel = SupabaseRepository.client.realtime.channel("available-menu-items")
        val flow = channel.postgresChangeFlow<PostgresAction>("public") { table = "menu_items" }
        val job = scope.launch {
            runCatching { SupabaseRepository.client.realtime.connect() }
            launch { runCatching { flow.collect { onAction(it) } } }
            runCatching { channel.subscribe() }
        }
        return OrderObserver(channel, job, scope)
    }

    suspend fun fetchAvailableProducts(): List<ProductRow> = client.postgrest.from("menu_items")
        .select(productColumns) {
            filter { eq("is_available", true) }
            order("created_at", Order.DESCENDING)
        }
        .decodeList<ProductRow>()
        .filter { it.name.isNotBlank() && it.priceIdr > 0 && it.category.isNotBlank() }

    /** Produk milik warung penjual ini saja (dua langkah agar sintaks PostgREST pasti valid). */
    suspend fun fetchSellerProducts(): List<ProductRow> {
        val uid = SupabaseRepository.currentUid() ?: return emptyList()
        val stallIds = runCatching {
            client.postgrest.from("stalls").select(Columns.list("id")) {
                filter { eq("owner_id", uid) }
            }.decodeList<IdRow>().map { it.id }
        }.getOrNull().orEmpty()
        if (stallIds.isEmpty()) return emptyList()
        return client.postgrest.from("menu_items")
            .select(productColumns) {
                filter { isIn("stall_id", stallIds.map { id -> "\"$id\"" }) }
                order("created_at", Order.DESCENDING)
            }
            .decodeList<ProductRow>()
    }

    /** Warung milik penjual ini; null bila belum ada (daftar produk pertama akan membuatnya). */
    suspend fun sellerStallId(): String? {
        val uid = SupabaseRepository.currentUid() ?: return null
        return runCatching {
            client.postgrest.from("stalls").select(Columns.list("id")) {
                filter { eq("owner_id", uid) }
                limit(1)
            }.decodeSingleOrNull<IdRow>()?.id
        }.getOrNull()
    }

    private fun encodeVariantSectionsJson(
        sections: List<com.jajanin.app.data.model.ProductVariantSection>,
    ): kotlinx.serialization.json.JsonArray {
        val cleaned = sections.mapNotNull { sec ->
            val opts = sec.cleanOptions.take(12)
            if (opts.isEmpty()) null else buildJsonObject {
                put("name", sec.cleanName.take(40))
                put(
                    "options",
                    kotlinx.serialization.json.JsonArray(
                        opts.map { opt -> kotlinx.serialization.json.JsonPrimitive(opt.take(40)) }
                    ),
                )
            }
        }.take(5)
        return kotlinx.serialization.json.JsonArray(cleaned)
    }

    private fun normalizeProductImages(
        urls: List<String>,
        fallbackSingle: String?,
    ): Pair<String?, kotlinx.serialization.json.JsonArray> {
        val clean = buildList {
            urls.forEach { raw ->
                val u = raw.trim()
                if (u.startsWith("https://") && u !in this) add(u)
            }
            val single = fallbackSingle?.trim().orEmpty()
            if (single.startsWith("https://") && single !in this) add(0, single)
        }.take(com.jajanin.app.data.model.MAX_PRODUCT_IMAGES)
        return clean.firstOrNull() to kotlinx.serialization.json.JsonArray(
            clean.map { kotlinx.serialization.json.JsonPrimitive(it) }
        )
    }

    suspend fun createProduct(draft: ProductDraft): ProductRow {
        val isPoOnly = draft.orderSchedule == "next_day"
        val dailyCapVal = if (isPoOnly) null else draft.stock
        if (isPoOnly) {
            val quotaVal = draft.poDailyQuota
            require(quotaVal != null && quotaVal in 1..100) {
                "Kuota PO per tanggal wajib diisi antara 1 sampai 100 untuk produk Pre-Order."
            }
        } else {
            require(dailyCapVal != null && dailyCapVal in 1..100) {
                "Stok harian wajib diisi antara 1 sampai 100 sebelum menjual produk."
            }
            if (draft.orderSchedule == "both" && draft.poDailyQuota != null) {
                require(draft.poDailyQuota in 1..100) {
                    "Kuota PO per tanggal harus antara 1 sampai 100."
                }
            }
        }
        val uid = SupabaseRepository.currentUid() ?: error("Silakan masuk untuk menyimpan produk.")
        val stallId = resolveSellerStall(uid)
        val (primaryImg, imgArray) = normalizeProductImages(draft.imageUrls, draft.imageUrl)
        val payload = buildJsonObject {
            put("stall_id", stallId)
            put("name", draft.name)
            put("description", draft.description)
            put("category", draft.category)
            put("price_idr", draft.priceIdr)
            put("image_url", primaryImg)
            put("image_urls", imgArray)
            put("is_available", draft.available)
            put("ingredients", draft.ingredients)
            put("order_schedule", draft.orderSchedule)
            put("pickup_sessions", draft.pickupSessions)
            put("po_dates", draft.poDates)
            put("po_cutoff_hour", draft.poCutoffHour.coerceIn(12, 23))
            put("po_daily_quota", draft.poDailyQuota)
            put("po_require_qris", draft.poRequireQris)
            put("po_allow_weekend", draft.poAllowWeekend)
            put("daily_stock_capacity", dailyCapVal)
            put("stock", dailyCapVal)
            put("variant_sections", encodeVariantSectionsJson(draft.variantSections))
        }
        return client.postgrest.from("menu_items").insert(payload) {
            select(productColumns)
        }.decodeSingle<ProductRow>()
    }

    suspend fun updateProduct(productId: String, draft: ProductDraft) {
        val isPoOnly = draft.orderSchedule == "next_day"
        val dailyCapVal = if (isPoOnly) null else draft.stock
        if (isPoOnly) {
            val quotaVal = draft.poDailyQuota
            require(quotaVal != null && quotaVal in 1..100) {
                "Kuota PO per tanggal wajib diisi antara 1 sampai 100 untuk produk Pre-Order."
            }
        } else {
            require(dailyCapVal != null && dailyCapVal in 1..100) {
                "Stok harian wajib diisi antara 1 sampai 100 sebelum menjual produk."
            }
            if (draft.orderSchedule == "both" && draft.poDailyQuota != null) {
                require(draft.poDailyQuota in 1..100) {
                    "Kuota PO per tanggal harus antara 1 sampai 100."
                }
            }
        }
        val (primaryImg, imgArray) = normalizeProductImages(draft.imageUrls, draft.imageUrl)
        val patch = buildJsonObject {
            put("name", draft.name)
            put("description", draft.description)
            put("category", draft.category)
            put("price_idr", draft.priceIdr)
            put("image_url", primaryImg)
            put("image_urls", imgArray)
            put("is_available", draft.available)
            put("ingredients", draft.ingredients)
            put("order_schedule", draft.orderSchedule)
            put("pickup_sessions", draft.pickupSessions)
            put("po_dates", draft.poDates)
            put("po_cutoff_hour", draft.poCutoffHour.coerceIn(12, 23))
            put("po_daily_quota", draft.poDailyQuota)
            put("po_require_qris", draft.poRequireQris)
            put("po_allow_weekend", draft.poAllowWeekend)
            put("daily_stock_capacity", dailyCapVal)
            if (isPoOnly) {
                put("stock", kotlinx.serialization.json.JsonNull)
            }
            put("variant_sections", encodeVariantSectionsJson(draft.variantSections))
        }
        val result = client.postgrest.from("menu_items").update(patch) {
            select(Columns.raw("id"))
            filter { eq("id", productId) }
        }
        if (result.decodeList<IdRow>().isEmpty()) error("Produk tidak dapat diperbarui.")
    }

    suspend fun deleteProduct(productId: String) {
        // Jangan menganggap representasi kosong sebagai kegagalan: sebagian
        // konfigurasi PostgREST membalas 204 tanpa body walau baris terhapus.
        // Verifikasi ulang ke server agar hasilnya pasti.
        val deleteError = runCatching {
            client.postgrest.from("menu_items").delete {
                select(Columns.raw("id"))
                filter { eq("id", productId) }
            }
        }.exceptionOrNull()

        val stillExists = runCatching {
            client.postgrest.from("menu_items").select(Columns.list("id")) {
                filter { eq("id", productId) }
                limit(1)
            }.decodeSingleOrNull<IdRow>() != null
        }.getOrElse { error -> throw deleteError ?: error }

        if (stillExists) {
            deleteError?.let { throw it }
            error("Produk gagal dihapus. Pastikan kamu pemilik warung ini.")
        }
    }

    suspend fun setProductAvailable(productId: String, available: Boolean) {
        val patch = buildJsonObject { put("is_available", available) }
        val result = client.postgrest.from("menu_items").update(patch) {
            select(Columns.raw("id"))
            filter { eq("id", productId) }
        }
        if (result.decodeList<IdRow>().isEmpty()) error("Produk tidak dapat diperbarui.")
    }

    private suspend fun resolveSellerStall(userId: String): String {
        val existing = client.postgrest.from("stalls").select(Columns.list("id")) {
            filter { eq("owner_id", userId) }
            limit(1)
        }.decodeSingleOrNull<IdRow>()
        if (existing != null) return existing.id
        val payload = buildJsonObject {
            put("name", "Kantin Penjual")
            put("description", "Menu kantin Jajanin")
            put("location", "Kantin")
            put("owner_id", userId)
        }
        return client.postgrest.from("stalls").insert(payload) {
            select(Columns.list("id"))
        }.decodeSingle<IdRow>().id
    }

    /**
     * Warung penjual wajib punya nama toko/brand. Dipanggil saat penjual
     * masuk dashboard: bila belum ada warung dibuatkan dengan nama yang
     * diinput; bila nama masih kosong/default, diperbarui ke nama baru.
     * Mengembalikan id warung.
     */
    suspend fun ensureSellerStall(name: String): String {
        val clean = name.trim()
        require(clean.length >= 3) { "Nama toko minimal 3 karakter." }
        val uid = SupabaseRepository.currentUid() ?: error("Silakan masuk untuk menyimpan warung.")
        val existing = client.postgrest.from("stalls").select(Columns.list("id")) {
            filter { eq("owner_id", uid) }
            limit(1)
        }.decodeSingleOrNull<IdRow>()
        if (existing != null) {
            updateStallName(existing.id, clean)
            return existing.id
        }
        val payload = buildJsonObject {
            put("name", clean)
            put("description", "Menu kantin Jajanin")
            put("location", "Kantin")
            put("owner_id", uid)
        }
        return client.postgrest.from("stalls").insert(payload) {
            select(Columns.list("id"))
        }.decodeSingle<IdRow>().id
    }

    /** Mengganti nama warung milik penjual ini. */
    suspend fun updateStallName(stallId: String, name: String) {
        val clean = name.trim()
        require(clean.length >= 3) { "Nama toko minimal 3 karakter." }
        val patch = buildJsonObject { put("name", clean) }
        val result = client.postgrest.from("stalls").update(patch) {
            select(Columns.raw("id"))
            filter { eq("id", stallId) }
        }
        if (result.decodeList<IdRow>().isEmpty()) error("Nama warung tidak dapat disimpan.")
    }

    /**
     * Menempatkan order lewat RPC server-side `place_order`: validasi menu,
     * ketersediaan, dan stok + hitung harga dari database, snapshot item,
     * kurangi stok, tulis order + items atomis. Total client tidak dipercaya.
     */
    suspend fun placeOrder(
        lines: List<OrderLineDraft>,
        paymentMethod: String,
        orderMode: String = "same_day",
        pickupSession: String = "Istirahat 1",
        pickupDate: String? = null,
    ): PlacedOrder {
        val method = paymentMethod.lowercase()
        require(method == "cash" || method == "qris") { "Metode bayar tidak valid." }
        require(lines.isNotEmpty()) { "Keranjang masih kosong." }
        val array = kotlinx.serialization.json.JsonArray(
            lines.map { line ->
                buildJsonObject {
                    put("menu_item_id", line.menuItemId)
                    put("quantity", line.quantity)
                    if (line.variantLabel.isNotBlank()) {
                        put("variant_label", line.variantLabel.take(120))
                    }
                }
            }
        )
        val params = buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("p_items", array)
            put("p_payment_method", kotlinx.serialization.json.JsonPrimitive(method))
            put("p_order_mode", kotlinx.serialization.json.JsonPrimitive(orderMode))
            put("p_pickup_session", kotlinx.serialization.json.JsonPrimitive(pickupSession.trim().ifBlank { "Istirahat 1" }))
            if (orderMode == "pre_order" && !pickupDate.isNullOrBlank()) {
                put("p_pickup_date", kotlinx.serialization.json.JsonPrimitive(pickupDate.trim()))
            }
        }
        return try {
            val placed = client.postgrest.rpc("place_order_v3", params).decodeAs<PlacedOrder>()
            if (placed.paymentMethod.isBlank()) placed.copy(paymentMethod = method) else placed
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
    }

    /**
     * Probe status pemesanan dari server (waktu WIB + hitungan order hari ini).
     * Hanya untuk tampilan; penegakan tetap di place_order.
     */
    suspend fun fetchOrderingStatus(): OrderingStatusRow {
        return client.postgrest.rpc("ordering_status").decodeAs<OrderingStatusRow>()
    }

    /**
     * Antrean aktif satu warung dari server (maksimal 10).
     * Hanya untuk tampilan; place_order selalu memeriksa ulang.
     */
    suspend fun fetchStallAvailability(stallId: String): StallAvailabilityRow {
        val params = mapOf("p_stall_id" to kotlinx.serialization.json.JsonPrimitive(stallId))
        return client.postgrest.rpc("stall_availability", params).decodeAs<StallAvailabilityRow>()
    }

    /** Pesan error DB yang aman tampil (ambil detail raise exception Postgres). */
    private fun parseDbError(t: Throwable): String {
        val msg = t.message.orEmpty()
        // PostgREST mengembalikan body JSON berisi "message" dari raise exception.
        val jsonMsg = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(msg)?.groupValues?.getOrNull(1)
        val clean = (jsonMsg ?: msg).replace("\\n", " ").trim()
        return when {
            clean.contains("Masuk dulu", true) -> "Masuk dulu sebelum memesan."
            clean.contains("Keranjang", true) -> "Keranjang masih kosong."
            clean.contains("ditutup pukul", true) -> clean.take(200)
            clean.contains("Warung sedang penuh", true) -> clean.take(200)
            clean.contains("Batas pesanan harian", true) -> clean.take(200)
            clean.contains("Satu pesanan hanya", true) -> clean.take(200)
            clean.contains("tepat 1", true) -> clean.take(200)
            clean.contains("ditangguhkan", true) -> clean.take(200)
            clean.contains("Tanggal Pre-Order", true) -> clean.take(200)
            clean.contains("Tanggal PO", true) -> clean.take(200)
            clean.contains("Batas pemesanan PO", true) -> clean.take(220)
            clean.contains("Batas pemesanan Pre-Order", true) -> clean.take(220)
            clean.contains("baru dibuka mulai", true) -> clean.take(220)
            clean.contains("Kuota PO", true) -> clean.take(200)
            clean.contains("sudah habis", true) -> clean.take(200)
            clean.contains("Senin-Jumat", true) -> clean.take(200)
            clean.contains("wajib pembayaran", true) -> clean.take(220)
            clean.contains("lebih dari 3 hari wajib", true) -> clean.take(220)
            clean.contains("mewajibkan pembayaran", true) -> clean.take(220)
            clean.contains("Maksimal 2 pesanan Pre-Order", true) -> clean.take(200)
            clean.contains("belum menentukan tanggal", true) -> clean.take(200)
            clean.contains("tidak dapat dibatalkan oleh pembeli", true) -> clean.take(220)
            clean.contains("pada hari pengambilan", true) -> clean.take(220)
            clean.contains("Tandai pesanan lunas", true) -> clean.take(220)
            clean.contains("Perpindahan status", true) -> clean.take(220)
            clean.contains("Pesanan serupa baru saja dibuat", true) -> clean.take(220)
            clean.contains("Verifikasi pembayaran QRIS dulu", true) -> clean.take(220)
            clean.contains("Verifikasi bukti bayar QRIS", true) -> clean.take(220)
            clean.contains("sudah lunas tidak dapat dibatalkan", true) -> clean.take(220)
            clean.contains("Pembeli sudah mengunggah bukti bayar QRIS", true) -> clean.take(240)
            clean.contains("tidak dapat dibatalkan manual oleh penjual", true) -> clean.take(240)
            clean.contains("sudah dibayar / mengunggah bukti QRIS", true) -> clean.take(220)
            clean.contains("foto bukti transfer", true) -> clean.take(220)
            clean.contains("Batas waktu bayar QRIS", true) -> clean.take(220)
            clean.contains("belum dibayar", true) -> clean.take(220)
            clean.contains("menunggu verifikasi", true) -> clean.take(220)
            clean.contains("Warung sedang tutup", true) -> clean.take(200)
            clean.contains("belum memasang kode QRIS", true) -> clean.take(200)
            clean.contains("Format tanggal", true) -> clean.take(200)
            clean.contains("khusus Pre-Order", true) -> clean.take(200)
            clean.contains("khusus ambil Hari Ini", true) -> clean.take(200)
            clean.contains("tidak valid", true) -> clean.take(160)
            clean.contains("tidak ditemukan", true) -> clean.take(200)
            clean.contains("tidak tersedia", true) -> clean.take(160)
            clean.contains("Stok", true) -> clean.take(200)
            else -> SupabaseRepository.errorMessage(t)
        }
    }

    /** Sapu pesanan Midtrans yang melewati batas bayar di server (idempoten, aman dipanggil berkala). */
    suspend fun expireUnpaidQrisOrders(): Int = runCatching {
        client.postgrest.rpc("expire_unpaid_qris_orders").decodeAs<Int>()
    }.getOrDefault(0)

    /** Buat atau ambil ulang sesi pembayaran Midtrans Sandbox untuk order terkait. */
    suspend fun createGatewayPayment(
        orderId: String,
        forceSnap: Boolean = false,
    ): GatewayPaymentSession {
        val body = buildJsonObject {
            put("order_id", orderId)
            put("force_snap", forceSnap)
        }.toString()
        var attempt = 0
        while (attempt < 2) {
            val (token, _) = SupabaseRepository.requireFreshSessionAuth(forceRefresh = attempt > 0)
            val (code, raw) = SupabaseRepository.postEdgeFunction("create-payment", body, token)
            if (code == 401 && attempt == 0) {
                attempt++
                continue
            }
            val parsed = runCatching { realtimeJson.decodeFromString<GatewayPaymentSession>(raw) }.getOrNull()
            if (code !in 200..299) {
                error(parsed?.error?.takeIf { it.isNotBlank() } ?: "Gagal membuat sesi Midtrans (HTTP $code).")
            }
            return parsed ?: error("Respons Midtrans tidak dapat dibaca.")
        }
        error("Sesi berakhir. Silakan masuk ulang.")
    }

    /** Periksa status pembayaran Midtrans secara real-time & sinkronkan ke DB bila sudah settlement. */
    suspend fun checkGatewayPaymentStatus(
        orderId: String,
        simulatePay: Boolean = false,
    ): GatewayStatusResult {
        val body = buildJsonObject {
            put("order_id", orderId)
            if (simulatePay) put("simulate_pay", true)
        }.toString()
        var attempt = 0
        while (attempt < 2) {
            val (token, _) = SupabaseRepository.requireFreshSessionAuth(forceRefresh = attempt > 0)
            val (code, raw) = SupabaseRepository.postEdgeFunction("check-payment-status", body, token)
            if (code == 401 && attempt == 0) {
                attempt++
                continue
            }
            val parsed = runCatching { realtimeJson.decodeFromString<GatewayStatusResult>(raw) }.getOrNull()
            if (code !in 200..299) {
                error(parsed?.error?.takeIf { it.isNotBlank() } ?: "Gagal mengecek status Midtrans (HTTP $code).")
            }
            return parsed ?: error("Respons status Midtrans tidak valid.")
        }
        error("Sesi berakhir. Silakan masuk ulang.")
    }

    /** Ambil ringkasan saldo hasil pembayaran Midtrans otomatis milik warung penjual. */
    suspend fun fetchMySellerLedgerSummary(): SellerLedgerSummary = runCatching {
        client.postgrest.rpc("my_seller_ledger_summary").decodeAs<SellerLedgerSummary>()
    }.getOrDefault(SellerLedgerSummary())

    /**
     * Mengubah status satu order (dipakai aksi tombol detail admin).
     *
     * Query UPDATE dengan RETURNING + optional optimistic CAS (`expectedStatus`) dipakai
     * agar perubahan dari layar usang (mis. pesanan baru dibatalkan pembeli) gagal aman.
     */
    suspend fun updateOrderStatus(orderId: String, status: String, expectedStatus: String? = null) {
        val result = try {
            client.postgrest.from("orders")
                .update(StatusPatch(status)) {
                    select()
                    filter {
                        eq("id", orderId)
                        if (!expectedStatus.isNullOrBlank()) {
                            eq("status", expectedStatus)
                        }
                    }
                }
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
        if (result.decodeList<OrderRow>().isEmpty()) {
            error("Status pesanan sudah berubah di server. Memuat ulang daftar pesanan.")
        }
    }

    /**
     * Penjual membatalkan pesanan disertai alasan wajib dan kontrol stok eksplisit
     * (kembalikan stok bila sudah terpotong, atau set stok = 0 bila alasan stok habis).
     */
    suspend fun cancelSellerOrder(
        orderId: String,
        reason: String,
        restoreStock: Boolean = true,
        markOutOfStock: Boolean = false,
    ) {
        val cleanReason = reason.trim()
        require(cleanReason.isNotBlank()) { "Alasan pembatalan wajib diisi." }
        try {
            client.postgrest.rpc(
                "cancel_seller_order_v2",
                buildJsonObject {
                    put("p_order_id", orderId)
                    put("p_reason", cleanReason)
                    put("p_restore_stock", restoreStock)
                    put("p_mark_out_of_stock", markOutOfStock)
                },
            )
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
    }

    /**
     * Pembeli membatalkan pesanannya sendiri sebelum dibayar & sebelum dikonfirmasi penjual.
     * Memanggil RPC atomik `buyer_cancel_order` (row lock FOR UPDATE + anti double stock restore + tolok jika lunas).
     */
    suspend fun cancelBuyerPendingOrder(orderId: String) {
        SupabaseRepository.currentUid() ?: error("Silakan masuk terlebih dahulu.")
        try {
            client.postgrest.rpc(
                "buyer_cancel_order",
                buildJsonObject {
                    put("p_order_id", orderId)
                },
            )
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
    }

    /**
     * Pembeli mengajukan bukti bayar QRIS disertai URL foto bukti transfer wajib:
     * unpaid|rejected -> waiting_verification. Trigger DB memvalidasi URL & batas waktu 10 menit.
     */
    suspend fun submitPaymentProof(orderId: String, proofUrl: String) {
        val cleanUrl = proofUrl.trim()
        require(cleanUrl.isNotBlank()) { "Wajib mengunggah foto bukti transfer QRIS terlebih dahulu." }
        val result = try {
            client.postgrest.from("orders")
                .update(PaymentProofPatch("waiting_verification", cleanUrl)) {
                    select(Columns.raw("id"))
                    filter { eq("id", orderId) }
                }
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
        if (result.decodeList<IdRow>().isEmpty()) {
            error("Konfirmasi bayar gagal disimpan.")
        }
    }

    /** Penjual menandai lunas (tunai saat ambil, atau verifikasi QRIS). Untuk QRIS, stok dipotong atomis di server saat ini. */
    suspend fun markOrderPaid(orderId: String) {
        val result = try {
            client.postgrest.from("orders")
                .update(PaymentPatch("paid")) {
                    select(Columns.raw("id"))
                    filter { eq("id", orderId) }
                }
        } catch (t: Throwable) {
            throw IllegalStateException(parseDbError(t), t)
        }
        if (result.decodeList<IdRow>().isEmpty()) {
            error("Gagal menandai lunas. Pastikan ini order warungmu.")
        }
    }

    /** Penjual menolak bukti bayar QRIS; pembeli boleh mengajukan ulang. */
    suspend fun rejectOrderPayment(orderId: String) {
        val result = client.postgrest.from("orders")
            .update(PaymentPatch("rejected")) {
                select(Columns.raw("id"))
                filter { eq("id", orderId) }
            }
        if (result.decodeList<IdRow>().isEmpty()) {
            error("Gagal menolak pembayaran.")
        }
    }

    /** Info publik satu warung (nama, ruangan ambil, kontak penjual, verifikasi, & QRIS) untuk layar pembeli. */
    suspend fun fetchStall(stallId: String): StallInfo? = runCatching {
        client.postgrest.from("stalls")
            .select(
                Columns.raw(
                    "id,name,location,description,owner_id,qris_image_url,is_open," +
                        "logo_url,banner_url,store_category,public_bio,is_verified,completed_orders_count"
                )
            ) {
                filter { eq("id", stallId) }
                limit(1)
            }
            .decodeSingleOrNull<StallInfo>()
    }.getOrElse {
        runCatching {
            client.postgrest.from("stalls")
                .select(Columns.raw("id,name,location,description,owner_id,qris_image_url,is_open")) {
                    filter { eq("id", stallId) }
                    limit(1)
                }
                .decodeSingleOrNull<StallInfo>()
        }.getOrNull()
    }

    /** Warung milik penjual ini beserta ruangan ambil, profil publik, status verifikasi, kontak, & QRIS-nya. */
    suspend fun fetchMyStall(): StallInfo? {
        val uid = SupabaseRepository.currentUid() ?: return null
        return runCatching {
            client.postgrest.from("stalls")
                .select(
                    Columns.raw(
                        "id,name,location,description,owner_id,qris_image_url,is_open," +
                            "logo_url,banner_url,store_category,public_bio,is_verified,completed_orders_count"
                    )
                ) {
                    filter { eq("owner_id", uid) }
                    limit(1)
                }
                .decodeSingleOrNull<StallInfo>()
        }.getOrElse {
            runCatching {
                client.postgrest.from("stalls")
                    .select(Columns.raw("id,name,location,description,owner_id,qris_image_url,is_open")) {
                        filter { eq("owner_id", uid) }
                        limit(1)
                    }
                    .decodeSingleOrNull<StallInfo>()
            }.getOrNull()
        }
    }

    /** Simpan ruangan pengambilan ("Ambil di ruangan") pada warung penjual. */
    suspend fun updateStallLocation(stallId: String, location: String) {
        val clean = location.trim()
        if (clean.isBlank()) return
        val patch = buildJsonObject { put("location", clean) }
        val res = client.postgrest.from("stalls").update(patch) {
            select(Columns.raw("id"))
            filter { eq("id", stallId) }
        }
        if (res.decodeList<IdRow>().isEmpty()) {
            error("Lokasi warung tidak dapat disimpan.")
        }
    }

    /** Sinkronkan nama asli pemilik + nomor telepon penjual ke metadata warung agar dapat dibaca di detail pesanan pembeli. */
    suspend fun syncStallContactMetadata(stallId: String, ownerName: String, phone: String) {
        val cleanOwner = ownerName.trim().replace("|", " ")
        val cleanPhone = phone.trim()
        val desc = buildString {
            if (cleanOwner.isNotBlank()) append("Pemilik: $cleanOwner")
            if (cleanPhone.isNotBlank()) {
                if (isNotEmpty()) append(" | ")
                append("HP: $cleanPhone")
            }
        }
        if (desc.isBlank()) return
        val patch = buildJsonObject { put("description", desc) }
        runCatching {
            client.postgrest.from("stalls").update(patch) {
                select(Columns.raw("id"))
                filter { eq("id", stallId) }
            }
        }
    }

    /** Penjual menyimpan URL gambar QRIS warungnya sendiri. */
    suspend fun updateStallQris(stallId: String, qrisUrl: String?) {
        val patch = buildJsonObject { put("qris_image_url", qrisUrl) }
        val result = client.postgrest.from("stalls").update(patch) {
            select(Columns.raw("id"))
            filter { eq("id", stallId) }
        }
        if (result.decodeList<IdRow>().isEmpty()) error("QRIS warung tidak dapat disimpan.")
    }

    suspend fun fetchAdminTodayOrders(): List<AdminOrder> {
        // Isolasi ketat per warung penjual: hanya pesanan masuk untuk warung milik uid ini
        // (tidak pernah menyertakan pesanan milik sendiri sebagai pembeli di warung orang lain).
        val uid = SupabaseRepository.currentUid() ?: return emptyList()
        val myStallIds = runCatching {
            client.postgrest.from("stalls").select(Columns.list("id")) {
                filter { eq("owner_id", uid) }
            }.decodeList<IdRow>().map { it.id }
        }.getOrDefault(emptyList())
        if (myStallIds.isEmpty()) return emptyList()
        val quotedStalls = myStallIds.map { id -> "\"$id\"" }
        val stallIdSet = myStallIds.toSet()

        val active = runCatching {
            client.postgrest.from("orders").select(orderColumns) {
                filter {
                    isIn("stall_id", quotedStalls)
                    neq("user_id", uid)
                    isIn("status", listOf(STATUS_PENDING, STATUS_CONFIRMED, STATUS_PREPARING, STATUS_PROCESSING_LEGACY, STATUS_READY))
                }
                order("created_at", Order.DESCENDING)
                limit(50)
            }.decodeList<OrderRow>()
        }.getOrDefault(emptyList())

        val todayWib = todayWibDateString()
        val todayDone = runCatching {
            client.postgrest.from("orders").select(orderColumns) {
                filter {
                    isIn("stall_id", quotedStalls)
                    neq("user_id", uid)
                    isIn("status", listOf(STATUS_COMPLETED, STATUS_CANCELLED))
                    or {
                        gte("created_at", todayStartIso())
                        eq("pickup_date", todayWib)
                    }
                }
                order("created_at", Order.DESCENDING)
                limit(50)
            }.decodeList<OrderRow>()
        }.getOrDefault(emptyList())

        val combined = (active + todayDone)
            .distinctBy { it.id }
            .filter { row -> row.userId != uid && (row.stallId == null || row.stallId in stallIdSet) }
        return hydrate(combined).filter { order ->
            order.userId != uid && (order.stallId.isBlank() || order.stallId in stallIdSet)
        }
    }

    /** Mengambil satu order berdasar id (dipakai deep-link notifikasi). Null bila tak terlihat oleh RLS. */
    suspend fun fetchOrderById(orderId: String): AdminOrder? {
        val row = client.postgrest.from("orders")
            .select(orderColumns) {
                filter { eq("id", orderId) }
                limit(1)
            }
            .decodeSingleOrNull<OrderRow>() ?: return null
        val order = hydrate(listOf(row)).firstOrNull() ?: return null
        return order.copy(buyerPhone = fetchOrderBuyerPhone(orderId))
    }

    /** Nomor HP pembeli untuk satu order; RPC memvalidasi akses seller/admin. */
    private suspend fun fetchOrderBuyerPhone(orderId: String): String = runCatching {
        client.postgrest.rpc(
            "order_buyer_phone",
            buildJsonObject { put("p_order_id", orderId) },
        ).decodeAsOrNull<String>()
    }.getOrNull().orEmpty()

    /**
     * Mendaftarkan/memperbarui token FCM perangkat ini untuk seluruh role (Buyer, Seller, Developer).
     * Memanggil RPC `upsert_user_device_token` agar satu akun dapat memiliki multi-perangkat
     * sekaligus mencegah kebocoran notifikasi lintas akun saat ganti akun di perangkat yang sama.
     */
    suspend fun registerDevice(
        userId: String,
        fcmToken: String,
        deviceLabel: String = "",
    ) {
        val cleanToken = fcmToken.trim()
        if (cleanToken.length < 20) return
        val rpcResult = runCatching {
            client.postgrest.rpc(
                "upsert_user_device_token",
                buildJsonObject {
                    put("p_fcm_token", cleanToken)
                    put("p_platform", "android")
                    put("p_device_label", deviceLabel.take(120))
                },
            )
        }
        if (rpcResult.isFailure) {
            client.postgrest.from("admin_devices")
                .upsert(NewDevice(userId, cleanToken), onConflict = "fcm_token", defaultToNull = false)
        }
    }

    /** Melepas token perangkat ini saat logout agar notifikasi tidak dikirim ke sesi yang sudah keluar. */
    suspend fun removeDevice(userId: String, fcmToken: String) {
        val cleanToken = fcmToken.trim()
        if (cleanToken.isEmpty()) return
        client.postgrest.from("admin_devices")
            .delete {
                filter {
                    eq("user_id", userId)
                    eq("fcm_token", cleanToken)
                }
            }
    }

    private val pendingChannelCleanups = java.util.concurrent.ConcurrentHashMap<String, Job>()

    internal fun registerChannelCleanup(topicKey: String, cleanupJob: Job) {
        pendingChannelCleanups[topicKey] = cleanupJob
    }

    internal suspend fun awaitChannelCleanup(topicKey: String) {
        pendingChannelCleanups.remove(topicKey)?.let { runCatching { it.join() } }
    }

    /**
     * Berlangganan perubahan tabel orders lewat Supabase Realtime dengan payload PostgresAction.
     */
    fun observeOrders(
        scope: CoroutineScope,
        channelName: String = "orders-live",
        onAction: (PostgresAction) -> Unit,
    ): OrderObserver {
        val uniqueTopic = "$channelName-${System.nanoTime()}"
        val channel = SupabaseRepository.client.realtime.channel(uniqueTopic)
        val flow = channel.postgresChangeFlow<PostgresAction>("public") { table = "orders" }
        val job = scope.launch {
            awaitChannelCleanup(channelName)
            runCatching { SupabaseRepository.client.realtime.connect() }
            launch { runCatching { flow.collect { onAction(it) } } }
            runCatching { channel.subscribe() }
        }
        return OrderObserver(channel, job, scope, topicKey = channelName)
    }

    private suspend fun hydrate(rows: List<OrderRow>): List<AdminOrder> = coroutineScope {
        if (rows.isEmpty()) return@coroutineScope emptyList()
        val buyerNamesDeferred = async { resolveBuyerNames(rows) }
        val menuIds = rows.flatMap { it.items }.mapNotNull { it.menuItemId?.takeIf(String::isNotBlank) }.distinct()
        val menuLookupDeferred = async {
            if (menuIds.isEmpty()) emptyMap() else runCatching {
                client.postgrest.from("menu_items")
                    .select(Columns.raw("id,stall_id,ingredients")) {
                        filter { isIn("id", menuIds.map { id -> "\"$id\"" }) }
                    }
                    .decodeList<MenuRoomLookupRow>()
                    .associateBy { it.id }
            }.getOrDefault(emptyMap())
        }
        val buyerNames = buyerNamesDeferred.await()
        val menuLookup = menuLookupDeferred.await()

        val stallIds = (menuLookup.values.map { it.stallId } + rows.mapNotNull { it.stallId?.takeIf(String::isNotBlank) }).distinct()
        val stallLookup = if (stallIds.isEmpty()) emptyMap() else runCatching {
            client.postgrest.from("stalls")
                .select(Columns.raw("id,name,location,description,owner_id,qris_image_url")) {
                    filter { isIn("id", stallIds.map { id -> "\"$id\"" }) }
                }
                .decodeList<StallInfo>()
                .associateBy { it.id }
        }.getOrDefault(emptyMap())

        rows.map { row ->
            val firstMenuId = row.items.firstNotNullOfOrNull { it.menuItemId?.takeIf(String::isNotBlank) }
            val menuRow = firstMenuId?.let { menuLookup[it] }
            val resolvedStallId = row.stallId?.takeIf(String::isNotBlank) ?: menuRow?.stallId.orEmpty()
            val stall = resolvedStallId.takeIf(String::isNotBlank)?.let { stallLookup[it] }
            val itemRoom = menuRow?.let { com.jajanin.app.data.model.extractRoomTag(it.ingredients) }.orEmpty()
            val resolvedRoom = itemRoom.ifBlank { stall?.location?.takeIf { it != "Kantin" }.orEmpty() }

            AdminOrder(
                id = row.id,
                userId = row.userId,
                status = row.status,
                totalIdr = row.totalIdr,
                pickupCode = row.pickupCode,
                createdAt = row.createdAt,
                items = row.items,
                buyerName = buyerNames[row.userId] ?: "Pembeli",
                timeLabel = formatOrderTime(row.createdAt),
                paymentMethod = row.paymentMethod,
                paymentStatus = row.paymentStatus,
                pickupRoom = resolvedRoom,
                sellerPhone = stall?.sellerPhone.orEmpty(),
                sellerStoreName = stall?.name.orEmpty(),
                sellerOwnerName = stall?.ownerRealName.orEmpty(),
                cancelReason = row.paymentReference?.trim().orEmpty(),
                orderMode = row.orderMode,
                pickupDate = row.pickupDate,
                pickupSession = row.pickupSession,
                stallId = resolvedStallId,
                paymentProofUrl = row.paymentProofUrl?.trim().orEmpty(),
                expiresAt = row.expiresAt?.trim()?.takeIf { it.isNotBlank() },
                paymentExpiresAt = row.paymentExpiresAt?.trim()?.takeIf { it.isNotBlank() },
                needsRefund = row.needsRefund,
                stockDeducted = row.stockDeducted,
            )
        }
    }

    internal fun todayWibDateString(): String = wibDateStringOffset(0)

    internal fun tomorrowWibDateString(): String = wibDateStringOffset(1)

    internal fun wibDateStringOffset(daysAhead: Int): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta")).apply {
            add(Calendar.DAY_OF_YEAR, daysAhead)
        }
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Jakarta")
        }.format(cal.time)
    }

    internal fun parseStrictWibIsoDate(isoDate: String): java.util.Date? {
        val clean = isoDate.trim()
        if (!clean.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) return null
        val tz = TimeZone.getTimeZone("Asia/Jakarta")
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            isLenient = false
            timeZone = tz
        }
        return runCatching { fmt.parse(clean) }.getOrNull()
    }

    internal fun isValidPreOrderDate(isoDate: String): Boolean {
        val clean = isoDate.trim()
        if (parseStrictWibIsoDate(clean) == null) return false
        val minDate = wibDateStringOffset(1)
        val maxDate = wibDateStringOffset(30)
        return clean >= minDate && clean <= maxDate
    }

    internal fun isWeekendWib(isoDate: String): Boolean {
        val tz = TimeZone.getTimeZone("Asia/Jakarta")
        val parsed = parseStrictWibIsoDate(isoDate) ?: return false
        val cal = Calendar.getInstance(tz).apply { time = parsed }
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        return dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
    }

    internal fun daysAheadFromTodayWib(isoDate: String): Int {
        val todayMs = parseStrictWibIsoDate(todayWibDateString())?.time ?: return 0
        val targetMs = parseStrictWibIsoDate(isoDate)?.time ?: return 0
        return ((targetMs - todayMs) / 86_400_000L).toInt()
    }

    internal fun isPastPoCutoffWib(isoDate: String, cutoffHour: Int = 20): Boolean {
        val tz = TimeZone.getTimeZone("Asia/Jakarta")
        val parsed = parseStrictWibIsoDate(isoDate) ?: return true
        val cutoffCal = Calendar.getInstance(tz).apply {
            time = parsed
            add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, cutoffHour.coerceIn(12, 23))
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return System.currentTimeMillis() >= cutoffCal.timeInMillis
    }

    internal fun nextOpenSchoolDatesWib(
        count: Int = 3,
        cutoffHour: Int = 20,
        allowWeekend: Boolean = false,
    ): List<String> {
        val out = mutableListOf<String>()
        for (offset in 1..30) {
            val iso = wibDateStringOffset(offset)
            if (!allowWeekend && isWeekendWib(iso)) continue
            if (isPastPoCutoffWib(iso, cutoffHour)) continue
            out.add(iso)
            if (out.size >= count) break
        }
        return out
    }

    suspend fun fetchPoSlotAvailability(menuItemId: String): PoAvailabilityResponse? = runCatching {
        val params = mapOf("p_menu_item_id" to kotlinx.serialization.json.JsonPrimitive(menuItemId))
        client.postgrest.rpc("po_slot_availability", params).decodeAs<PoAvailabilityResponse>()
    }.getOrNull()

    /** Ringkasan inventory aktual milik penjual langsung dari database (`available = total - reserved - sold`). */
    suspend fun fetchSellerInventorySummary(): Map<String, com.jajanin.app.data.model.ProductInventoryInfo> = runCatching {
        client.postgrest.rpc("get_seller_inventory_summary")
            .decodeList<com.jajanin.app.data.model.ProductInventoryInfo>()
            .associateBy { it.menuItemId }
    }.getOrDefault(emptyMap())

    /** Ringkasan inventory katalog pembeli langsung dari database (HABIS / KUOTA_PO_HABIS / PO / TERSEDIA). */
    suspend fun fetchCatalogInventorySummary(): Map<String, com.jajanin.app.data.model.ProductInventoryInfo> = runCatching {
        client.postgrest.rpc("get_catalog_inventory_summary")
            .decodeList<com.jajanin.app.data.model.ProductInventoryInfo>()
            .associateBy { it.menuItemId }
    }.getOrDefault(emptyMap())

    /** Riwayat order pembeli yang sedang masuk (dipakai layar Pesanan pembeli). */
    suspend fun fetchMyOrders(max: Int = 20): List<AdminOrder> {
        val uid = SupabaseRepository.currentUid() ?: return emptyList()
        val rows = client.postgrest.from("orders")
            .select(orderColumns) {
                filter { eq("user_id", uid) }
                order("created_at", Order.DESCENDING)
                limit(max.toLong())
            }
            .decodeList<OrderRow>()
        return hydrate(rows)
    }

    /**
     * Ambil statistik penjualan terbanyak & paling sering dibeli dari semua pembeli lewat RPC server
     * (`top_selling_items`) agar tidak terblokir RLS `orders` per-pembeli.
     */
    suspend fun fetchTopSellingStats(limit: Int = 20): Map<String, SalesStat> = runCatching {
        val rows = client.postgrest.rpc(
            "top_selling_items",
            buildJsonObject { put("p_limit", limit) },
        ).decodeList<TopSellingRow>()
        val stats = HashMap<String, SalesStat>()
        rows.forEach { row ->
            if (row.totalQty <= 0) return@forEach
            val key = row.menuItemId?.takeIf { it.isNotBlank() } ?: row.normName.trim().lowercase()
            if (key.isNotBlank()) {
                val prev = stats[key]
                stats[key] = SalesStat(
                    totalQty = (prev?.totalQty ?: 0) + row.totalQty,
                    orderCount = (prev?.orderCount ?: 0) + row.orderCount,
                )
            }
        }
        stats
    }.getOrDefault(emptyMap())

    private suspend fun resolveBuyerNames(rows: List<OrderRow>): Map<String, String> {
        val userIds = rows.map { it.userId }.distinct()
        if (userIds.isEmpty()) return emptyMap()
        return runCatching {
            client.postgrest.from("profiles")
                .select(Columns.list("id", "display_name", "email")) {
                    filter { isIn("id", userIds.map { id -> "\"$id\"" }) }
                }
                .decodeList<ProfileRow>()
                .associate { profile ->
                    profile.id to (
                        profile.displayName?.takeIf { it.isNotBlank() }
                            ?: profile.email?.substringBefore('@')
                            ?: "Pembeli"
                        )
                }
        }.getOrElse { emptyMap() }
    }

    /** Awal hari WIB (Asia/Jakarta) dalam format ISO-8601 UTC; tanpa '+' agar aman di query string. */
    private fun todayStartIso(): String {
        val wibMidnight = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta")).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return format.format(wibMidnight.time)
    }

    /**
     * Jam tampil (HH:mm waktu perangkat) dari timestamp ISO PostgREST.
     * Bagian tanggal dibaca sebagai UTC karena kolom timestamptz disimpan UTC;
     * hasil akhir diformat dengan zona perangkat. Dipanggil sekali saat fetch,
     * bukan tiap frame, karena SimpleDateFormat tidak thread-safe.
     */
    private fun formatOrderTime(createdAt: String): String {
        val parsed = runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(createdAt.take(19))
        }.getOrNull()
        if (parsed != null) return SimpleDateFormat("HH:mm", Locale.US).format(parsed)
        return createdAt.substringAfter('T', "").take(5)
    }
}

internal fun formatShortIdDate(isoDate: String): String {
    val parsed = OrderRepository.parseStrictWibIsoDate(isoDate.take(10)) ?: return isoDate.take(10)
    return SimpleDateFormat("d MMM", Locale("id", "ID")).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }.format(parsed)
}

internal fun formatCalendarShortChip(isoDate: String): String {
    val parsed = OrderRepository.parseStrictWibIsoDate(isoDate.take(10)) ?: return isoDate.take(10)
    return SimpleDateFormat("EEE, d MMM", Locale("id", "ID")).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }.format(parsed)
}

internal fun formatCalendarFullIdDate(isoDate: String): String {
    val parsed = OrderRepository.parseStrictWibIsoDate(isoDate.take(10)) ?: return isoDate.take(10)
    return SimpleDateFormat("EEEE, d MMM yyyy", Locale("id", "ID")).apply {
        timeZone = TimeZone.getTimeZone("Asia/Jakarta")
    }.format(parsed)
}

internal fun sellerPoAdvanceBlockReason(order: AdminOrder, nextStatus: String): String? {
    val target = nextStatus.lowercase()
    if (order.paymentMethod.equals("qris", ignoreCase = true)
        && target in setOf(STATUS_CONFIRMED, STATUS_PREPARING, STATUS_PROCESSING_LEGACY, STATUS_READY, STATUS_COMPLETED)
        && !order.paymentStatus.equals("paid", ignoreCase = true)
    ) {
        return "Menunggu pembayaran Midtrans lunas otomatis sebelum menerima pesanan."
    }
    if (target == STATUS_COMPLETED && !order.paymentStatus.equals("paid", ignoreCase = true)) {
        return "Tandai pesanan lunas terlebih dahulu sebelum menyelesaikan pesanan."
    }
    if (!order.isPreOrder) return null
    if (target !in setOf(STATUS_PREPARING, STATUS_PROCESSING_LEGACY, STATUS_READY, STATUS_COMPLETED)) return null
    val today = OrderRepository.todayWibDateString()
    if (order.pickupDate.isNotBlank() && order.pickupDate > today) {
        return "Pesanan PO untuk ${formatCalendarShortChip(order.pickupDate)} baru bisa disiapkan pada Hari-H."
    }
    return null
}

internal fun sellerCanCancelOrder(order: AdminOrder): Boolean {
    if (com.jajanin.app.core.ui.isTerminalStatus(order.status)) return false
    if (order.status.equals(STATUS_READY, ignoreCase = true)) return false
    val pay = order.paymentStatus.lowercase()
    if (pay == "paid") return false
    val isQris = order.paymentMethod.equals("qris", ignoreCase = true)
    if (isQris && (pay == "waiting_verification" || pay == "rejected" || order.paymentProofUrl.isNotBlank())) {
        return false
    }
    return true
}

/**
 * Pembeli dapat membatalkan pesanan selama berstatus pending, belum dibayar lunas,
 * dan belum melewati batas waktu pembayaran.
 */
internal fun buyerCanCancelOrder(order: AdminOrder, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (!order.status.equals(STATUS_PENDING, ignoreCase = true)) return false
    val pay = order.paymentStatus.lowercase()
    if (pay == "paid" || pay == "waiting_verification") return false
    if (order.paymentMethod.equals("qris", ignoreCase = true) && order.paymentProofUrl.isNotBlank()) return false
    val rem = remainingPaymentSeconds(order.effectiveDeadlineIso, nowMs)
    if (rem != null && rem <= 0L) return false
    return true
}

/** Pembeli hanya boleh membayar pesanan pending Midtrans yang belum lunas dan belum kedaluwarsa. */
internal fun buyerCanPayOrder(order: AdminOrder, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (!order.status.equals(STATUS_PENDING, ignoreCase = true)) return false
    if (!order.paymentMethod.equals("qris", ignoreCase = true)) return false
    val pay = order.paymentStatus.lowercase()
    if (pay == "paid") return false
    val rem = remainingPaymentSeconds(order.effectiveDeadlineIso, nowMs)
    if (rem != null && rem <= 0L) return false
    return true
}

/** Parse timestamp ISO-8601 Postgres (UTC / +00:00 / Z) ke epoch millis. */
internal fun parseIsoInstantMillis(raw: String?): Long? {
    val s = raw?.trim()?.takeIf { it.length >= 19 } ?: return null
    val base = s.substring(0, 19) // yyyy-MM-dd'T'HH:mm:ss
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(base)?.time
    }.getOrNull()
}

/** Durasi default batas waktu pembayaran Midtrans (menit) & ambang warna mendesak (detik). */
internal const val PAYMENT_EXPIRY_MINUTES = 5L
internal const val PAYMENT_URGENT_THRESHOLD_SECONDS = 60L

/** Sisa detik batas waktu pembayaran (<= 0 jika sudah lewat deadline), atau null bila tidak ada batas waktu. */
internal fun remainingPaymentSeconds(expiresAtIso: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val expMs = parseIsoInstantMillis(expiresAtIso) ?: return null
    return ((expMs - nowMs) / 1000L)
}

internal fun formatCountdownMmSs(seconds: Long): String {
    if (seconds <= 0L) return "00:00"
    val h = seconds / 3600L
    val m = (seconds % 3600L) / 60L
    val s = seconds % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
