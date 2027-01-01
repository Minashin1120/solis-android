package com.solis.sns.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class McpRelayTest {

    @Test
    fun `relay URL requires wss and rejects userinfo query fragment and malformed values`() {
        assertNull(McpRelayProtocol.validateRelayUrl("wss://relay.example.com/relay"))
        assertNull(McpRelayProtocol.validateRelayUrl("wss://relay.example.com:8443/ws"))
        assertNull(McpRelayProtocol.validateRelayUrl("  wss://relay.example.com/relay  "))

        assertNotNull(McpRelayProtocol.validateRelayUrl(""))
        assertNotNull(McpRelayProtocol.validateRelayUrl("   "))
        assertNotNull(McpRelayProtocol.validateRelayUrl("ws://relay.example.com/relay"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("https://relay.example.com/relay"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("wss://user:pass@relay.example.com/relay"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("wss://relay.example.com/relay?token=1"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("wss://relay.example.com/relay#frag"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("wss:///relay"))
        assertNotNull(McpRelayProtocol.validateRelayUrl("wss://relay.example.com/relay path"))

        assertEquals(
            "https://relay.example.com/mcp",
            McpRelayProtocol.agentEndpointUrl("wss://relay.example.com/relay"),
        )
        assertEquals(
            "https://relay.example.com:8443/mcp",
            McpRelayProtocol.agentEndpointUrl("wss://relay.example.com:8443/relay"),
        )
        assertNull(McpRelayProtocol.agentEndpointUrl("ws://relay.example.com/relay"))
        assertEquals(
            "wss://relay.example.com:8443",
            McpRelayProtocol.relayOrigin("wss://relay.example.com:8443/relay"),
        )
        assertNull(McpRelayProtocol.relayOrigin("ws://relay.example.com/relay"))

        assertNull(McpRelayProtocol.validateRelaySecret("a".repeat(32)))
        assertNotNull(McpRelayProtocol.validateRelaySecret("short"))
        assertNotNull(McpRelayProtocol.validateRelaySecret("a".repeat(513)))
        assertNotNull(McpRelayProtocol.validateRelaySecret("has space in secret value"))
    }

    @Test
    fun `relay frames round-trip body bytes unchanged and only carry metadata events`() {
        val hello = Json.parseToJsonElement(
            McpRelayProtocol.encodeHelloFrame("solis_inst_demo", "shared-secret-demo"),
        ).jsonObject
        assertEquals("hello", hello["type"]!!.jsonPrimitive.content)
        assertEquals("solis_inst_demo", hello["instanceId"]!!.jsonPrimitive.content)
        assertEquals("shared-secret-demo", hello["secret"]!!.jsonPrimitive.content)

        val body = byteArrayOf(0x7b, 0x22, 0x78, 0x22, 0x3a, 0xff.toByte(), 0x00, 0x7d)
        val response = Json.parseToJsonElement(
            McpRelayProtocol.encodeResponseFrame("req-1", 200, body),
        ).jsonObject
        assertEquals("response", response["type"]!!.jsonPrimitive.content)
        assertEquals("req-1", response["id"]!!.jsonPrimitive.content)
        assertEquals("200", response["status"]!!.jsonPrimitive.content)
        assertArrayEquals(
            body,
            Base64.getDecoder().decode(response["bodyBase64"]!!.jsonPrimitive.content),
        )
        assertFalse(response.containsKey("retryAfterSec"))

        val locked = Json.parseToJsonElement(
            McpRelayProtocol.encodeResponseFrame("req-2", 429, body, retryAfterSec = 600L),
        ).jsonObject
        assertEquals("600", locked["retryAfterSec"]!!.jsonPrimitive.content)
        val notLocked = Json.parseToJsonElement(
            McpRelayProtocol.encodeResponseFrame("req-3", 200, body, retryAfterSec = 600L),
        ).jsonObject
        assertFalse(notLocked.containsKey("retryAfterSec"))

        val event = Json.parseToJsonElement(
            McpRelayProtocol.encodeNotificationEventFrame(
                count = 3,
                unreadCount = 2,
                latestCreatedAtEpochMs = 1_700_000_000_000L,
            ),
        ).jsonObject
        assertEquals("event", event["type"]!!.jsonPrimitive.content)
        assertEquals("notification", event["event"]!!.jsonPrimitive.content)
        assertEquals("3", event["count"]!!.jsonPrimitive.content)
        assertFalse(event.containsKey("body"))
        assertFalse(event.containsKey("bodyBase64"))

        val request = """{"type":"request","id":"abc","headers":{"X-Solis-Agent-Id":"k1","Content-Type":"application/json"},"bodyBase64":"${Base64.getEncoder().encodeToString(body)}"}"""
        val parsed = McpRelayProtocol.parseIncomingFrame(request)
        assertTrue(parsed is McpRelayIncoming.Request)
        parsed as McpRelayIncoming.Request
        assertEquals("abc", parsed.id)
        assertEquals("k1", parsed.headers["x-solis-agent-id"])
        assertEquals("application/json", parsed.headers["content-type"])
        assertArrayEquals(body, parsed.bodyBytes)

        assertTrue(McpRelayProtocol.parseIncomingFrame("""{"type":"hello_ok"}""") is McpRelayIncoming.HelloAck)
        assertTrue(McpRelayProtocol.parseIncomingFrame("not json") is McpRelayIncoming.Invalid)
        assertTrue(McpRelayProtocol.parseIncomingFrame("""{"type":"request","id":"x"}""") is McpRelayIncoming.Invalid)
        assertTrue(
            McpRelayProtocol.parseIncomingFrame(
                """{"type":"request","id":"x","headers":{},"bodyBase64":"%%%"}""",
            ) is McpRelayIncoming.Invalid,
        )
        assertTrue(McpRelayProtocol.parseIncomingFrame("""{"type":{}}""") is McpRelayIncoming.Invalid)
        assertTrue(McpRelayProtocol.parseIncomingFrame("""{"type":[]}""") is McpRelayIncoming.Invalid)
        assertTrue(
            McpRelayProtocol.parseIncomingFrame(
                """{"type":"request","id":{},"headers":{},"bodyBase64":"e30="}""",
            ) is McpRelayIncoming.Invalid,
        )
        assertTrue(
            McpRelayProtocol.parseIncomingFrame(
                """{"type":"request","id":"x","headers":{},"bodyBase64":{}}""",
            ) is McpRelayIncoming.Invalid,
        )
        assertTrue(
            McpRelayProtocol.parseIncomingFrame(
                """{"type":"request","id":"x","headers":{"X-Solis-Agent-Id":{}},"bodyBase64":"e30="}""",
            ) is McpRelayIncoming.Request,
        )
        assertTrue(
            McpRelayProtocol.parseIncomingFrame(
                """{"type":"request","id":"${"i".repeat(129)}","headers":{},"bodyBase64":"e30="}""",
            ) is McpRelayIncoming.Invalid,
        )
    }

    @Test
    fun `reconnect backoff grows exponentially with jitter and caps at 60 seconds`() {
        assertEquals(500L, McpRelayProtocol.backoffDelayMs(attempt = 1, jitterFraction = 0.0))
        assertEquals(1500L, McpRelayProtocol.backoffDelayMs(attempt = 1, jitterFraction = 1.0))
        assertEquals(1000L, McpRelayProtocol.backoffDelayMs(attempt = 2, jitterFraction = 0.0))
        assertEquals(2000L, McpRelayProtocol.backoffDelayMs(attempt = 3, jitterFraction = 0.0))
        assertEquals(60_000L, McpRelayProtocol.backoffDelayMs(attempt = 20, jitterFraction = 1.0))
        assertEquals(30_000L, McpRelayProtocol.backoffDelayMs(attempt = 20, jitterFraction = 0.0))
        assertEquals(setOf(4001, 4003), McpRelayProtocol.FATAL_CLOSE_CODES)
        assertFalse(McpRelayProtocol.FATAL_CLOSE_CODES.contains(4029))
        assertFalse(McpRelayProtocol.FATAL_CLOSE_CODES.contains(4008))
        assertFalse(McpRelayProtocol.FATAL_CLOSE_CODES.contains(4400))
    }
}
