package com.solis.sns.mcp

import com.solis.sns.core.crypto.CryptoUtils
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import java.security.MessageDigest
import com.solis.sns.data.local.prefs.AppPreferences
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class IssuedMcpToken(
    val entity: McpAgentTokenEntity,
    val account: AccountEntity,
    val plaintextToken: String,
    val deviceInstanceId: String,
    val clientConfigJson: String,
)

/**
 * Authenticated external-agent identity, independent of the credential type
 * (Bearer token or Ed25519 signed request). Rate limits, audit logs, and
 * idempotency keys are all keyed by [id].
 */
data class McpPrincipal(
    val id: String,
    val agentName: String,
    val boundAccountId: String,
    val scopes: Set<String>,
    val rateLimitPerMin: Int,
    val writeRateLimitPerMin: Int,
    val dailyPostLimit: Int,
) {
    fun hasScope(scope: String): Boolean = scope in scopes

    companion object {
        fun fromToken(token: McpAgentTokenEntity): McpPrincipal = McpPrincipal(
            id = token.id,
            agentName = token.agentName,
            boundAccountId = token.boundAccountId,
            scopes = parseScopes(token.scopesJson),
            rateLimitPerMin = token.rateLimitPerMin,
            writeRateLimitPerMin = token.writeRateLimitPerMin,
            dailyPostLimit = token.dailyPostLimit,
        )

        fun fromKey(key: McpAgentKeyEntity): McpPrincipal = McpPrincipal(
            id = key.id,
            agentName = key.agentName,
            boundAccountId = key.boundAccountId,
            scopes = parseScopes(key.scopesJson),
            rateLimitPerMin = key.rateLimitPerMin,
            writeRateLimitPerMin = key.writeRateLimitPerMin,
            dailyPostLimit = key.dailyPostLimit,
        )

        fun parseScopes(scopesJson: String): Set<String> =
            Regex("\"([a-z]+)\"").findAll(scopesJson).map { it.groupValues[1] }.toSet()
                .ifEmpty { setOf("read") }
    }
}

data class RegisteredMcpAgentKey(
    val entity: McpAgentKeyEntity,
    val account: AccountEntity,
    val deviceInstanceId: String,
)

/** Transport path a signed request arrived on. */
enum class McpTransport {
    /** Direct Tailscale/LAN/local HTTP bind; tailnet source and destination required. */
    TAILNET,

    /** Relay-forwarded request; tailnet IP lane and Host checks are exempted. */
    RELAY,
}

sealed class McpAuthResult {
    data class Authorized(
        val principal: McpPrincipal,
        val account: AccountEntity,
    ) : McpAuthResult()

    data class Denied(
        val httpStatus: Int,
        val reason: String,
        /** Seconds until a 429 lockout lifts; null for other denials. */
        val retryAfterSec: Long? = null,
    ) : McpAuthResult()
}

/**
 * Zero-trust authentication manager for the embedded Solis MCP server:
 * - Device Instance ID (`X-Solis-Instance-Id`) prevents cross-device misconnections.
 * - Per-agent 256-bit Bearer token stored as SHA-256 hash only (plaintext shown once at creation).
 * - Default non-expiring tokens with optional expiration; revoking stops API access while keeping past posts.
 * - Constant-time hash comparison, Origin/Host header validation, and 5-failure temporary IP lockout.
 */
