package com.spatialmedia.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class PrivacyLockHelperTest {

    @Test
    fun `hashPin produces v2 PBKDF2 salted hash and verifies correctly`() {
        val hashA = PrivacyLockHelper.hashPin("2580")
        val hashB = PrivacyLockHelper.hashPin("2580")

        assertTrue("New hashes should use v2 prefix", hashA.startsWith("v2:"))
        assertTrue(PrivacyLockHelper.hasConfiguredPin(hashA))
        assertNotEquals("Same PIN must produce distinct random salts", hashA, hashB)

        assertTrue(PrivacyLockHelper.verifyPin("2580", hashA))
        assertTrue(PrivacyLockHelper.verifyPin("2580", hashB))
        assertFalse(PrivacyLockHelper.verifyPin("2581", hashA))
        assertFalse(PrivacyLockHelper.verifyPin("0000", hashA))
        assertFalse(PrivacyLockHelper.verifyPin("abcd", hashA))
    }

    @Test
    fun `verifyPin remains backward compatible with legacy v1 SHA-256 hashes`() {
        val saltHex = "0123456789abcdef0123456789abcdef"
        val pin = "1357"
        val legacyDigest = MessageDigest.getInstance("SHA-256")
            .digest("$saltHex:$pin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val legacyStored = "v1:$saltHex:$legacyDigest"

        assertTrue(PrivacyLockHelper.hasConfiguredPin(legacyStored))
        assertTrue(PrivacyLockHelper.verifyPin("1357", legacyStored))
        assertFalse(PrivacyLockHelper.verifyPin("1358", legacyStored))
    }

    @Test
    fun `hasConfiguredPin rejects malformed or unknown version hashes`() {
        assertFalse(PrivacyLockHelper.hasConfiguredPin(""))
        assertFalse(PrivacyLockHelper.hasConfiguredPin("v3:" + "a".repeat(32) + ":" + "b".repeat(64)))
        assertFalse(PrivacyLockHelper.hasConfiguredPin("v2:short:" + "b".repeat(64)))
        assertFalse(PrivacyLockHelper.hasConfiguredPin("v2:" + "z".repeat(32) + ":" + "b".repeat(64)))
    }
}
