package com.solis.sns.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

enum class McpRelayPhase { STOPPED, CONNECTING, CONNECTED, RECONNECTING, FAILED }

data class McpRelayState(
    val phase: McpRelayPhase = McpRelayPhase.STOPPED,
    val message: String? = null,
    val retryAttempt: Int = 0,
    val reconnectDelayMs: Long = 0L,
)

/**
 * Outbound WSS transport for MCP relay mode. The phone dials the relay,
 * authenticates with the phone relay secret, then verifies and processes each
 * relayed MCP request with the same Ed25519 signed-request auth manager used by
 * the direct tailnet mode (tailnet IP and Host checks are exempted; every
 * other check including Origin rejection remains enforced).
 *
 * MCP body bytes are decoded from Base64 and passed to signature verification
 * and [McpJsonRpcHandler] without modification.
 */
class McpRelayClient(
    httpClient: OkHttpClient,
    private val authManager: McpAuthManager,
    private val rpcHandler: McpJsonRpcHandler,
) {
    private val wsClient: OkHttpClient = httpClient.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val requestSlots = Semaphore(McpRelayProtocol.MAX_CONCURRENT_REQUESTS)

    private val _state = MutableStateFlow(McpRelayState())
    val state: StateFlow<McpRelayState> = _state.asStateFlow()

    private var currentJob: Job? = null
    private var currentUrl: String? = null
    private var currentSecret: String? = null

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var authenticated: Boolean = false

    @Synchronized
    fun start(url: String, secret: String, forceRetry: Boolean = false) {
        val trimmedUrl = url.trim()
        val urlError = McpRelayProtocol.validateRelayUrl(trimmedUrl)
        if (urlError != null) {
            failConfiguration("リレー設定エラー: $urlError")
            return
        }
        val trimmedSecret = secret.trim()
        if (trimmedSecret.isEmpty()) {
            failConfiguration("リレー設定エラー: リレーシークレットが未設定です")
            return
        }
        McpRelayProtocol.validateRelaySecret(trimmedSecret)?.let { error ->
            failConfiguration("リレー設定エラー: $error")
            return
        }
        synchronized(lock) {
            if (currentJob?.isActive == true &&
                currentUrl == trimmedUrl &&
                currentSecret == trimmedSecret
            ) {
                return
            }
            if (!forceRetry &&
                currentUrl == trimmedUrl &&
                currentSecret == trimmedSecret &&
                _state.value.phase == McpRelayPhase.FAILED
            ) {
                return
            }
            currentJob?.cancel()
            closeActiveSocket()
            currentUrl = trimmedUrl
            currentSecret = trimmedSecret
            _state.value = McpRelayState(
                phase = McpRelayPhase.CONNECTING,
                message = "リレーに接続中...",
            )
            currentJob = scope.launch { runLoop(trimmedUrl, trimmedSecret) }
        }
    }

    @Synchronized
    fun stop() {
        synchronized(lock) {
            currentJob?.cancel()
            currentJob = null
            currentUrl = null
            currentSecret = null
            closeActiveSocket()
        }
        _state.value = McpRelayState(phase = McpRelayPhase.STOPPED)
    }

    /** Stops reconnecting and exposes a fatal configuration/authentication error in the UI. */
    @Synchronized
    fun failConfiguration(message: String) {
        synchronized(lock) {
            currentJob?.cancel()
            currentJob = null
            currentUrl = null
            currentSecret = null
            closeActiveSocket()
        }
        _state.value = McpRelayState(phase = McpRelayPhase.FAILED, message = message)
    }

    /**
     * Metadata-only notification event hook for future immediate-notification
     * delivery through the relay. Never carries notification or post bodies.
     */
    fun sendNotificationEvent(
        count: Int,
        unreadCount: Int? = null,
        latestCreatedAtEpochMs: Long? = null,
    ): Boolean {
        val socket = activeWebSocket ?: return false
        if (!authenticated) return false
        return socket.send(
            McpRelayProtocol.encodeNotificationEventFrame(
                count = count,
                unreadCount = unreadCount,
                latestCreatedAtEpochMs = latestCreatedAtEpochMs,
            ),
        )
    }

    private suspend fun runLoop(url: String, secret: String) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val outcome = connectSession(url, secret)
            if (!currentCoroutineContext().isActive) break
            if (outcome.fatal) {
                _state.value = McpRelayState(
                    phase = McpRelayPhase.FAILED,
                    message = outcome.message,
                )
                return
            }
            if (outcome.healthy) attempt = 0
            attempt += 1
            val delayMs = McpRelayProtocol.backoffDelayMs(attempt)
            _state.value = McpRelayState(
                phase = McpRelayPhase.RECONNECTING,
                message = outcome.message,
                retryAttempt = attempt,
                reconnectDelayMs = delayMs,
            )
            delay(delayMs)
        }
    }

    private suspend fun connectSession(url: String, secret: String): SessionOutcome {
        val instanceId = authManager.getOrCreateInstanceId()
        val request = runCatching { Request.Builder().url(url).build() }.getOrNull()
            ?: return SessionOutcome(fatal = true, message = "リレーURLが不正です", healthy = false)

        val parentJob = currentCoroutineContext()[Job]
        return suspendCancellableCoroutine { cont ->
            val settled = AtomicBoolean(false)
            val handlerJob = SupervisorJob(parentJob)
            val handlerScope = CoroutineScope(handlerJob + Dispatchers.IO)
            var helloTimer: Job? = null
            var socket: WebSocket? = null
            var helloAtNanos: Long? = null
            var sessionAuthenticated = false

            fun sessionHealthy(): Boolean {
                if (!sessionAuthenticated) return false
                val helloAt = helloAtNanos ?: return false
                return System.nanoTime() - helloAt >= McpRelayProtocol.STABLE_SESSION_MS * 1_000_000L
            }

            fun finish(outcome: SessionOutcome) {
                if (!settled.compareAndSet(false, true)) return
                helloTimer?.cancel()
                if (socket != null && activeWebSocket === socket) activeWebSocket = null
                authenticated = false
                if (cont.isActive) cont.resume(outcome)
                handlerJob.cancel()
            }

            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    socket = webSocket
                    activeWebSocket = webSocket
                    val hello = McpRelayProtocol.encodeHelloFrame(instanceId, secret)
                    if (!webSocket.send(hello)) {
                        webSocket.cancel()
                        finish(
                            SessionOutcome(
                                fatal = false,
                                message = "リレーへのhello送信に失敗しました",
                                healthy = false,
                            ),
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== activeWebSocket) return
                    when (val frame = McpRelayProtocol.parseIncomingFrame(text)) {
                        is McpRelayIncoming.HelloAck -> {
                            if (sessionAuthenticated) return
                            sessionAuthenticated = true
                            authenticated = true
                            helloAtNanos = System.nanoTime()
                            helloTimer?.cancel()
                            _state.value = McpRelayState(
                                phase = McpRelayPhase.CONNECTED,
                                message = "リレー接続中",
                            )
                        }
                        is McpRelayIncoming.Request -> {
                            if (!sessionAuthenticated || !authenticated) return
                            if (!requestSlots.tryAcquire()) return
                            val permitReleased = AtomicBoolean(false)
                            fun releasePermit() {
                                if (permitReleased.compareAndSet(false, true)) {
                                    requestSlots.release()
                                }
                            }
                            val job = handlerScope.launch {
                                try {
                                    handleRequestFrame(webSocket, frame)
                                } finally {
                                    releasePermit()
                                }
                            }
                            job.invokeOnCompletion { releasePermit() }
                        }
                        is McpRelayIncoming.Invalid,
                        is McpRelayIncoming.Other,
                        -> Unit
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(code, "") }
                    finish(classifyClose(code, sessionHealthy()))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finish(classifyClose(code, sessionHealthy()))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val httpCode = response?.code
                    val message = when {
                        httpCode == 401 || httpCode == 403 ->
                            "リレー接続が拒否されました（HTTP $httpCode）。設定を確認してください。"
                        httpCode != null -> "リレー接続に失敗しました（HTTP $httpCode）"
                        else -> "リレー接続が切断されました"
                    }
                    finish(
                        SessionOutcome(
                            fatal = false,
                            message = message,
                            healthy = sessionHealthy(),
                        ),
                    )
                }
            }

            val webSocket = wsClient.newWebSocket(request, listener)
            socket = webSocket
            activeWebSocket = webSocket
            helloTimer = handlerScope.launch {
                delay(McpRelayProtocol.HELLO_TIMEOUT_MS)
                if (!settled.get() && !sessionAuthenticated) {
                    runCatching { webSocket.cancel() }
                    finish(
                        SessionOutcome(
                            fatal = false,
                            message = "リレーのhelloがタイムアウトしました",
                            healthy = false,
                        ),
                    )
                }
            }
            cont.invokeOnCancellation {
                helloTimer?.cancel()
                handlerJob.cancel()
                runCatching { webSocket.cancel() }
                if (activeWebSocket === webSocket) activeWebSocket = null
                authenticated = false
            }
        }
    }

    private fun classifyClose(code: Int, healthy: Boolean): SessionOutcome {
        if (code in McpRelayProtocol.FATAL_CLOSE_CODES) {
            val message = when (code) {
                McpRelayProtocol.CLOSE_UNAUTHORIZED ->
                    "リレー認証に失敗しました。スマホ用リレーシークレットを確認してください。"
                McpRelayProtocol.CLOSE_INSTANCE_DENIED ->
                    "この端末のインスタンスIDはリレーで許可されていません。"
                else -> "リレーのhello処理に失敗しました。"
            }
            return SessionOutcome(fatal = true, message = message, healthy = healthy)
        }
        val message = when (code) {
            4000 -> "リレー接続が置き換えられました"
            McpRelayProtocol.CLOSE_HELLO_TIMEOUT -> "リレーのhelloがタイムアウトしました"
            McpRelayProtocol.CLOSE_RATE_LIMITED -> "リレーが混雑しています（レート制限）。再試行します"
            McpRelayProtocol.CLOSE_PROTOCOL_ERROR -> "リレーのプロトコルエラーが発生しました"
            1013 -> "リレー接続数が上限に達しています"
            1009 -> "リレーのフレームサイズ上限を超えました"
            else -> "リレー接続が切断されました"
        }
        return SessionOutcome(fatal = false, message = message, healthy = healthy)
    }

    private suspend fun handleRequestFrame(webSocket: WebSocket, frame: McpRelayIncoming.Request) {
        val headers = frame.headers
        val authResult = runCatching {
            authManager.authenticateSigned(
                clientIp = RELAY_CLIENT_IP,
                localAddress = null,
                method = "POST",
                path = "/mcp",
                hostHeader = headers["host"],
                originHeader = headers["origin"],
                instanceIdHeader = headers["x-solis-instance-id"],
                agentIdHeader = headers["x-solis-agent-id"],
                timestampHeader = headers["x-solis-timestamp"],
                nonceHeader = headers["x-solis-nonce"],
                signatureHeader = headers["x-solis-signature"],
                bodyBytes = frame.bodyBytes,
                // Relay terminates HTTP Host at the relay domain, and Host is not part of the
                // signed canonical string; RELAY transport explicitly exempts the Host check.
                expectedBoundHosts = emptySet(),
                transport = McpTransport.RELAY,
            )
        }.getOrElse {
            McpAuthResult.Denied(500, "Internal authentication error")
        }

        val status: Int
        val responseBytes: ByteArray
        var retryAfterSec: Long? = null
        when (authResult) {
            is McpAuthResult.Denied -> {
                status = authResult.httpStatus
                retryAfterSec = authResult.retryAfterSec
                responseBytes = """{"error":"${authResult.reason.replace("\"", "'")}"}"""
                    .toByteArray(Charsets.UTF_8)
            }
            is McpAuthResult.Authorized -> {
                status = 200
                val response = runCatching {
                    rpcHandler.handleRequest(
                        rawBody = String(frame.bodyBytes, Charsets.UTF_8),
                        principal = authResult.principal,
                        agentAccount = authResult.account,
                        clientIp = RELAY_CLIENT_IP,
                    )
                }.getOrDefault(
                    """{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"Internal error"}}""",
                )
                responseBytes = response.toByteArray(Charsets.UTF_8)
            }
        }
        var encoded = McpRelayProtocol.encodeResponseFrame(frame.id, status, responseBytes, retryAfterSec)
        if (encoded.toByteArray(Charsets.UTF_8).size > McpRelayProtocol.MAX_FRAME_BYTES) {
            encoded = McpRelayProtocol.encodeResponseFrame(
                frame.id,
                500,
                """{"jsonrpc":"2.0","id":null,"error":{"code":-32000,"message":"Response too large for relay frame"}}"""
                    .toByteArray(Charsets.UTF_8),
            )
        }
        runCatching {
            webSocket.send(encoded)
        }
    }

    private fun closeActiveSocket() {
        authenticated = false
        activeWebSocket?.let { socket -> runCatching { socket.cancel() } }
        activeWebSocket = null
    }

    private data class SessionOutcome(
        val fatal: Boolean,
        val message: String,
        val healthy: Boolean,
    )

    companion object {
        const val RELAY_CLIENT_IP = "relay"
    }
}
