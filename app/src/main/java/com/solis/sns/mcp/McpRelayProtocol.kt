package com.solis.sns.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Base64

/** Incoming frame from the relay to the Android phone. */
sealed class McpRelayIncoming {
    data class HelloAck(val raw: String) : McpRelayIncoming()
    data class Request(
        val id: String,
        val headers: Map<String, String>,
        val bodyBytes: ByteArray,
    ) : McpRelayIncoming()
    data class Other(val type: String) : McpRelayIncoming()
    data class Invalid(val reason: String) : McpRelayIncoming()
}

/**
 * Pure wire helpers for the MCP relay transport. MCP JSON-RPC payloads are
 * carried as untouched Base64 bytes because Ed25519 signatures cover the exact
 * body bytes. No relay helper logs or retains secrets/signatures/nonces.
 */
object McpRelayProtocol {
    const val MAX_BODY_BYTES = 4 * 1024 * 1024
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024
    const val MAX_BACKOFF_MS = 60_000L
    const val MIN_SECRET_LENGTH = 16
    const val MAX_SECRET_LENGTH = 512
    const val MAX_REQUEST_ID_LENGTH = 128
    const val MAX_HEADERS = 32
    const val MAX_HEADER_NAME_LENGTH = 64
    const val MAX_HEADER_VALUE_LENGTH = 4096
    const val MAX_CONCURRENT_REQUESTS = 8
    const val HELLO_TIMEOUT_MS = 15_000L
    const val STABLE_SESSION_MS = 30_000L
    private const val MAX_BODY_BASE64_CHARS = ((MAX_BODY_BYTES + 2) / 3) * 4

    const val CLOSE_UNAUTHORIZED = 4001
    const val CLOSE_INSTANCE_DENIED = 4003
    const val CLOSE_HELLO_TIMEOUT = 4008
    const val CLOSE_RATE_LIMITED = 4029
    const val CLOSE_PROTOCOL_ERROR = 4400

    /** Close codes the Android client must not retry (authentication/config failure). */
    val FATAL_CLOSE_CODES = setOf(CLOSE_UNAUTHORIZED, CLOSE_INSTANCE_DENIED)

    private val json = Json { ignoreUnknownKeys = true }

