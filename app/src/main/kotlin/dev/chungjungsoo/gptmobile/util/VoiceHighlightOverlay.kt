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
import android.view.ViewOutlineProvider
import android.view.WindowManager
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
    dismiss: suspend () -> Unit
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
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.TOP
            x = (17 * density).toInt()
            y = ((manager.currentWindowMetrics.bounds.height() - size - 160 * density).coerceAtLeast(0f) * position.coerceIn(0f, 1f) + 48 * density).toInt()
        }
        var outcome = 0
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
            var down = 0f
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> down = event.rawX
                    MotionEvent.ACTION_UP -> if (event.rawX - down > density * 20) outcome = 2 else view.performClick()
                }
                true
            }
            setOnClickListener {
                if (outcome != 0 || !allowed()) return@setOnClickListener
                outcome = 1
                val open = Intent(context, MainActivity::class.java).apply {
                    action = ACTION_ASSIST_HIGHLIGHTS
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_NOTIFICATION_EVENT_ID, VoiceHighlightTap.arm(brief.item.deliveryKey))
                }
                try {
                    context.startActivity(open)
                } catch (_: RuntimeException) {
                    // Android can decline the launch. The item remains in Today's brief.
                }
            }
        }
        if (!reserve() || !allowed()) return@withContext
        manager.addView(button, params)
        try {
            button.animate().alpha(1f).translationX(0f).setDuration(540).start()
            val end = SystemClock.elapsedRealtime() + seconds.coerceIn(6, 30) * 1000L
            while (outcome == 0 && SystemClock.elapsedRealtime() < end && allowed()) delay(150)
            if (outcome == 0 && allowed()) {
                button.animate().alpha(0f).translationX(size.toFloat()).setDuration(300).start()
                delay(300)
            }
        } finally {
            button.animate().cancel()
            manager.removeViewImmediate(button)
        }
        if (outcome == 2) dismiss()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The window can be revoked while visible. Never retry a completed public search for display failures.
    }
}
