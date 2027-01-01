package dev.chungjungsoo.gptmobile.data.workspace

import android.app.NotificationManager as AndroidNotifications
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.util.NotificationManager
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** No network request, memory capture or raw reminder text in the spoken acknowledgement. */
@Singleton
class VoiceReminders @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AssistStore,
    private val settings: SettingRepository,
    private val privacy: PrivacyModeStore
) {
    /** Null means ordinary conversation. Every recognized command, including a failed one, stays local. */
    suspend fun handle(transcript: String, profileId: String?, stillAllowed: () -> Boolean = { true }): String? {
        if (!VoiceReminderParser.isCommand(transcript)) return null
        val request = VoiceReminderParser.parse(transcript)
            ?: return "I couldn't set that reminder. Say the time in minutes or hours and what to remind you to do."
        val due = System.currentTimeMillis() + request.minutes * 60_000L
        return save(request.subject, due, profileId, request, stillAllowed)
    }

    internal suspend fun confirmHome(subject: String, due: Long, profileId: String, stillAllowed: () -> Boolean): String =
        save(subject, due, profileId, null, stillAllowed)

    private suspend fun save(subject: String, due: Long, profileId: String?, request: VoiceReminder?, stillAllowed: () -> Boolean): String =
        withContext(Dispatchers.IO) {
            try {
                val protection = privacy.snapshot()
                if (!store.options.value.enabled) return@withContext "Virtual Assist is off. No reminder was set."
                if (protection.enabled || !stillAllowed()) return@withContext "Reminders are unavailable in this chat. No reminder was set."
                val profiles = settings.fetchPlatformV2s()
                val profile = profiles.firstOrNull {
                    (profileId.isNullOrBlank() || it.uid == profileId) && AssistProfileResolver.issue(it, profiles) == null
                } ?: return@withContext "Enable your reply profile in Settings, then ask again. No reminder was set."
                val task = AssistTask(profile.uid, due, homeOnly = request == null, profileRevision = CapturedProviderAuthority.routeRevision(profile))
                store.addIfAllowed(subject, task) {
                    privacy.snapshot() == protection && stillAllowed() && due > System.currentTimeMillis()
                }
                val options = store.options.value
                if (!options.enabled || privacy.snapshot().enabled) return@withContext "Your reminder was saved, but Virtual Assist is paused."
                if (request == null) return@withContext "Reminder set for 8:45 AM on Home only. Android may delay delivery."
                val alerts = options.notifications && context.assistNotificationsAvailable()
                request.confirmation(options, due, alerts)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AssistTaskLimitException) {
                "No reminder was set. Remove an older task in Virtual Assist first."
            } catch (_: Exception) {
                "I couldn't confirm this reminder. Check Virtual Assist before trying again."
            }
        }
}

/** Recheck at delivery too. Android can suppress a notification without suppressing app vibration. */
internal fun Context.assistNotificationsAvailable(): Boolean = try {
    val system = getSystemService(AndroidNotifications::class.java)
    system != null &&
        system.areNotificationsEnabled() &&
        system.getNotificationChannel(NotificationManager.CHANNEL_ID)?.importance != AndroidNotifications.IMPORTANCE_NONE
} catch (_: RuntimeException) {
    // A failed system service call must not invalidate an already saved reminder.
    false
}

internal fun AssistOptions.quietAt(time: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean = quiet && Instant.ofEpochMilli(time).atZone(zone).hour !in 8..20

internal fun VoiceReminder.confirmation(options: AssistOptions, due: Long, alerts: Boolean): String {
    val (amount, unit) = when {
        minutes % 1440L == 0L -> minutes / 1440 to "day"
        minutes % 60L == 0L -> minutes / 60 to "hour"
        else -> minutes to "minute"
    }
    val plural = if (amount == 1L) "" else "s"
    val notice = when {
        !options.notifications -> " Alerts are off in Virtual Assist. Check the app."
        !alerts -> " Android notifications are blocked. Check the app."
        options.quietAt(due) -> " This falls in quiet hours. Check the app."
        else -> ""
    }
    return "Reminder set for $amount $unit$plural from now.$notice Android may delay delivery."
}
