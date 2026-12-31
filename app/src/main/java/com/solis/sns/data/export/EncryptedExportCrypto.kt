package com.solis.sns.data.export

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** The selected import file is password-encrypted but no password was supplied. */
class ExportPasswordRequiredException :
    IllegalArgumentException("このファイルはパスワードで暗号化されています")

/** Decryption failed authentication: wrong password or a tampered/corrupt file. */
class WrongExportPasswordException :
    IllegalArgumentException("パスワードが違うか、ファイルが壊れています")

/**
 * Password encryption for full backups that include secrets.
 *
 * Container format (all integers big-endian):
 * `SOLISENC1` magic, PBKDF2 iteration count, salt length + salt,
 * IV length + IV, then AES-256-GCM ciphertext of the plain ZIP archive.
 * The header (magic through IV) is bound as GCM additional authenticated
 * data, so tampering with KDF parameters is detected. The password itself
 * is never stored anywhere; callers wipe their copy after use.
 */
object EncryptedExportCrypto {
    private val MAGIC = "SOLISENC1".toByteArray(Charsets.US_ASCII)
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    /** OWASP-recommended order of magnitude for PBKDF2-HMAC-SHA256. */
    const val DEFAULT_ITERATIONS = 600_000

    /** Reject absurd KDF parameters from untrusted files before deriving. */
    private const val MAX_ITERATIONS = 5_000_000
    private const val MIN_ITERATIONS = 10_000

    fun isEncrypted(bytes: ByteArray): Boolean =
        bytes.size > MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    fun encrypt(
        plainBytes: ByteArray,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray {
        require(password.isNotEmpty()) { "パスワードが空です" }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Invalid iteration count" }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val header = ByteBuffer.allocate(MAGIC.size + 4 + 1 + salt.size + 1 + iv.size)
            .put(MAGIC)
            .putInt(iterations)
            .put(salt.size.toByte())
            .put(salt)
            .put(iv.size.toByte())
            .put(iv)
            .array()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt, iterations),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        cipher.updateAAD(header)
        return header + cipher.doFinal(plainBytes)
    }

    fun decrypt(container: ByteArray, password: CharArray): ByteArray {
        require(isEncrypted(container)) { "Not an encrypted Solis export" }
        if (password.isEmpty()) throw ExportPasswordRequiredException()
        var offset = MAGIC.size
        fun need(count: Int) {
            require(container.size >= offset + count) { "Corrupted encrypted export" }
        }
        need(4)
        val iterations = ByteBuffer.wrap(container, offset, 4).int
        offset += 4
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "Corrupted encrypted export (KDF parameters)"
        }
        need(1)
        val saltSize = container[offset].toInt() and 0xFF
        offset += 1
        require(saltSize in 8..64) { "Corrupted encrypted export (salt)" }
        need(saltSize)
        val salt = container.copyOfRange(offset, offset + saltSize)
        offset += saltSize
        need(1)
        val ivSize = container[offset].toInt() and 0xFF
        offset += 1
        require(ivSize in 12..16) { "Corrupted encrypted export (IV)" }
        need(ivSize)
        val iv = container.copyOfRange(offset, offset + ivSize)
        offset += ivSize
        val header = container.copyOfRange(0, offset)
        val cipherText = container.copyOfRange(offset, container.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(password, salt, iterations),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        cipher.updateAAD(header)
        return try {
            cipher.doFinal(cipherText)
        } catch (e: AEADBadTagException) {
            throw WrongExportPasswordException()
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            val keyBytes = SecretKeyFactory.getInstance(KDF_ALGORITHM)
                .generateSecret(spec)
                .encoded
            return SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
