package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

@Composable
internal fun AssistGreetingPreview(preferences: AssistPreferences, now: LocalDateTime = LocalDateTime.now()) {
    if (preferences.stackedHome) {
        AssistWelcomeGreeting(AssistCalendar.welcome(preferences, now), Modifier.heightIn(min = 124.dp))
        return
    }
    GreetingScene(preferences, now, Modifier.clip(RoundedCornerShape(24.dp))) {
        GreetingText(preferences, now, Modifier.heightIn(min = 124.dp))
    }
}

@Composable
internal fun AssistGreetingBar(
    preferences: AssistPreferences,
    now: LocalDateTime,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onPersonalize: () -> Unit
) {
    GreetingScene(preferences, now) {
        Column(Modifier.statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(22.dp), tint = Color.White)
                Text(
                    stringResource(R.string.app_name),
                    Modifier.padding(start = 9.dp).weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(onSearch) { Icon(Icons.Rounded.Search, stringResource(R.string.search), tint = Color.White) }
                IconButton(onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings), tint = Color.White) }
            }
            GreetingText(preferences, now, Modifier.clickable(onClickLabel = "Personalize Virtual Assist", onClick = onPersonalize))
        }
    }
}

@Composable
private fun GreetingText(preferences: AssistPreferences, now: LocalDateTime, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 54.dp, top = 6.dp, bottom = 21.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            AssistCalendar.greeting(preferences, now),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = Color.White
        )
        Spacer(Modifier.size(5.dp))
        val place = preferences.area.takeIf { preferences.nearby && it.isNotBlank() }
        Text(
            listOfNotNull(now.format(DateTimeFormatter.ofPattern("EEE, MMM d")), place).joinToString("  ·  "),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = Color.White
        )
    }
}

@Composable
private fun GreetingScene(preferences: AssistPreferences, now: LocalDateTime, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val occasion = AssistCalendar.occasion(preferences, now.toLocalDate())
    Box(modifier.fillMaxWidth()) {
        Canvas(Modifier.matchParentSize()) {
            val day = now.hour in 5..16
            val horizon = if (day) Color(0xFFFFB982) else Color(0xFFD98583)
            val middle = lerp(if (day) Color(0xFF5895C7) else Color(0xFF354681), accent, 0.17f)
            drawRect(Brush.verticalGradient(0f to Color(0xFF111A39), 0.5f to middle, 0.9f to horizon, 1f to middle))
            val random = Random(34)
            val w = size.width
            val h = size.height
            if (!day) {
                repeat(42) {
                    drawCircle(Color.White.copy(alpha = 0.65f), 0.6.dp.toPx(), Offset(random.nextFloat() * w, random.nextFloat() * h * 0.68f))
                }
            }
            val sun = Offset(w * 0.69f, h * 0.41f)
            val radius = h * 0.067f
            drawCircle(Brush.radialGradient(listOf(Color(0x7AFFF1B7), Color.Transparent), sun, radius * 3.6f), radius * 3.6f, sun)
            drawCircle(Color(0xFFFFE5BA), radius, sun)
            if (!day) drawCircle(middle, radius * 0.94f, sun + Offset(radius * 0.49f, -radius * 0.42f))
            buildings(random)
            if (occasion == "Christmas") {
                repeat(72) {
                    drawCircle(Color.White.copy(alpha = 0.73f), (0.6f + random.nextFloat()).dp.toPx(), Offset(random.nextFloat() * w, random.nextFloat() * h))
                }
            } else if (occasion != null) {
                for (centre in listOf(Offset(w * 0.91f, h * 0.42f), Offset(w * 0.58f, h * 0.23f))) {
                    repeat(15) {
                        val a = it * 2.0 * Math.PI / 15
                        val direction = Offset(cos(a).toFloat(), sin(a).toFloat()) * radius
                        drawLine(Color(0xFFFFDE97), centre + direction * 0.6f, centre + direction * (1.4f + random.nextFloat()), 1.dp.toPx())
                    }
                }
            }
            drawRect(Brush.horizontalGradient(0f to Color(0xDC0D1530), 0.56f to Color(0x900D1530), 1f to Color.Transparent))
        }
        content()
    }
}

private fun DrawScope.buildings(random: Random) {
    val width = size.width
    val height = size.height
    val shoreline = height * 0.89f
    val scale = (width / 400f).coerceAtMost(1.5.dp.toPx())
    for (layer in 0..1) {
        var x = 0f
        while (x < width) {
            val blockWidth = (8f + 13f * random.nextFloat()) * scale
            val blockHeight = height * (0.06f + random.nextFloat() * (if (x < width * 0.63f) 0.14f else 0.33f)) * (1f - 0.3f * layer)
            val top = shoreline - blockHeight
            drawRect(if (layer == 0) Color(0xFF3F4266) else Color(0xFF191E3C), Offset(x, top), Size(blockWidth, blockHeight))
            var y = top + scale * 4f
            while (y < shoreline) {
                if (random.nextBoolean()) drawRect(Color(0xBEFFCF99), Offset(x + scale * 3, y), Size(scale * 1.6f, scale))
                y += scale * 4f
            }
            x += blockWidth + random.nextFloat() * scale * 3f
        }
    }
    val x = width * 0.79f
    val ink = Color(0xFF202239)
    drawLine(ink, Offset(x, height * 0.19f), Offset(x, shoreline), scale * 1.5f)
    drawLine(ink, Offset(x, height * 0.46f), Offset(x, shoreline), scale * 4f)
    drawOval(ink, Offset(x - 9 * scale, height * 0.44f), Size(18 * scale, 8 * scale))
    drawLine(Color(0xFFFFC18B), Offset(x - 7 * scale, height * 0.44f + 3 * scale), Offset(x + 7 * scale, height * 0.44f + 3 * scale), scale)
    drawRect(Color(0xFF1C2644), Offset(0f, shoreline), Size(width, height - shoreline))
    repeat(48) {
        val offset = Offset(width * random.nextFloat(), shoreline + height * 0.1f * random.nextFloat())
        drawLine(Color(0x53F6C3BA), offset, offset + Offset(9 * scale, 0f), scale * 0.62f)
    }
}
