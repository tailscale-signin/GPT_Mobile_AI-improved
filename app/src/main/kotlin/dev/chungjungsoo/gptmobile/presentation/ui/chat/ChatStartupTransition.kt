package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import kotlin.math.roundToInt

internal const val STARTUP_EXIT_MILLIS = 420

@Composable
internal fun startupExitProgress(startupVisible: Boolean, animate: Boolean): Float = rememberStartupExitProgress(startupVisible, animate).value

@Composable
internal fun rememberStartupExitProgress(startupVisible: Boolean, animate: Boolean): State<Float> {
    val motion = startupMotionEnabled(animate)
    return animateFloatAsState(
        targetValue = if (startupVisible) 0f else 1f,
        animationSpec = tween(if (motion) STARTUP_EXIT_MILLIS else 0, easing = FastOutSlowInEasing),
        label = "startup_chat_transition"
    )
}

/** The profile has one visible owner: its selector, this flight, or its toolbar destination. */
@Composable
internal fun ChatStartupProfileFlight(
    profileName: String,
    mode: NewChatType,
    source: Rect?,
    destination: Rect?,
    containerOrigin: Offset,
    progress: Float
) {
    if (source == null || destination == null || source.isEmpty || destination.isEmpty || progress <= 0f || progress >= 1f) return
    val rect = androidx.compose.ui.geometry.lerp(source, destination, progress)
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(
            Modifier.absoluteOffset {
                IntOffset((rect.left - containerOrigin.x).roundToInt(), (rect.top - containerOrigin.y).roundToInt())
            }.requiredSize(with(density) { rect.width.toDp() }, with(density) { rect.height.toDp() })
                .testTag("startup_profile_flight")
                // Decorative duplicate: the destination owns accessibility and never steals focus.
                .clearAndSetSemantics { }
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape((18 - progress * 6).dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f - progress * 0.35f)
            ) {
                ChatStartupProfileToken(profileName, mode, Modifier.fillMaxSize())
            }
        }
    }
}
