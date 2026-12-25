package dev.chungjungsoo.gptmobile.presentation.service

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ResearchCompletionNotificationsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun report(id: Int) = ResearchNotificationTarget(UUID.randomUUID().toString(), 17, id, false, 10, 10, id.toString().padStart(64, '0'))

    @Test fun duplicateAlertIsSuppressedAndAnotherMessageCannotRetargetTheFirst() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val first = report(3)
        val second = report(5)
        assertTrue(ResearchCompletionNotifications.post(context, first))
        assertFalse(ResearchCompletionNotifications.post(context, first))
        assertTrue(ResearchCompletionNotifications.post(context, second))
        val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java)).activeNotifications
        for (target in listOf(first, second)) {
            val notification = notifications.single { it.tag == target.eventId }.notification
            val intent = shadowOf(requireNotNull(notification.contentIntent)).savedIntent
            assertEquals(MainActivity::class.java.name, intent.component?.className)
            assertEquals(17, intent.getIntExtra(MainActivity.EXTRA_CHAT_ROOM_ID, -1))
            assertEquals(target.messageId, intent.getIntExtra(MainActivity.EXTRA_TARGET_MESSAGE_ID, -1))
            assertEquals(target.eventId, intent.getStringExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID))
            assertEquals(target.reportId, intent.getStringExtra(MainActivity.EXTRA_RESEARCH_REPORT_ID))
        }
    }

    @Test fun deniedPermissionDoesNotConsumeAnAlertOrThrow() {
        val target = report(3)
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(ResearchCompletionNotifications.post(context, target))
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(ResearchCompletionNotifications.post(context, target))
    }
}
