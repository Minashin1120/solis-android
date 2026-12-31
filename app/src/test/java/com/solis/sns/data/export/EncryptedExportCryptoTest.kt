package com.solis.sns.data.export

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedExportCryptoTest {

    private val plain = "backup-bytes-with-secrets".toByteArray(Charsets.UTF_8)

    @Test
    fun encryptDecryptRoundTrip() {
        val container = EncryptedExportCrypto.encrypt(
            plain,
            "correct horse battery".toCharArray(),
            iterations = 10_000,
        )
        assertTrue(EncryptedExportCrypto.isEncrypted(container))
        assertFalse(String(container, Charsets.ISO_8859_1).contains("backup-bytes"))
        val restored = EncryptedExportCrypto.decrypt(
            container,
            "correct horse battery".toCharArray(),
        )
        assertArrayEquals(plain, restored)
    }

    @Test
    fun wrongPasswordIsRejected() {
        val container = EncryptedExportCrypto.encrypt(
            plain,
            "right-password".toCharArray(),
            iterations = 10_000,
        )
        assertThrows(WrongExportPasswordException::class.java) {
            EncryptedExportCrypto.decrypt(container, "wrong-password".toCharArray())
        }
    }

    @Test
    fun tamperedContainerIsRejected() {
        val container = EncryptedExportCrypto.encrypt(
            plain,
            "right-password".toCharArray(),
            iterations = 10_000,
        )
        val tampered = container.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 1).toByte()
        assertThrows(WrongExportPasswordException::class.java) {
            EncryptedExportCrypto.decrypt(tampered, "right-password".toCharArray())
        }
    }

    @Test
    fun plainZipIsNotDetectedAsEncrypted() {
        val zipMagic = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(32)
        assertFalse(EncryptedExportCrypto.isEncrypted(zipMagic))
    }
}
