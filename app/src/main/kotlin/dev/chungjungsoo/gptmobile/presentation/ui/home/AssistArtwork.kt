package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

private val cream = Color(0xFFFFE7B9)
private val gold = Color(0xFFFFB65D)
private val coral = Color(0xFFEF6D53)
private val navy = Color(0xFF101D38)
private val mint = Color(0xFF59CAAB)
private val sky = Color(0xFFBBE0FF)

@Composable
internal fun AssistArtwork(card: AssistHomeCard, hidden: Boolean, fallback: ImageVector, modifier: Modifier) {
    val kind = card.item.kind
    val league = card.follow?.id?.substringBefore('-')
    Box(modifier.size(80.dp), contentAlignment = Alignment.Center) {
        when {
            hidden -> Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(50.dp), tint = sky)
            kind == "calendar" -> {
                Canvas(Modifier.matchParentSize()) { normalized { calendarPage() } }
                Text(
                    card.item.id.takeLast(2).trimStart('0'),
                    modifier = Modifier.rotate(-10f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Black,
                    color = Color(0xFF422553),
                    maxLines = 1
                )
            }
            kind == "opening" -> Canvas(Modifier.matchParentSize()) { normalized { storefront() } }
            kind == "deal" -> Canvas(Modifier.matchParentSize()) { normalized { prints() } }
            league == "nhl" -> Canvas(Modifier.matchParentSize()) { normalized { hockey() } }
            league == "nba" -> Canvas(Modifier.matchParentSize()) { normalized { basketball() } }
            else -> Icon(fallback, null, Modifier.size(54.dp).rotate(-10f), tint = sky)
        }
    }
}

private fun DrawScope.normalized(draw: DrawScope.() -> Unit) {
    scale(size.minDimension / 100f, pivot = Offset.Zero) { draw() }
}

private fun DrawScope.twinkle(x: Float, y: Float, radius: Float) {
    drawLine(cream, Offset(x, y - radius), Offset(x, y + radius), 1.6f)
    drawLine(cream, Offset(x - radius, y), Offset(x + radius, y), 1.6f)
    drawCircle(Color.White, 1.8f, Offset(x, y))
}

private fun DrawScope.calendarPage() {
    rotate(-10f, Offset(50f, 50f)) {
        drawRoundRect(Color(0xFFB777BC), Offset(17f, 19f), Size(66f, 72f), CornerRadius(8f))
        drawRoundRect(cream, Offset(17f, 15f), Size(66f, 69f), CornerRadius(7f))
        drawRoundRect(Color(0xFFFFFAE1), Offset(17f, 13f), Size(66f, 66f), CornerRadius(7f))
        drawRoundRect(Color(0xFFED5B81), Offset(17f, 12f), Size(66f, 19f), CornerRadius(6f))
        drawRect(Color(0xFFED5B81), Offset(17f, 25f), Size(66f, 7f))
        repeat(4) { i ->
            drawCircle(navy, 4f, Offset(28f + i * 15f, 22f))
            drawRoundRect(gold, Offset(26f + i * 15f, 5f), Size(4f, 19f), CornerRadius(2f))
        }
        drawRect(Color(0xFFF7B68A), Offset(23f, 68f), Size(49f, 2f))
    }
    twinkle(12f, 73f, 6f)
    twinkle(88f, 16f, 7f)
}

private fun DrawScope.storefront() {
    val dark = Color(0xFF073F42)
    drawOval(navy.copy(alpha = 0.48f), Offset(6f, 83f), Size(94f, 11f))
    drawRoundRect(mint, Offset(16f, 15f), Size(74f, 71f), CornerRadius(3f))
    drawRect(dark, Offset(20f, 20f), Size(66f, 64f))
    drawRect(Brush.verticalGradient(listOf(gold, cream), 35f, 68f), Offset(23f, 36f), Size(38f, 31f))
    drawRect(mint, Offset(23f, 69f), Size(38f, 6f))
    drawRect(dark, Offset(41f, 36f), Size(2f, 31f))
    drawRect(dark, Offset(23f, 59f), Size(38f, 2f))
    drawRect(Color(0xFF218477), Offset(64f, 37f), Size(20f, 47f))
    drawRect(gold, Offset(67f, 39f), Size(14f, 25f))
    drawCircle(cream, 1.5f, Offset(79f, 69f))
    drawRect(cream, Offset(30f, 84f), Size(62f, 3f))
    repeat(10) { index ->
        val color = if (index % 2 == 0) coral else cream
        val x = 12f + index * 8f
        val top = 16f + index * 7.2f
        drawPath(
            Path().apply {
                moveTo(top, 22f)
                lineTo(top + 7.2f, 22f)
                lineTo(x + 8f, 37f)
                lineTo(x, 37f)
                close()
            },
            color
        )
        drawCircle(color, 4f, Offset(x + 4f, 37f))
    }
    drawCircle(dark, 11f, Offset(13f, 42f))
    drawCircle(gold, 11f, Offset(13f, 42f), style = Stroke(1.7f))
    drawRoundRect(cream, Offset(7f, 40f), Size(10f, 7f), CornerRadius(2f))
    drawCircle(cream, 2.2f, Offset(17f, 43f), style = Stroke(1.5f))
    drawRect(coral, Offset(8f, 76f), Size(12f, 11f))
    repeat(3) { drawCircle(mint, 5f, Offset(9f + it * 5, if (it == 1) 69f else 73f)) }
    twinkle(84f, 10f, 5f)
}

