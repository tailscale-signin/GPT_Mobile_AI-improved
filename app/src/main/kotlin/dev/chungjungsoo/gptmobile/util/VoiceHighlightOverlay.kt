package dev.chungjungsoo.gptmobile.util

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.ImageButton
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.readiness.ApplicationVisibility
import dev.chungjungsoo.gptmobile.data.security.DevicePrivacySettings
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.presentation.ui.main.ACTION_ASSIST_HIGHLIGHTS
import dev.chungjungsoo.gptmobile.presentation.ui.main.MainActivity
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceBackgroundPlayback
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceHighlightBusy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VoiceOverlayDependencies {
    fun voicePlayback(): VoiceBackgroundPlayback
}

/** The optional overlay carries no subject, transcript, URL, profile or microphone. Home rechecks every grant. */
internal suspend fun showVoiceHighlightOverlay(
    context: Context,
    brief: VoiceHighlightBrief,
    position: Float,
    seconds: Int,
    permitted: () -> Boolean,
    reserve: suspend () -> Boolean,
    dismiss: suspend () -> Unit,
    move: suspend (Float) -> Unit
) = withContext(Dispatchers.Main.immediate) {
    try {
        if (!ApplicationVisibility.isBackgrounded || !Settings.canDrawOverlays(context)) return@withContext
        DevicePrivacySettings.initialize(context)
        val manager = context.getSystemService(WindowManager::class.java) ?: return@withContext
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return@withContext
        val power = context.getSystemService(PowerManager::class.java) ?: return@withContext
        val audio = context.getSystemService(AudioManager::class.java) ?: return@withContext
        val dependency = EntryPointAccessors.fromApplication(context, VoiceOverlayDependencies::class.java)
        val playback = dependency.voicePlayback()
        fun allowed(): Boolean {
            val device = DevicePrivacySettings.state.value ?: return false
            return !device.appLock &&
                !device.privacyMode &&
                Settings.canDrawOverlays(context) &&
                !keyguard.isKeyguardLocked &&
                power.isInteractive &&
                ApplicationVisibility.isBackgrounded &&
                audio.mode == AudioManager.MODE_NORMAL &&
                !voiceHighlightBusy(playback) &&
                permitted()
        }
        if (!allowed()) return@withContext
        val density = context.resources.displayMetrics.density
        val size = (62 * density).toInt()
        val minY = (48 * density).toInt()
        val travel = (manager.currentWindowMetrics.bounds.height() - size - 160 * density).toInt().coerceAtLeast(0)
        val gesture = VoiceOverlayTouch(ViewConfiguration.get(context).scaledTouchSlop.toFloat(), 24 * density)
        var movedTo: Float? = null
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.TOP
            x = (17 * density).toInt()
            y = minY + (travel * position.coerceIn(0f, 1f)).toInt()
        }
        var outcome: VoiceOverlayTouch.Result? = null
        val button = ImageButton(context).apply {
            setImageResource(R.mipmap.ic_gpt_mobile)
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xff07343b.toInt())
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            contentDescription = "Listen to a Nexus voice highlight"
            elevation = density * 6
            filterTouchesWhenObscured = true
            alpha = 0f
            translationX = size.toFloat()
            setOnTouchListener { view, event ->
                if (outcome != null) return@setOnTouchListener true
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> gesture.begin(event.rawX, event.rawY, params.y)
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> gesture.cancel()
                    MotionEvent.ACTION_MOVE -> {
                        gesture.move(event.rawX, event.rawY, minY, minY + travel)?.let { top ->
                            params.y = top
                            try {
                                manager.updateViewLayout(view, params)
                            } catch (_: RuntimeException) {
                                // Revocation can detach the window between motion events.
                                outcome = VoiceOverlayTouch.Result.CANCEL
                            }
                        }
                    }
                    MotionEvent.ACTION_UP -> when (val result = gesture.finish(event.rawX, event.rawY)) {
                        VoiceOverlayTouch.Result.TAP -> view.performClick()
                        VoiceOverlayTouch.Result.DISMISS -> outcome = result
                        VoiceOverlayTouch.Result.MOVE -> if (travel > 0) movedTo = (params.y - minY).toFloat() / travel
                        VoiceOverlayTouch.Result.CANCEL -> Unit
                    }
                }
                true
            }
            setOnClickListener {
                if (outcome != null || !allowed()) return@setOnClickListener
                outcome = VoiceOverlayTouch.Result.TAP
                val token = VoiceHighlightTap.arm(brief.item.deliveryKey)
                val open = Intent(context, MainActivity::class.java).apply {
                    action = ACTION_ASSIST_HIGHLIGHTS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, token)
                }
                try {
                    context.startActivity(open)
                } catch (_: RuntimeException) {
                    VoiceHighlightTap.revoke(token)
                    // Android can decline the launch. The item remains in Today's brief.
                }
            }
        }
        // An OEM may refuse the window even after permission was granted. Attach it
        // invisibly first so a failure neither spends quota nor suppresses the notification.
        button.isEnabled = false
        manager.addView(button, params)
        try {
            if (!allowed() || !reserve() || !allowed()) return@withContext
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            manager.updateViewLayout(button, params)
            button.isEnabled = true
            button.animate().alpha(1f).translationX(0f).setDuration(540).start()
            val requested = seconds.coerceIn(6, 30) * 1000
            val flags = AccessibilityManager.FLAG_CONTENT_ICONS or AccessibilityManager.FLAG_CONTENT_CONTROLS
            val duration = context.getSystemService(AccessibilityManager::class.java)?.getRecommendedTimeoutMillis(requested, flags) ?: requested
            val end = SystemClock.elapsedRealtime() + duration
            while (outcome == null && SystemClock.elapsedRealtime() < end && allowed()) delay(150)
            button.isEnabled = false
            if (outcome == null && allowed()) {
                button.animate().alpha(0f).translationX(size.toFloat()).setDuration(300).start()
                delay(300)
            }
        } finally {
            button.animate().cancel()
            manager.removeViewImmediate(button)
        }
        if (outcome == VoiceOverlayTouch.Result.DISMISS) dismiss()
        if (outcome != VoiceOverlayTouch.Result.CANCEL && permitted()) movedTo?.let { move(it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The window can be revoked while visible. Never retry a completed public search for display failures.
    }
}
