package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One 54 x 100 marker. Cache the paths and gradients while the barrel moves under the shelf. */
@Composable
internal fun HighlightMarkerPen(
    colour: Color,
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lift by animateFloatAsState(
        if (selected) 1f else 0f,
        animationSpec = tween(330, easing = CubicBezierEasing(.2f, .9f, .3f, 1.3f)),
        label = "Marker lift"
    )
    Box(
        modifier.clipToBounds()
            .testTag("highlighter_pen_${colour.highlightHex()}")
            .semantics { contentDescription = label }
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .drawWithCache {
                fun shape(data: String) = PathParser().parsePathString(data).toPath()
                fun shade(alpha: Float) = colour.copy(alpha = alpha).compositeOver(Color(0xFF050D12))
                fun tint(alpha: Float) = colour.copy(alpha = alpha).compositeOver(Color.White)
                val nib = shape("M17 31V12Q17 10 19 9L35 2Q37 1 37 4V30Z")
                val cut = shape("M17 13Q17 11 19 10L35 3Q36 2.5 36.6 3.4V6L17 15Z")
                val overlap = shape("M17 23Q26 20 37 21V28H17Z")
                val neck = shape("M11.7 47L13 25Q13.3 22 16.4 21.8Q27 21 37.6 21.8Q40.7 22 41 25L42.3 47Z")
                val glint = shape("M14 23Q27 21 40 23M8 44.4H46")
                val ring = shape("M7 51V46Q7 43 10 43H44Q47 43 47 46V51Z")
                val barrel = shape("M5.6 105V52Q5.6 49 9 49H45Q48.4 49 48.4 52V105Z")
                val grooves = shape("M11.6 64V105M14 64V105M16.4 64V105")
                val check = shape("M22.5 83L25.5 86L31.5 80")
                val tip = Brush.horizontalGradient(
                    0f to shade(.7f),
                    .12f to colour,
                    .77f to colour,
                    1f to shade(.82f),
                    startX = 17f,
                    endX = 37f
                )
                val plastic = Brush.horizontalGradient(
                    0f to shade(.63f), .08f to shade(.94f), .23f to tint(.55f),
                    .3f to tint(.8f), .48f to colour, .7f to colour, .88f to shade(.8f), 1f to shade(.57f),
                    startX = 9f, endX = 45f
                )
                val graphite = Brush.horizontalGradient(
                    0f to Color(0xFF303A41), .03f to Color(0xFF45515B), .09f to Color(0xFF28343D),
                    .22f to Color(0xFF424E58), .41f to Color(0xFF303C45), .76f to Color(0xFF19232B),
                    .9f to Color(0xFF121B23), .97f to Color(0xFF26313A), 1f to Color(0xFF10171E),
                    startX = 5.6f, endX = 48.4f
                )
                val unit = minOf(size.width / 54f, size.height / 108f, 1.dp.toPx())
                val markInk = highlightInk(colour)
                onDrawBehind {
                    val progress = lift
                    withTransform({
                        translate((size.width - unit * 54f) / 2, size.height - unit * (84f + 15f * progress))
                        scale(unit, unit, Offset.Zero)
                    }) {
                        drawPath(nib, tip)
                        drawPath(cut, tint(.55f))
                        drawLine(tint(.31f), Offset(17.8f, 12.8f), Offset(36.6f, 4f), .8f, alpha = .6f)
                        drawPath(overlap, shade(.62f), alpha = .62f)
                        drawPath(neck, plastic)
                        drawLine(shade(.64f), Offset(11.5f, 42.5f), Offset(42.5f, 42.5f), 2f)
                        drawPath(ring, plastic)
                        drawPath(glint, Color.White, alpha = .45f, style = Stroke(1f))
                        drawPath(barrel, graphite)
                        drawLine(Color(0x55E2F7FF), Offset(8f, 50f), Offset(46f, 50f))
                        drawLine(plastic, Offset(5.6f, 58f), Offset(48.4f, 58f), 4f)
                        drawLine(Color(0xAA000000), Offset(6f, 60.4f), Offset(48f, 60.4f))
                        drawPath(grooves, Color(0x2291A2B3), style = Stroke(.65f))
                        val alpha = progress.coerceIn(0f, 1f)
                        drawCircle(colour, 10.5f * alpha, Offset(27f, 83f), alpha)
                        drawPath(check, markInk, alpha = alpha, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
    )
}
