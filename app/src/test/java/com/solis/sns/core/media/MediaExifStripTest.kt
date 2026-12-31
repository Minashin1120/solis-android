package com.solis.sns.core.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class MediaExifStripTest {

    private fun createSyntheticJpegWithExif(exifPayload: String): ByteArray {
        val out = ByteArrayOutputStream()
        // SOI
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        // APP0 (JFIF) - should be preserved
        val jfif = byteArrayOf(0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00)
        out.write(byteArrayOf(0xFF.toByte(), 0xE0.toByte()))
        val jfifLen = jfif.size + 2
        out.write((jfifLen shr 8) and 0xFF)
        out.write(jfifLen and 0xFF)
        out.write(jfif)
        // APP1 (EXIF with GPS / camera info) - should be stripped on human photos, preserved on AI images
        val exifBytes = ("Exif\u0000\u0000$exifPayload").toByteArray(Charsets.UTF_8)
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte()))
        val exifLen = exifBytes.size + 2
        out.write((exifLen shr 8) and 0xFF)
        out.write(exifLen and 0xFF)
        out.write(exifBytes)
        // SOS + dummy scan data + EOI
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x11, 0x22, 0x33, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    @Test
    fun humanPhotoStripsExifMetadata() {
        val tmpDir = Files.createTempDirectory("solis_media_test").toFile()
        try {
            val storage = MediaStorage(tmpDir)
            val secretGps = "GPS_LAT_35.6812_LON_139.7671_PIXEL9"
            val jpegWithExif = createSyntheticJpegWithExif(secretGps)

            val savedFile = storage.saveHumanPhotoStrippingExif(jpegWithExif)
            val savedBytes = savedFile.readBytes()
            val asString = String(savedBytes, Charsets.ISO_8859_1)

            assertTrue(savedFile.name.startsWith("human_"))
            assertFalse("EXIF GPS payload must be stripped from human photo", asString.contains("GPS_LAT_35"))
            assertFalse("EXIF marker text must be stripped", asString.contains("Exif\u0000\u0000"))
            // SOI and EOI preserved
            assertTrue(savedBytes[0] == 0xFF.toByte() && savedBytes[1] == 0xD8.toByte())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun aiGeneratedImagePreservesProvenanceAndWatermarkVerbatim() {
        val tmpDir = Files.createTempDirectory("solis_media_ai_test").toFile()
        try {
            val storage = MediaStorage(tmpDir)
            val provenance = "C2PA_SPACEXSI_GROK_IMAGINE_WATERMARK_V2"
            val aiBytes = createSyntheticJpegWithExif(provenance)

            val savedFile = storage.saveAiGeneratedImagePreservingProvenance(aiBytes, "image/jpeg")
            val savedBytes = savedFile.readBytes()

            assertTrue(savedFile.name.startsWith("ai_"))
            assertArrayEquals(
                "AI-generated image bytes (provenance/watermark) must be preserved verbatim",
                aiBytes,
                savedBytes,
            )
            assertTrue(String(savedBytes, Charsets.ISO_8859_1).contains(provenance))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
