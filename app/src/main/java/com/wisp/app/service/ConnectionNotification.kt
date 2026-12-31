package com.wisp.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.wisp.app.R
import com.wisp.app.ui.MainActivity
import com.wisp.core.compile.ProxyMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ConnectionNotification(private val context: Context) {
    companion object {
        const val CHANNEL_ID = "wisp_connection"
        const val NOTIFICATION_ID = 1001
        private const val BRAND_COLOR = 0xFF0A6CFF.toInt()
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_status),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_status_desc)
            setShowBadge(false)
        }
        manager?.createNotificationChannel(channel)
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun actionIntent(requestCode: Int, action: String): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun build(
        title: String,
        text: String,
        mode: ProxyMode? = null,
        connected: Boolean = false,
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (connected && mode != null && mode != ProxyMode.DIRECT) {
            val switchLabel = if (mode == ProxyMode.RULE) com.wisp.app.ui.AppLang.tr("切至全局", "Switch to Global")
            else com.wisp.app.ui.AppLang.tr("切至智能", "Switch to Smart")
            builder.addAction(
                R.drawable.ic_stat_mode,
                switchLabel,
                actionIntent(11, NotificationActionReceiver.ACTION_TOGGLE_MODE),
            )
            builder.addAction(
                R.drawable.ic_stat_pause,
                com.wisp.app.ui.AppLang.tr("暂停 15 分", "Pause 15m"),
                actionIntent(12, NotificationActionReceiver.ACTION_PAUSE_15M),
            )
        }
        builder.addAction(
            R.drawable.ic_stat_close,
            com.wisp.app.ui.AppLang.tr("断开连接", "Disconnect"),
            actionIntent(10, NotificationActionReceiver.ACTION_DISCONNECT),
        )
        return builder.build()
    }

    fun buildConnecting(): Notification = build(
        com.wisp.app.ui.AppLang.tr("正在连接…", "Connecting…"),
        com.wisp.app.ui.AppLang.tr("准备内核与代理通道", "Preparing core and proxy tunnel"),
    )

    fun buildPaused(untilMs: Long, profileName: String?): Notification {
        val clock = SimpleDateFormat("HH:mm", Locale.US).format(Date(untilMs))
        val text = buildString {
            if (!profileName.isNullOrBlank()) append(profileName).append(" · ")
            if (com.wisp.app.ui.AppLang.isEnglish) {
                append("Resumes at ").append(clock)
            } else {
                append("将于 ").append(clock).append(" 自动恢复")
            }
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(com.wisp.app.ui.AppLang.tr("已暂停代理", "Proxy Paused"))
            .setContentText(text)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                R.drawable.ic_stat_play,
                com.wisp.app.ui.AppLang.tr("立即恢复", "Resume Now"),
                actionIntent(13, NotificationActionReceiver.ACTION_RESUME_PAUSE),
            )
            .addAction(
                R.drawable.ic_stat_close,
                com.wisp.app.ui.AppLang.tr("取消暂停", "Cancel Pause"),
                actionIntent(14, NotificationActionReceiver.ACTION_CANCEL_PAUSE),
            )
            .build()
    }

    fun showPaused(untilMs: Long, profileName: String?) {
        runCatching { manager?.notify(NOTIFICATION_ID, buildPaused(untilMs, profileName)) }
    }

    fun cancel() {
        manager?.cancel(NOTIFICATION_ID)
    }
}
