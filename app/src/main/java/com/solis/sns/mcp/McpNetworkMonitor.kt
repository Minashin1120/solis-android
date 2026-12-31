package com.solis.sns.mcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.os.Build
import com.solis.sns.data.local.prefs.McpBindMode
import java.net.Inet4Address
import java.net.NetworkInterface

data class McpNetworkStatus(
    val bindAllowed: Boolean,
    val bindAddress: String?,
    val warningMessage: String? = null,
    val tailscaleIp: String? = null,
    val lanWifiIp: String? = null,
    val isVpnActive: Boolean = false,
    val isWifiActive: Boolean = false,
    val isCellularOnly: Boolean = false,
    val isUntrustedOpenWifi: Boolean = false,
)

/**
 * Inspects local network interfaces and Android ConnectivityManager capabilities to ensure:
 * - LOCALHOST_ONLY always binds safely to 127.0.0.1.
 * - VPN_ONLY binds strictly to a Tailscale/WireGuard VPN interface IP (works over 4G/5G + Tailscale),
 *   and automatically pauses if the VPN disconnects.
 * - LAN_WIFI binds to private Wi-Fi IPv4 only when Wi-Fi is encrypted (blocks OPEN/WEP on API 31+,
 *   captive portals, and standalone mobile data).
 */
