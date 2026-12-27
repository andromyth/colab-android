package com.colabworkspace.drive

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Portable authenticated encrypted snapshots. Recovery secret is never uploaded. */
object BackupCrypto {
    private val magic = byteArrayOf(67, 65, 73, 66, 1) // CAIB v1
    private const val SALT = 16
    private const val NONCE = 12
    private const val MAX_PLAIN = 8 * 1024 * 1024
    private const val ITERATIONS = 600_000
    private val random = SecureRandom()

    fun encrypt(plain: ByteArray, secret: CharArray): ByteArray {
        require(secret.size >= 12) { "Use at least 12 characters for your backup passphrase." }
        require(plain.size <= MAX_PLAIN)
        val salt = ByteArray(SALT).also(random::nextBytes)
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val header = magic + salt + nonce
        val cipher = cipher(Cipher.ENCRYPT_MODE, secret, salt, nonce)
        cipher.updateAAD(header)
        return header + cipher.doFinal(plain)
    }

    fun decrypt(encrypted: ByteArray, secret: CharArray): ByteArray {
        val offset = magic.size + SALT + NONCE
        require(encrypted.size in (offset + 16)..(offset + MAX_PLAIN + 16))
        require(encrypted.copyOfRange(0, magic.size).contentEquals(magic)) { "Unsupported backup type." }
        val salt = encrypted.copyOfRange(magic.size, magic.size + SALT)
        val nonce = encrypted.copyOfRange(magic.size + SALT, offset)
        val cipher = cipher(Cipher.DECRYPT_MODE, secret, salt, nonce)
        cipher.updateAAD(encrypted.copyOfRange(0, offset))
        return cipher.doFinal(encrypted, offset, encrypted.size - offset)
    }

    private fun cipher(mode: Int, secret: CharArray, salt: ByteArray, nonce: ByteArray): Cipher {
        val spec = PBEKeySpec(secret, salt, ITERATIONS, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            }
        } finally { key.fill(0) }
    }
}
