package com.vplay.android.data.session

import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTokenCipherTest {

    private fun testAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `protect and unprotect round-trips token with random IV`() {
        val key = testAesKey()
        val protector = AesGcmTokenProtector(secretKeyProvider = { key }, useExplicitIv = true)
        val plain = "emby-access-token-secret-12345"

        val cipher1 = protector.protect(plain)
        val cipher2 = protector.protect(plain)

        assertTrue(cipher1.startsWith(AesGcmTokenProtector.PREFIX))
        assertTrue(cipher2.startsWith(AesGcmTokenProtector.PREFIX))
        assertNotEquals(cipher1, cipher2)
        assertFalse(cipher1.contains(plain))
        assertEquals(plain, protector.unprotect(cipher1))
        assertEquals(plain, protector.unprotect(cipher2))
    }

    @Test
    fun `unprotect passes through legacy plaintext tokens for seamless migration`() {
        val key = testAesKey()
        val protector = AesGcmTokenProtector(secretKeyProvider = { key }, useExplicitIv = true)

        assertEquals("legacy-plain-token", protector.unprotect("legacy-plain-token"))
    }

    @Test
    fun `unprotect returns empty string for tampered or wrong-key ciphertext without crashing`() {
        val protectorA = AesGcmTokenProtector(secretKeyProvider = { testAesKey() }, useExplicitIv = true)
        val protectorB = AesGcmTokenProtector(secretKeyProvider = { testAesKey() }, useExplicitIv = true)

        val encrypted = protectorA.protect("top-secret-token")

        assertEquals("", protectorB.unprotect(encrypted))
        assertEquals("", protectorA.unprotect("${AesGcmTokenProtector.PREFIX}corrupted"))
    }

    @Test
    fun `shouldClearSession matches expected plaintext after unprotecting stored ciphertext`() {
        val key = testAesKey()
        val protector = AesGcmTokenProtector(secretKeyProvider = { key }, useExplicitIv = true)
        val storedCipher = protector.protect("token-a")

        assertTrue(shouldClearSession("token-a", protector.unprotect(storedCipher)))
        assertFalse(shouldClearSession("token-b", protector.unprotect(storedCipher)))
        assertTrue(shouldClearSession(null, protector.unprotect(storedCipher)))
    }
}
