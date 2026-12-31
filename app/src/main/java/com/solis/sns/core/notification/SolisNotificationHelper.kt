package com.solis.sns.core.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.solis.sns.R
import java.util.concurrent.atomic.AtomicInteger

class SolisNotificationHelper(
    private val context: Context,
) {
    private val nextId = AtomicInteger(1000)

    fun ensureChannels() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_SNS,
                context.getString(R.string.sns_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
            NotificationChannel(
                CHANNEL_SAFETY,
                context.getString(R.string.safety_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ),
            NotificationChannel(
                CHANNEL_MCP,
                context.getString(R.string.mcp_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        channels.forEach { manager.createNotificationChannel(it) }
    }

    fun notifySnsEvent(title: String, body: String, enabled: Boolean) {
        if (!enabled || !hasPostPermission()) return
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_SNS)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(nextId.incrementAndGet(), notification)
        } catch (_: SecurityException) {
            // Permission revoked at runtime
        }
    }

    fun notifySafetyAlert(title: String, body: String) {
        if (!hasPostPermission()) return
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_SAFETY)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(nextId.incrementAndGet(), notification)
        } catch (_: SecurityException) {
            // Permission revoked at runtime
        }
    }

    private fun hasPostPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val CHANNEL_SNS = "solis_sns_events"
        const val CHANNEL_SAFETY = "solis_safety_alerts"
        const val CHANNEL_MCP = "solis_mcp_server"
    }
}
