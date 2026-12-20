package dev.chungjungsoo.gptmobile.presentation.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity

internal object ResearchCompletionNotifications {
    private const val CHANNEL = "research_reports"
    private const val NOTIFICATION_ID = 8012
    private const val RECEIPT_LIMIT = 256

    internal fun contentIntent(context: Context, target: ResearchNotificationTarget): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            identifier = target.eventId
            putExtra(MainActivity.EXTRA_CHAT_ROOM_ID, target.chatId)
            putExtra(MainActivity.EXTRA_TARGET_MESSAGE_ID, target.messageId)
            putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, target.eventId)
            putExtra(MainActivity.EXTRA_RESEARCH_REPORT_ID, target.reportId)
        }
        return PendingIntent.getActivity(context, target.eventId.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Only opaque event identities are retained. Denied alerts leave the Library's unread state intact. */
    @Synchronized
    internal fun post(context: Context, target: ResearchNotificationTarget): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Research reports", NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val history = context.getSharedPreferences("research_report_alerts", Context.MODE_PRIVATE)
        if (history.contains(target.eventId)) return false
        val text = if (target.target > 0) "${target.readable} of ${target.target} sources read" else "${target.readable} sources read"
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle(if (target.partial) "Partial research report ready" else "Research complete")
            .setContentText("$text · Tap to view")
            .setContentIntent(contentIntent(context, target))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        manager.notify(target.eventId, NOTIFICATION_ID, notification)
        val old = history.all
        val edit = history.edit().putLong(target.eventId, System.currentTimeMillis())
        old.entries.sortedBy { it.value as? Long ?: 0L }.take((old.size + 1 - RECEIPT_LIMIT).coerceAtLeast(0)).forEach { edit.remove(it.key) }
        edit.apply()
        return true
    }
}