    /** Returns null when [raw] is an acceptable relay URL, otherwise a user-facing reason. */
    fun validateRelayUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "リレーURLを入力してください"
        if (trimmed.length > 2048) return "リレーURLが長すぎます"
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return "リレーURLに空白や制御文字は使えません"
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return "リレーURLの形式が不正です"
        if (!uri.scheme.equals("wss", ignoreCase = true)) {
            return "リレーURLは wss:// で始まる必要があります"
        }
        if (uri.userInfo != null) return "リレーURLにユーザー情報を含めないでください"
        if (uri.rawQuery != null) return "リレーURLにクエリを含めないでください"
        if (uri.rawFragment != null) return "リレーURLにフラグメントを含めないでください"
        if (uri.host.isNullOrBlank()) return "リレーURLにホスト名が必要です"
        if (uri.port !in -1..65535) return "リレーURLのポートが不正です"
        return null
    }

    /** Returns null when [raw] is an acceptable relay secret, otherwise a user-facing reason. */
    fun validateRelaySecret(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "リレーシークレットを入力してください"
        if (trimmed.length !in MIN_SECRET_LENGTH..MAX_SECRET_LENGTH) {
            return "リレーシークレットは${MIN_SECRET_LENGTH}〜${MAX_SECRET_LENGTH}文字で入力してください"
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return "リレーシークレットに空白や制御文字は使えません"
        }
        return null
    }

    /** Normalized origin (`wss://host:port`) used to bind a stored secret to the relay host. */
    fun relayOrigin(raw: String): String? {
        if (validateRelayUrl(raw) != null) return null
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port == -1) 443 else uri.port
        return "$scheme://$host:$port"
    }

    /** Agent-facing HTTPS endpoint for a relay URL (`wss://host[:port]/...` -> `https://host[:port]/mcp`). */
    fun agentEndpointUrl(relayUrl: String): String? {
        if (validateRelayUrl(relayUrl) != null) return null
        val uri = runCatching { URI(relayUrl.trim()) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val hostPart = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val portPart = if (uri.port != -1) ":${uri.port}" else ""
        return "https://$hostPart$portPart/mcp"
    }

    fun encodeHelloFrame(instanceId: String, secret: String): String =
        buildJsonObject {
            put("type", "hello")
            put("instanceId", instanceId)
            put("secret", secret)
        }.toString()

    fun encodeResponseFrame(
        id: String,
        status: Int,
        bodyBytes: ByteArray,
        retryAfterSec: Long? = null,
    ): String =
        buildJsonObject {
            put("type", "response")
            put("id", id)
            put("status", status)
            put("bodyBase64", Base64.getEncoder().encodeToString(bodyBytes))
            // Only a phone-side 429 lockout carries this; relays validate the
            // range again before emitting it as the Retry-After header.
            if (status == 429 && retryAfterSec != null && retryAfterSec in 1..3600L) {
                put("retryAfterSec", retryAfterSec)
            }
        }.toString()

    /** Metadata-only notification event; never carries post/notification bodies. */
    fun encodeNotificationEventFrame(
        count: Int,
        unreadCount: Int? = null,
        latestCreatedAtEpochMs: Long? = null,
    ): String = buildJsonObject {
        put("type", "event")
        put("event", "notification")
        put("count", count)
        if (unreadCount != null) put("unreadCount", unreadCount)
        if (latestCreatedAtEpochMs != null) put("latestCreatedAtEpochMs", latestCreatedAtEpochMs)
    }.toString()

    fun parseIncomingFrame(raw: String): McpRelayIncoming {
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_FRAME_BYTES) {
            return McpRelayIncoming.Invalid("Frame too large")
        }
        return runCatching { parseIncomingFrameUnsafe(raw) }
            .getOrElse { McpRelayIncoming.Invalid("Malformed frame") }
    }

    private fun parseIncomingFrameUnsafe(raw: String): McpRelayIncoming {
        val obj = json.parseToJsonElement(raw) as? JsonObject
            ?: return McpRelayIncoming.Invalid("Malformed JSON")
        val type = obj["type"].primitiveTextOrNull()
            ?: return McpRelayIncoming.Invalid("Missing type")
        return when (type) {
            "hello_ok" -> McpRelayIncoming.HelloAck(raw)
            "request" -> parseRequest(obj)
            "response", "event", "error" -> McpRelayIncoming.Other(type)
            else -> McpRelayIncoming.Other(type)
        }
    }

    private fun parseRequest(obj: JsonObject): McpRelayIncoming {
        val id = obj["id"].primitiveTextOrNull()
            ?.takeIf { it.isNotBlank() && it.length <= MAX_REQUEST_ID_LENGTH }
            ?: return McpRelayIncoming.Invalid("Missing request id")
        val headersObj = obj["headers"] as? JsonObject
            ?: return McpRelayIncoming.Invalid("Missing headers")
        if (headersObj.size > MAX_HEADERS) return McpRelayIncoming.Invalid("Too many headers")
        val headers = mutableMapOf<String, String>()
        for ((k, v) in headersObj) {
            if (k.length > MAX_HEADER_NAME_LENGTH) return McpRelayIncoming.Invalid("Invalid header name")
            val text = v.primitiveTextOrNull() ?: continue
            if (text.length > MAX_HEADER_VALUE_LENGTH) {
                return McpRelayIncoming.Invalid("Invalid header value")
            }
            headers[k.lowercase()] = text
        }
        val bodyBase64 = obj["bodyBase64"].primitiveTextOrNull()
            ?: return McpRelayIncoming.Invalid("Missing bodyBase64")
        if (bodyBase64.length > MAX_BODY_BASE64_CHARS) {
            return McpRelayIncoming.Invalid("Body too large")
        }
        val bodyBytes = runCatching { Base64.getDecoder().decode(bodyBase64) }.getOrNull()
            ?: return McpRelayIncoming.Invalid("Invalid bodyBase64")
        if (bodyBytes.size > MAX_BODY_BYTES) return McpRelayIncoming.Invalid("Body too large")
        return McpRelayIncoming.Request(id = id, headers = headers, bodyBytes = bodyBytes)
    }

    private fun JsonElement?.primitiveTextOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull

    /**
     * Exponential backoff with additive jitter, capped at [MAX_BACKOFF_MS].
     * [jitterFraction] is expected in 0..1 and maps to a 0.5x..1.5x factor.
     */
    fun backoffDelayMs(
        attempt: Int,
        jitterFraction: Double = Math.random(),
        maxMs: Long = MAX_BACKOFF_MS,
    ): Long {
        val exp = (attempt.coerceAtLeast(1) - 1).coerceAtMost(20)
        val base = (1000L shl exp).coerceAtMost(maxMs)
        val factor = 0.5 + jitterFraction.coerceIn(0.0, 1.0)
        return (base * factor).toLong().coerceIn(0L, maxMs)
    }
}