class McpNetworkMonitor(
    private val context: Context?,
) {
    fun evaluate(mode: McpBindMode): McpNetworkStatus {
        val (vpnIp, lanIp) = scanLocalAddresses()
        if (mode == McpBindMode.LOCALHOST_ONLY) {
            return McpNetworkStatus(
                bindAllowed = true,
                bindAddress = "127.0.0.1",
                tailscaleIp = vpnIp,
                lanWifiIp = lanIp,
                isVpnActive = vpnIp != null,
                isWifiActive = lanIp != null,
            )
        }

        val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasVpnTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true || vpnIp != null
        val hasWifiTransport = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val hasCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val hasCaptivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true

        return when (mode) {
            McpBindMode.VPN_ONLY, McpBindMode.TAILNET_SIGNED -> {
                // Signed mode additionally requires a real tailnet (100.64.0.0/10)
                // address: a generic VPN private IP is not a tailnet identity.
                val tailnetOk = mode != McpBindMode.TAILNET_SIGNED ||
                    (vpnIp != null && isTailscaleCgnatIp(vpnIp))
                if (hasVpnTransport && vpnIp != null && tailnetOk) {
                    McpNetworkStatus(
                        bindAllowed = true,
                        bindAddress = vpnIp,
                        tailscaleIp = vpnIp,
                        lanWifiIp = lanIp,
                        isVpnActive = true,
                        isWifiActive = hasWifiTransport,
                    )
                } else {
                    McpNetworkStatus(
                        bindAllowed = false,
                        bindAddress = null,
                        warningMessage = if (mode == McpBindMode.TAILNET_SIGNED) {
                            "tailnet IP（100.64.0.0/10）が検出されないため、署名認証モードの MCP サーバーを一時停止しています。スマホで Tailscale を ON にしてください。"
                        } else {
                            "Tailscale / VPN 接続が検出されないため MCP サーバーを一時停止しています。Tailscale を ON にすると 4G/5G 回線でも安全に接続できます。"
                        },
                        tailscaleIp = vpnIp,
                        lanWifiIp = lanIp,
                        isVpnActive = false,
                        isWifiActive = hasWifiTransport,
                        isCellularOnly = hasCellular && !hasWifiTransport,
                    )
                }
            }

            McpBindMode.LAN_WIFI -> {
                if (!hasWifiTransport || lanIp == null) {
                    return McpNetworkStatus(
                        bindAllowed = false,
                        bindAddress = null,
                        warningMessage = if (hasCellular) {
                            "モバイル回線単体（CGNAT）では LAN モードを利用できません。Tailscale (VPN) モードに切り替えてください。"
                        } else {
                            "Wi-Fi 未接続のため MCP サーバー（LAN モード）を一時停止しています。"
                        },
                        tailscaleIp = vpnIp,
                        lanWifiIp = lanIp,
                        isVpnActive = hasVpnTransport,
                        isWifiActive = false,
                        isCellularOnly = hasCellular,
                    )
                }
                if (hasCaptivePortal) {
                    return McpNetworkStatus(
                        bindAllowed = false,
                        bindAddress = null,
                        warningMessage = "公衆 Wi-Fi のキャプティブポータルを検出したため、安全のため MCP サーバーを自動停止しました。",
                        tailscaleIp = vpnIp,
                        lanWifiIp = lanIp,
                        isVpnActive = hasVpnTransport,
                        isWifiActive = true,
                        isUntrustedOpenWifi = true,
                    )
                }
                val isOpenWifi = isCurrentWifiUnencrypted(caps)
                if (isOpenWifi) {
                    return McpNetworkStatus(
                        bindAllowed = false,
                        bindAddress = null,
                        warningMessage = "暗号化されていない Wi-Fi（OPEN / WEP）を検出したため、安全のため LAN モードの MCP サーバーを自動停止しました。",
                        tailscaleIp = vpnIp,
                        lanWifiIp = lanIp,
                        isVpnActive = hasVpnTransport,
                        isWifiActive = true,
                        isUntrustedOpenWifi = true,
                    )
                }
                McpNetworkStatus(
                    bindAllowed = true,
                    bindAddress = lanIp,
                    tailscaleIp = vpnIp,
                    lanWifiIp = lanIp,
                    isVpnActive = hasVpnTransport,
                    isWifiActive = true,
                )
            }

            McpBindMode.RELAY -> McpNetworkStatus(
                bindAllowed = true,
                bindAddress = null,
                tailscaleIp = vpnIp,
                lanWifiIp = lanIp,
                isVpnActive = hasVpnTransport || vpnIp != null,
                isWifiActive = hasWifiTransport,
                isCellularOnly = hasCellular && !hasWifiTransport,
            )

            McpBindMode.LOCALHOST_ONLY -> McpNetworkStatus(true, "127.0.0.1")
        }
    }

    private fun isCurrentWifiUnencrypted(caps: NetworkCapabilities?): Boolean {
        if (caps == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val wifiInfo = caps.transportInfo as? WifiInfo ?: return false
        return when (wifiInfo.currentSecurityType) {
            WifiInfo.SECURITY_TYPE_OPEN,
            WifiInfo.SECURITY_TYPE_WEP,
            WifiInfo.SECURITY_TYPE_OWE, // OWE is opportunistic; treat standard WPA2/WPA3 as trusted LAN
            -> wifiInfo.currentSecurityType == WifiInfo.SECURITY_TYPE_OPEN ||
                wifiInfo.currentSecurityType == WifiInfo.SECURITY_TYPE_WEP
            else -> false
        }
    }

    companion object {
        /**
         * Scans local IPv4 interfaces to find a Tailscale/CGNAT VPN IP (100.64.0.0/10 or tun/wg/tailscale)
         * and a private LAN Wi-Fi IP (192.168.x.x / 10.x.x.x / 172.16-31.x.x).
         */
        fun scanLocalAddresses(): Pair<String?, String?> {
            var vpnIp: String? = null
            var lanIp: String? = null
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                for (ni in interfaces) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val name = ni.name.lowercase()
                    val isVpnIface = name.startsWith("tun") || name.startsWith("wg") || name.contains("tailscale")
                    val isWifiIface = name.startsWith("wlan") || name.startsWith("en") || name.startsWith("eth")
                    for (addr in ni.inetAddresses.toList()) {
                        val ipv4 = addr as? Inet4Address ?: continue
                        val ip = ipv4.hostAddress ?: continue
                        if (isTailscaleCgnatIp(ip) || (isVpnIface && isPrivateOrCgnat(ip))) {
                            if (vpnIp == null) vpnIp = ip
                        } else if (isWifiIface && isRfc1918Private(ip)) {
                            if (lanIp == null) lanIp = ip
                        } else if (lanIp == null && isRfc1918Private(ip) && !isVpnIface) {
                            lanIp = ip
                        }
                    }
                }
            }
            return vpnIp to lanIp
        }

        fun isTailscaleCgnatIp(ip: String): Boolean {
            val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
            if (parts.size != 4) return false
            return parts[0] == 100 && parts[1] in 64..127
        }

        fun isRfc1918Private(ip: String): Boolean {
            val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
            if (parts.size != 4) return false
            return parts[0] == 10 ||
                (parts[0] == 192 && parts[1] == 168) ||
                (parts[0] == 172 && parts[1] in 16..31)
        }

        private fun isPrivateOrCgnat(ip: String): Boolean = isTailscaleCgnatIp(ip) || isRfc1918Private(ip)
    }
}