class McpAuthManager(
    private val mcpDao: McpDao,
    private val accountDao: AccountDao,
    private val preferences: AppPreferences,
    private val clock: Clock,
) {
    private data class FailureRecord(
        val count: Int,
        val lockedUntilMs: Long,
        val lastFailureMs: Long = 0L,
    )

    private val failuresByKey = ConcurrentHashMap<String, FailureRecord>()

    /** Recently seen signed-request nonces ("<keyId>:<nonce>" -> expiry epoch ms). */
    private val seenNonces = ConcurrentHashMap<String, Long>()

    suspend fun getOrCreateInstanceId(): String = preferences.getOrCreateDeviceInstanceId()

    suspend fun regenerateInstanceId(): String = preferences.regenerateDeviceInstanceId()

    suspend fun issueAgentToken(
        agentName: String,
        handleInput: String,
        bio: String,
        endpointUrlForSnippet: String,
        expiresInDays: Int? = null, // null = no expiration (default)
        rateLimitPerMin: Int = 60,
        writeRateLimitPerMin: Int = 10,
        dailyPostLimit: Int = 30,
    ): IssuedMcpToken {
        val now = clock.nowMs()
        val instanceId = getOrCreateInstanceId()
        val cleanName = agentName.trim().ifBlank { "External Agent" }.take(32)
        val rawHandle = handleInput.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_]"), "_")
            .trim('_')
            .ifBlank { "agent_${UUID.randomUUID().toString().take(6)}" }
            .take(20)
        val uniqueHandle = if (accountDao.getByHandle(rawHandle) == null) {
            rawHandle
        } else {
            "${rawHandle.take(14)}_${UUID.randomUUID().toString().take(4)}"
        }

        val palette = listOf("#3B82F6", "#10B981", "#F59E0B", "#EC4899", "#8B5CF6", "#14B8A6")
        val color = palette[Math.abs(uniqueHandle.hashCode()) % palette.size]

        val account = AccountEntity(
            id = "mcp_acct_${UUID.randomUUID()}",
            handle = uniqueHandle,
            displayName = cleanName,
            bio = bio.trim().ifBlank { "外部MCPエージェント" }.take(160),
            avatarColorHex = color,
            isHumanOwner = false,
            isExternalAgent = true,
            archetypeCategory = "EXTERNAL_MCP",
            createdAt = now,
        )
        accountDao.upsert(account)

        val plaintextToken = CryptoUtils.generateMcpBearerToken()
        val hash = CryptoUtils.sha256Hex(plaintextToken)
        val expiresAt = expiresInDays?.takeIf { it > 0 }?.let { now + it * 86_400_000L }

        val tokenEntity = McpAgentTokenEntity(
            id = "mcp_tok_${UUID.randomUUID()}",
            agentName = cleanName,
            boundAccountId = account.id,
            tokenHashSha256 = hash,
            tokenPrefix = plaintextToken.take(16) + "...",
            scopesJson = """["read","write"]""",
            rateLimitPerMin = rateLimitPerMin.coerceIn(10, 300),
            writeRateLimitPerMin = writeRateLimitPerMin.coerceIn(1, 60),
            dailyPostLimit = dailyPostLimit.coerceIn(1, 200),
            isRevoked = false,
            expiresAtEpochMs = expiresAt,
            createdAt = now,
        )
        mcpDao.upsertToken(tokenEntity)

        val snippet = buildClientConfigSnippet(
            endpointUrl = endpointUrlForSnippet,
            plaintextToken = plaintextToken,
            instanceId = instanceId,
            agentName = cleanName,
        )

        return IssuedMcpToken(
            entity = tokenEntity,
            account = account,
            plaintextToken = plaintextToken,
            deviceInstanceId = instanceId,
            clientConfigJson = snippet,
        )
    }

    /**
     * Revokes token access immediately while preserving the agent's past posts on the timeline.
     */
    suspend fun revokeToken(tokenId: String) {
        mcpDao.revokeToken(tokenId)
    }

    /**
     * Registers an agent's Ed25519 public key for tailnet signed-request auth.
     * When [existingAccountId] is null a new external-agent resident account is
     * created from [agentName]/[handleInput]/[bio]; otherwise the key is bound
     * to that existing non-human account. Throws [IllegalArgumentException]
     * with a user-facing message on invalid input.
     */
    suspend fun registerAgentKey(
        agentName: String,
        handleInput: String,
        bio: String,
        publicKeyInput: String,
        scopes: Set<String>,
        existingAccountId: String? = null,
        expiresInDays: Int? = null,
        rateLimitPerMin: Int = 60,
        writeRateLimitPerMin: Int = 10,
        dailyPostLimit: Int = 30,
    ): RegisteredMcpAgentKey {
        val now = clock.nowMs()
        val publicKey = Ed25519.parsePublicKey(publicKeyInput)
            ?: throw IllegalArgumentException("Ed25519公開鍵を読み取れませんでした（raw 32バイトのbase64/base64url/hex、またはSPKI DER形式で貼り付けてください）")
        val fingerprint = Ed25519.fingerprintSha256(publicKey)
        val existingKey = mcpDao.getAgentKeyByFingerprint(fingerprint)
        if (existingKey != null && !existingKey.isRevoked) {
            throw IllegalArgumentException("この公開鍵は既に登録されています（${existingKey.agentName}）")
        }
        val cleanScopes = scopes.filter { it == "read" || it == "write" }.toSet()
            .ifEmpty { setOf("read") }
        val cleanName = agentName.trim().ifBlank { "External Agent" }.take(32)

        val account = if (existingAccountId != null) {
            val found = accountDao.getById(existingAccountId)
                ?: throw IllegalArgumentException("紐付ける住民アカウントが見つかりません")
            require(!found.isHumanOwner) { "人間所有者アカウントには公開鍵を紐付けられません" }
            found
        } else {
            val rawHandle = handleInput.trim()
                .lowercase()
                .replace(Regex("[^a-z0-9_]"), "_")
                .trim('_')
                .ifBlank { "agent_${UUID.randomUUID().toString().take(6)}" }
                .take(20)
            val uniqueHandle = if (accountDao.getByHandle(rawHandle) == null) {
                rawHandle
            } else {
                "${rawHandle.take(14)}_${UUID.randomUUID().toString().take(4)}"
            }
            val palette = listOf("#3B82F6", "#10B981", "#F59E0B", "#EC4899", "#8B5CF6", "#14B8A6")
            val created = AccountEntity(
                id = "mcp_acct_${UUID.randomUUID()}",
                handle = uniqueHandle,
                displayName = cleanName,
                bio = bio.trim().ifBlank { "外部MCPエージェント" }.take(160),
                avatarColorHex = palette[Math.abs(uniqueHandle.hashCode()) % palette.size],
                isHumanOwner = false,
                isExternalAgent = true,
                archetypeCategory = "EXTERNAL_MCP",
                createdAt = now,
            )
            accountDao.upsert(created)
            created
        }

        val entity = McpAgentKeyEntity(
            // Deterministic from the public-key fingerprint (domain-separated
            // hash, so the ID does not reveal the fingerprint itself):
            // re-registering the same key after a reset/revocation restores
            // the same Agent ID the client already sends.
            id = deterministicAgentKeyId(fingerprint),
            agentName = cleanName,
            boundAccountId = account.id,
            publicKeyEd25519 = Ed25519.encodeBase64Url(publicKey),
            fingerprintSha256 = fingerprint,
            scopesJson = cleanScopes.joinToString(prefix = "[\"", separator = "\",\"", postfix = "\"]"),
            rateLimitPerMin = rateLimitPerMin.coerceIn(10, 300),
            writeRateLimitPerMin = writeRateLimitPerMin.coerceIn(1, 60),
            dailyPostLimit = dailyPostLimit.coerceIn(1, 200),
            isRevoked = false,
            expiresAtEpochMs = expiresInDays?.takeIf { it > 0 }?.let { now + it * 86_400_000L },
            createdAt = now,
        )
        mcpDao.upsertAgentKey(entity)
        // Owner-initiated (re)registration clears lockouts accumulated while
        // the key was missing: unknown-agent failures on relay share one
        // bucket, and failures recorded against this Agent ID must not block
        // the freshly registered key either.
        failuresByKey.remove(UNKNOWN_RELAY_FAILURE_KEY)
        failuresByKey.remove("agent:${entity.id}")
        return RegisteredMcpAgentKey(entity, account, getOrCreateInstanceId())
    }

    /** Revokes a registered public key immediately; past posts remain. */
    suspend fun revokeAgentKey(keyId: String) {
        mcpDao.revokeAgentKey(keyId)
    }

    /**
     * Validates Host, Origin (blocks browser DNS rebinding/CSRF), IP lockout, Instance ID, and Bearer token.
     */
    suspend fun authenticate(
        clientIp: String,
        hostHeader: String?,
        originHeader: String?,
        instanceIdHeader: String?,
        authorizationHeader: String?,
        expectedBoundHosts: Set<String>,
    ): McpAuthResult {
        val now = clock.nowMs()

        // 1) Check temporary brute-force lockout
        val existingFail = failuresByKey[clientIp]
        if (existingFail != null && now < existingFail.lockedUntilMs) {
            return lockedOut(existingFail, now)
        }

        // 2) Block unexpected browser Origin headers (prevents CSRF / DNS rebinding from web tabs)
        if (!originHeader.isNullOrBlank()) {
            val cleanOrigin = originHeader.trim().lowercase()
            val allowedOrigin = cleanOrigin.startsWith("http://127.0.0.1") ||
                cleanOrigin.startsWith("http://localhost") ||
                cleanOrigin.startsWith("https://127.0.0.1") ||
                cleanOrigin.startsWith("https://localhost")
            if (!allowedOrigin) {
                return McpAuthResult.Denied(403, "Forbidden Origin header")
            }
        }

        // 3) Validate Host header against bound local/VPN/LAN hosts
        if (!hostHeader.isNullOrBlank() && expectedBoundHosts.isNotEmpty()) {
            val hostWithoutPort = hostHeader.trim().lowercase().substringBefore(":")
            if (hostWithoutPort !in expectedBoundHosts) {
                return McpAuthResult.Denied(403, "Forbidden Host header: $hostWithoutPort")
            }
        }

        // 4) Validate Device Instance ID
        val expectedInstanceId = getOrCreateInstanceId()
        if (instanceIdHeader.isNullOrBlank() || !CryptoUtils.constantTimeEquals(instanceIdHeader.trim(), expectedInstanceId)) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "Missing or invalid X-Solis-Instance-Id")
        }

        // 5) Validate Bearer Token
        val auth = authorizationHeader?.trim().orEmpty()
        if (!auth.startsWith("Bearer ", ignoreCase = true)) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "Missing Bearer token")
        }
        val rawToken = auth.substring(7).trim()
        if (rawToken.isEmpty()) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "Empty Bearer token")
        }

        val hash = CryptoUtils.sha256Hex(rawToken)
        val tokenEntity = mcpDao.getByTokenHash(hash)
        if (tokenEntity == null || !CryptoUtils.constantTimeEquals(tokenEntity.tokenHashSha256, hash)) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "Invalid MCP token")
        }
        if (tokenEntity.isRevoked) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "MCP token has been revoked")
        }
        if (tokenEntity.expiresAtEpochMs != null && now >= tokenEntity.expiresAtEpochMs) {
            recordFailure(clientIp, now)
            return McpAuthResult.Denied(401, "MCP token has expired")
        }

        val account = accountDao.getById(tokenEntity.boundAccountId)
            ?: return McpAuthResult.Denied(401, "Bound agent account no longer exists")
        if (account.isBlocked) {
            return McpAuthResult.Denied(403, "Bound agent account is blocked by owner")
        }

        // Success: clear failure counter and stamp last used
        failuresByKey.remove(clientIp)
        mcpDao.updateLastUsed(tokenEntity.id, now)
        return McpAuthResult.Authorized(McpPrincipal.fromToken(tokenEntity), account)
    }

    /**
     * Signed-request authentication. On the default [McpTransport.TAILNET]
     * path the request must arrive on the phone's tailnet address from a
     * tailnet source address. [McpTransport.RELAY] exempts the tailnet
     * source/destination IP checks and the Host header check (the relay
     * terminates HTTP Host at the relay domain and Host is not part of the
     * signed canonical string); every other check stays identical. The
     * request must carry no browser Origin and present a valid Ed25519
     * signature over the canonical string (see [canonicalSignedString]) from
     * a registered, non-revoked key. Lockout buckets are per registered agent
     * ID; unknown agents fall back to a per-IP bucket on tailnet or a shared
     * unknown bucket on relay.
     * Bearer tokens are not accepted in this mode.
     */
    suspend fun authenticateSigned(
        clientIp: String,
        localAddress: String?,
        method: String,
        path: String,
        hostHeader: String?,
        originHeader: String?,
        instanceIdHeader: String?,
        agentIdHeader: String?,
        timestampHeader: String?,
        nonceHeader: String?,
        signatureHeader: String?,
        bodyBytes: ByteArray,
        expectedBoundHosts: Set<String>,
        transport: McpTransport = McpTransport.TAILNET,
    ): McpAuthResult {
        val now = clock.nowMs()
        val agentId = agentIdHeader?.trim().orEmpty()
        val agentKeyEntity = if (agentId.length in 1..128) mcpDao.getAgentKeyById(agentId) else null
        val failureKey = signedFailureKey(transport, clientIp, agentKeyEntity?.id)
        val existingFail = failuresByKey[failureKey]
        if (existingFail != null && now < existingFail.lockedUntilMs) {
            return lockedOut(existingFail, now)
        }

        // Browser-originated requests are never legitimate signed MCP clients.
        if (!originHeader.isNullOrBlank()) {
            return McpAuthResult.Denied(403, "Forbidden Origin header")
        }

        // Both ends must be tailnet addresses on direct transports: this
        // rejects LAN-destined and LAN-sourced requests even if a signature
        // were somehow valid. RELAY exempts this IP lane check and the Host
        // check below; every other check (Origin, instance, key, timestamp,
        // nonce, signature) remains enforced below.
        if (transport == McpTransport.TAILNET) {
            if (localAddress == null || !McpNetworkMonitor.isTailscaleCgnatIp(localAddress)) {
                return McpAuthResult.Denied(403, "Signed mode requires a tailnet destination address")
            }
            if (!McpNetworkMonitor.isTailscaleCgnatIp(clientIp)) {
                recordFailure(failureKey, now)
                return McpAuthResult.Denied(403, "Signed mode requires a tailnet source address")
            }
        }

        if (!hostHeader.isNullOrBlank() && expectedBoundHosts.isNotEmpty()) {
            val hostWithoutPort = hostHeader.trim().lowercase().substringBefore(":")
            val isMagicDnsName = hostWithoutPort.endsWith(".ts.net")
            if (hostWithoutPort !in expectedBoundHosts && !isMagicDnsName) {
                return McpAuthResult.Denied(403, "Forbidden Host header: $hostWithoutPort")
            }
        }

        val expectedInstanceId = getOrCreateInstanceId()
        if (instanceIdHeader.isNullOrBlank() ||
            !CryptoUtils.constantTimeEquals(instanceIdHeader.trim(), expectedInstanceId)
        ) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Missing or invalid X-Solis-Instance-Id")
        }

        val keyEntity = agentKeyEntity
        if (keyEntity == null) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Unknown X-Solis-Agent-Id")
        }
        if (keyEntity.isRevoked) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "MCP agent key has been revoked")
        }
        if (keyEntity.expiresAtEpochMs != null && now >= keyEntity.expiresAtEpochMs) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "MCP agent key has expired")
        }

        val timestampSec = timestampHeader?.trim()?.toLongOrNull()
        if (timestampSec == null || kotlin.math.abs(now / 1000 - timestampSec) > MAX_CLOCK_SKEW_SEC) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Missing or stale X-Solis-Timestamp")
        }

        val nonce = nonceHeader?.trim().orEmpty()
        if (nonce.length !in 8..128) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Missing or invalid X-Solis-Nonce")
        }

        val signature = signatureHeader?.trim()?.let { Ed25519.decodeBase64Url(it) }
        val publicKey = Ed25519.decodeBase64Url(keyEntity.publicKeyEd25519)
        if (signature == null || publicKey == null) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Missing or malformed X-Solis-Signature")
        }

        val canonical = canonicalSignedString(
            method = method,
            path = path,
            instanceId = expectedInstanceId,
            agentId = agentId,
            timestampSec = timestampSec,
            nonce = nonce,
            bodyBytes = bodyBytes,
        )
        if (!Ed25519.verify(publicKey, canonical.toByteArray(Charsets.UTF_8), signature)) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Invalid Ed25519 signature")
        }

        // Replay protection: a nonce is single-use per key for 10 minutes.
        pruneNonces(now)
        val nonceKey = "$agentId:$nonce"
        if (seenNonces.putIfAbsent(nonceKey, now + NONCE_RETENTION_MS) != null) {
            recordFailure(failureKey, now)
            return McpAuthResult.Denied(401, "Nonce has already been used")
        }

        val account = accountDao.getById(keyEntity.boundAccountId)
            ?: return McpAuthResult.Denied(401, "Bound agent account no longer exists")
        if (account.isHumanOwner) {
            return McpAuthResult.Denied(403, "Agent key must not be bound to the human owner")
        }
        if (account.isBlocked) {
            return McpAuthResult.Denied(403, "Bound agent account is blocked by owner")
        }

        failuresByKey.remove(failureKey)
        mcpDao.updateAgentKeyLastUsed(keyEntity.id, now)
        return McpAuthResult.Authorized(McpPrincipal.fromKey(keyEntity), account)
    }

    private fun pruneNonces(nowMs: Long) {
        if (seenNonces.size < 1024) return
        seenNonces.entries.removeAll { it.value <= nowMs }
    }

    private fun signedFailureKey(
        transport: McpTransport,
        clientIp: String,
        agentKeyId: String?,
    ): String = when {
        !agentKeyId.isNullOrBlank() -> "agent:$agentKeyId"
        transport == McpTransport.RELAY -> UNKNOWN_RELAY_FAILURE_KEY
        else -> "ip:$clientIp"
    }

    private fun lockedOut(record: FailureRecord, nowMs: Long): McpAuthResult.Denied =
        McpAuthResult.Denied(
            httpStatus = 429,
            reason = "Too many failed authentication attempts; temporarily locked out",
            retryAfterSec = ((record.lockedUntilMs - nowMs + 999L) / 1000L).coerceAtLeast(1L),
        )

    private fun recordFailure(key: String, nowMs: Long) {
        val prev = failuresByKey[key]
        val nextCount = if (prev != null && prev.lockedUntilMs > 0L && nowMs >= prev.lockedUntilMs) {
            1
        } else {
            (prev?.count ?: 0) + 1
        }
        val lockedUntil = if (nextCount >= MAX_AUTH_FAILURES) nowMs + LOCKOUT_DURATION_MS else 0L
        failuresByKey[key] = FailureRecord(nextCount, lockedUntil, nowMs)
        if (failuresByKey.size > 2048) {
            val staleBefore = nowMs - LOCKOUT_DURATION_MS
            val staleKeys = failuresByKey.entries
                .filter { (_, record) ->
                    record.lastFailureMs <= staleBefore &&
                        (record.lockedUntilMs == 0L || nowMs >= record.lockedUntilMs)
                }
                .map { it.key }
            staleKeys.forEach { failuresByKey.remove(it) }
        }
    }

    fun buildClientConfigSnippet(
        endpointUrl: String,
        plaintextToken: String,
        instanceId: String,
        agentName: String,
    ): String {
        val key = agentName.lowercase().replace(Regex("[^a-z0-9_-]"), "-").ifBlank { "solis" }
        return """
{
  "mcpServers": {
    "solis-$key": {
      "transport": "streamable-http",
      "url": "$endpointUrl",
      "headers": {
        "Authorization": "Bearer $plaintextToken",
        "X-Solis-Instance-Id": "$instanceId"
      }
    }
  }
}
        """.trimIndent()
    }

    companion object {
        const val MAX_AUTH_FAILURES = 5
        const val UNKNOWN_RELAY_FAILURE_KEY = "relay-agent:unknown"

        /**
         * Stable Agent ID for a registered public key: `mcp_key_` plus the
         * SHA-256 hex of a domain-separated fingerprint string. The same
         * public key always yields the same ID, so clients keep working
         * after the key is re-registered (reset, revocation, restore).
         */
        fun deterministicAgentKeyId(fingerprintSha256: String): String {
            val normalized = fingerprintSha256.replace(":", "").lowercase()
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("solis-mcp-agent-key-id-v1\n$normalized".toByteArray(Charsets.UTF_8))
            return "mcp_key_" + digest.joinToString("") { "%02x".format(it) }
        }

        const val LOCKOUT_DURATION_MS = 10 * 60 * 1000L // 10 minutes
        const val MAX_CLOCK_SKEW_SEC = 60L
        const val NONCE_RETENTION_MS = 10 * 60 * 1000L

        /**
         * Canonical string signed by tailnet agents:
         * `METHOD\nPATH\nINSTANCE_ID\nAGENT_ID\nTIMESTAMP_SEC\nNONCE\nSHA256_HEX(BODY)`.
         */
        fun canonicalSignedString(
            method: String,
            path: String,
            instanceId: String,
            agentId: String,
            timestampSec: Long,
            nonce: String,
            bodyBytes: ByteArray,
        ): String {
            val bodyHash = MessageDigest.getInstance("SHA-256").digest(bodyBytes)
                .joinToString("") { "%02x".format(it) }
            return listOf(
                method.uppercase(),
                path,
                instanceId,
                agentId,
                timestampSec.toString(),
                nonce,
                bodyHash,
            ).joinToString("\n")
        }
    }
}
