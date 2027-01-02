package com.solis.sns.mcp

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.solis.sns.R
import com.solis.sns.SolisApplication
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.core.notification.SolisNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service keeping the embedded Solis MCP server alive with a persistent notification
 * and one-tap Stop action. Automatically pauses the server if network security degrades
 * (e.g., VPN drops in VPN_ONLY mode or device joins unencrypted/captive Wi-Fi in LAN_WIFI mode).
 */
class McpForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var watchdogJob: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndService()
            return START_NOT_STICKY
        }

        val container = (application as? SolisApplication)?.containerOrNull()
        if (container == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        container.notificationHelper.ensureChannels()
        if (!startForegroundCompat("MCP サーバー起動中...")) {
            // Android refused the foreground start (e.g. type restrictions
            // from BOOT_COMPLETED). Never crash; the next app open retries.
            stopSelf()
            return START_NOT_STICKY
        }
        registerNetworkWatcher()

        serviceScope.launch {
            applyCurrentNetworkAndStart(forceRelayRetry = true)
        }
        startWatchdog()
        return START_STICKY
    }

    /**
     * Detects a relay that stopped while MCP is still enabled (fatal close,
     * configuration failure, or a dropped client loop) and restarts it in the
     * background. CONNECTING / RECONNECTING are left to the client's own
     * exponential backoff; FAILED is retried at a slower cadence so a bad
     * secret does not spin.
     */
    private fun startWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = serviceScope.launch {
            var failedChecks = 0
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                val container = (application as? SolisApplication)?.containerOrNull() ?: continue
                val settings = container.preferences.current()
                if (!settings.mcpServerEnabled) {
                    stopServerAndService()
                    break
                }
                if (settings.mcpBindMode != McpBindMode.RELAY) continue
                when (container.mcpRelayClient.state.value.phase) {
                    McpRelayPhase.STOPPED -> {
                        failedChecks = 0
                        applyCurrentNetworkAndStart(forceRelayRetry = true)
                    }
                    McpRelayPhase.FAILED -> {
                        failedChecks += 1
                        if (failedChecks >= FAILED_RETRY_CHECKS) {
                            failedChecks = 0
                            applyCurrentNetworkAndStart(forceRelayRetry = true)
                        }
                    }
                    else -> failedChecks = 0
                }
            }
        }
    }

    private suspend fun applyCurrentNetworkAndStart(forceRelayRetry: Boolean = false) {
        val container = (application as? SolisApplication)?.containerOrNull() ?: return
        val settings = container.preferences.current()
        if (!settings.mcpServerEnabled) {
            stopServerAndService()
            return
        }
        if (settings.mcpBindMode == McpBindMode.RELAY) {
            container.mcpServer.stop("リレー接続中")
            val url = settings.mcpRelayUrl.trim()
            val secret = container.preferences.getMcpRelaySecret()
            val urlError = McpRelayProtocol.validateRelayUrl(url)
            val secretError = if (secret.isBlank()) {
                "リレーシークレットが未設定です"
            } else {
                McpRelayProtocol.validateRelaySecret(secret)
            }
            when {
                urlError != null -> {
                    container.mcpRelayClient.failConfiguration("リレー設定エラー: $urlError")
                    startForegroundCompat("MCP リレー設定エラー")
                }
                secretError != null -> {
                    container.mcpRelayClient.failConfiguration("リレー設定エラー: $secretError")
                    startForegroundCompat("MCP リレー設定エラー")
                }
                else -> {
                    container.mcpRelayClient.start(url, secret, forceRetry = forceRelayRetry)
                    startForegroundCompat("MCP リレー接続中: $url")
                }
            }
            return
        }
        container.mcpRelayClient.stop()
        val netStatus = container.mcpNetworkMonitor.evaluate(settings.mcpBindMode)
        if (!netStatus.bindAllowed || netStatus.bindAddress == null) {
            container.mcpServer.stop(netStatus.warningMessage ?: "ネットワーク待機中")
            startForegroundCompat(netStatus.warningMessage ?: "安全なネットワーク待機中（一時停止）")
            return
        }
        runCatching {
            container.mcpServer.start(
                netStatus.bindAddress,
                settings.mcpPort,
                authMode = if (settings.mcpBindMode == McpBindMode.TAILNET_SIGNED) {
                    McpAuthMode.TAILNET_SIGNED
                } else {
                    McpAuthMode.TOKEN
                },
            )
            startForegroundCompat("稼働中: http://${netStatus.bindAddress}:${settings.mcpPort}/mcp")
        }.onFailure { err ->
            container.mcpServer.stop("起動エラー: ${err.message}")
            startForegroundCompat("MCP 起動エラー")
        }
    }

    private fun registerNetworkWatcher() {
        if (networkCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                serviceScope.launch { applyCurrentNetworkAndStart() }
            }

            override fun onLost(network: Network) {
                serviceScope.launch { applyCurrentNetworkAndStart() }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                serviceScope.launch { applyCurrentNetworkAndStart() }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun stopServerAndService() {
        val container = (application as? SolisApplication)?.containerOrNull()
        container?.mcpServer?.stop("停止中")
        container?.mcpRelayClient?.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        serviceScope.launch {
            try {
                container?.preferences?.update { it.copy(mcpServerEnabled = false) }
            } finally {
                stopSelf()
            }
        }
    }

    private fun startForegroundCompat(contentText: String): Boolean {
        val stopIntent = Intent(this, McpForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            901,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, SolisNotificationHelper.CHANNEL_MCP)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Solis MCP サーバー")
            .setContentText(contentText)
            .setOngoing(true)
            .addAction(0, "停止", stopPending)
            .build()

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, 0)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: IllegalStateException) {
            // Includes ForegroundServiceStartNotAllowedException (API 31+).
            false
        } catch (e: SecurityException) {
            false
        }
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        val container = (application as? SolisApplication)?.containerOrNull()
        container?.mcpServer?.stop("停止中")
        container?.mcpRelayClient?.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val WATCHDOG_INTERVAL_MS = 60_000L
        private const val FAILED_RETRY_CHECKS = 5
        const val ACTION_START = "com.solis.sns.mcp.ACTION_START"
        const val ACTION_STOP = "com.solis.sns.mcp.ACTION_STOP"
        private const val NOTIFICATION_ID = 4102

        fun start(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java).apply { action = ACTION_START }
            // Android may refuse a foreground-service start from the
            // background; that must never crash the caller (boot receiver,
            // Application.onCreate). The watchdog / next app open retries.
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }
    }
}
