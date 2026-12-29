package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.diagnostics.FrameEffectPressure
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

/** Filled unread replies stay still; only actual work pulses. */
@Composable
internal fun GatewayConversationIcon(
    working: Boolean,
    unread: Boolean,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    conversationType: NewChatType? = null,
    privacyEnabled: Boolean = false,
    privacyLocked: Boolean = false
) {
    ConversationIcon(conversationType, true, working, unread, modifier, animate, privacyEnabled, privacyLocked)
}

/** One decoration owner for chat lists, search, favorites and remote history. */
@Composable
internal fun ConversationIcon(
    conversationType: NewChatType?,
    gateway: Boolean,
    working: Boolean,
    unread: Boolean,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    privacyEnabled: Boolean = false,
    privacyLocked: Boolean = false,
    voice: Boolean = false
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    val reduced by FrameEffectPressure.guard.reduced.collectAsStateWithLifecycle()
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val pulse = gateway && working && animate && !reduced && scale > 0f && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val alpha = if (pulse) {
        val transition = rememberInfiniteTransition(label = "gateway_work")
        val value by transition.animateFloat(1f, 0.45f, infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "gateway_work_alpha")
        value
    } else {
        1f
    }
    val status = when {
        working -> "working"
        unread -> "unread reply"
        else -> "read"
    }
    if (conversationType == null) {
        Icon(
            if (working || unread) Icons.Rounded.Cloud else Icons.Rounded.CloudQueue,
            "Gateway · $status",
            modifier.size(24.dp).testTag("gateway_conversation_icon").graphicsLayer { this.alpha = alpha },
            tint = MaterialTheme.colorScheme.primary
        )
    } else {
        val name = if (voice) "VOICE" else conversationType.name
        val title = if (voice) "Voice chat" else conversationType.title
        val icon = if (voice) Icons.Rounded.GraphicEq else conversationTypeIcon(conversationType, unread)
        Box(
            modifier.size(24.dp).testTag("${if (gateway) "gateway" else "ordinary"}_conversation_mode_$name")
                .semantics { contentDescription = "${if (gateway) "Gateway · " else ""}$title · $status" },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, Modifier.size(24.dp).graphicsLayer { this.alpha = alpha }, tint = MaterialTheme.colorScheme.primary)
            if (gateway) {
                Box(
                    Modifier.align(AbsoluteAlignment.BottomRight)
                        .absoluteOffset(x = 6.dp, y = 6.dp).size(14.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .testTag("gateway_conversation_cloud"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Cloud, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (privacyEnabled) {
                ConversationPrivacyBadge(
                    if (gateway) Modifier.align(AbsoluteAlignment.TopRight).absoluteOffset(x = 6.dp, y = (-6).dp) else Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 6.dp),
                    locked = privacyLocked
                )
            }
        }
    }
}
