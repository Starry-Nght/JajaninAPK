package com.jajanin.app.core.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaUpdaterTest {

    @Test
    fun isTrustedOtaUrl_requiresHttpsAndExactTrustedSupabaseHost() {
        val trustedHost = "yezxyhpczfnkcndfpuht.supabase.co"
        assertTrue(
            isTrustedOtaUrl(
                "https://yezxyhpczfnkcndfpuht.supabase.co/storage/v1/object/public/releases/app-v64.apk",
                trustedHost,
            )
        )
        assertFalse(
            isTrustedOtaUrl(
                "http://yezxyhpczfnkcndfpuht.supabase.co/storage/v1/object/public/releases/app-v64.apk",
                trustedHost,
            )
        )
        assertFalse(
            isTrustedOtaUrl(
                "https://evil.example.com/yezxyhpczfnkcndfpuht.supabase.co/app.apk",
                trustedHost,
            )
        )
        assertFalse(
            isTrustedOtaUrl(
                "https://yezxyhpczfnkcndfpuht.supabase.co.evil.com/app.apk",
                trustedHost,
            )
        )
        assertFalse(isTrustedOtaUrl("not-a-url", trustedHost))
        assertFalse(isTrustedOtaUrl("https://yezxyhpczfnkcndfpuht.supabase.co/app.apk", ""))
    }

    @Test
    fun isValidSha256Hex_acceptsOnlyExact64HexCharacters() {
        val validLower = "a".repeat(64)
        val validMixed = "0123456789abcdefABCDEF0123456789abcdefABCDEF0123456789abcdefABCD"
        assertTrue(isValidSha256Hex(validLower))
        assertTrue(isValidSha256Hex("  $validMixed  "))

        assertFalse(isValidSha256Hex(null))
        assertFalse(isValidSha256Hex(""))
        assertFalse(isValidSha256Hex("   "))
        assertFalse(isValidSha256Hex("a".repeat(63)))
        assertFalse(isValidSha256Hex("a".repeat(65)))
        assertFalse(isValidSha256Hex("g".repeat(64)))
    }

    @Test
    fun isNewerOtaRelease_comparesVersionCodeAndSuppressesIdenticalSha() {
        val shaA = "1".repeat(64)
        val shaB = "2".repeat(64)

        // Higher versionCode with different SHA -> newer even if versionName would have matched
        assertTrue(isNewerOtaRelease(releaseCode = 64, installedCode = 63, releaseSha = shaB, localSha = shaA))
        // Higher versionCode when local SHA unavailable -> still newer
        assertTrue(isNewerOtaRelease(releaseCode = 64, installedCode = 63, releaseSha = shaB, localSha = null))
        // Identical installed APK SHA -> suppressed
        assertFalse(isNewerOtaRelease(releaseCode = 64, installedCode = 63, releaseSha = shaA, localSha = shaA.uppercase()))
        // Same or older versionCode -> rejected
        assertFalse(isNewerOtaRelease(releaseCode = 63, installedCode = 63, releaseSha = shaB, localSha = shaA))
        assertFalse(isNewerOtaRelease(releaseCode = 62, installedCode = 63, releaseSha = shaB, localSha = shaA))
    }
}
