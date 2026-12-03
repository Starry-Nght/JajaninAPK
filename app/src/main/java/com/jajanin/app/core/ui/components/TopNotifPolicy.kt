package com.jajanin.app.core.ui.components

/** Nada visual untuk pop-up notifikasi atas. */
internal enum class TopNotifTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

/** Konten terstruktur untuk pop-up notifikasi atas (opsional judul + isi). */
internal data class TopNotifContent(
    val title: String?,
    val body: String,
)

/** Klasifikasi nada dan pemecahan baris notifikasi (pure Kotlin agar mudah diuji JVM). */
internal object TopNotifClassifier {

    private val SUCCESS_HINTS = listOf(
        "berhasil",
        "sukses",
        "terima kasih",
        "lunas",
        "disimpan",
        "diperbarui",
        "disalin",
        "dikirim",
        "dihapus",
        "ditambahkan",
        "dijadikan",
        "direset",
        "dikembalikan",
        "dikonfirmasi",
        "diterima",
        "siap diambil",
        "selesai",
        "aktif!",
        "tema gelap aktif",
        "tema terang aktif",
        "tema ",
        "sudah versi terbaru",
    )

    private val ERROR_HINTS = listOf(
        "gagal",
        "error",
        "salah",
        "ditolak",
        "habis",
        "tutup",
        "penuh",
        "kedaluwarsa",
        "ditangguhkan",
        "dibatalkan",
        "tidak dapat",
        "tidak bisa",
        "tidak cocok",
        "tidak ditemukan",
        "tidak valid",
        "tidak diaktifkan",
        "belum dikonfigurasi",
        "belum tersedia",
        "melebihi stok",
        "koneksi",
        "timeout",
        "hanya akun siswa",
    )

    private val WARNING_HINTS = listOf(
        "wajib",
        "minimal",
        "maksimal",
        "kosong",
        "masuk dulu",
        "masuk terlebih dahulu",
        "lengkapi",
        "pilih ",
        "masukkan ",
        "isi ",
        "jelaskan ",
        "hanya tersedia",
        "hanya membuka",
        "hanya bisa",
        "menunggu",
        "belum ",
        "kuota",
        "batas",
        "pre-order",
        "peringatan",
        "sedang dimuat",
        "coba lagi",
    )

    fun parseContent(raw: String): TopNotifContent {
        val lines = raw.replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return TopNotifContent(null, "")
        if (lines.size == 1) return TopNotifContent(null, lines.first())
        return TopNotifContent(
            title = lines.first(),
            body = lines.drop(1).joinToString(" "),
        )
    }

    fun inferTone(raw: String): TopNotifTone {
        val lower = raw.trim().lowercase()
        if (lower.isEmpty()) return TopNotifTone.INFO
        // Cek error kritis lebih dulu bila jelas-jelas menyatakan kegagalan/penolakan
        val hasStrongSuccess = SUCCESS_HINTS.any { lower.contains(it) }
        val hasError = ERROR_HINTS.any { lower.contains(it) }
        val hasWarning = WARNING_HINTS.any { lower.contains(it) }

        return when {
            lower.contains("gagal") ||
                lower.contains("error") ||
                lower.contains("ditolak") ||
                lower.contains("tidak diaktifkan") ||
                lower.contains("belum dikonfigurasi") -> TopNotifTone.ERROR

            hasStrongSuccess && !lower.contains("belum ") && !lower.contains("tidak ") -> TopNotifTone.SUCCESS
            hasError -> TopNotifTone.ERROR
            hasWarning -> TopNotifTone.WARNING
            else -> TopNotifTone.INFO
        }
    }
}

/**
 * Mesin anti-spam & deduplikasi untuk pop-up notifikasi atas:
 * - Tidak pernah menumpuk antrean (zero queue).
 * - Pesan identik dalam jendela cooldown diabaikan agar tidak spam saat tombol ditekan berulang.
 * - Pesan baru yang berbeda langsung menggantikan banner aktif secara mulus.
 */
internal class TopNotifDeduplicator(
    private val duplicateCooldownMs: Long = 1_800L,
    private val postDismissGuardMs: Long = 650L,
    private val shortDurationMs: Long = 2_300L,
    private val longDurationMs: Long = 3_300L,
    private val richDurationMs: Long = 3_800L,
) {
    enum class Decision {
        IGNORE_EMPTY,
        IGNORE_DUPLICATE,
        SHOW_FRESH,
        REPLACE_IN_PLACE,
    }

    data class Result(
        val decision: Decision,
        val durationMs: Long,
    )

    private var lastKey: String? = null
    private var lastShownAtMs: Long = 0L
    private var visibleUntilMs: Long = 0L

    fun evaluate(
        message: String,
        isLong: Boolean,
        hasTitle: Boolean,
        nowMs: Long,
    ): Result {
        val normalized = normalizeKey(message)
        if (normalized.isEmpty()) {
            return Result(Decision.IGNORE_EMPTY, 0L)
        }
        val duration = when {
            hasTitle -> richDurationMs
            isLong || normalized.length > 65 -> longDurationMs
            else -> shortDurationMs
        }
        val isVisible = nowMs < visibleUntilMs
        val elapsedSinceLast = (nowMs - lastShownAtMs).coerceAtLeast(0L)
        val sameAsLast = normalized == lastKey

        if (sameAsLast && isVisible && elapsedSinceLast < duplicateCooldownMs) {
            return Result(Decision.IGNORE_DUPLICATE, 0L)
        }
        if (sameAsLast && !isVisible && lastShownAtMs > 0L && elapsedSinceLast < postDismissGuardMs) {
            return Result(Decision.IGNORE_DUPLICATE, 0L)
        }

        val decision = if (isVisible) Decision.REPLACE_IN_PLACE else Decision.SHOW_FRESH
        lastKey = normalized
        lastShownAtMs = nowMs
        visibleUntilMs = nowMs + duration
        return Result(decision, duration)
    }

    fun onDismissed() {
        visibleUntilMs = 0L
        lastKey = null
        lastShownAtMs = 0L
    }

    companion object {
        internal fun normalizeKey(message: String): String =
            message.trim().replace(Regex("\\s+"), " ").lowercase()
    }
}
