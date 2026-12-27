package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun VoiceHighlightLogo(modifier: Modifier) {
    // painterResource cannot inflate Android's adaptive launcher icon.
    val theme = LocalContext.current.theme
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val pixels = with(LocalDensity.current) { 62.dp.roundToPx() }
    val logo = remember(resources, configuration, theme, pixels) {
        resources.getDrawable(R.mipmap.ic_gpt_mobile, theme).toBitmap(pixels, pixels).asImageBitmap()
    }
    Image(logo, null, modifier.clip(CircleShape))
}

/** Its parent reserves the app bar and action buttons. Only the visible capsule intercepts input. */
@Composable
internal fun VoiceHighlightAlert(
    topic: String,
    clipSeconds: Int,
    timeoutSeconds: Int,
    verticalPosition: Float,
    onMove: (Float) -> Unit,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onTimeout: () -> Unit = onDismiss
) {
    val accessibility = LocalAccessibilityManager.current
    val requested = timeoutSeconds.coerceIn(1, 120) * 1000L
    val timeout = accessibility?.calculateRecommendedTimeoutMillis(requested, true, true, true) ?: requested
    val shown = remember { Animatable(0f) }
    val expanded = remember { Animatable(0f) }
    val close by rememberUpdatedState(onDismiss)
    val expire by rememberUpdatedState(onTimeout)
    val move by rememberUpdatedState(onMove)
    var dragging by remember { mutableStateOf(false) }
    var fraction by remember(verticalPosition) { mutableFloatStateOf(verticalPosition.coerceIn(0f, 1f)) }
    var slide by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(timeout, dragging) {
        if (dragging) return@LaunchedEffect
        launch { shown.animateTo(1f, tween(540)) }
        launch { expanded.animateTo(1f, tween(530, delayMillis = 220)) }
        val hold = (timeout * .56).toLong()
        delay(hold)
        launch { expanded.animateTo(0f, tween(500)) }
        delay(timeout - hold)
        shown.animateTo(0f, tween(420))
        expire()
    }
    val colors = MaterialTheme.colorScheme
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val pulse = if (motion > 0f) {
        rememberInfiniteTransition(label = "Voice highlight").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(1900, easing = LinearEasing)),
            label = "Voice highlight pulse"
        )
    } else {
        null
    }
    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 17.dp), contentAlignment = AbsoluteAlignment.TopRight) {
        val travel = (maxHeight - 62.dp).coerceAtLeast(0.dp)
        val travelPx = with(LocalDensity.current) { travel.toPx().coerceAtLeast(1f) }
        val fullWidth = 236.dp.coerceAtMost(maxWidth)
        val width = 62.dp + (fullWidth - 62.dp) * expanded.value
        fun reposition(delta: Float): Boolean {
            fraction = (fraction + delta).coerceIn(0f, 1f)
            move(fraction)
            return true
        }
        Box(
            Modifier.absoluteOffset(y = travel * fraction)
                .width(width).height(62.dp)
                .graphicsLayer {
                    translationX = slide + 91.dp.toPx() * (1f - shown.value)
                    alpha = shown.value
                }
                .testTag("voice.highlight.alert")
                .semantics {
                    contentDescription = "Play $topic voice highlight, $clipSeconds seconds"
                    dismiss {
                        close()
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction("Move up") { reposition(-.15f) },
                        CustomAccessibilityAction("Move down") { reposition(.15f) }
                    )
                }
                .pointerInput(travelPx, verticalPosition) {
                    val threshold = 24.dp.toPx()
                    detectDragGestures(
                        onDragStart = { dragging = true },
                        onDragCancel = {
                            slide = 0f
                            dragging = false
                        },
                        onDragEnd = {
                            if (slide >= threshold) close() else move(fraction)
                            slide = 0f
                            dragging = false
                        }
                    ) { change, delta ->
                        change.consume()
                        fraction = (fraction + delta.y / travelPx).coerceIn(0f, 1f)
                        slide = (slide + delta.x).coerceIn(0f, 80.dp.toPx())
                    }
                }
                .clickable(role = Role.Button, onClick = onPlay),
            contentAlignment = AbsoluteAlignment.CenterRight
        ) {
            // Clip a fixed-width row as the label retracts. The emblem stays docked to the right.
            if (expanded.value > 0f) {
                Box(
                    Modifier.fillMaxWidth().height(60.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainer)))
                        .border(1.dp, colors.primary.copy(alpha = .65f), CircleShape)
                ) {
                    Row(
                        Modifier.fillMaxSize().graphicsLayer { alpha = expanded.value * expanded.value }
                            .absolutePadding(left = 15.dp, right = 68.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = colors.primary)
                        Column {
                            Text(topic, color = colors.onPrimaryContainer, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Tap to listen  ·  ${clipSeconds}s", color = colors.onPrimaryContainer, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            VoiceHighlightLogo(
                Modifier.size(62.dp).drawBehind {
                    val radius = size.minDimension / 2f
                    val glow = radius * 1.64f
                    drawCircle(Brush.radialGradient(listOf(colors.primary.copy(.33f), Color.Transparent), radius = glow), glow)
                    pulse?.let {
                        repeat(2) { index ->
                            val phase = (it.value + index * .5f) % 1f
                            drawCircle(
                                colors.primary.copy(.75f * (1 - phase) * (1 - phase)),
                                radius * (1 + .53f * phase),
                                style = Stroke(1.dp.toPx())
                            )
                        }
                    }
                }.border(1.dp, colors.primary.copy(.75f), CircleShape)
            )
        }
    }
}
