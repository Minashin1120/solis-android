package com.solis.sns.mcp

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64

/**
 * Minimal pure-Kotlin Ed25519 signature verification (RFC 8032).
 *
 * Android only exposes Ed25519 through JCA from API 33, while Solis supports
 * API 26+, so verification is implemented directly on [BigInteger] field
 * arithmetic. Only verification is provided: private keys never enter Solis.
 * The equation checked is `[S]B = R + [H(R || A || M)]A` with canonical
 * encodings, `S < L`, and prime-order subgroup checks for `A` and `R`.
 */
object Ed25519 {

    const val PUBLIC_KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val Q: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger =
        BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = mod(BigInteger.valueOf(-121665).multiply(inv(BigInteger.valueOf(121666))))
    private val I: BigInteger = BigInteger.valueOf(2).modPow(Q.subtract(BigInteger.ONE).shiftRight(2), Q)

    private data class Point(val x: BigInteger, val y: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)
    private val BASE: Point by lazy {
        val by = mod(BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))))
        recoverX(by, signBit = 0)?.let { Point(it, by) }
            ?: error("Ed25519 base point recovery failed")
    }

    /** Returns true iff [signature] is a valid Ed25519 signature of [message] under [publicKey]. */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        val a = decodePoint(publicKey) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val r = decodePoint(rBytes) ?: return false
        val s = littleEndianToBigInteger(signature.copyOfRange(32, 64))
        if (s >= L) return false
        // Reject small-order / non-subgroup points (identity included).
        if (!isInPrimeOrderSubgroup(a) || !isInPrimeOrderSubgroup(r)) return false

        val digest = MessageDigest.getInstance("SHA-512").apply {
            update(rBytes)
            update(publicKey)
            update(message)
        }.digest()
        val k = littleEndianToBigInteger(digest).mod(L)

        val left = scalarMultiply(BASE, s)
        val right = addPoints(r, scalarMultiply(a, k))
        return left.x == right.x && left.y == right.y
    }

    /** True iff [publicKey] is a canonical encoding of a prime-order subgroup point. */
    fun isValidPublicKey(publicKey: ByteArray): Boolean {
        if (publicKey.size != PUBLIC_KEY_BYTES) return false
        val point = decodePoint(publicKey) ?: return false
        return isInPrimeOrderSubgroup(point)
    }

    /**
     * Parses a user-pasted Ed25519 public key. Accepts raw 32-byte keys encoded
     * as base64 / base64url / hex, and DER SubjectPublicKeyInfo (44 bytes, as
     * produced by `openssl pkey -pubout -outform DER`) in base64 / hex.
     * Returns the raw 32 bytes, or null when unparsable or not a valid point.
     */
    fun parsePublicKey(input: String): ByteArray? {
        val cleaned = input.trim()
            .removePrefix("-----BEGIN PUBLIC KEY-----")
            .removeSuffix("-----END PUBLIC KEY-----")
            .replace(Regex("\\s+"), "")
        if (cleaned.isEmpty()) return null

        val candidates = mutableListOf<ByteArray>()
        runCatching { Base64.getUrlDecoder().decode(padBase64(cleaned)) }.getOrNull()?.let(candidates::add)
        runCatching { Base64.getDecoder().decode(padBase64(cleaned)) }.getOrNull()?.let(candidates::add)
        hexToBytes(cleaned.removePrefix("0x"))?.let(candidates::add)

        for (candidate in candidates) {
            val raw = when {
                candidate.size == PUBLIC_KEY_BYTES -> candidate
                candidate.size == SPKI_PREFIX.size + PUBLIC_KEY_BYTES &&
                    candidate.copyOfRange(0, SPKI_PREFIX.size).contentEquals(SPKI_PREFIX) ->
                    candidate.copyOfRange(SPKI_PREFIX.size, candidate.size)
                else -> null
            } ?: continue
            if (isValidPublicKey(raw)) return raw
        }
        return null
    }

    /** SHA-256 fingerprint of the raw public key, formatted as colon-separated hex. */
    fun fingerprintSha256(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return digest.joinToString(":") { "%02x".format(it) }
    }

    fun encodeBase64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decodeBase64Url(input: String): ByteArray? =
        runCatching { Base64.getUrlDecoder().decode(padBase64(input.trim())) }.getOrNull()

    private val SPKI_PREFIX: ByteArray = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
    )

    private fun padBase64(value: String): String {
        val remainder = value.length % 4
        return if (remainder == 0) value else value + "=".repeat(4 - remainder)
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0 || hex.isEmpty()) return null
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun littleEndianToBigInteger(bytes: ByteArray): BigInteger {
        var result = BigInteger.ZERO
        for (i in bytes.indices.reversed()) {
            result = result.shiftLeft(8).add(BigInteger.valueOf((bytes[i].toInt() and 0xFF).toLong()))
        }
        return result
    }

    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val signBit = (bytes[31].toInt() shr 7) and 1
        val yBytes = bytes.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7F).toByte()
        val y = littleEndianToBigInteger(yBytes)
        if (y >= Q) return null // non-canonical encoding
        val x = recoverX(y, signBit) ?: return null
        if (x.signum() == 0 && signBit == 1) return null // RFC 8032: x = 0 with sign bit set is invalid
        return Point(x, y)
    }

    /** Recovers x from y on -x^2 + y^2 = 1 + d x^2 y^2, choosing the root with the given sign bit. */
    private fun recoverX(y: BigInteger, signBit: Int): BigInteger? {
        val y2 = mod(y.multiply(y))
        val numerator = mod(y2.subtract(BigInteger.ONE))
        val denominator = mod(D.multiply(y2).add(BigInteger.ONE))
        if (denominator.signum() == 0) return null
        val xx = mod(numerator.multiply(inv(denominator)))
        // x = xx^((q+3)/8); if that squares to -xx, multiply by sqrt(-1).
        var x = xx.modPow(Q.add(BigInteger.valueOf(3)).shiftRight(3), Q)
        val x2 = mod(x.multiply(x))
        when {
            x2 == xx -> Unit
            x2 == mod(xx.negate()) -> x = mod(x.multiply(I))
            else -> return null
        }
        if (mod(x.multiply(x)) != xx) return null
        if ((x.testBit(0).let { if (it) 1 else 0 }) != signBit) {
            x = Q.subtract(x)
        }
        return x
    }

    private fun isInPrimeOrderSubgroup(point: Point): Boolean {
        if (point.x.signum() == 0 && point.y == BigInteger.ONE) return false
        val result = scalarMultiply(point, L)
        return result.x.signum() == 0 && result.y == BigInteger.ONE
    }

    private fun addPoints(p: Point, q: Point): Point {
        val x1x2 = mod(p.x.multiply(q.x))
        val y1y2 = mod(p.y.multiply(q.y))
        val dxxyy = mod(D.multiply(x1x2).multiply(y1y2))
        val x3 = mod(
            p.x.multiply(q.y).add(q.x.multiply(p.y))
                .multiply(inv(BigInteger.ONE.add(dxxyy))),
        )
        val y3 = mod(
            y1y2.add(x1x2)
                .multiply(inv(BigInteger.ONE.subtract(dxxyy))),
        )
        return Point(x3, y3)
    }

    private fun scalarMultiply(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var addend = point
        var remaining = scalar
        while (remaining.signum() > 0) {
            if (remaining.testBit(0)) result = addPoints(result, addend)
            addend = addPoints(addend, addend)
            remaining = remaining.shiftRight(1)
        }
        return result
    }

    private fun mod(value: BigInteger): BigInteger = value.mod(Q)

    private fun inv(value: BigInteger): BigInteger = mod(value).modInverse(Q)
}
