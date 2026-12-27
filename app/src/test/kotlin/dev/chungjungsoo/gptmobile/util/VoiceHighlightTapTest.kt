package dev.chungjungsoo.gptmobile.util

import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import android.widget.ImageButton
import dagger.Lazy
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import dev.chungjungsoo.gptmobile.data.security.DevicePrivacySettings
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import dev.chungjungsoo.gptmobile.presentation.ui.setting.voiceAlerts
import dev.chungjungsoo.gptmobile.presentation.ui.setting.voicePopupDelivery
import dev.chungjungsoo.gptmobile.presentation.ui.setting.voiceTopic
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceBackgroundPlayback
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

class VoiceHighlightTapTest {
    @Test
    fun overlayDragSwipeAndMultitouchCannotTriggerSpeech() {
        val touch = VoiceOverlayTouch(slop = 6f, swipe = 24f)
        fun down() = touch.begin(100f, 250f, 200)
        down()
        assertEquals(VoiceOverlayTouch.Result.TAP, touch.finish(102f, 253f))
        down()
        assertEquals(VoiceOverlayTouch.Result.DISMISS, touch.finish(130f, 252f))
        down()
        assertEquals(VoiceOverlayTouch.Result.CANCEL, touch.finish(50f, 251f))
        down()
        assertEquals(20, touch.move(102f, 10f, 20, 480))
        assertEquals(480, touch.move(105f, 720f, 20, 480))
        assertEquals(VoiceOverlayTouch.Result.MOVE, touch.finish(100f, 250f))
        down()
        touch.cancel()
        assertEquals(VoiceOverlayTouch.Result.CANCEL, touch.finish(100f, 250f))
    }

    @Test
    fun failedLaunchSupersededRequestAndDelayedInAppTapCannotSpeak() {
        val first = VoiceHighlightTap.arm("first", 100)
        VoiceHighlightTap.accept(first, 105)
        val failed = VoiceHighlightTap.arm("failed", 110)
        assertNull(VoiceHighlightTap.pending.value)
        VoiceHighlightTap.revoke(failed)
        VoiceHighlightTap.accept(failed, 113)
        assertNull(VoiceHighlightTap.pending.value)
        val internal = VoiceHighlightTap.inApp("manual", 115)
        assertFalse(internal.overlay)
        assertFalse(VoiceHighlightTap.fresh(internal, 15_116))
    }

    @Test
    fun manualListeningKeepsReplayAndOtherBubblesButRevokesOverlayDelivery() {
        val manual = AssistPreferences(voiceHighlights = true, voiceOverlay = true, voiceCaptions = true).voicePopupDelivery(false)
        assertTrue(manual.voiceHighlights && manual.showHighlights && manual.showBubbles && manual.voiceCaptions)
        assertFalse(manual.voicePopups || manual.voiceOverlay)
        val restored = manual.voiceAlerts(false).voiceAlerts(true)
        assertFalse(restored.voicePopups || restored.voiceOverlay)
        assertTrue(restored.voicePopupDelivery(true).voicePopups)
        assertFalse(restored.voicePopupDelivery(true).voiceOverlay)
    }

    @Test
    fun externalIntentCannotStartSpeechAndRealTapIsConsumedExactlyOnce() {
        val id = VoiceHighlightTap.arm("one", 100)
        VoiceHighlightTap.accept("other", 101)
        assertNull(VoiceHighlightTap.pending.value)
        VoiceHighlightTap.accept(id, 105)
        val request = requireNotNull(VoiceHighlightTap.pending.value)
        assertEquals("one", request.delivery)
        assertTrue(VoiceHighlightTap.consume(request, 106))
        assertFalse(VoiceHighlightTap.consume(request, 107))
        VoiceHighlightTap.accept(id, 108)
        assertNull(VoiceHighlightTap.pending.value)
    }

    @Test
    fun staleOrSupersededTapCannotReplayAfterUnlockOrNavigation() {
        val old = VoiceHighlightTap.arm("a", 5)
        val current = VoiceHighlightTap.arm("b", 10)
        VoiceHighlightTap.accept(old, 11)
        assertNull(VoiceHighlightTap.pending.value)
        VoiceHighlightTap.accept(current, 15_011)
        assertNull(VoiceHighlightTap.pending.value)
        val delivered = VoiceHighlightTap.arm("c", 25_000)
        VoiceHighlightTap.accept(delivered, 25_010)
        assertFalse(VoiceHighlightTap.consume(requireNotNull(VoiceHighlightTap.pending.value), 41_000))
        assertNull(VoiceHighlightTap.pending.value)
    }

