package com.solis.sns.mcp

import android.annotation.SuppressLint
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.solis.sns.core.crypto.InMemorySecretCipher
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.prefs.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

// Unit tests run on the JVM (JDK 21), where JCA Ed25519 is available even
// though Android only exposes it from API 33. Production code verifies
// signatures with the pure-Kotlin Ed25519 implementation instead.
@SuppressLint("NewApi")
class McpSignedAuthTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `Ed25519 verify matches RFC 8032 test vector and rejects tampering`() {
        // RFC 8032, TEST 1 (empty message)
        val publicKey = hex(
            "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
        )
        val signature = hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )
        assertTrue(Ed25519.isValidPublicKey(publicKey))
        assertTrue(Ed25519.verify(publicKey, ByteArray(0), signature))
        assertFalse(Ed25519.verify(publicKey, "x".toByteArray(), signature))

        val tampered = signature.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse(Ed25519.verify(publicKey, ByteArray(0), tampered))
        assertFalse(Ed25519.verify(publicKey, ByteArray(0), signature.copyOf(63)))
        assertFalse(Ed25519.isValidPublicKey(ByteArray(32))) // identity-ish / small order
    }

    @Test
    fun `parsePublicKey accepts raw base64url hex and SPKI forms`() {
        val keyPair = generateKeyPair()
        val raw = rawPublicKey(keyPair)
        val spki = keyPair.public.encoded

        assertTrue(raw.contentEquals(Ed25519.parsePublicKey(Ed25519.encodeBase64Url(raw))))
        assertTrue(raw.contentEquals(Ed25519.parsePublicKey(Base64.getEncoder().encodeToString(raw))))
        assertTrue(raw.contentEquals(Ed25519.parsePublicKey(raw.joinToString("") { "%02x".format(it) })))
        assertTrue(raw.contentEquals(Ed25519.parsePublicKey(Base64.getEncoder().encodeToString(spki))))
        assertNull(Ed25519.parsePublicKey("not a key"))
        assertNull(Ed25519.parsePublicKey(""))
        assertNotNull(Ed25519.fingerprintSha256(raw))
    }

    @Test
    fun `tailnet signed auth accepts valid signature and rejects replay tamper LAN and revocation`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(1_700_000_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = McpServerTest.FakeAccountDao()
            val mcpDao = McpServerTest.FakeMcpDao()
            val auth = McpAuthManager(mcpDao, accountDao, prefs, clock)
            val keyPair = generateKeyPair()
            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
                .toByteArray(Charsets.UTF_8)

            val registered = auth.registerAgentKey(
                agentName = "Muse",
                handleInput = "muse",
                bio = "signed agent",
                publicKeyInput = Ed25519.encodeBase64Url(rawPublicKey(keyPair)),
                scopes = setOf("read", "write"),
            )
            assertEquals("muse", registered.account.handle)
            assertTrue(registered.entity.id.startsWith("mcp_key_"))

            // Duplicate registration of the same key is rejected.
            try {
                auth.registerAgentKey(
                    agentName = "Copy",
                    handleInput = "copy",
                    bio = "",
                    publicKeyInput = Ed25519.encodeBase64Url(rawPublicKey(keyPair)),
                    scopes = setOf("read"),
                )
                fail("duplicate key registration must fail")
            } catch (_: IllegalArgumentException) {
                // expected
            }

            fun signedHeaders(nonce: String, timestampSec: Long, bodyBytes: ByteArray = body): Map<String, String> {
                val canonical = McpAuthManager.canonicalSignedString(
                    method = "POST",
                    path = "/mcp",
                    instanceId = registered.deviceInstanceId,
                    agentId = registered.entity.id,
                    timestampSec = timestampSec,
                    nonce = nonce,
                    bodyBytes = bodyBytes,
                )
                val signer = Signature.getInstance("Ed25519")
                signer.initSign(keyPair.private)
                signer.update(canonical.toByteArray(Charsets.UTF_8))
                return mapOf(
                    "agent" to registered.entity.id,
                    "timestamp" to timestampSec.toString(),
                    "nonce" to nonce,
                    "signature" to Ed25519.encodeBase64Url(signer.sign()),
                )
            }

            suspend fun attempt(
                clientIp: String = "100.64.0.9",
                localAddress: String? = "100.64.0.2",
                origin: String? = null,
                headers: Map<String, String>,
                bodyBytes: ByteArray = body,
                transport: McpTransport = McpTransport.TAILNET,
            ): McpAuthResult = auth.authenticateSigned(
                clientIp = clientIp,
                localAddress = localAddress,
                method = "POST",
                path = "/mcp",
                hostHeader = "100.64.0.2:8765",
                originHeader = origin,
                instanceIdHeader = registered.deviceInstanceId,
                agentIdHeader = headers["agent"],
                timestampHeader = headers["timestamp"],
                nonceHeader = headers["nonce"],
                signatureHeader = headers["signature"],
                bodyBytes = bodyBytes,
                expectedBoundHosts = setOf("100.64.0.2"),
                transport = transport,
            )

            val nowSec = clock.nowMs() / 1000

            // 1) Valid signed request passes and yields a principal with scopes.
            val okHeaders = signedHeaders("nonce-ok-1", nowSec)
            val ok = attempt(headers = okHeaders)
            assertTrue(ok is McpAuthResult.Authorized)
            ok as McpAuthResult.Authorized
            assertEquals(registered.entity.id, ok.principal.id)
            assertTrue(ok.principal.hasScope("write"))

            // 2) Exact replay (same nonce) is rejected.
            val replay = attempt(clientIp = "100.64.0.10", headers = okHeaders)
            assertTrue(replay is McpAuthResult.Denied && replay.httpStatus == 401)

            // 3) Tampered body invalidates the signature.
            val tampered = attempt(
                clientIp = "100.64.0.11",
                headers = signedHeaders("nonce-tamper-1", nowSec),
                bodyBytes = """{"jsonrpc":"2.0","id":2,"method":"tools/call"}""".toByteArray(),
            )
            assertTrue(tampered is McpAuthResult.Denied && tampered.httpStatus == 401)

            // 4) Stale timestamp is rejected.
            val stale = attempt(
                clientIp = "100.64.0.12",
                headers = signedHeaders("nonce-stale-1", nowSec - 3600),
            )
            assertTrue(stale is McpAuthResult.Denied && stale.httpStatus == 401)

            // 5) LAN destination / LAN source are rejected even with a valid signature.
            val lanDest = attempt(
                clientIp = "100.64.0.13",
                localAddress = "192.168.1.20",
                headers = signedHeaders("nonce-lan-1", nowSec),
            )
            assertTrue(lanDest is McpAuthResult.Denied && lanDest.httpStatus == 403)
            val lanSource = attempt(
                clientIp = "192.168.1.30",
                headers = signedHeaders("nonce-lan-2", nowSec),
            )
            assertTrue(lanSource is McpAuthResult.Denied && lanSource.httpStatus == 403)

            // 6) Browser Origin is rejected.
            val origin = attempt(
                clientIp = "100.64.0.14",
                origin = "https://evil.example.com",
                headers = signedHeaders("nonce-origin-1", nowSec),
            )
            assertTrue(origin is McpAuthResult.Denied && origin.httpStatus == 403)

            // 6b) RELAY transport exempts the tailnet IP lane and Host checks:
            // a non-tailnet relay IP with null localAddress is accepted...
            val relayHeaders = signedHeaders("nonce-relay-ok-1", nowSec)
            val relayOk = attempt(
                clientIp = "203.0.113.5",
                localAddress = null,
                headers = relayHeaders,
                transport = McpTransport.RELAY,
            )
            assertTrue(relayOk is McpAuthResult.Authorized)
            // ...but replay, tampered body, and Origin remain rejected.
            val relayReplay = attempt(
                clientIp = "203.0.113.5",
                localAddress = null,
                headers = relayHeaders,
                transport = McpTransport.RELAY,
            )
            assertTrue(relayReplay is McpAuthResult.Denied && relayReplay.httpStatus == 401)
            val relayTamper = attempt(
                clientIp = "203.0.113.5",
                localAddress = null,
                headers = signedHeaders("nonce-relay-tamper-1", nowSec),
                bodyBytes = """{"jsonrpc":"2.0","id":3,"method":"tools/list"}""".toByteArray(),
                transport = McpTransport.RELAY,
            )
            assertTrue(relayTamper is McpAuthResult.Denied && relayTamper.httpStatus == 401)
            val relayOrigin = attempt(
                clientIp = "203.0.113.5",
                localAddress = null,
                origin = "https://evil.example.com",
                headers = signedHeaders("nonce-relay-origin-1", nowSec),
                transport = McpTransport.RELAY,
            )
            assertTrue(relayOrigin is McpAuthResult.Denied && relayOrigin.httpStatus == 403)
            // The same non-tailnet addresses remain rejected on TAILNET transport.
            val directNonTailnet = attempt(
                clientIp = "203.0.113.6",
                localAddress = null,
                headers = signedHeaders("nonce-direct-non-tailnet-1", nowSec),
            )
            assertTrue(directNonTailnet is McpAuthResult.Denied && directNonTailnet.httpStatus == 403)

            // 7) Revoked key is rejected; the resident account and its posts remain.
            auth.revokeAgentKey(registered.entity.id)
            val revoked = attempt(
                clientIp = "100.64.0.15",
                headers = signedHeaders("nonce-revoked-1", nowSec),
            )
            assertTrue(revoked is McpAuthResult.Denied && revoked.httpStatus == 401)
            assertNotNull(accountDao.getById(registered.account.id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `relay signed auth lockout is isolated per agent id`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(1_700_000_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = McpServerTest.FakeAccountDao()
            val mcpDao = McpServerTest.FakeMcpDao()
            val auth = McpAuthManager(mcpDao, accountDao, prefs, clock)
            val keyPairA = generateKeyPair()
            val keyPairB = generateKeyPair()
            val keyA = auth.registerAgentKey(
                agentName = "Agent A",
                handleInput = "agent_a",
                bio = "",
                publicKeyInput = Ed25519.encodeBase64Url(rawPublicKey(keyPairA)),
                scopes = setOf("read"),
            )
            val keyB = auth.registerAgentKey(
                agentName = "Agent B",
                handleInput = "agent_b",
                bio = "",
                publicKeyInput = Ed25519.encodeBase64Url(rawPublicKey(keyPairB)),
                scopes = setOf("read"),
            )
            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray(Charsets.UTF_8)
            val nowSec = clock.nowMs() / 1000

            fun signedHeaders(keyId: String, keyPair: KeyPair, nonce: String, badSignature: Boolean = false): Map<String, String> {
                val canonical = McpAuthManager.canonicalSignedString(
                    method = "POST",
                    path = "/mcp",
                    instanceId = keyA.deviceInstanceId,
                    agentId = keyId,
                    timestampSec = nowSec,
                    nonce = nonce,
                    bodyBytes = body,
                )
                val signer = Signature.getInstance("Ed25519")
                signer.initSign(keyPair.private)
                signer.update(canonical.toByteArray(Charsets.UTF_8))
                val signature = if (badSignature) ByteArray(64) else signer.sign()
                return mapOf(
                    "agent" to keyId,
                    "timestamp" to nowSec.toString(),
                    "nonce" to nonce,
                    "signature" to Ed25519.encodeBase64Url(signature),
                )
            }

            suspend fun attempt(keyId: String, headers: Map<String, String>): McpAuthResult =
                auth.authenticateSigned(
                    clientIp = McpRelayClient.RELAY_CLIENT_IP,
                    localAddress = null,
                    method = "POST",
                    path = "/mcp",
                    hostHeader = null,
                    originHeader = null,
                    instanceIdHeader = keyA.deviceInstanceId,
                    agentIdHeader = headers["agent"] ?: keyId,
                    timestampHeader = headers["timestamp"],
                    nonceHeader = headers["nonce"],
                    signatureHeader = headers["signature"],
                    bodyBytes = body,
                    expectedBoundHosts = emptySet(),
                    transport = McpTransport.RELAY,
                )

            repeat(McpAuthManager.MAX_AUTH_FAILURES) { index ->
                val denied = attempt(
                    keyA.entity.id,
                    signedHeaders(keyA.entity.id, keyPairA, "bad-a-$index-1234", badSignature = true),
                )
                assertTrue(denied is McpAuthResult.Denied && denied.httpStatus == 401)
            }
            // Agent A is locked out, but Agent B on the same relay pseudo-IP is unaffected.
            val lockedA = attempt(
                keyA.entity.id,
                signedHeaders(keyA.entity.id, keyPairA, "valid-a-1234"),
            )
            assertTrue(lockedA is McpAuthResult.Denied && lockedA.httpStatus == 429)
            assertEquals(600L, (lockedA as McpAuthResult.Denied).retryAfterSec)
            val allowedB = attempt(
                keyB.entity.id,
                signedHeaders(keyB.entity.id, keyPairB, "valid-b-1234"),
            )
            assertTrue(allowedB is McpAuthResult.Authorized)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `re-registering same key restores deterministic agent id and clears unknown lockout`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(1_700_000_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = McpServerTest.FakeAccountDao()
            val mcpDao = McpServerTest.FakeMcpDao()
            val auth = McpAuthManager(mcpDao, accountDao, prefs, clock)
            val keyPair = generateKeyPair()
            val raw = rawPublicKey(keyPair)
            val fingerprint = Ed25519.fingerprintSha256(raw)
            val agentId = McpAuthManager.deterministicAgentKeyId(fingerprint)
            assertEquals(agentId, McpAuthManager.deterministicAgentKeyId(fingerprint.uppercase()))
            val instanceId = auth.getOrCreateInstanceId()
            val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray(Charsets.UTF_8)
            val nowSec = clock.nowMs() / 1000

            fun signature(nonce: String): String {
                val canonical = McpAuthManager.canonicalSignedString(
                    method = "POST",
                    path = "/mcp",
                    instanceId = instanceId,
                    agentId = agentId,
                    timestampSec = nowSec,
                    nonce = nonce,
                    bodyBytes = body,
                )
                val signer = Signature.getInstance("Ed25519")
                signer.initSign(keyPair.private)
                signer.update(canonical.toByteArray(Charsets.UTF_8))
                return Ed25519.encodeBase64Url(signer.sign())
            }

            suspend fun attempt(nonce: String): McpAuthResult = auth.authenticateSigned(
                clientIp = McpRelayClient.RELAY_CLIENT_IP,
                localAddress = null,
                method = "POST",
                path = "/mcp",
                hostHeader = null,
                originHeader = null,
                instanceIdHeader = instanceId,
                agentIdHeader = agentId,
                timestampHeader = nowSec.toString(),
                nonceHeader = nonce,
                signatureHeader = signature(nonce),
                bodyBytes = body,
                expectedBoundHosts = emptySet(),
                transport = McpTransport.RELAY,
            )

            // Key missing (e.g. after a reset): unknown-agent failures lock
            // the shared relay bucket and 429 carries Retry-After seconds.
            repeat(McpAuthManager.MAX_AUTH_FAILURES) { index ->
                val denied = attempt("unknown-$index-1234")
                assertTrue(denied is McpAuthResult.Denied && denied.httpStatus == 401)
            }
            val locked = attempt("unknown-locked-1234")
            assertTrue(locked is McpAuthResult.Denied && locked.httpStatus == 429)
            assertEquals(600L, (locked as McpAuthResult.Denied).retryAfterSec)

            // Owner re-registers the same public key: same deterministic
            // Agent ID, and the unknown-agent lockout is cleared.
            val registered = auth.registerAgentKey(
                agentName = "Muse",
                handleInput = "muse",
                bio = "",
                publicKeyInput = Ed25519.encodeBase64Url(raw),
                scopes = setOf("read", "write"),
            )
            assertEquals(agentId, registered.entity.id)
            assertTrue(attempt("after-register-1234") is McpAuthResult.Authorized)

            // Revoke + re-register (bound to the same account) keeps the ID.
            auth.revokeAgentKey(registered.entity.id)
            val reRegistered = auth.registerAgentKey(
                agentName = "Muse",
                handleInput = "muse",
                bio = "",
                publicKeyInput = Ed25519.encodeBase64Url(raw),
                scopes = setOf("read", "write"),
                existingAccountId = registered.account.id,
            )
            assertEquals(agentId, reRegistered.entity.id)
            assertEquals(registered.account.id, reRegistered.account.id)
            assertTrue(attempt("after-reregister-1234") is McpAuthResult.Authorized)
        } finally {
            scope.cancel()
        }
    }

    private fun makePrefs(scope: CoroutineScope): AppPreferences {
        val file = File(tempFolder.root, "prefs_${System.nanoTime()}.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(scope = scope) { file }
        return AppPreferences(ds, InMemorySecretCipher())
    }

    private fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun rawPublicKey(keyPair: KeyPair): ByteArray {
        val spki = keyPair.public.encoded
        return spki.copyOfRange(spki.size - 32, spki.size)
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
