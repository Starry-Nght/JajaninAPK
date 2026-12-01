 package com.jajanin.app.feature.seller

import com.jajanin.app.MainActivity
import com.jajanin.app.feature.buyer.*
import com.jajanin.app.feature.seller.*
import com.jajanin.app.feature.developer.*
import com.jajanin.app.feature.chat.openConversationById
import com.jajanin.app.feature.chat.startChatObserver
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
import android.widget.Toast
import com.jajanin.app.core.constants.LOCATION_OPTIONS
import com.jajanin.app.core.constants.STATUS_CANCELLED
import com.jajanin.app.core.constants.STATUS_COMPLETED
import com.jajanin.app.core.constants.STATUS_CONFIRMED
import com.jajanin.app.core.constants.STATUS_PENDING
import com.jajanin.app.core.constants.STATUS_PREPARING
import com.jajanin.app.core.constants.STATUS_READY
import com.jajanin.app.core.navigation.Screen
import com.jajanin.app.core.ui.ProductImageCache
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
import com.jajanin.app.feature.buyer.store_discovery.SELLER_STORE_CATEGORIES
import com.jajanin.app.feature.buyer.store_discovery.StoreDiscoveryRepository
import com.jajanin.app.feature.buyer.store_discovery.StoreSearchViewModel
import com.jajanin.app.notifications.NotificationHelper
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.realtime.PostgresAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import com.jajanin.app.R

internal fun MainActivity.showProductForm() {
    val self = this
    if (!SupabaseRepository.hasSession()) {
        Toast.makeText(this, "Masuk sebagai penjual untuk menambah produk.", Toast.LENGTH_LONG).show()
        return
    }
    authScope.launch {
        val stallId = OrderRepository.sellerStallId()
        if (stallId == null) {
            Toast.makeText(self, "Lengkapi nama warung dulu.", Toast.LENGTH_LONG).show()
            ensureSellerStallName { openProductForm(null) }
            return@launch
        }
        openProductForm(null)
    }
}

internal fun MainActivity.showProductEditForm(productId: String) {
    val product = ui.sellerProducts.firstOrNull { it.id == productId }
    if (product == null) {
        Toast.makeText(this, "Produk belum termuat. Coba muat ulang daftar produk.", Toast.LENGTH_SHORT).show()
        refreshSellerProducts()
        return
    }
    openProductForm(product)
}

private const val PREFS_SELLER_ROOMS = "jajanin_recent_rooms"

internal fun MainActivity.loadRecentSellerRooms(): List<String> {
    val uid = SupabaseRepository.currentUid().orEmpty()
    val prefs = getSharedPreferences(PREFS_SELLER_ROOMS, Context.MODE_PRIVATE)
    val raw = prefs.getString("rooms:$uid", "").orEmpty()
    val list = raw.split("||").map { it.trim() }.filter { it.isNotBlank() }.distinct().take(4)
    ui.recentSellerRooms = list
    return list
}

internal fun MainActivity.recordRecentSellerRoom(room: String) {
    val clean = room.trim()
    if (clean.isBlank()) return
    val uid = SupabaseRepository.currentUid().orEmpty()
    val updated = (listOf(clean) + loadRecentSellerRooms())
        .distinctBy { it.lowercase() }
        .take(4)
    ui.recentSellerRooms = updated
    getSharedPreferences(PREFS_SELLER_ROOMS, Context.MODE_PRIVATE)
        .edit()
        .putString("rooms:$uid", updated.joinToString("||"))
        .apply()
}

/** Buka halaman form produk (geser, bukan dialog). */
internal fun MainActivity.showSellerProductPoDatePicker() {
    val wibTz = java.util.TimeZone.getTimeZone("Asia/Jakarta")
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
    val curCal = java.util.Calendar.getInstance(wibTz).apply { timeInMillis = minCal.timeInMillis }
    val lastSelected = ui.productPoDates.filter { OrderRepository.isValidPreOrderDate(it) }.sorted().lastOrNull()
    if (lastSelected != null) {
        runCatching {
            java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                timeZone = wibTz
            }.parse(lastSelected)
        }.getOrNull()?.let { parsed ->
            if (parsed.time in minCal.timeInMillis..maxCal.timeInMillis) {
                curCal.time = parsed
            }
        }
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
            if (!OrderRepository.isValidPreOrderDate(picked)) {
                Toast.makeText(this, "Pilih tanggal antara besok sampai 30 hari ke depan.", Toast.LENGTH_SHORT).show()
                return@DatePickerDialog
            }
            if (OrderRepository.isWeekendWib(picked)) {
                Toast.makeText(this, "Pre-Order hanya tersedia pada hari sekolah (Senin–Jumat).", Toast.LENGTH_LONG).show()
                return@DatePickerDialog
            }
            if (picked in ui.productPoDates) {
                ui.productPoDates.remove(picked)
                Toast.makeText(this, "Tanggal ${com.jajanin.app.data.repository.formatCalendarShortChip(picked)} dihapus.", Toast.LENGTH_SHORT).show()
            } else if (ui.productPoDates.size >= 14) {
                Toast.makeText(this, "Maksimal 14 tanggal PO per produk.", Toast.LENGTH_SHORT).show()
            } else {
                ui.productPoDates.add(picked)
                Toast.makeText(this, "Tanggal PO ditambahkan: ${com.jajanin.app.data.repository.formatCalendarShortChip(picked)}", Toast.LENGTH_SHORT).show()
            }
            ui.invalidate()
            productFormOverlay.syncAsyncState()
        },
        curCal.get(java.util.Calendar.YEAR),
        curCal.get(java.util.Calendar.MONTH),
        curCal.get(java.util.Calendar.DAY_OF_MONTH),
    )
    picker.datePicker.minDate = minCal.timeInMillis
    picker.datePicker.maxDate = maxCal.timeInMillis
    picker.setTitle("Pilih Tanggal Pre-Order")
    picker.show()
}

internal fun MainActivity.openProductForm(existing: ProductRow?) {
    if (ui.myAccountStatus == "suspended") {
        Toast.makeText(this, "Akun ditangguhkan. Kamu tidak bisa mengelola produk.", Toast.LENGTH_LONG).show()
        return
    }
    productImageUploadJob?.cancel()
    productImageUploadJob = null
    productFormSessionId++
    ui.productImageUploading = false
    val recent = loadRecentSellerRooms()
    val fallbackRoom = recent.firstOrNull() ?: ui.myStallRoom
    if (existing != null) {
        ui.productEditId = existing.id
        ui.productName = existing.name
        ui.productDescription = existing.description
        ui.productCategory = normalizeCategory(existing.category)
        ui.productPrice = existing.priceIdr.toString()
        ui.productStock = existing.stock?.toString().orEmpty()
        ui.productImageUrls = existing.allImageUrls.toMutableList()
        ui.productImageUrl = ui.productImageUrls.firstOrNull().orEmpty()
        ui.productIngredients = existing.cleanIngredients
        ui.productRoom = existing.pickupRoom.ifBlank { fallbackRoom }
        ui.productAvailable = existing.available
        ui.productOrderSchedule = existing.orderSchedule
        ui.productPickupSessions = LinkedHashSet(existing.parsedPickupSessions)
        ui.productPoDates = LinkedHashSet(existing.parsedPoDates)
        ui.productPoCutoffHour = existing.poCutoffHour.coerceIn(12, 23)
        ui.productPoDailyQuota = existing.poDailyQuota?.toString().orEmpty()
        ui.productPoRequireQris = existing.poRequireQris
        ui.productVariantSections = existing.activeVariantSections
            .map { com.jajanin.app.data.model.ProductVariantSection(it.name, it.options.toList()) }
            .toMutableList()
            .ifEmpty { mutableListOf(com.jajanin.app.data.model.ProductVariantSection("Rasa", emptyList())) }
    } else {
        ui.productEditId = null
        ui.productName = ""
        ui.productDescription = ""
        ui.productCategory = "Food"
        ui.productPrice = ""
        ui.productStock = ""
        ui.productImageUrls = mutableListOf()
        ui.productImageUrl = ""
        ui.productIngredients = ""
        ui.productRoom = fallbackRoom
        ui.productAvailable = true
        ui.productOrderSchedule = "both"
        ui.productPickupSessions = linkedSetOf("Istirahat 1", "Istirahat 2", "Pulang")
        ui.productPoDates = linkedSetOf()
        ui.productPoCutoffHour = 20
        ui.productPoDailyQuota = ""
        ui.productPoRequireQris = false
        ui.productVariantSections = mutableListOf(
            com.jajanin.app.data.model.ProductVariantSection("Rasa", emptyList())
        )
    }
    ui.productSaving = false
    ui.productError = ""
    ui.go(Screen.PRODUCT_FORM)
}

/** Input satu baris form produk lewat dialog fokus (judul + keyboard sesuai). */
internal fun MainActivity.showProductTextField(field: String) {
    // title, hint, initial, numeric, maxLen, multiline
    val spec = when (field) {
        "harga" -> arrayOf("Harga", "cth. 12000", ui.productPrice, "1", "8", "0")
        "stok" -> arrayOf("Stok Produk (Wajib 1–100)", "Isi stok antara 1 sampai 100", ui.productStock, "1", "3", "0")
        "po_quota" -> arrayOf("Kuota PO per Tanggal", "cth. 15 (kosongkan = tanpa batas)", ui.productPoDailyQuota, "1", "3", "0")
        "deskripsi" -> arrayOf("Deskripsi", "Singkat saja", ui.productDescription, "0", "200", "1")
        "bahan" -> arrayOf("Bahan", "Opsional", ui.productIngredients, "0", "120", "1")
        "ruangan" -> arrayOf("Ambil di Kelas / Ruangan", "cth. Kelas XII RPL 1 / Kantin Utama", ui.productRoom, "0", "45", "0")
        else -> arrayOf("Nama produk", "cth. Nasi goreng", ui.productName, "0", "60", "0")
    }
    val title = spec[0]
    val hintText = spec[1]
    val initial = spec[2]
    val numeric = spec[3] == "1"
    val multiline = spec[5] == "1"
    val input = EditText(this).apply {
        setSingleLine(!multiline)
        if (multiline) {
            minLines = 2
            gravity = android.view.Gravity.TOP
        }
        if (numeric) inputType = android.text.InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(android.text.InputFilter.LengthFilter(spec[4].toInt()))
        setText(initial)
        setSelection(initial.length)
        hint = hintText
    }
    android.app.AlertDialog.Builder(this).setTitle(title)
        .setView(input)
        .setPositiveButton("OK") { _, _ ->
            val value = input.text.toString().trim()
            when (field) {
                "harga" -> ui.productPrice = value.filter(Char::isDigit)
                "stok" -> ui.productStock = value.filter(Char::isDigit)
                "po_quota" -> ui.productPoDailyQuota = value.filter(Char::isDigit)
                "deskripsi" -> ui.productDescription = value
                "bahan" -> ui.productIngredients = value
                "ruangan" -> ui.productRoom = value
                else -> ui.productName = value
            }
            ui.productError = ""
            ui.invalidate()
        }
        .setNegativeButton("Batal", null)
        .show()
    input.requestFocus()
    input.post {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }
}

