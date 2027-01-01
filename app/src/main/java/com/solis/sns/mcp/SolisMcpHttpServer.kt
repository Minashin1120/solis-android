package com.solis.sns.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/** How requests to the embedded MCP server are authenticated. */
enum class McpAuthMode {
    /** Per-agent Bearer token (localhost / VPN / LAN modes). */
    TOKEN,

    /** Ed25519 signed requests from registered keys, tailnet addresses only. */
    TAILNET_SIGNED,
}

data class McpServerState(
    val authMode: McpAuthMode = McpAuthMode.TOKEN,
    val isRunning: Boolean = false,
    val boundAddress: String? = null,
    val boundPort: Int = 8765,
    val statusMessage: String = "停止中",
) {
    val endpointUrl: String?
        get() = boundAddress?.let { "http://$it:$boundPort/mcp" }
}

/**
 * Lightweight embedded Streamable HTTP server for MCP (`POST /mcp`).
 * Binds strictly to the resolved interface address (`127.0.0.1`, Tailscale VPN IP, or encrypted LAN Wi-Fi IP)
 * — never `0.0.0.0` — and enforces zero-trust auth on every request.
 */
class SolisMcpHttpServer(
    private val authManager: McpAuthManager,
    private val rpcHandler: McpJsonRpcHandler,
) {
    private val _state = MutableStateFlow(McpServerState())
    val state: StateFlow<McpServerState> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Synchronized
    fun start(bindAddress: String, port: Int, authMode: McpAuthMode = McpAuthMode.TOKEN) {
        stop()
        val bindInet = InetAddress.getByName(bindAddress)
        val socket = ServerSocket(port, 32, bindInet)
        val actualPort = socket.localPort
        serverSocket = socket

        val allowedHosts = buildSet {
            add(bindAddress.lowercase())
            if (bindAddress == "127.0.0.1") {
                add("localhost")
            }
        }

        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        _state.value = McpServerState(
            authMode = authMode,
            isRunning = true,
            boundAddress = bindAddress,
            boundPort = actualPort,
            statusMessage = if (authMode == McpAuthMode.TAILNET_SIGNED) {
                "稼働中・署名認証 ($bindAddress:$actualPort)"
            } else {
                "稼働中 ($bindAddress:$actualPort)"
            },
        )

        acceptJob = serverScope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    continue
                }
                launch {
                    handleClient(client, allowedHosts, authMode)
                }
            }
        }
    }

    @Synchronized
    fun stop(reasonMessage: String = "停止中") {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope?.cancel()
        scope = null
        _state.value = McpServerState(
            isRunning = false,
            boundAddress = null,
            boundPort = _state.value.boundPort,
            statusMessage = reasonMessage,
        )
    }

    private suspend fun handleClient(socket: Socket, allowedHosts: Set<String>, authMode: McpAuthMode) {
        socket.use { client ->
            client.soTimeout = 15_000
            val clientIp = client.inetAddress?.hostAddress ?: "unknown"
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val requestLine = readLineCrlf(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeHttpResponse(output, 400, """{"error":"Malformed request line"}""")
                return
            }
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")

            val headers = mutableMapOf<String, String>()
            var headerCount = 0
            while (headerCount < 64) {
                val line = readLineCrlf(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                headerCount++
            }

            if (path == "/health" && method == "GET") {
                writeHttpResponse(output, 200, """{"status":"ok","service":"solis-mcp"}""")
                return
            }

            if (path != "/mcp") {
                writeHttpResponse(output, 404, """{"error":"Not Found"}""")
                return
            }

            if (method != "POST") {
                writeHttpResponse(output, 405, """{"error":"Method Not Allowed. Use POST /mcp"}""")
                return
            }

            // Read the body before authentication: signed mode verifies a
            // signature over the body hash, so the bytes must be available.
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
                writeHttpResponse(output, 413, """{"error":"Invalid or oversized Content-Length"}""")
                return
            }
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n == -1) break
                readTotal += n
            }
            if (readTotal < contentLength) {
                writeHttpResponse(output, 400, """{"error":"Truncated request body"}""")
                return
            }

            val authResult = when (authMode) {
                McpAuthMode.TOKEN -> authManager.authenticate(
                    clientIp = clientIp,
                    hostHeader = headers["host"],
                    originHeader = headers["origin"],
                    instanceIdHeader = headers["x-solis-instance-id"],
                    authorizationHeader = headers["authorization"],
                    expectedBoundHosts = allowedHosts,
                )

                McpAuthMode.TAILNET_SIGNED -> authManager.authenticateSigned(
                    clientIp = clientIp,
                    localAddress = client.localAddress?.hostAddress,
                    method = method,
                    path = path,
                    hostHeader = headers["host"],
                    originHeader = headers["origin"],
                    instanceIdHeader = headers["x-solis-instance-id"],
                    agentIdHeader = headers["x-solis-agent-id"],
                    timestampHeader = headers["x-solis-timestamp"],
                    nonceHeader = headers["x-solis-nonce"],
                    signatureHeader = headers["x-solis-signature"],
                    bodyBytes = bodyBytes,
                    expectedBoundHosts = allowedHosts,
                )
            }

            when (authResult) {
                is McpAuthResult.Denied -> {
                    writeHttpResponse(
                        output,
                        authResult.httpStatus,
                        """{"error":"${authResult.reason.replace("\"", "'")}"}""",
                        retryAfterSec = authResult.retryAfterSec,
                    )
                    return
                }

                is McpAuthResult.Authorized -> {
                    val bodyStr = String(bodyBytes, Charsets.UTF_8)
                    val jsonRpcResp = rpcHandler.handleRequest(
                        rawBody = bodyStr,
                        principal = authResult.principal,
                        agentAccount = authResult.account,
                        clientIp = clientIp,
                    )
                    writeHttpResponse(output, 200, jsonRpcResp)
                }
            }
        }
    }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (baos.size() < 8192) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
        return baos.toString(Charsets.UTF_8.name())
    }

    private fun writeHttpResponse(
        output: OutputStream,
        status: Int,
        bodyJson: String,
        retryAfterSec: Long? = null,
    ) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            else -> "Internal Server Error"
        }
        val bodyBytes = bodyJson.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("MCP-Protocol-Version: ${McpJsonRpcHandler.MCP_PROTOCOL_VERSION}\r\n")
            if (status == 429 && retryAfterSec != null && retryAfterSec > 0L) {
                append("Retry-After: $retryAfterSec\r\n")
            }
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }

    companion object {
        // Allows up to 4 Base64-encoded images plus JSON payload
        const val MAX_BODY_BYTES = 16 * 1024 * 1024
    }
}
