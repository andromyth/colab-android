package com.colabworkspace.drive

import org.junit.Assert.*
import org.junit.Test

class BackupCryptoTest {
    @Test fun encryptedBackupRoundTripAndUniqueNonce() {
        val payload = "বাংলা chat".toByteArray()
        val key = "long recovery secret".toCharArray()
        val encrypted = BackupCrypto.encrypt(payload, key)
        assertArrayEquals(payload, BackupCrypto.decrypt(encrypted, key))
        assertFalse(encrypted.contentEquals(BackupCrypto.encrypt(payload, key)))
    }

    @Test fun wrongKeyOrTamperingFails() {
        val secret = "long recovery secret".toCharArray()
        val encrypted = BackupCrypto.encrypt("private content".toByteArray(), secret)
        assertTrue(runCatching { BackupCrypto.decrypt(encrypted, "wrong recovery key".toCharArray()) }.isFailure)
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertTrue(runCatching { BackupCrypto.decrypt(encrypted, secret) }.isFailure)
    }

    @Test fun rejectsShortSecretAndInvalidInput() {
        assertTrue(runCatching { BackupCrypto.encrypt(byteArrayOf(), "short".toCharArray()) }.isFailure)
        assertTrue(runCatching { BackupCrypto.decrypt(byteArrayOf(1), "long recovery secret".toCharArray()) }.isFailure)
    }
}
