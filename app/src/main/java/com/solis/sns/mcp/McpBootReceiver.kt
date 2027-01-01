package com.solis.sns.mcp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.solis.sns.SolisApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Restarts the MCP foreground service (including relay mode) after reboot or
 * app update when the owner left MCP enabled. Android may refuse a
 * foreground-service start from this context; [McpForegroundService.start]
 * swallows that and the in-service watchdog / next app open retries.
 */
class McpBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val container = (context.applicationContext as? SolisApplication)
                    ?.containerOrNull() ?: return@launch
                if (container.preferences.current().mcpServerEnabled) {
                    McpForegroundService.start(context.applicationContext)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
