package com.jajanin.app.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneRepositoryTest {

    @Test
    fun normalizePhone_acceptsValidIndonesianFormats() {
        assertEquals("+628123456789", PhoneRepository.normalizePhone("08123456789"))
        assertEquals("+628123456789", PhoneRepository.normalizePhone("628123456789"))
        assertEquals("+628123456789", PhoneRepository.normalizePhone("+62 812-3456-789"))
        assertEquals("+6281234567", PhoneRepository.normalizePhone("081234567"))
        assertEquals("+628123456789012", PhoneRepository.normalizePhone("08123456789012"))
        assertEquals("+62211234567", PhoneRepository.normalizePhone("0211234567"))
    }

    @Test
    fun normalizePhone_stripsStrayInternalPlusAndFormattingCharacters() {
        assertEquals("+628123456789", PhoneRepository.normalizePhone("0812+3456789"))
        assertEquals("+628123456789", PhoneRepository.normalizePhone("62812+3456789"))
        assertEquals("+628123456789", PhoneRepository.normalizePhone("(+62) 812.3456.789"))
        assertEquals("+628123456789", PhoneRepository.normalizePhone("+62+812+3456+789"))
    }

    @Test
    fun normalizePhone_rejectsInvalidEmptyNonIndonesianAndOutOfBoundsInputs() {
        assertNull(PhoneRepository.normalizePhone(""))
        assertNull(PhoneRepository.normalizePhone("   "))
        assertNull(PhoneRepository.normalizePhone("abcde"))
        assertNull(PhoneRepository.normalizePhone("0812345"))
        assertNull(PhoneRepository.normalizePhone("081234567890123"))
        assertNull(PhoneRepository.normalizePhone("0812345678901234"))
        assertNull(PhoneRepository.normalizePhone("0012345678"))
        assertNull(PhoneRepository.normalizePhone("0112345678"))
        assertNull(PhoneRepository.normalizePhone("+18123456789"))
        assertNull(PhoneRepository.normalizePhone("8123456789"))
    }
}