private fun DrawScope.prints() {
    rotate(12f, Offset(53f, 54f)) {
        drawRect(Color(0xFFFFB1A3), Offset(26f, 12f), Size(61f, 75f))
        drawRect(Color(0xFF7B3249), Offset(30f, 16f), Size(53f, 67f))
    }
    rotate(-12f, Offset(46f, 54f)) {
        drawRect(cream, Offset(12f, 16f), Size(62f, 76f))
        drawRect(gold, Offset(17f, 21f), Size(52f, 59f))
        drawCircle(Color(0xFFFFF3BF), 9f, Offset(54f, 36f))
        drawPath(
            Path().apply {
                moveTo(17f, 55f)
                lineTo(33f, 39f)
                lineTo(57f, 62f)
                lineTo(69f, 51f)
                lineTo(69f, 80f)
                lineTo(17f, 80f)
                close()
            },
            coral
        )
        drawPath(
            Path().apply {
                moveTo(17f, 72f)
                lineTo(39f, 60f)
                lineTo(49f, 66f)
                lineTo(69f, 57f)
                lineTo(69f, 80f)
                lineTo(17f, 80f)
                close()
            },
            Color(0xFF563257)
        )
    }
    twinkle(9f, 15f, 6f)
    twinkle(89f, 75f, 7f)
}

private fun DrawScope.hockey() {
    rotate(-25f, Offset(51f, 56f)) {
        drawOval(navy, Offset(10f, 47f), Size(82f, 37f))
        drawRect(navy, Offset(10f, 44f), Size(82f, 23f))
        repeat(22) {
            val x = 11f + it * 3.8f
            val y = 68f - (x - 51f) * (x - 51f) * 0.009f
            drawRect(Color(0xFF3A527C), Offset(x, y), Size(1.6f, 9f))
        }
        val top = Offset(10f, 26f)
        val size = Size(82f, 37f)
        drawOval(Brush.verticalGradient(listOf(Color(0xFF5776A8), navy), 26f, 61f), top, size)
        drawOval(sky, top, size, style = Stroke(2f))
        drawOval(Color(0xFF85A8D9), Offset(16f, 29f), Size(70f, 30f), style = Stroke(1f))
        drawPath(
            Path().apply {
                moveTo(51f, 34f)
                lineTo(55f, 42f)
                lineTo(73f, 44f)
                lineTo(55f, 47f)
                lineTo(51f, 55f)
                lineTo(47f, 47f)
                lineTo(29f, 44f)
                lineTo(47f, 42f)
                close()
            },
            sky
        )
    }
    twinkle(15f, 29f, 5f)
}

private fun DrawScope.basketball() {
    rotate(23f, Offset(50f, 50f)) {
        drawCircle(Brush.radialGradient(listOf(gold, coral), Offset(43f, 36f), 59f), 38f, Offset(50f, 50f))
        drawLine(navy, Offset(12f, 50f), Offset(88f, 50f), 3f)
        drawLine(navy, Offset(50f, 12f), Offset(50f, 88f), 3f)
        for (sign in listOf(-1f, 1f)) {
            val x = 50f + sign * 27f
            drawPath(
                Path().apply {
                    moveTo(x, 23f)
                    quadraticTo(50f - sign * 8f, 50f, x, 77f)
                },
                navy,
                style = Stroke(3f)
            )
        }
        drawCircle(cream, 38f, Offset(50f, 50f), style = Stroke(1.5f))
    }
}