/** Pilih kategori lewat opsi bertema. */
internal fun MainActivity.showProductCategoryPicker() {
    val choices = listOf("Food", "Drinks")
    showThemedOptions("Kategori", choices, choices.indexOf(ui.productCategory).coerceAtLeast(0)) { which ->
        ui.productCategory = choices[which]
        ui.invalidate()
    }
}

/** Saklar tampil di etalase dari halaman form. */
internal fun MainActivity.toggleProductFormAvailable() {
    ui.productAvailable = !ui.productAvailable
    ui.invalidate()
}

/** Tambah section varian baru pada form produk (maks 5 section, mis. Rasa, Topping, Ukuran). */
internal fun MainActivity.showAddVariantSectionDialog() {
    if (ui.productVariantSections.size >= 5) {
        Toast.makeText(this, "Maksimal 5 section varian per produk.", Toast.LENGTH_SHORT).show()
        return
    }
    val input = EditText(this).apply {
        hint = "cth. Rasa, Topping, Level Pedas, Ukuran"
        setSingleLine(true)
        filters = arrayOf(android.text.InputFilter.LengthFilter(40))
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 20, 48, 8)
        addView(input)
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Tambah Section Varian")
        .setMessage("Beri nama section pilihan untuk pembeli (mis. Rasa atau Topping).")
        .setView(box)
        .setPositiveButton("Tambah") { _, _ ->
            val clean = input.text.toString().trim().replace("||", " ")
            if (clean.isBlank()) {
                Toast.makeText(this, "Nama section wajib diisi.", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            ui.productVariantSections.add(
                com.jajanin.app.data.model.ProductVariantSection(clean, emptyList())
            )
            ui.invalidate()
        }
        .setNegativeButton("Batal", null)
        .show()
}

/** Ubah nama section varian (mis. "Rasa" -> "Level Pedas" / "Topping"). */
internal fun MainActivity.showRenameVariantSectionDialog(index: Int) {
    val cur = ui.productVariantSections.getOrNull(index) ?: return
    val input = EditText(this).apply {
        hint = "Nama section (cth. Rasa, Ukuran, Topping)"
        setSingleLine(true)
        setText(cur.name)
        setSelection(cur.name.length)
        filters = arrayOf(android.text.InputFilter.LengthFilter(40))
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 20, 48, 8)
        addView(input)
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Ubah Nama Section")
        .setView(box)
        .setPositiveButton("Simpan") { _, _ ->
            val clean = input.text.toString().trim().replace("||", " ")
            if (clean.isBlank()) {
                Toast.makeText(this, "Nama section tidak boleh kosong.", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            ui.productVariantSections[index] = cur.copy(name = clean)
            ui.invalidate()
        }
        .setNegativeButton("Batal", null)
        .show()
}

internal fun MainActivity.removeVariantSection(index: Int) {
    if (index !in ui.productVariantSections.indices) return
    val removed = ui.productVariantSections.removeAt(index)
    Toast.makeText(this, "Section ${removed.cleanName} dihapus.", Toast.LENGTH_SHORT).show()
    ui.invalidate()
}

/** Tambah satu atau beberapa pilihan sekaligus (pisahkan koma) ke dalam sebuah section varian. */
internal fun MainActivity.showAddVariantOptionDialog(sectionIndex: Int) {
    val cur = ui.productVariantSections.getOrNull(sectionIndex) ?: return
    if (cur.options.size >= 12) {
        Toast.makeText(this, "Maksimal 12 pilihan per section.", Toast.LENGTH_SHORT).show()
        return
    }
    val input = EditText(this).apply {
        hint = "cth. Cokelat, Stroberi, Matcha"
        minLines = 1
        maxLines = 3
        filters = arrayOf(android.text.InputFilter.LengthFilter(200))
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 20, 48, 8)
        addView(input)
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Tambah Pilihan ${cur.cleanName}")
        .setMessage("Tulis satu pilihan, atau pisahkan dengan koma untuk menambah beberapa sekaligus (cth. Cokelat, Stroberi, Vanilla).")
        .setView(box)
        .setPositiveButton("Tambah") { _, _ ->
            val newOpts = input.text.toString()
                .split(',', '\n')
                .map { it.trim().replace("||", " ").take(40) }
                .filter { it.isNotBlank() }
            if (newOpts.isEmpty()) {
                Toast.makeText(this, "Isi minimal 1 pilihan.", Toast.LENGTH_SHORT).show()
                return@setPositiveButton
            }
            val merged = (cur.options + newOpts)
                .distinctBy { it.lowercase() }
                .take(12)
            ui.productVariantSections[sectionIndex] = cur.copy(options = merged)
            ui.invalidate()
        }
        .setNegativeButton("Batal", null)
        .show()
}

internal fun MainActivity.removeVariantOption(sectionIndex: Int, optionIndex: Int) {
    val cur = ui.productVariantSections.getOrNull(sectionIndex) ?: return
    if (optionIndex !in cur.options.indices) return
    val nextOpts = cur.options.toMutableList().apply { removeAt(optionIndex) }
    ui.productVariantSections[sectionIndex] = cur.copy(options = nextOpts)
    ui.invalidate()
}

/** Validasi + simpan dari halaman form (error tampil inline). */
internal fun MainActivity.saveProductForm() {
    if (ui.productSaving) return
    if (ui.myAccountStatus == "suspended") {
        ui.productError = "Akun ditangguhkan. Kamu tidak bisa menyimpan produk."
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_LONG).show()
        return
    }
    if (ui.productImageUploading) {
        ui.productError = "Tunggu gambar selesai diunggah."
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_SHORT).show()
        return
    }
    val cleanName = ui.productName.trim()
    val priceValue = ui.productPrice.filter(Char::isDigit).toIntOrNull()
    val stockText = ui.productStock.trim()
    val stockValue = stockText.filter(Char::isDigit).toIntOrNull()
    val poQuotaText = ui.productPoDailyQuota.trim()
    val poQuotaValue = poQuotaText.filter(Char::isDigit).toIntOrNull()
    val invalidPoQuota = ui.productOrderSchedule != "same_day" &&
        poQuotaText.isNotBlank() &&
        (poQuotaValue == null || poQuotaValue !in 1..100)
    ui.productError = when {
        cleanName.length < 2 -> "Nama produk minimal 2 karakter."
        ui.productRoom.isBlank() -> "Kelas / ruangan pengambilan (Ambil di Kelas / Ruangan) wajib diisi."
        priceValue == null || priceValue < 500 -> "Harga minimal Rp 500."
        priceValue > 10_000_000 -> "Harga maksimal Rp 10.000.000."
        stockText.isBlank() || stockValue == null ->
            "Stok wajib diisi antara 1 sampai 100 sebelum menjual produk."
        stockValue !in 1..100 ->
            "Stok produk wajib antara 1 sampai 100 porsi."
        invalidPoQuota ->
            "Kuota PO harian harus antara 1 sampai 100 (atau kosongkan)."
        else -> ""
    }
    if (ui.productError.isNotBlank()) {
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_SHORT).show()
        return
    }
    ui.productSaving = true
    ui.invalidate()
    productFormOverlay.syncAsyncState()
    saveProduct(null)
}

internal fun MainActivity.pickProductImage() {
    val maxPhotos = com.jajanin.app.data.model.MAX_PRODUCT_IMAGES
    if (ui.productImageUrls.size >= maxPhotos) {
        Toast.makeText(this, "Maksimal $maxPhotos foto per produk.", Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }
    startActivityForResult(intent, REQUEST_PRODUCT_IMAGE)
}

/** Upload satu atau beberapa foto produk (maks 5 total) ke Storage publik lalu simpan URL-nya. */
internal fun MainActivity.uploadProductImage(uri: android.net.Uri) = uploadProductImages(listOf(uri))

internal fun MainActivity.uploadProductImages(uris: List<android.net.Uri>) {
    val self = this
    val maxPhotos = com.jajanin.app.data.model.MAX_PRODUCT_IMAGES
    val remaining = (maxPhotos - ui.productImageUrls.size).coerceAtLeast(0)
    if (remaining <= 0) {
        Toast.makeText(this, "Maksimal $maxPhotos foto per produk.", Toast.LENGTH_SHORT).show()
        return
    }
    val batch = uris.take(remaining)
    if (uris.size > remaining) {
        Toast.makeText(
            this,
            "Maksimal $maxPhotos foto per produk. Hanya $remaining foto pertama yang diunggah.",
            Toast.LENGTH_LONG,
        ).show()
    }
    val sessionId = productFormSessionId
    productImageUploadJob?.cancel()
    ui.productImageUploading = true
    ui.invalidate()
    productFormOverlay.syncAsyncState()
    productImageUploadJob = authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        var uploadedCount = 0
        var lastError: Throwable? = null
        try {
            // Pastikan sesi & access token sudah segar sebelum mengunggah batch foto.
            SupabaseRepository.requireFreshSessionAuth()
            for (uri in batch) {
                ensureActive()
                try {
                    val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("Gambar tidak bisa dibaca.")
                    // Kecilkan dulu di HP (maks 1280px, JPEG q82): upload 10-50x
                    // lebih ringan daripada foto mentah, jarang gagal/timeout.
                    val bytes = compressForUpload(raw)
                    require(bytes.size <= 5 * 1024 * 1024) { "Ukuran gambar maksimal 5MB." }
                    val publicUrl = SupabaseRepository.uploadStorageObject(
                        bucket = "product-images",
                        pathBuilder = { uid -> "$uid/${java.util.UUID.randomUUID()}.jpg" },
                        bytes = bytes,
                    )
                    uploadedCount++
                    launch(kotlinx.coroutines.Dispatchers.Main) {
                        if (sessionId != productFormSessionId) return@launch
                        if (ui.productImageUrls.size < maxPhotos && publicUrl !in ui.productImageUrls) {
                            ui.productImageUrls.add(publicUrl)
                        }
                        ui.productImageUrl = ui.productImageUrls.firstOrNull().orEmpty()
                        ui.invalidate()
                        productFormOverlay.syncAsyncState()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = e
        } finally {
            launch(kotlinx.coroutines.Dispatchers.Main) {
                if (sessionId != productFormSessionId) return@launch
                ui.productImageUploading = false
                ui.productImageUrl = ui.productImageUrls.firstOrNull().orEmpty()
                ui.invalidate()
                productFormOverlay.syncAsyncState()
                when {
                    uploadedCount > 0 && lastError == null -> {
                        val msg = if (uploadedCount == 1) "Foto terunggah." else "$uploadedCount foto terunggah."
                        Toast.makeText(self, msg, Toast.LENGTH_SHORT).show()
                    }
                    uploadedCount > 0 && lastError != null -> {
                        Toast.makeText(self, "$uploadedCount foto terunggah, sebagian gagal.", Toast.LENGTH_LONG).show()
                    }
                    lastError != null -> {
                        Toast.makeText(self, SupabaseRepository.errorMessage(lastError!!), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}

/**
 * Decode secukupnya (sisi terpanjang [maxEdge]) + putar sesuai EXIF +
 * kompres JPEG. Foto 12MP (~4-8MB) jadi ~150-400KB tanpa beda kasat mata
 * di ubin menu. Gagal decode = kembalikan bytes asli.
 */
internal fun MainActivity.compressForUpload(raw: ByteArray, maxEdge: Int = 1280, quality: Int = 82): ByteArray {
    return runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return raw
        var sample = 1
        while (w / sample > maxEdge || h / sample > maxEdge) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            ?: return raw
        val edge = maxOf(bmp.width, bmp.height)
        if (edge > maxEdge) {
            val scale = maxEdge.toFloat() / edge
            val scaled = android.graphics.Bitmap.createScaledBitmap(
                bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1), true,
            )
            if (scaled != bmp) bmp.recycle()
            bmp = scaled
        }
        val oriented = applyExifOrientation(raw, bmp)
        val out = java.io.ByteArrayOutputStream()
        oriented.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
        if (oriented != bmp) oriented.recycle()
        bmp.recycle()
        out.toByteArray().takeIf { it.isNotEmpty() } ?: raw
    }.getOrDefault(raw)
}

/** Putar bitmap sesuai tag EXIF Orientation (foto kamera sering miring). */
internal fun MainActivity.applyExifOrientation(raw: ByteArray, bmp: android.graphics.Bitmap): android.graphics.Bitmap {
    val orientation = runCatching {
        android.media.ExifInterface(java.io.ByteArrayInputStream(raw))
            .getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL,
            )
    }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
    val matrix = android.graphics.Matrix()
    when (orientation) {
        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return bmp
    }
    return runCatching {
        android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
    }.getOrDefault(bmp)
}

internal fun MainActivity.loadProductImage(url: String) {
    if (ProductImageCache.images.containsKey(url) || !ProductImageCache.inFlight.add(url)) return
    authScope.launch(Dispatchers.IO) {
        try {
            val bitmap = runCatching {
                val connection = java.net.URL(url).openConnection().apply { connectTimeout = 6000; readTimeout = 6000 }
                val raw = connection.getInputStream().use { it.readBytes() }
                // Decode tanpa mengubah rasio asli hingga 1280px agar galeri penuh Detail Produk tetap tajam.
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
                    ?: return@runCatching null
                val oriented = applyExifOrientation(raw, decoded)
                if (oriented != decoded) decoded.recycle()
                oriented
            }.getOrNull()
            if (bitmap != null) {
                ProductImageCache.images[url] = bitmap
                launch(Dispatchers.Main) {
                    ui.invalidate()
                    productFormOverlay.syncAsyncState()
                }
            }
        } finally {
            ProductImageCache.inFlight.remove(url)
        }
    }
}

internal fun MainActivity.saveProduct(dialog: Dialog? = null) {
    val self = this
    if (ui.myAccountStatus == "suspended") {
        ui.productError = "Akun ditangguhkan. Kamu tidak bisa menyimpan produk."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_LONG).show()
        return
    }
    if (ui.productImageUploading) {
        ui.productError = "Tunggu gambar selesai diunggah."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        return
    }
    val cleanName = ui.productName.trim()
    val cleanDesc = ui.productDescription.trim()
    val price = ui.productPrice.filter(Char::isDigit).toIntOrNull()
    val stock = ui.productStock.filter(Char::isDigit).toIntOrNull()
    val rawPoQuota = ui.productPoDailyQuota.trim()
    val poDailyQuota = if (ui.productOrderSchedule == "same_day" || rawPoQuota.isBlank()) {
        null
    } else {
        rawPoQuota.filter(Char::isDigit).toIntOrNull()
    }
    if (cleanName.length < 2) {
        ui.productError = "Nama produk minimal 2 karakter."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        return
    }
    if (price == null || price !in 500..10_000_000) {
        ui.productError = "Harga wajib antara Rp 500 sampai Rp 10.000.000."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        return
    }
    if (stock == null || stock !in 1..100) {
        ui.productError = "Stok wajib diisi antara 1 sampai 100 sebelum menjual produk."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_LONG).show()
        return
    }
    if (ui.productOrderSchedule != "same_day" && rawPoQuota.isNotBlank() && (poDailyQuota == null || poDailyQuota !in 1..100)) {
        ui.productError = "Kuota PO harian harus antara 1 sampai 100 (atau kosongkan)."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_LONG).show()
        return
    }
    val validPoDates = ui.productPoDates.filter {
        OrderRepository.isValidPreOrderDate(it) && !OrderRepository.isWeekendWib(it)
    }.sorted()
    if (ui.productOrderSchedule == "next_day" && validPoDates.isEmpty()) {
        ui.productError = "Menu khusus Pre-Order wajib memilih minimal 1 tanggal kalender PO (Senin–Jumat)."
        ui.productSaving = false
        ui.invalidate()
        productFormOverlay.syncAsyncState()
        Toast.makeText(this, ui.productError, Toast.LENGTH_LONG).show()
        return
    }
    authScope.launch {
        try {
            val cleanUrls = buildList {
                ui.productImageUrls.forEach { raw ->
                    val u = raw.trim()
                    if (u.startsWith("https://") && u !in this) add(u)
                }
                val single = ui.productImageUrl.trim()
                if (single.startsWith("https://") && single !in this) add(0, single)
            }.take(com.jajanin.app.data.model.MAX_PRODUCT_IMAGES)
            val imageUrl = cleanUrls.firstOrNull()
            val cleanRoom = ui.productRoom.trim()
            val packedIngredients = com.jajanin.app.data.model.packRoomAndIngredients(cleanRoom, ui.productIngredients)
            val draft = ProductDraft(
                name = cleanName,
                description = cleanDesc,
                category = ui.productCategory,
                priceIdr = price,
                imageUrl = imageUrl,
                imageUrls = cleanUrls,
                stock = stock,
                ingredients = packedIngredients,
                available = ui.productAvailable,
                orderSchedule = ui.productOrderSchedule,
                pickupSessions = ui.productPickupSessions.joinToString(",").ifBlank { "Istirahat 1,Istirahat 2,Pulang" },
                poDates = if (ui.productOrderSchedule == "same_day") "" else validPoDates.joinToString(","),
                poCutoffHour = ui.productPoCutoffHour.coerceIn(12, 23),
                poDailyQuota = if (ui.productOrderSchedule == "same_day") null else poDailyQuota,
                poRequireQris = if (ui.productOrderSchedule == "same_day") false else ui.productPoRequireQris,
                poAllowWeekend = false,
                variantSections = ui.productVariantSections.toList(),
            )
            val editingId = ui.productEditId
            if (editingId == null) {
                OrderRepository.createProduct(draft)
            } else {
                OrderRepository.updateProduct(editingId, draft)
                ui.productEditId = null
            }
            if (cleanRoom.isNotBlank()) {
                recordRecentSellerRoom(cleanRoom)
                if (ui.myStallRoom.isBlank()) {
                    ui.myStallRoom = cleanRoom
                    val stallId = ui.myStallId ?: OrderRepository.sellerStallId()
                    if (!stallId.isNullOrBlank()) {
                        runCatching { OrderRepository.updateStallLocation(stallId, cleanRoom) }
                    }
                }
            }
            dialog?.dismiss()
            ui.productSaving = false
            ui.productError = ""
            refreshProducts()
            refreshSellerProducts()
            Toast.makeText(self, "Produk berhasil disimpan.", Toast.LENGTH_SHORT).show()
            if (dialog == null && ui.currentScreen == Screen.PRODUCT_FORM) ui.goBack()
        } catch (error: Throwable) {
            ui.productSaving = false
            ui.productError = SupabaseRepository.errorMessage(error)
            ui.invalidate()
            productFormOverlay.syncAsyncState()
            Toast.makeText(self, ui.productError, Toast.LENGTH_LONG).show()
        }
    }
}

/** Konfirmasi lalu hapus produk milik penjual. */
internal fun MainActivity.confirmDeleteProduct(productId: String) {
    val self = this
    if (ui.productSaving) return
    // Jangan bergantung pada sellerProducts: daftar bisa sedang dimuat ulang
    // atau form dibuka dari alur lain. Tetap konfirmasi walau nama belum ada.
    val product = ui.sellerProducts.firstOrNull { it.id == productId }
    val label = product?.name?.let { "\"$it\"" } ?: "Produk ini"
    showThemedInfo(
        title = "Hapus produk?",
        message = "$label akan dihapus permanen dan tidak lagi tampil di beranda pembeli.",
        posLabel = "Hapus",
        destructivePos = true,
        onPos = {
            if (ui.productSaving) return@showThemedInfo
            ui.productSaving = true
            ui.invalidate()
            productFormOverlay.syncAsyncState()
            authScope.launch {
                try {
                    OrderRepository.deleteProduct(productId)
                    // Optimis: hilangkan dari kedua daftar sebelum refresh server.
                    ui.sellerProducts = ui.sellerProducts.filterNot { it.id == productId }
                    ui.products = ui.products.filterNot { it.id == productId }
                    if (ui.productEditId == productId) ui.productEditId = null
                    ui.invalidate()
                    refreshProducts()
                    refreshSellerProducts()
                    Toast.makeText(self, "Produk dihapus.", Toast.LENGTH_SHORT).show()
                    if (ui.currentScreen == Screen.PRODUCT_FORM) ui.goBack()
                } catch (error: Throwable) {
                    val errStr = SupabaseRepository.errorMessage(error)
                    showThemedInfo(
                        title = "Gagal menghapus",
                        message = errStr,
                        posLabel = "Mengerti",
                    )
                    refreshSellerProducts()
                } finally {
                    ui.productSaving = false
                    ui.invalidate()
                    productFormOverlay.syncAsyncState()
                }
            }
        },
        negLabel = "Batal",
    )
}

internal fun MainActivity.refreshSellerProducts() {
    val self = this
    authScope.launch {
        runCatching { OrderRepository.fetchSellerProducts() }
            .onSuccess { products ->
                ui.sellerProducts = products
                val inv = OrderRepository.fetchSellerInventorySummary()
                if (inv.isNotEmpty() || products.isEmpty()) {
                    ui.sellerInventory = inv
                }
                ui.invalidate()
            }
            .onFailure { error -> Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show() }
    }
}

internal fun MainActivity.toggleProductAvailability(productId: String) {
    val self = this
    if (!togglingProductIds.add(productId)) return
    val product = ui.sellerProducts.firstOrNull { it.id == productId }
    if (product == null) {
        togglingProductIds.remove(productId)
        return
    }
    val optimistic = !product.available
    if (optimistic && (product.stock == null || product.stock !in 1..100)) {
        togglingProductIds.remove(productId)
        Toast.makeText(self, "Isi stok antara 1 sampai 100 terlebih dahulu sebelum menjual produk.", Toast.LENGTH_LONG).show()
        openProductForm(product.copy(available = true))
        return
    }
    // Optimis: pill "Aktif/Mati" langsung berpindah; server mengonfirmasi lewat refresh.
    ui.sellerProducts = ui.sellerProducts.map { if (it.id == productId) it.copy(available = optimistic) else it }
    ui.invalidate()
    authScope.launch {
        try {
            OrderRepository.setProductAvailable(productId, optimistic)
            refreshSellerProducts()
            refreshProducts()
        } catch (error: Throwable) {
            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            refreshSellerProducts()
        } finally {
            togglingProductIds.remove(productId)
        }
    }
}

private fun MainActivity.patchAdminOrderLocal(
    orderId: String,
    status: String? = null,
    paymentStatus: String? = null,
    cancelReason: String? = null,
    paymentProofUrl: String? = null,
    paymentExpiresAt: String? = null,
    stockDeducted: Boolean? = null,
) {
    ui.adminOrders = ui.adminOrders.map { order ->
        if (order.id == orderId) {
            order.copy(
                status = status ?: order.status,
                paymentStatus = paymentStatus ?: order.paymentStatus,
                cancelReason = cancelReason ?: order.cancelReason,
                paymentProofUrl = paymentProofUrl ?: order.paymentProofUrl,
                paymentExpiresAt = paymentExpiresAt ?: order.paymentExpiresAt,
                stockDeducted = stockDeducted ?: order.stockDeducted,
            )
        } else {
            order
        }
    }
    ui.adminDetailOrder?.let { detail ->
        if (detail.id == orderId) {
            ui.adminDetailOrder = detail.copy(
                status = status ?: detail.status,
                paymentStatus = paymentStatus ?: detail.paymentStatus,
                cancelReason = cancelReason ?: detail.cancelReason,
                paymentProofUrl = paymentProofUrl ?: detail.paymentProofUrl,
                paymentExpiresAt = paymentExpiresAt ?: detail.paymentExpiresAt,
                stockDeducted = stockDeducted ?: detail.stockDeducted,
            )
        }
    }
    ui.invalidate()
}

internal fun MainActivity.markOrderPaid(orderId: String) {
    val self = this
    val order = ui.adminOrders.firstOrNull { it.id == orderId }
        ?: ui.adminDetailOrder?.takeIf { it.id == orderId }
    if (order != null) {
        if (order.status.equals(STATUS_CANCELLED, ignoreCase = true)) {
            Toast.makeText(self, "Pesanan yang dibatalkan tidak bisa ditandai lunas.", Toast.LENGTH_SHORT).show()
            return
        }
        if (order.paymentStatus.equals("paid", ignoreCase = true)) return
        if (!order.paymentMethod.equals("cash", ignoreCase = true)) {
            Toast.makeText(self, "Pembayaran Midtrans diverifikasi otomatis oleh sistem.", Toast.LENGTH_LONG).show()
            return
        }
    }
    if (!inFlightOrderIds.add(orderId)) return
    adminStatusBusy = inFlightOrderIds.isNotEmpty()
    patchAdminOrderLocal(orderId, paymentStatus = "paid", stockDeducted = true)
    authScope.launch {
        try {
            OrderRepository.markOrderPaid(orderId)
            refreshAdminOrders()
            refreshSellerProducts()
            refreshProducts()
            Toast.makeText(self, "Pembayaran diverifikasi lunas.", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            Toast.makeText(self, msg, Toast.LENGTH_LONG).show()
            refreshAdminOrders()
            if (ui.adminDetailId == orderId) loadAdminOrderDetail(orderId)
        } finally {
            inFlightOrderIds.remove(orderId)
            adminStatusBusy = inFlightOrderIds.isNotEmpty()
        }
    }
}

/** Penjual menolak bukti bayar QRIS. */
internal fun MainActivity.rejectOrderPayment(orderId: String) {
    val self = this
    if (!inFlightOrderIds.add(orderId)) return
    adminStatusBusy = inFlightOrderIds.isNotEmpty()
    patchAdminOrderLocal(orderId, paymentStatus = "rejected", paymentProofUrl = "")
    authScope.launch {
        try {
            OrderRepository.rejectOrderPayment(orderId)
            refreshAdminOrders()
            Toast.makeText(self, "Bukti ditolak. Pembeli diberi waktu 10 menit untuk unggah ulang.", Toast.LENGTH_LONG).show()
        } catch (error: Throwable) {
            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            refreshAdminOrders()
            if (ui.adminDetailId == orderId) loadAdminOrderDetail(orderId)
        } finally {
            inFlightOrderIds.remove(orderId)
            adminStatusBusy = inFlightOrderIds.isNotEmpty()
        }
    }
}

/** Muat pengaturan warung penjual + ringkasan saldo Midtrans untuk layar profil. */
internal fun MainActivity.refreshSellerSettings() {
    authScope.launch {
        val stall = runCatching { OrderRepository.fetchMyStall() }.getOrNull()
        val ledger = runCatching { OrderRepository.fetchMySellerLedgerSummary() }.getOrNull()
        ui.myStallId = stall?.id
        ui.myStallName = stall?.name.orEmpty()
        ui.myStallRoom = stall?.location?.takeIf { it != "Kantin" }.orEmpty()
        ui.myStallQris = stall?.qrisImageUrl.orEmpty()
        ui.myStallIsOpen = stall?.isOpen ?: true
        ui.myStallLogoUrl = stall?.logoUrl.orEmpty()
        ui.myStallBannerUrl = stall?.bannerUrl.orEmpty()
        ui.myStallCategory = stall?.storeCategory?.takeIf { it.isNotBlank() } ?: "Makanan & Minuman"
        ui.myStallBio = stall?.publicBio.orEmpty()
        ui.myStallIsVerified = stall?.isVerified ?: false
        ui.myStallCompletedOrders = stall?.completedOrdersCount ?: 0
        if (ledger != null) {
            ui.sellerLedgerAvailable = ledger.availableIdr
            ui.sellerLedgerPaidOut = ledger.paidOutIdr
            ui.sellerLedgerTxCount = ledger.txCount
        }
        val rawName = runCatching { SupabaseRepository.myRawDisplayName() }.getOrNull().orEmpty()
        val cleanName = SupabaseRepository.extractCleanName(rawName)
        val nis = SupabaseRepository.extractNis(rawName)
        val kelas = SupabaseRepository.extractClass(rawName)
        if (cleanName.isNotBlank()) ui.myDisplayName = cleanName
        if (nis.isNotBlank()) ui.myNis = nis
        if (kelas.isNotBlank()) ui.myClass = kelas
        val phone = runCatching { PhoneRepository.myPhone() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: stall?.sellerPhone.orEmpty()
        if (phone.isNotBlank()) ui.myPhone = phone
        if (stall != null && (ui.myDisplayName.isNotBlank() || ui.myPhone.isNotBlank())) {
            val ownerWithNis = if (ui.myNis.isNotBlank()) "${ui.myDisplayName} (NIS: ${ui.myNis})" else ui.myDisplayName
            OrderRepository.syncStallContactMetadata(stall.id, ownerWithNis, ui.myPhone)
        }
        ui.invalidate()
    }
}

/** Ringkasan pembayaran Midtrans otomatis & saldo warung. */
internal fun MainActivity.showSellerMidtransInfo() {
    refreshSellerSettings()
    val avail = com.jajanin.app.core.util.formatRupiah(ui.sellerLedgerAvailable)
    val paidOut = com.jajanin.app.core.util.formatRupiah(ui.sellerLedgerPaidOut)
    val msg = buildString {
        appendLine("Semua pembayaran non-tunai diproses otomatis lewat Midtrans Sandbox.")
        appendLine()
        appendLine("Saldo masuk tersedia: $avail")
        appendLine("Sudah dicairkan: $paidOut")
        appendLine("Total transaksi lunas: ${ui.sellerLedgerTxCount}")
        appendLine()
        append("Penjual tidak perlu mengunggah foto QRIS statis atau mengecek bukti transfer secara manual. Pesanan otomatis berstatus Lunas begitu pembayaran diterima Midtrans.")
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Pembayaran Midtrans")
        .setMessage(msg)
        .setPositiveButton("Tutup", null)
        .show()
}

/** Dialog pengaturan QRIS warung: unggah gambar atau tempel URL. */
internal fun MainActivity.showQrisSettings() {
    refreshSellerSettings()
    val current = ui.myStallQris
    val items = if (current.isBlank()) {
        arrayOf("Pilih gambar dari galeri", "Tempel URL gambar")
    } else {
        arrayOf("Lihat QR terpasang", "Pilih gambar dari galeri", "Tempel URL gambar", "Hapus QRIS")
    }
    android.app.AlertDialog.Builder(this).setTitle("QRIS ${ui.myStallName.takeIf { it.isNotBlank() } ?: "warung saya"}")
        .setItems(items) { _, which ->
            val choice = items[which]
            when {
                choice.startsWith("Lihat") -> showQrisPreview(current)
                choice.startsWith("Pilih") -> pickQrisImage()
                choice.startsWith("Tempel") -> showQrisUrlForm()
                choice.startsWith("Hapus") -> confirmRemoveQris()
            }
        }
        .show()
}

internal fun MainActivity.showQrisPreview(url: String) {
    val self = this
    authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val bmp = runCatching {
            val conn = java.net.URL(url).openConnection().apply { connectTimeout = 8000; readTimeout = 8000 }
            conn.getInputStream().use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull()
        launch(kotlinx.coroutines.Dispatchers.Main) {
            if (bmp != null) {
                ProductImageCache.images[url] = bmp
                val view = android.widget.ImageView(self).apply { setImageBitmap(bmp) }
                android.app.AlertDialog.Builder(self).setTitle("QRIS terpasang")
                    .setView(view).setPositiveButton("Tutup", null).show()
            } else {
                Toast.makeText(self, "QR tidak bisa dimuat.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/** Konfirmasi sebelum menghapus QRIS warung (tindakan destruktif). */
internal fun MainActivity.confirmRemoveQris() {
    android.app.AlertDialog.Builder(this).setTitle("Hapus QRIS warung?")
        .setMessage("Pembeli tidak bisa bayar QRIS sampai QR baru dipasang.")
        .setPositiveButton("Hapus") { _, _ -> saveStallQrisUrl("") }
        .setNegativeButton("Batal", null)
        .show()
}

/** Penjual menyimpan URL gambar QRIS warungnya (paste URL). */
internal fun MainActivity.showQrisUrlForm() {
    val input = EditText(this).apply {
        hint = "https://..."
        setSingleLine(true)
        setText(ui.myStallQris)
    }
    android.app.AlertDialog.Builder(this).setTitle("URL gambar QRIS")
        .setView(input)
        .setPositiveButton("Simpan") { _, _ -> saveStallQrisUrl(input.text.toString().trim()) }
        .setNegativeButton("Batal", null)
        .show()
}

/** Penjual menyimpan URL gambar QRIS warungnya (paste URL). */
internal fun MainActivity.saveStallQrisUrl(url: String) {
    val self = this
    val stallId = ui.myStallId
    if (stallId == null) {
        Toast.makeText(this, "Warung belum ada.", Toast.LENGTH_SHORT).show()
        return
    }
    authScope.launch {
        try {
            OrderRepository.updateStallQris(stallId, url.ifBlank { null })
            ui.myStallQris = url
            ui.invalidate()
            Toast.makeText(self, "QRIS warung disimpan.", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
        }
    }
}

/** Penjual mengunggah file gambar QRIS ke Storage publik lalu menyimpan URL-nya. */
internal fun MainActivity.uploadStallQrisImage(uri: android.net.Uri) {
    val self = this
    val stallId = ui.myStallId
    if (stallId == null) {
        Toast.makeText(this, "Warung belum ada.", Toast.LENGTH_SHORT).show()
        return
    }
    authScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Gambar tidak bisa dibaca.")
            // QR tetap tajam di 1000px q90, jauh lebih ringan dari mentah.
            val bytes = compressForUpload(raw, maxEdge = 1000, quality = 90)
            require(bytes.size <= 5 * 1024 * 1024) { "Ukuran gambar maksimal 5MB." }
            val publicUrl = SupabaseRepository.uploadStorageObject(
                bucket = "qris",
                pathBuilder = { uid -> "$uid.jpg" },
                bytes = bytes,
            )
            OrderRepository.updateStallQris(stallId, publicUrl)
            launch(kotlinx.coroutines.Dispatchers.Main) {
                ui.myStallQris = publicUrl
                ui.invalidate()
                Toast.makeText(self, "QRIS warung disimpan.", Toast.LENGTH_SHORT).show()
            }
        } catch (error: Throwable) {
            launch(kotlinx.coroutines.Dispatchers.Main) {
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
}

internal fun MainActivity.pickQrisImage() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "image/*"
    }
    startActivityForResult(intent, REQUEST_QRIS_IMAGE)
}

internal fun MainActivity.toggleMyStoreOpenStatus() {
    val self = this
    if (storeOpenToggling) return
    val stallId = ui.myStallId
    if (stallId.isNullOrBlank()) {
        Toast.makeText(this, "Lengkapi nama warung terlebih dahulu.", Toast.LENGTH_SHORT).show()
        return
    }
    val nextOpen = !ui.myStallIsOpen
    fun applyToggle() {
        if (storeOpenToggling) return
        storeOpenToggling = true
        authScope.launch {
            try {
                StoreDiscoveryRepository.updateMyStoreProfile(stallId = stallId, isOpen = nextOpen)
                ui.myStallIsOpen = nextOpen
                ui.invalidate()
                StoreSearchViewModel.refreshStoreDirectory(self)
                Toast.makeText(
                    self,
                    if (nextOpen) "Warung dibuka untuk menerima pesanan." else "Warung ditutup sementara.",
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (error: Throwable) {
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            } finally {
                storeOpenToggling = false
            }
        }
    }
    if (!nextOpen) {
        showThemedInfo(
            title = "Tutup warung sementara?",
            message = "Pembeli tetap dapat melihat profil & katalog warungmu, tetapi tidak bisa membuat pesanan baru sampai warung dibuka kembali.",
            posLabel = "Tutup Warung",
            destructivePos = true,
            onPos = { applyToggle() },
            negLabel = "Batal",
        )
    } else {
        applyToggle()
    }
}

internal fun MainActivity.showSellerStoreCategoryPicker() {
    val self = this
    val stallId = ui.myStallId
    if (stallId.isNullOrBlank()) {
        Toast.makeText(this, "Lengkapi nama warung terlebih dahulu.", Toast.LENGTH_SHORT).show()
        return
    }
    val checked = SELLER_STORE_CATEGORIES.indexOf(ui.myStallCategory).coerceAtLeast(0)
    showThemedOptions("Kategori Warung", SELLER_STORE_CATEGORIES, checked) { which ->
        val picked = SELLER_STORE_CATEGORIES[which]
        authScope.launch {
            try {
                StoreDiscoveryRepository.updateMyStoreProfile(stallId = stallId, storeCategory = picked)
                ui.myStallCategory = picked
                ui.invalidate()
                StoreSearchViewModel.refreshStoreDirectory(self)
                Toast.makeText(self, "Kategori warung disimpan.", Toast.LENGTH_SHORT).show()
            } catch (error: Throwable) {
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
}

internal fun MainActivity.showSellerStoreBioEdit() {
    val self = this
    val stallId = ui.myStallId
    if (stallId.isNullOrBlank()) {
        Toast.makeText(this, "Lengkapi nama warung terlebih dahulu.", Toast.LENGTH_SHORT).show()
        return
    }
    val input = EditText(this).apply {
        hint = "Ceritakan menu andalan atau info jam operasional..."
        minLines = 3
        gravity = android.view.Gravity.TOP
        filters = arrayOf(android.text.InputFilter.LengthFilter(300))
        setText(ui.myStallBio)
        setSelection(ui.myStallBio.length)
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 20, 48, 8)
        addView(input)
    }
    android.app.AlertDialog.Builder(this)
        .setTitle("Deskripsi Publik Warung")
        .setView(box)
        .setPositiveButton("Simpan") { _, _ ->
            val value = input.text.toString().trim()
            authScope.launch {
                try {
                    StoreDiscoveryRepository.updateMyStoreProfile(stallId = stallId, publicBio = value)
                    ui.myStallBio = value
                    ui.invalidate()
                    StoreSearchViewModel.refreshStoreDirectory(self)
                    Toast.makeText(self, "Deskripsi warung disimpan.", Toast.LENGTH_SHORT).show()
                } catch (error: Throwable) {
                    Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
                }
            }
        }
        .setNegativeButton("Batal", null)
        .show()
}

internal fun MainActivity.showSellerStoreImageOptions(isBanner: Boolean) {
    val self = this
    val stallId = ui.myStallId
    if (stallId.isNullOrBlank()) {
        Toast.makeText(this, "Lengkapi nama warung terlebih dahulu.", Toast.LENGTH_SHORT).show()
        return
    }
    val currentUrl = if (isBanner) ui.myStallBannerUrl else ui.myStallLogoUrl
    val title = if (isBanner) "Sampul / Banner Warung" else "Logo / Foto Profil Warung"
    val reqCode = if (isBanner) REQUEST_STORE_BANNER else REQUEST_STORE_LOGO
    val options = if (currentUrl.isBlank()) {
        arrayOf("Pilih gambar dari galeri")
    } else {
        arrayOf("Pilih gambar baru dari galeri", "Lihat gambar saat ini", "Hapus gambar")
    }
    android.app.AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(options) { _, which ->
            val picked = options[which]
            when {
                picked.startsWith("Pilih") -> {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                    }
                    startActivityForResult(intent, reqCode)
                }
                picked.startsWith("Lihat") -> showQrisPreview(currentUrl)
                picked.startsWith("Hapus") -> {
                    authScope.launch {
                        try {
                            StoreDiscoveryRepository.updateMyStoreProfile(
                                stallId = stallId,
                                clearLogo = !isBanner,
                                clearBanner = isBanner,
                            )
                            if (isBanner) ui.myStallBannerUrl = "" else ui.myStallLogoUrl = ""
                            ui.invalidate()
                            StoreSearchViewModel.refreshStoreDirectory(self)
                            Toast.makeText(self, "$title dihapus.", Toast.LENGTH_SHORT).show()
                        } catch (error: Throwable) {
                            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        .show()
}

internal fun MainActivity.uploadSellerStoreImage(uri: android.net.Uri, isBanner: Boolean) {
    val self = this
    val stallId = ui.myStallId
    if (stallId.isNullOrBlank()) {
        Toast.makeText(this, "Warung belum siap.", Toast.LENGTH_SHORT).show()
        return
    }
    Toast.makeText(this, "Mengunggah gambar warung...", Toast.LENGTH_SHORT).show()
    authScope.launch(Dispatchers.IO) {
        try {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Gambar tidak bisa dibaca.")
            val bytes = compressForUpload(
                raw,
                maxEdge = if (isBanner) 1400 else 640,
                quality = 84,
            )
            require(bytes.size <= 5 * 1024 * 1024) { "Ukuran gambar maksimal 5MB." }
            val kind = if (isBanner) "banner" else "logo"
            val publicUrl = SupabaseRepository.uploadStorageObject(
                bucket = "product-images",
                pathBuilder = { uid -> "$uid/store_${kind}_${java.util.UUID.randomUUID()}.jpg" },
                bytes = bytes,
            )
            StoreDiscoveryRepository.updateMyStoreProfile(
                stallId = stallId,
                logoUrl = if (!isBanner) publicUrl else null,
                bannerUrl = if (isBanner) publicUrl else null,
            )
            launch(Dispatchers.Main) {
                if (isBanner) ui.myStallBannerUrl = publicUrl else ui.myStallLogoUrl = publicUrl
                ui.invalidate()
                StoreSearchViewModel.refreshStoreDirectory(self)
                Toast.makeText(
                    self,
                    if (isBanner) "Sampul warung disimpan." else "Logo warung disimpan.",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        } catch (error: Throwable) {
            launch(Dispatchers.Main) {
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
}

internal fun MainActivity.startAdminOrders() {
    adminObserver?.close()
    adminObserver = OrderRepository.observeOrders(authScope, "admin-orders") { action ->
        if (!applyRealtimeOrderToSeller(action)) refreshAdminOrders()
    }
    refreshAdminOrders()
}

private fun MainActivity.applyRealtimeOrderToSeller(action: PostgresAction): Boolean {
    val myUid = SupabaseRepository.currentUid()
    val myStall = ui.myStallId
    return when (action) {
        is PostgresAction.Insert -> {
            val patch = OrderRepository.decodeOrderPatch(action.record) ?: return false
            // Abaikan pesanan yang dibuat akun ini sendiri sebagai pembeli atau untuk warung lain.
            if (myUid != null && patch.userId == myUid) return true
            if (!myStall.isNullOrBlank() && !patch.stallId.isNullOrBlank() && patch.stallId != myStall) return true
            false
        }
        is PostgresAction.Update -> {
            val patch = OrderRepository.decodeOrderPatch(action.record) ?: return false
            if (myUid != null && patch.userId == myUid) return true
            if (!myStall.isNullOrBlank() && !patch.stallId.isNullOrBlank() && patch.stallId != myStall) return true
            if (ui.adminOrders.none { it.id == patch.id }) return false
            patchAdminOrderLocal(
                patch.id,
                status = patch.status,
                paymentStatus = patch.paymentStatus,
                cancelReason = patch.paymentReference,
                paymentProofUrl = patch.paymentProofUrl,
                paymentExpiresAt = patch.paymentExpiresAt,
                stockDeducted = patch.stockDeducted,
            )
            detectAndNotifySellerOrderChanges(ui.adminOrders)
            refreshSellerProducts()
            true
        }
        is PostgresAction.Delete -> {
            val deletedId = OrderRepository.extractRecordId(action.oldRecord) ?: return false
            if (ui.adminOrders.any { it.id == deletedId }) {
                ui.adminOrders = ui.adminOrders.filterNot { it.id == deletedId }
                if (ui.adminDetailOrder?.id == deletedId) ui.adminDetailOrder = null
                ui.invalidate()
            }
            true
        }
        else -> false
    }
}

/** Pilihan peran dari layar ROLE: hanya Pembeli/Penjual. Developer masuk
 * otomatis lewat login karena role-nya dikunci di database. */
internal fun MainActivity.backToSellerHome() {
    authScope.launch {
        if (!SupabaseRepository.hasSession()) {
            ui.myRole = "buyer"
            ui.showHome()
            refreshProducts()
            return@launch
        }
        val prof = SupabaseRepository.fetchMyAccountProfile()
        val role = prof?.role ?: SupabaseRepository.currentRole()
        if (role == "developer") {
            if (!developerUnlocked) {
                requirePrivilegedAccess("developer") { backToSellerHome() }
                return@launch
            }
            ui.myRole = "developer"
            ui.showDev()
            refreshDeveloper()
            return@launch
        }
        val isVerifiedSeller = prof?.isSellerVerified == true || role == "seller" || ui.myIsSellerVerified
        ui.myIsSellerVerified = isVerifiedSeller
        if (!isVerifiedSeller) {
            ui.myRole = "buyer"
            ui.showHome()
            refreshProducts()
            return@launch
        }
        ui.myRole = "seller"
        ensureSellerStallName {
            ui.showAdmin()
            refreshAdminOrders()
        }
    }
}

// ============ Nama toko/warung wajib untuk penjual ============

internal fun MainActivity.isDefaultStallName(name: String): Boolean {
    val t = name.trim()
    return t.isEmpty() ||
        t.equals("Kantin Penjual", ignoreCase = true) ||
        t.equals("Kantin Jajanin", ignoreCase = true)
}

/**
 * Pastikan penjual punya nama toko/brand sebelum dashboard dibuka.
 * Bila warung belum ada / nama masih default, tampilkan dialog wajib
 * isi; bila sudah ada nama proper, langsung [onReady].
 */
/**
 * Pastikan penjual punya:
 * 1) Nama asli pemilik akun + NIS wajib (profiles.display_name)
 * 2) Nama toko/warung (stalls.name)
 * 3) Nomor telepon aktif (wajib bagi penjual)
 * sebelum dashboard dibuka.
 */
internal fun MainActivity.ensureSellerStallName(onReady: () -> Unit) {
    authScope.launch {
        val rawName = runCatching { SupabaseRepository.myRawDisplayName() }.getOrNull()?.trim().orEmpty()
        val cleanName = SupabaseRepository.extractCleanName(rawName)
        val nis = SupabaseRepository.extractNis(rawName)
        val kelas = SupabaseRepository.extractClass(rawName)
        if (cleanName.isNotBlank()) ui.myDisplayName = cleanName
        if (nis.isNotBlank()) ui.myNis = nis
        if (kelas.isNotBlank()) ui.myClass = kelas

        val stall = runCatching { OrderRepository.fetchMyStall() }.getOrNull()
        val current = stall?.name?.trim().orEmpty()
        if (stall == null || isDefaultStallName(current)) {
            showStallNameDialog(prefill = if (isDefaultStallName(current)) "" else current) {
                ensureSellerStallName(onReady)
            }
            return@launch
        }

        ui.myStallId = stall.id
        ui.myStallName = current
        ui.myStallRoom = stall.location.takeIf { it != "Kantin" }.orEmpty()
        ui.myStallQris = stall.qrisImageUrl.orEmpty()

        val phone = runCatching { PhoneRepository.myPhone() }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: stall.sellerPhone
        if (phone.isNotBlank()) {
            ui.myPhone = phone
            val ownerWithNis = if (ui.myNis.isNotBlank()) "${ui.myDisplayName} (NIS: ${ui.myNis})" else ui.myDisplayName
            OrderRepository.syncStallContactMetadata(stall.id, ownerWithNis, phone)
            ui.invalidate()
            onReady()
            return@launch
        }

        showSellerMandatoryPhoneDialog(stall.id) { onReady() }
    }
}

/**
 * Dialog wajib isi nomor telepon penjual; tidak bisa dilewat tanpa disimpan.
 */
internal fun MainActivity.showSellerMandatoryPhoneDialog(stallId: String, onSaved: () -> Unit) {
    val self = this
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 0)
    }
    val input = EditText(this).apply {
        hint = "cth. 0812xxxxxxx"
        inputType = android.text.InputType.TYPE_CLASS_PHONE
        setSingleLine(true)
        setText(ui.myPhone)
    }
    container.addView(input)
    val dialog = android.app.AlertDialog.Builder(this)
        .setTitle("Nomor Telepon Penjual (Wajib)")
        .setMessage("Penjual wajib mencantumkan nomor telepon/WA aktif agar tampil di detail pesanan pembeli untuk koordinasi pengambilan.")
        .setView(container)
        .setPositiveButton("Simpan", null)
        .setNegativeButton("Batal") { _, _ ->
            ui.myRole = "buyer"
            ui.showHome()
            refreshProducts()
        }
        .show()
    dialog.setCancelable(false)
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val raw = input.text.toString().trim()
        val norm = PhoneRepository.normalizePhone(raw)
        if (norm == null) {
            Toast.makeText(this, "Nomor telepon tidak valid. Gunakan 08... atau +62...", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        val saveBtn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        saveBtn.isEnabled = false
        authScope.launch {
            try {
                val savedPhone = runCatching { PhoneRepository.setMyPhone(raw) }.getOrDefault(norm)
                ui.myPhone = savedPhone
                OrderRepository.syncStallContactMetadata(stallId, ui.myDisplayName, savedPhone)
                ui.invalidate()
                dialog.dismiss()
                Toast.makeText(self, "Nomor telepon penjual disimpan.", Toast.LENGTH_SHORT).show()
                onSaved()
            } catch (error: Throwable) {
                saveBtn.isEnabled = true
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
    input.requestFocus()
}

internal fun MainActivity.showStallRoomEdit() {
    val self = this
    val input = EditText(this).apply {
        setSingleLine(true)
        filters = arrayOf(android.text.InputFilter.LengthFilter(45))
        hint = "cth. Kelas XII RPL 1 / Kantin Utama"
        setText(ui.myStallRoom)
        setSelection(ui.myStallRoom.length)
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 8)
        addView(input)
    }
    val dialog = android.app.AlertDialog.Builder(this)
        .setTitle("Ambil di Kelas / Ruangan")
        .setMessage("Kelas atau ruangan default tempat pembeli mengambil pesanan warungmu.")
        .setView(container)
        .setPositiveButton("Simpan", null)
        .setNegativeButton("Batal", null)
        .show()
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val value = input.text.toString().trim()
        if (value.isBlank()) {
            Toast.makeText(this, "Nama kelas / ruangan tidak boleh kosong.", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        val saveBtn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        saveBtn.isEnabled = false
        authScope.launch {
            try {
                val stallId = ui.myStallId ?: OrderRepository.sellerStallId()
                if (stallId != null) {
                    OrderRepository.updateStallLocation(stallId, value)
                }
                ui.myStallRoom = value
                recordRecentSellerRoom(value)
                ui.invalidate()
                dialog.dismiss()
                Toast.makeText(self, "Lokasi ambil disimpan: $value", Toast.LENGTH_SHORT).show()
            } catch (error: Throwable) {
                saveBtn.isEnabled = true
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
    input.requestFocus()
}

internal fun MainActivity.copyPhoneToClipboard(phone: String) {
    val clean = if (phone.startsWith("+62")) "0" + phone.removePrefix("+62") else phone
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Nomor Telepon Penjual", clean))
    Toast.makeText(this, "Nomor disalin: $clean", Toast.LENGTH_SHORT).show()
}

internal fun MainActivity.openDialer(phone: String) {
    runCatching {
        val clean = phone.filter { it.isDigit() || it == '+' }
        startActivity(Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$clean")))
    }.onFailure {
        Toast.makeText(this, "Tidak dapat membuka aplikasi telepon.", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Dialog wajib isi nama toko; tidak bisa dilewat tanpa disimpan.
 * Tombol Batal = mundur ke home pembeli (tidak masuk dashboard).
 */
internal fun MainActivity.showStallNameDialog(prefill: String, onSaved: () -> Unit) {
    val self = this
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 0)
    }
    val input = EditText(this).apply {
        hint = "cth. Warung Bu Tini"
        setSingleLine(true)
        setText(prefill)
    }
    container.addView(input)
    val dialog = android.app.AlertDialog.Builder(this).setTitle("Nama toko/warung")
        .setMessage("Setiap penjual wajib punya nama toko/brand. Isi dulu sebelum membuka dashboard.")
        .setView(container)
        .setPositiveButton("Simpan", null)
        .setNegativeButton("Batal") { _, _ ->
            ui.myRole = "buyer"
            ui.showHome()
            refreshProducts()
        }
        .show()
    dialog.setCancelable(false)
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val value = input.text.toString().trim()
        if (value.length < 3) {
            Toast.makeText(this, "Nama toko minimal 3 karakter.", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        val saveBtn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        saveBtn.isEnabled = false
        authScope.launch {
            try {
                val stallId = OrderRepository.ensureSellerStall(value)
                ui.myStallId = stallId
                ui.myStallName = value
                ui.invalidate()
                dialog.dismiss()
                Toast.makeText(self, "Warung \"$value\" siap digunakan.", Toast.LENGTH_SHORT).show()
                onSaved()
            } catch (error: Throwable) {
                saveBtn.isEnabled = true
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
    input.requestFocus()
    input.post {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }
}

/**
 * Dialog ubah nama toko dari layar Profil seller (bisa dibatalkan).
 * Memakai nama toko yang tersimpan, bukan email akun.
 */
internal fun MainActivity.showStallNameEdit() {
    val self = this
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 0)
    }
    val input = EditText(this).apply {
        hint = "cth. Warung Bu Tini"
        setSingleLine(true)
        setText(ui.myStallName)
        selectAll()
    }
    container.addView(input)
    val dialog = android.app.AlertDialog.Builder(this).setTitle("Ubah nama toko")
        .setMessage("Nama ini tampil di profil dan dashboard penjual.")
        .setView(container)
        .setPositiveButton("Simpan", null)
        .setNegativeButton("Batal", null)
        .show()
    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val value = input.text.toString().trim()
        if (value.length < 3) {
            Toast.makeText(this, "Nama toko minimal 3 karakter.", Toast.LENGTH_SHORT).show()
            return@setOnClickListener
        }
        if (value == ui.myStallName.trim()) {
            dialog.dismiss()
            return@setOnClickListener
        }
        val saveBtn = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        saveBtn.isEnabled = false
        authScope.launch {
            try {
                val stallId = ui.myStallId
                val newId = if (stallId != null) {
                    OrderRepository.updateStallName(stallId, value)
                    stallId
                } else {
                    OrderRepository.ensureSellerStall(value)
                }
                ui.myStallId = newId
                ui.myStallName = value
                ui.invalidate()
                dialog.dismiss()
                Toast.makeText(self, "Nama toko diganti jadi \"$value\".", Toast.LENGTH_SHORT).show()
            } catch (error: Throwable) {
                saveBtn.isEnabled = true
                Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            }
        }
    }
    input.requestFocus()
}

internal fun MainActivity.enterSellerDashboard() {
    // Dual-mode v2.0: tanpa kode akses developer; akun terverifikasi OTP Email langsung masuk Mode Penjual.
    if (!SupabaseRepository.hasSession()) {
        Toast.makeText(this, "Masuk dulu untuk membuka Mode Penjual.", Toast.LENGTH_LONG).show()
        showAuthForm(false)
        return
    }
    authScope.launch {
        val prof = SupabaseRepository.fetchMyAccountProfile()
        val isVerified = prof?.isSellerVerified == true || prof?.role == "seller" || ui.myIsSellerVerified
        ui.myIsSellerVerified = isVerified
        prof?.stallId?.takeIf { it.isNotBlank() }?.let { ui.myStallId = it }
        prof?.stallName?.takeIf { it.isNotBlank() }?.let { ui.myStallName = it }
        if (!isVerified) {
            ui.myRole = "buyer"
            showSellerOtpActivationDialog()
            return@launch
        }
        ui.myRole = "seller"
        ui.adminOrders = emptyList()
        ui.adminLoading = false
        ui.adminError = null
        ui.adminNotifOpen = false
        ensureSellerStallName {
            ui.showAdmin()
            startAdminOrders()
            refreshSellerProducts()
            registerMyDevice()
            refreshInbox()
            startInboxObserver()
            startChatObserver()
            ensureOnlinePresence("seller")
            pendingChatConversationId?.let { cid ->
                pendingChatConversationId = null
                openConversationById(cid)
            }
        }
    }
}

internal fun MainActivity.refreshAdminOrders() {
    if (!SupabaseRepository.hasSession()) return
    adminRefreshJob?.cancel()
    ui.adminLoading = ui.adminOrders.isEmpty()
    ui.adminError = null
    ui.invalidate()
    adminRefreshJob = authScope.launch {
        try {
            OrderRepository.expireUnpaidQrisOrders()
            val freshOrders = OrderRepository.fetchAdminTodayOrders()
            detectAndNotifySellerOrderChanges(freshOrders)
            ui.adminOrders = freshOrders
            ui.adminError = null
            // Jika layar detail sedang terbuka, ikutkan perubahan realtime
            // (mis. pembeli baru mengirim bukti bayar) tanpa perlu tarik-ulang.
            ui.adminDetailId?.let { id ->
                ui.adminOrders.firstOrNull { it.id == id }?.let { fresh ->
                    // Nomor HP hanya diambil saat detail dibuka; pertahankan saat realtime refresh.
                    ui.adminDetailOrder = fresh.copy(buyerPhone = ui.adminDetailOrder?.buyerPhone.orEmpty())
                }
            }
        } catch (error: Throwable) {
            ui.adminError = SupabaseRepository.errorMessage(error)
        } finally {
            ui.adminLoading = false
            ui.invalidate()
        }
    }
}

private var sellerInventoryTick = 0

/** Auto-refresh penjual setiap 1 detik di latar belakang tanpa mengaktifkan spinner loading. */
internal suspend fun MainActivity.silentRefreshSellerTick() {
    if (!SupabaseRepository.hasSession() || inFlightOrderIds.isNotEmpty() || adminStatusBusy) return
    val hasExpiredQris = ui.adminOrders.any { o ->
        o.status.equals(STATUS_PENDING, ignoreCase = true) &&
            o.paymentMethod.equals("qris", ignoreCase = true) &&
            (o.paymentStatus == "unpaid" || o.paymentStatus == "rejected") &&
            (com.jajanin.app.data.repository.remainingPaymentSeconds(o.paymentExpiresAt) ?: 1L) <= 0L
    }
    if (hasExpiredQris) {
        runCatching { OrderRepository.expireUnpaidQrisOrders() }
    }
    var ordersChanged = false
    runCatching {
        val freshOrders = OrderRepository.fetchAdminTodayOrders()
        detectAndNotifySellerOrderChanges(freshOrders)
        if (freshOrders != ui.adminOrders) {
            ordersChanged = true
            ui.adminOrders = freshOrders
            ui.adminDetailId?.let { id ->
                freshOrders.firstOrNull { it.id == id }?.let { fresh ->
                    ui.adminDetailOrder = fresh.copy(buyerPhone = ui.adminDetailOrder?.buyerPhone.orEmpty())
                }
            }
            ui.adminLoading = false
            ui.invalidate()
        }
    }
    if (ordersChanged || sellerInventoryTick++ % 2 == 0) {
        runCatching {
            val freshProducts = OrderRepository.fetchSellerProducts()
            val freshInventory = OrderRepository.fetchSellerInventorySummary()
            if (freshProducts != ui.sellerProducts || freshInventory != ui.sellerInventory) {
                ui.sellerProducts = freshProducts
                ui.sellerInventory = freshInventory
                ui.invalidate()
            }
        }
    }
}

// ================= Developer Dashboard =================

internal fun MainActivity.cancelAdminOrder(orderId: String) {
    val self = this
    val order = ui.adminOrders.firstOrNull { it.id == orderId }
        ?: ui.adminDetailOrder?.takeIf { it.id == orderId }
        ?: return
    if (isTerminalStatus(order.status)) return
    if (!com.jajanin.app.data.repository.sellerCanCancelOrder(order)) {
        val lockMsg = when {
            order.paymentStatus.equals("paid", ignoreCase = true) ->
                "Pesanan yang sudah lunas tidak dapat dibatalkan oleh penjual."
            order.status.equals(STATUS_READY, ignoreCase = true) ->
                "Pesanan yang sudah siap diambil tidak dapat dibatalkan."
            else ->
                "Pembayaran Midtrans sedang diproses. Penjual tidak dapat membatalkan pesanan."
        }
        Toast.makeText(this, lockMsg, Toast.LENGTH_LONG).show()
        return
    }

    val input = EditText(this).apply {
        hint = "cth. Stok menu habis / Warung tutup"
        setSingleLine(false)
        maxLines = 3
    }
    val restoreStockCheck = android.widget.CheckBox(this).apply {
        text = "Kembalikan stok menu ke etalase"
        isChecked = order.stockDeducted
        visibility = if (order.stockDeducted) View.VISIBLE else View.GONE
    }
    val markEmptyCheck = android.widget.CheckBox(this).apply {
        text = "Tandai stok menu pesanan jadi 0 (Habis)"
        isChecked = false
    }
    val stockNote = TextView(this).apply {
        text = if (order.stockDeducted) {
            "Pilih salah satu: kembalikan stok jika menu masih ada, atau tandai 0 jika stok benar-benar habis."
        } else {
            "Stok menu belum terpotong karena pembayaran Midtrans belum lunas."
        }
        textSize = 12f
        setPadding(0, 14, 0, 8)
    }

    markEmptyCheck.setOnCheckedChangeListener { _, checked ->
        if (checked) restoreStockCheck.isChecked = false
    }
    restoreStockCheck.setOnCheckedChangeListener { _, checked ->
        if (checked) markEmptyCheck.isChecked = false
    }

    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 20, 48, 8)
        addView(input)
        addView(stockNote)
        addView(restoreStockCheck)
        addView(markEmptyCheck)
    }

    val dialog = android.app.AlertDialog.Builder(this)
        .setTitle("Batalkan pesanan #${order.pickupCode}?")
        .setMessage("${order.buyerName}\nMasukkan alasan pembatalan (wajib diisi):")
        .setView(container)
        .setPositiveButton("Batalkan Pesanan", null)
        .setNegativeButton("Kembali", null)
        .create()

    dialog.setOnShowListener {
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (orderId in inFlightOrderIds) return@setOnClickListener
            val reason = input.text?.toString()?.trim().orEmpty()
            if (reason.isBlank()) {
                input.error = "Alasan pembatalan wajib diisi"
                Toast.makeText(self, "Wajib mengisi alasan pembatalan pesanan.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val markEmpty = markEmptyCheck.isChecked
            val restoreStock = order.stockDeducted && restoreStockCheck.isChecked && !markEmpty
            dialog.dismiss()
            submitAdminOrderCancel(orderId, reason, restoreStock, markEmpty)
        }
    }
    dialog.show()
    input.requestFocus()
}

internal fun MainActivity.submitAdminOrderCancel(
    orderId: String,
    reason: String,
    restoreStock: Boolean = true,
    markOutOfStock: Boolean = false,
) {
    val self = this
    if (!inFlightOrderIds.add(orderId)) return
    adminStatusBusy = inFlightOrderIds.isNotEmpty()
    patchAdminOrderLocal(orderId, status = STATUS_CANCELLED, cancelReason = reason, stockDeducted = false)
    authScope.launch {
        try {
            OrderRepository.cancelSellerOrder(orderId, reason, restoreStock, markOutOfStock)
            refreshAdminOrders()
            refreshSellerProducts()
            refreshProducts()
            val msg = when {
                markOutOfStock -> "Pesanan dibatalkan & stok menu ditandai habis (0)."
                restoreStock -> "Pesanan dibatalkan & stok menu dikembalikan."
                else -> "Pesanan dibatalkan (stok tidak berubah)."
            }
            Toast.makeText(self, msg, Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            val msg = (error as? IllegalStateException)?.message ?: SupabaseRepository.errorMessage(error)
            Toast.makeText(self, msg, Toast.LENGTH_LONG).show()
            refreshAdminOrders()
            if (ui.adminDetailId == orderId) loadAdminOrderDetail(orderId)
        } finally {
            inFlightOrderIds.remove(orderId)
            adminStatusBusy = inFlightOrderIds.isNotEmpty()
        }
    }
}

internal fun MainActivity.submitAdminOrderStatus(orderId: String, nextStatus: String) {
    val self = this
    val expectedStatus = ui.adminOrders.firstOrNull { it.id == orderId }?.status
        ?: ui.adminDetailOrder?.takeIf { it.id == orderId }?.status
    if (!inFlightOrderIds.add(orderId)) return
    adminStatusBusy = inFlightOrderIds.isNotEmpty()
    patchAdminOrderLocal(orderId, status = nextStatus)
    authScope.launch {
        try {
            OrderRepository.updateOrderStatus(orderId, nextStatus, expectedStatus = expectedStatus)
            refreshAdminOrders()
        } catch (error: Throwable) {
            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            refreshAdminOrders()
            if (ui.adminDetailId == orderId) loadAdminOrderDetail(orderId)
        } finally {
            inFlightOrderIds.remove(orderId)
            adminStatusBusy = inFlightOrderIds.isNotEmpty()
        }
    }
}

/** Memuat satu order ke layar detail (dipanggil dari tap baris & deep-link notifikasi). */
internal fun MainActivity.loadAdminOrderDetail(orderId: String) {
    val cached = ui.adminOrders.firstOrNull { it.id == orderId }
    ui.adminDetailId = orderId
    if (cached != null) ui.adminDetailOrder = cached
    ui.adminDetailLoading = cached == null && ui.adminDetailOrder?.id != orderId
    ui.adminDetailError = null
    ui.invalidate()
    if (ui.sellerProducts.isEmpty()) {
        refreshSellerProducts()
    }
    authScope.launch {
        try {
            val order = OrderRepository.fetchOrderById(orderId)
            if (order == null) {
                ui.adminDetailOrder = null
                ui.adminDetailError = "Pesanan tidak ditemukan atau bukan milikmu."
            } else {
                ui.adminDetailOrder = order
                ui.adminDetailError = null
            }
        } catch (error: Throwable) {
            if (ui.adminDetailOrder == null) {
                ui.adminDetailError = SupabaseRepository.errorMessage(error)
            }
        } finally {
            ui.adminDetailLoading = false
            ui.invalidate()
        }
    }
}

/** Mengubah status order dari layar detail. */
internal fun MainActivity.setAdminOrderStatus(orderId: String, status: String) {
    val self = this
    val expectedStatus = ui.adminDetailOrder?.takeIf { it.id == orderId }?.status
        ?: ui.adminOrders.firstOrNull { it.id == orderId }?.status
    if (!inFlightOrderIds.add(orderId)) return
    adminStatusBusy = inFlightOrderIds.isNotEmpty()
    patchAdminOrderLocal(orderId, status = status)
    authScope.launch {
        try {
            OrderRepository.updateOrderStatus(orderId, status, expectedStatus = expectedStatus)
            refreshAdminOrders()
        } catch (error: Throwable) {
            Toast.makeText(self, SupabaseRepository.errorMessage(error), Toast.LENGTH_LONG).show()
            refreshAdminOrders()
            loadAdminOrderDetail(orderId)
        } finally {
            inFlightOrderIds.remove(orderId)
            adminStatusBusy = inFlightOrderIds.isNotEmpty()
        }
    }
}

/** Order dari tap notifikasi; dikonsumsi routeSignedInUser bila restore session menang lebih dulu. */
internal fun MainActivity.openOrderDetail(orderId: String) {
    if (ui.currentScreen != Screen.ADMIN_DETAIL) ui.go(Screen.ADMIN_DETAIL)
    loadAdminOrderDetail(orderId)
}

/** Tap notifikasi "Pesanan Baru": buka dashboard + layar detail order terkait. */
