package com.solis.sns.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID

/**
 * Handles local media storage with strict policy separation:
 * 1) Human-uploaded photos (including MCP agent uploads): EXIF metadata (GPS, camera, timestamps)
 *    is stripped on both save and Vision API transmission.
 * 2) AI-generated images (e.g., Grok Imagine): saved verbatim as raw bytes WITHOUT re-encoding
 *    or EXIF stripping to comply with provider provenance/watermark retention requirements.
 */
class MediaStorage(
    private val mediaDir: File,
) {
    constructor(context: Context) : this(File(context.filesDir, "media"))

    init {
        if (!mediaDir.exists()) {
            mediaDir.mkdirs()
        }
    }

    fun getMediaDir(): File = mediaDir

    fun saveHumanPhotoFromUri(context: Context, uri: Uri): File {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Unable to read image URI: $uri")
        return saveHumanPhotoStrippingExif(rawBytes)
    }

    /**
     * Strips EXIF metadata from human-provided images.
     * Applies orientation transform if Android Bitmap decoding is available; falls back to
     * pure-byte JPEG APP1/EXIF segment stripping so it also works deterministically in JVM unit tests.
     */
    fun saveHumanPhotoStrippingExif(rawBytes: ByteArray, maxDimension: Int = 1600): File {
        val cleanedBytes = cleanHumanImageBytes(rawBytes, maxDimension)
        val outFile = File(mediaDir, "human_${UUID.randomUUID()}.jpg")
        outFile.writeBytes(cleanedBytes)
        return outFile
    }

    /**
     * Preserves raw bytes of AI-generated images verbatim so embedded provenance metadata
     * and watermarks remain completely unaltered.
     */
    fun saveAiGeneratedImagePreservingProvenance(
        rawBytes: ByteArray,
        mimeType: String? = "image/jpeg",
    ): File {
        val ext = when (mimeType?.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        val outFile = File(mediaDir, "ai_${UUID.randomUUID()}.$ext")
        outFile.writeBytes(rawBytes)
        return outFile
    }

    fun saveFromBase64StrippingExif(base64Data: String, maxBytes: Int = 8 * 1024 * 1024): File {
        val cleanB64 = base64Data.substringAfter("base64,", base64Data).trim()
        val decoded = Base64.getDecoder().decode(cleanB64)
        require(decoded.size <= maxBytes) { "Image exceeds maximum allowed size ($maxBytes bytes)" }
        return saveHumanPhotoStrippingExif(decoded)
    }

    /**
     * Prepares a local media file for multimodal Vision LLM submission (Base64 + MIME type).
     * Human photos are guaranteed EXIF-free and resized to <= 1024px on the longest edge.
     */
    fun prepareForVisionBase64(filePath: String, maxDimension: Int = 1024): Pair<String, String>? {
        val file = resolveMediaFile(filePath) ?: return null
        if (!file.exists()) return null
        val raw = file.readBytes()
        val isAi = file.name.startsWith("ai_")
        val payload = if (isAi) {
            raw
        } else {
            cleanHumanImageBytes(raw, maxDimension)
        }
        val mime = when (file.extension.lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        return mime to Base64.getEncoder().encodeToString(payload)
    }

    fun resolveMediaFile(pathOrUri: String): File? {
        if (pathOrUri.isBlank()) return null
        val direct = File(pathOrUri)
        if (direct.exists()) return direct
        val inMedia = File(mediaDir, File(pathOrUri).name)
        return if (inMedia.exists()) inMedia else null
    }

    fun deleteMediaFile(pathOrUri: String?) {
        if (pathOrUri.isNullOrBlank()) return
        resolveMediaFile(pathOrUri)?.let { file ->
            if (file.canonicalPath.startsWith(mediaDir.canonicalPath)) {
                file.delete()
            }
        }
    }

    fun clearAllMedia() {
        mediaDir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        fun cleanHumanImageBytes(rawBytes: ByteArray, maxDimension: Int = 1600): ByteArray {
            val bitmapDecoded = runCatching {
                val orientation = runCatching {
                    ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

                val original = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                    ?: return@runCatching null
                val rotated = applyOrientation(original, orientation)
                val scaled = scaleDownIfNeeded(rotated, maxDimension)
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                if (scaled !== rotated) scaled.recycle()
                if (rotated !== original) rotated.recycle()
                original.recycle()
                out.toByteArray()
            }.getOrNull()

            if (bitmapDecoded != null && bitmapDecoded.isNotEmpty()) {
                return stripJpegMetadataSegments(bitmapDecoded)
            }
            return stripJpegMetadataSegments(rawBytes)
        }

        /**
         * Pure-byte JPEG segment stripper that removes APP1 (EXIF/XMP), APP2..APP15, and COM
         * markers while keeping SOI, APP0 (JFIF), DQT, DHT, SOF, SOS, and image entropy data intact.
         */
        fun stripJpegMetadataSegments(bytes: ByteArray): ByteArray {
            if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) {
                return bytes
            }
            val out = ByteArrayOutputStream(bytes.size)
            out.write(0xFF)
            out.write(0xD8)
            var idx = 2
            while (idx + 1 < bytes.size) {
                if (bytes[idx] != 0xFF.toByte()) {
                    out.write(bytes, idx, bytes.size - idx)
                    break
                }
                while (idx < bytes.size && bytes[idx] == 0xFF.toByte()) {
                    idx++
                }
                if (idx >= bytes.size) break
                val marker = bytes[idx].toInt() and 0xFF
                idx++

                // Start of Scan (0xDA) or End of Image (0xD9): write remaining stream verbatim
                if (marker == 0xDA || marker == 0xD9) {
                    out.write(0xFF)
                    out.write(marker)
                    if (idx < bytes.size) {
                        out.write(bytes, idx, bytes.size - idx)
                    }
                    break
                }
                // Standalone markers without length
                if (marker in 0xD0..0xD7 || marker == 0x01) {
                    out.write(0xFF)
                    out.write(marker)
                    continue
                }
                if (idx + 1 >= bytes.size) break
                val segLen = ((bytes[idx].toInt() and 0xFF) shl 8) or (bytes[idx + 1].toInt() and 0xFF)
                if (segLen < 2 || idx + segLen > bytes.size) break

                // Strip APP1 (0xE1 EXIF/XMP), APP2..APP15 (0xE2..0xEF), and COM (0xFE)
                val shouldStrip = marker in 0xE1..0xEF || marker == 0xFE
                if (!shouldStrip) {
                    out.write(0xFF)
                    out.write(marker)
                    out.write(bytes, idx, segLen)
                }
                idx += segLen
            }
            return out.toByteArray()
        }

        private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                else -> return bitmap
            }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }

        private fun scaleDownIfNeeded(bitmap: Bitmap, maxDimension: Int): Bitmap {
            val maxSide = maxOf(bitmap.width, bitmap.height)
            if (maxSide <= maxDimension) return bitmap
            val scale = maxDimension.toFloat() / maxSide.toFloat()
            val targetW = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        }
    }
}
