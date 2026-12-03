package com.jajanin.app.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TopNotifPolicyTest {

    @Test
    fun blankMessageIsIgnored() {
        val dedup = TopNotifDeduplicator()
        val r = dedup.evaluate("   \n  ", isLong = false, hasTitle = false, nowMs = 1_000L)
        assertEquals(TopNotifDeduplicator.Decision.IGNORE_EMPTY, r.decision)
        assertEquals(0L, r.durationMs)
    }

    @Test
    fun rapidIdenticalSpamIsSuppressedWithinCooldown() {
        val dedup = TopNotifDeduplicator(duplicateCooldownMs = 1_800L, longDurationMs = 3_300L)
        val msg = "Jadwal Pre-Order untuk menu di keranjang sedang tutup atau tidak cocok."

        val first = dedup.evaluate(msg, isLong = true, hasTitle = false, nowMs = 10_000L)
        assertEquals(TopNotifDeduplicator.Decision.SHOW_FRESH, first.decision)
        assertEquals(3_300L, first.durationMs)

        // Tap cepat berulang dengan pesan sama (termasuk beda huruf/spasi) harus diabaikan
        val tap2 = dedup.evaluate(msg, isLong = true, hasTitle = false, nowMs = 10_300L)
        val tap3 = dedup.evaluate("  ${msg.lowercase()}  ", isLong = true, hasTitle = false, nowMs = 11_500L)
        assertEquals(TopNotifDeduplicator.Decision.IGNORE_DUPLICATE, tap2.decision)
        assertEquals(TopNotifDeduplicator.Decision.IGNORE_DUPLICATE, tap3.decision)

        // Setelah melewati cooldown saat banner masih tampil, boleh refresh in-place
        val afterCooldown = dedup.evaluate(msg, isLong = true, hasTitle = false, nowMs = 12_000L)
        assertEquals(TopNotifDeduplicator.Decision.REPLACE_IN_PLACE, afterCooldown.decision)
    }

    @Test
    fun differentMessageReplacesInPlaceWithoutQueuing() {
        val dedup = TopNotifDeduplicator()

        val first = dedup.evaluate("Keranjang masih kosong.", isLong = false, hasTitle = false, nowMs = 5_000L)
        assertEquals(TopNotifDeduplicator.Decision.SHOW_FRESH, first.decision)

        val second = dedup.evaluate("Berhasil keluar", isLong = false, hasTitle = false, nowMs = 5_200L)
        assertEquals(TopNotifDeduplicator.Decision.REPLACE_IN_PLACE, second.decision)
        assertEquals(2_300L, second.durationMs)
    }

    @Test
    fun explicitDismissResetsStateForImmediateNextShow() {
        val dedup = TopNotifDeduplicator()
        val msg = "Jadwal Pre-Order untuk menu di keranjang sedang tutup atau tidak cocok."

        assertEquals(
            TopNotifDeduplicator.Decision.SHOW_FRESH,
            dedup.evaluate(msg, isLong = true, hasTitle = false, nowMs = 1_000L).decision,
        )
        dedup.onDismissed()
        assertEquals(
            TopNotifDeduplicator.Decision.SHOW_FRESH,
            dedup.evaluate(msg, isLong = true, hasTitle = false, nowMs = 1_100L).decision,
        )
    }

    @Test
    fun parseContentSplitsTitleAndBodyForForegroundAlerts() {
        val single = TopNotifClassifier.parseContent("  Berhasil masuk  ")
        assertNull(single.title)
        assertEquals("Berhasil masuk", single.body)

        val rich = TopNotifClassifier.parseContent("Pesanan #015 Siap Diambil!\nPesananmu sudah siap di Kantin A.\nTunjukkan kode #015.")
        assertEquals("Pesanan #015 Siap Diambil!", rich.title)
        assertEquals("Pesananmu sudah siap di Kantin A. Tunjukkan kode #015.", rich.body)
    }

    @Test
    fun inferToneClassifiesCommonAppMessagesAccurately() {
        assertEquals(TopNotifTone.ERROR, TopNotifClassifier.inferTone("Jadwal Pre-Order untuk menu di keranjang sedang tutup atau tidak cocok."))
        assertEquals(TopNotifTone.ERROR, TopNotifClassifier.inferTone("Simulasi pembayaran tidak diaktifkan di server ini."))
        assertEquals(TopNotifTone.ERROR, TopNotifClassifier.inferTone("Gagal memuat riwayat pesan."))
        assertEquals(TopNotifTone.SUCCESS, TopNotifClassifier.inferTone("Berhasil masuk"))
        assertEquals(TopNotifTone.SUCCESS, TopNotifClassifier.inferTone("Pesanan berhasil dibatalkan."))
        assertEquals(TopNotifTone.SUCCESS, TopNotifClassifier.inferTone("Pembayaran #015 Lunas"))
        assertEquals(TopNotifTone.WARNING, TopNotifClassifier.inferTone("Masuk dulu untuk membuka profil."))
        assertEquals(TopNotifTone.WARNING, TopNotifClassifier.inferTone("Pembayaran masih menunggu konfirmasi Midtrans."))
        assertEquals(TopNotifTone.INFO, TopNotifClassifier.inferTone("Memeriksa status server..."))
    }

    @Test
    fun richNotificationUsesExtendedDuration() {
        val dedup = TopNotifDeduplicator(shortDurationMs = 2_300L, longDurationMs = 3_300L, richDurationMs = 3_800L)
        val res = dedup.evaluate("Pesanan #015 Lunas\nPembayaran telah dikonfirmasi.", isLong = false, hasTitle = true, nowMs = 1_000L)
        assertEquals(TopNotifDeduplicator.Decision.SHOW_FRESH, res.decision)
        assertEquals(3_800L, res.durationMs)
    }
}
