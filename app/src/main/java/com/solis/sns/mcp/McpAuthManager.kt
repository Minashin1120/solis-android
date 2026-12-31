package com.solis.sns.mcp

import com.solis.sns.core.crypto.CryptoUtils
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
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

sealed class McpAuthResult {
    data class Authorized(
        val token: McpAgentTokenEntity,
        val account: AccountEntity,
    ) : McpAuthResult()

    data class Denied(
        val httpStatus: Int,
        val reason: String,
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
    private data class FailureRecord(val count: Int, val lockedUntilMs: Long)

    private val failuresByIp = ConcurrentHashMap<String, FailureRecord>()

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
        val existingFail = failuresByIp[clientIp]
        if (existingFail != null && now < existingFail.lockedUntilMs) {
            return McpAuthResult.Denied(429, "Too many failed authentication attempts; temporarily locked out")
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
        failuresByIp.remove(clientIp)
        mcpDao.updateLastUsed(tokenEntity.id, now)
        return McpAuthResult.Authorized(tokenEntity, account)
    }

    private fun recordFailure(clientIp: String, nowMs: Long) {
        val prev = failuresByIp[clientIp]
        val nextCount = if (prev != null && prev.lockedUntilMs > 0L && nowMs >= prev.lockedUntilMs) {
            1
        } else {
            (prev?.count ?: 0) + 1
        }
        val lockedUntil = if (nextCount >= MAX_AUTH_FAILURES) nowMs + LOCKOUT_DURATION_MS else 0L
        failuresByIp[clientIp] = FailureRecord(nextCount, lockedUntil)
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
        const val LOCKOUT_DURATION_MS = 10 * 60 * 1000L // 10 minutes
    }
}
