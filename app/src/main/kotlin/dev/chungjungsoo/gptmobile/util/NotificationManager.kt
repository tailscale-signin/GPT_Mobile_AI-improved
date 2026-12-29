package dev.chungjungsoo.gptmobile.util

import android.app.NotificationChannel
import android.app.NotificationManager as AndroidNotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.ui.main.ACTION_ASSIST_HIGHLIGHTS
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Custom notification manager for AI assistant notifications.
 * Features: deep-linking to conversations, custom icon, multi-pattern vibration, and tool call alerts.
 */
@Singleton
class NotificationManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val notificationManager: AndroidNotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as AndroidNotificationManager

    init {
        createNotificationChannel(context)
    }

    /** No topic, score, location or synthetic conversation ID is exposed on the lock screen. */
    fun showAssistHighlights(deliveryId: String? = null) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_ASSIST_HIGHLIGHTS
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, deliveryId ?: java.util.UUID.randomUUID().toString())
        }
        val target = PendingIntent.getActivity(context, 881042, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle("Virtual Assist")
            .setContentText(if (deliveryId == null) "New highlights are available on Home." else "Your update is ready. Tap to open the chat.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(target)
            .setAutoCancel(true)
            .build()
        notificationManager.notify("virtual-assist", 1, notification)
    }

    /**
     * Shows a notification for AI assistant response with deep-linking support.
     */
    fun showAIResponseNotification(
        conversationId: String,
        messageId: String = "",
        title: String = "AI Assistant",
        content: String = "New message received"
    ) {
        val chatId = conversationId.toIntOrNull() ?: 0
        val targetMsgId = messageId.toIntOrNull() ?: -1

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (chatId > 0) {
                putExtra(EXTRA_CHAT_ROOM_ID, chatId)
                putExtra(dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity.EXTRA_NOTIFICATION_EVENT_ID, java.util.UUID.randomUUID().toString())
            }
            if (targetMsgId > 0) {
                putExtra(EXTRA_TARGET_MESSAGE_ID, targetMsgId)
            }
        }

        val notificationId = responseNotificationId(chatId, targetMsgId)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val preview = content.trim().take(MAX_RESPONSE_PREVIEW_CHARS)
        val compactPreview = preview.replace(Regex("\\s+"), " ").take(COMPACT_RESPONSE_PREVIEW_CHARS)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle(title)
            .setContentText(compactPreview)
            .setSubText("AI response completed • Tap to open")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(preview)
                    .setBigContentTitle(title)
                    .setSummaryText("Tap to jump to this response")
            )
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVibrate(VIBRATION_PATTERN)
            .build()

        // Let Android enforce the channel's vibration and Do Not Disturb settings.
        notificationManager.notify(notificationId, notification)
    }

    /**
     * Shows a notification for tool call events.
     */
    fun showToolCallNotification(
        toolName: String,
        status: String = "Called"
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID + 1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ai_notification)
            .setContentTitle("Tool Call")
            .setContentText("$status: $toolName")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(NOTIFICATION_ID + 1, notification)
    }

    /**
     * Dismisses the current AI notification.
     */
    fun dismissAIResponseNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }

    fun showGitHubDecision(requestId: String, chatId: Int, messageId: Int, question: String, title: String, action: String, choices: List<dev.chungjungsoo.gptmobile.data.github.GitHubDecisionNotificationAction> = emptyList()) {
        if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val id = decisionNotificationId(requestId)
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_CHAT_ROOM_ID, chatId)
            putExtra(EXTRA_TARGET_MESSAGE_ID, messageId)
            putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, requestId)
        }
        val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        notificationManager.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ai_notification)
                .setContentTitle(title)
                .setContentText(question.take(180).takeUnless { it == title })
                .setStyle(NotificationCompat.BigTextStyle().bigText(question.take(400).takeUnless { it == title }))
                .setSubText("GitHub")
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .apply {
                    choices.take(2).forEach { choice ->
                        val answer = PendingIntent.getBroadcast(context, 0, dev.chungjungsoo.gptmobile.data.github.GitHubDecisionActionReceiver.intent(context, choice), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                        addAction(NotificationCompat.Action.Builder(R.drawable.ic_ai_notification, choice.label.take(40).dropLastWhile(Char::isHighSurrogate), answer).setAuthenticationRequired(true).build())
                    }
                }
                .addAction(R.drawable.ic_ai_notification, action, pending)
                .build()
        )
    }

    fun dismissGitHubDecision(requestId: String) {
        notificationManager.cancel(decisionNotificationId(requestId))
    }

    private fun decisionNotificationId(requestId: String): Int = ("github-decision:$requestId".hashCode() and 0x3FFFFFFF) or 0x40000000

    companion object {
        const val CHANNEL_ID = "ai_assistant_channel"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_CHAT_ROOM_ID = "chatRoomId"
        const val EXTRA_TARGET_MESSAGE_ID = "targetMessageId"
        private const val MAX_RESPONSE_PREVIEW_CHARS = 640
        private const val COMPACT_RESPONSE_PREVIEW_CHARS = 180
        val VIBRATION_PATTERN = longArrayOf(0, 200, 100, 200)

        private fun responseNotificationId(chatId: Int, messageId: Int): Int {
            val stable = 31 * chatId + messageId
            return if (stable == 0) NOTIFICATION_ID else stable and 0x7FFFFFFF
        }

        /**
         * Creates the notification channel for Android O+ compatibility.
         */
        fun createNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as AndroidNotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "AI Assistant Notifications",
                    AndroidNotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifications for AI assistant messages and tool execution"
                    enableVibration(true)
                    vibrationPattern = VIBRATION_PATTERN
                }
                manager.createNotificationChannel(channel)
            }
        }

        /**
         * Triggers multi-pattern vibration.
         */
        fun triggerVibration(context: Context) {
            runCatching {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vibratorManager?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }

                vibrator?.let { vib ->
                    if (vib.hasVibrator()) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val effect = VibrationEffect.createWaveform(VIBRATION_PATTERN, -1)
                            vib.vibrate(effect)
                        } else {
                            @Suppress("DEPRECATION")
                            vib.vibrate(VIBRATION_PATTERN, -1)
                        }
                    }
                }
            }
        }
    }
}