    @Test
    fun optingInDoesNotGrantLearningOverlayOrRemoteSpeechAndTurningOffRevokesBoth() {
        val before = AssistPreferences(showHighlights = false, showBubbles = false, publicChecks = false)
        val enabled = before.voiceAlerts(true)
        assertTrue(enabled.voiceHighlights && enabled.showHighlights && enabled.showBubbles)
        assertFalse(enabled.publicChecks || enabled.learning || enabled.voiceRemoteSpeech || enabled.voiceOverlay)
        val muted = enabled.voiceTopic("topic", false).voiceTopic("topic", false)
        assertEquals(listOf("topic"), muted.voiceMuted)
        assertTrue(muted.voiceTopic("topic", true).voiceMuted.isEmpty())
        val disabled = muted.copy(voiceOverlay = true, voiceRemoteSpeech = true).voiceAlerts(false)
        assertFalse(disabled.voiceHighlights || disabled.voiceOverlay || disabled.voiceRemoteSpeech)
    }
}

/** Resolve only the background audio owner. Opening the overlay must not need a chat or database. */
internal class HighlightOverlayApplication :
    Application(),
    GeneratedComponentManager<Any> {
    override fun generatedComponent(): Any = object : VoiceOverlayDependencies, GeneratedComponent {
        override fun voicePlayback() = VoiceBackgroundPlayback(
            this@HighlightOverlayApplication,
            Lazy { error("Overlay accessed persistence") },
            Lazy { error("Overlay accessed a chat") }
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36], application = HighlightOverlayApplication::class, qualifiers = "w390dp-h844dp-mdpi")
class VoiceHighlightOverlayWindowTest {
    @Test
    fun deniedAndRevokedWindowsStaySilentAndOnlyATapLaunchesNexus() {
        val app = RuntimeEnvironment.getApplication()
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        var shown = 0
        var dismissed = 0
        var position = -1f
        val item = AssistHighlight("id", "topic", "Blender updates", "Tools", "blender.org", "https://www.blender.org/news/updates", 1, Long.MAX_VALUE, "topic")
        val brief = VoiceHighlightBrief(item, "Blender", "Tools", "teaser", "summary", "what changed", "suggestion", "why")
        DevicePrivacySettings.initialize(app)
        runBlocking {
            withTimeout(5000) {
                while (DevicePrivacySettings.state.value == null) delay(5)
            }
        }
        fun display() = CoroutineScope(Dispatchers.Main.immediate).launch {
            showVoiceHighlightOverlay(
                app,
                brief,
                .6f,
                10,
                { true },
                reserve = {
                    shown++
                    true
                },
                dismiss = { dismissed++ },
                move = { position = it }
            )
        }
        fun icon() = WindowInspector.getGlobalWindowViews().filterIsInstance<ImageButton>().firstOrNull()
        fun settle() = looper.idleFor(Duration.ofMillis(650))
        fun touch(type: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(400, 401, type, x, y, 0)
            try {
                requireNotNull(icon()).dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        ShadowSettings.setCanDrawOverlays(false)
        display()
        settle()
        assertEquals(0, shown)
        ShadowSettings.setCanDrawOverlays(true)
        display()
        settle()
        assertEquals(1, shown)
        assertNotNull(icon())
        touch(MotionEvent.ACTION_DOWN, 10f, 30f)
        touch(MotionEvent.ACTION_MOVE, 10f, 2f)
        touch(MotionEvent.ACTION_UP, 10f, 2f)
        settle()
        assertNull(Shadows.shadowOf(app).nextStartedActivity)
        assertNotNull(icon())
        touch(MotionEvent.ACTION_DOWN, 10f, 15f)
        touch(MotionEvent.ACTION_UP, 50f, 16f)
        settle()
        assertEquals(1, dismissed)
        assertTrue(position in 0f..0.59f)
        assertNull(icon())

        display()
        settle()
        ShadowSettings.setCanDrawOverlays(false)
        settle()
        assertNull(icon())
        ShadowSettings.setCanDrawOverlays(true)
        display()
        settle()
        requireNotNull(icon()).performClick()
        settle()
        val intent = requireNotNull(Shadows.shadowOf(app).nextStartedActivity)
        assertFalse(intent.toString().contains("Blender"))
        val token = requireNotNull(intent.getStringExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID))
        VoiceHighlightTap.accept(token)
        assertEquals("id", VoiceHighlightTap.pending.value?.delivery)
        assertTrue(VoiceHighlightTap.consume(requireNotNull(VoiceHighlightTap.pending.value)))
        assertNull(icon())
        ShadowSettings.setCanDrawOverlays(false)
    }
}
