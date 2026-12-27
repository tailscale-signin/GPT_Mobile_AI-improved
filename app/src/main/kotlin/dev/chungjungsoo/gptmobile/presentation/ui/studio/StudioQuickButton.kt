package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled

@Composable
internal fun quickMotionEnabled() = voiceMotionEnabled() && !LocalReadingComfort.current.reduceDecorativeEffects

@Composable
internal fun StudioQuickButton(
    visible: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val motion = quickMotionEnabled()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (motion) {
            expandHorizontally(tween(190), expandFrom = Alignment.End) + fadeIn(tween(200)) + scaleIn(tween(200), initialScale = .75f)
        } else {
            EnterTransition.None
        },
        exit = if (motion) {
            shrinkHorizontally(tween(190), shrinkTowards = Alignment.End) + fadeOut(tween(200)) + scaleOut(tween(200), targetScale = .75f)
        } else {
            ExitTransition.None
        }
    ) {
        val surface by animateColorAsState(
            if (expanded) MaterialTheme.colorScheme.primary.copy(alpha = .14f) else Color.Transparent,
            tween(if (motion) 180 else 0),
            label = "Image control selection"
        )
        IconButton(
            onClick = onClick,
            enabled = visible,
            modifier = Modifier.size(44.dp).background(surface, CircleShape)
                .testTag("studio.quick.button")
                .semantics {
                    contentDescription = "Image settings"
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
        ) {
            StudioQuickGlyph(visible && motion)
        }
    }
}

@Composable
internal fun StudioQuickGlyph(animate: Boolean) {
    val tint = MaterialTheme.colorScheme.primary
    val frame = remember {
        Path().apply {
            moveTo(13f, 4f)
            lineTo(5f, 4f)
            quadraticTo(2.7f, 4f, 2.7f, 6.3f)
            lineTo(2.7f, 18.2f)
            quadraticTo(2.7f, 20.6f, 5f, 20.6f)
            lineTo(18f, 20.6f)
            quadraticTo(20.3f, 20.6f, 20.3f, 18.2f)
            lineTo(20.3f, 11f)
            moveTo(3f, 17f)
            lineTo(7.8f, 12.5f)
            lineTo(11f, 15.2f)
            lineTo(14.2f, 11.7f)
            lineTo(20f, 17.8f)
        }
    }
    val star = remember {
        Path().apply {
            moveTo(19f, .5f)
            quadraticTo(18.5f, 4.5f, 14.5f, 5f)
            quadraticTo(18.5f, 5.5f, 19f, 9.5f)
            quadraticTo(19.5f, 5.5f, 23.5f, 5f)
            quadraticTo(19.5f, 4.5f, 19f, .5f)
            close()
        }
    }
    val twinkle = remember { Animatable(if (animate) .3f else 1f) }
    LaunchedEffect(animate) {
        if (animate) {
            twinkle.snapTo(.3f)
            twinkle.animateTo(
                1f,
                keyframes {
                    durationMillis = 580
                    1.28f at 261
                }
            )
        } else {
            twinkle.snapTo(1f)
        }
    }
    Canvas(Modifier.size(25.dp)) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(frame, tint, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(tint, 1.45f, Offset(7.8f, 8.5f))
            val pivot = Offset(19f, 5f)
            val pulse = twinkle.value
            scale(pulse, pivot) {
                rotate((pulse - 1f) * if (pulse > 1f) 36f else 64f, pivot) {
                    drawPath(star, tint)
                    drawPath(star, tint, style = Stroke(.75f, join = StrokeJoin.Round))
                }
            }
        }
    }
}
