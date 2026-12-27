package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SportsBasketball
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.workspace.VoiceHighlightBrief
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceHighlightPlaybackState
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun VoiceHighlightDetail(
    brief: VoiceHighlightBrief,
    state: VoiceHighlightPlaybackState,
    captions: Boolean,
    saved: Boolean,
    onCaptions: () -> Unit,
    onToggle: () -> Unit,
    onSeek: (Float) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onSettings: () -> Unit,
    onSource: () -> Unit,
    onAsk: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val opening = remember { Animatable(0f) }
    LaunchedEffect(Unit) { opening.animateTo(1f, tween(440)) }
    Surface(
        modifier.fillMaxSize().testTag("voice.highlight.detail")
            .graphicsLayer {
                translationX = (1f - opening.value) * size.width
                alpha = .2f + .8f * opening.value
            },
        color = colors.background,
        contentColor = colors.onBackground
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("voice.highlight.back")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = colors.onBackground)
                }
                Text("Highlight", Modifier.weight(1f).padding(start = 6.dp), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                IconButton(onClick = onSave, modifier = Modifier.testTag("voice.highlight.save")) {
                    Icon(
                        if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                        if (saved) "Remove saved highlight" else "Save highlight",
                        tint = if (saved) colors.primary else colors.onBackground
                    )
                }
                IconButton(onClick = onSettings, modifier = Modifier.testTag("voice.highlight.settings")) {
                    Icon(Icons.Rounded.MoreVert, "Voice highlight settings", tint = colors.onBackground)
                }
            }
            Column(
                Modifier.weight(1f).widthIn(max = 680.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).testTag("voice.highlight.story")
            ) {
                HighlightArtwork(brief)
                Column(Modifier.padding(start = 20.dp, top = 19.dp, end = 20.dp)) {
                    Attribution(brief)
                    Text(
                        brief.title,
                        modifier = Modifier.padding(top = 8.dp, bottom = 13.dp).semantics { heading() },
                        fontWeight = FontWeight.Bold,
                        fontSize = 32.sp,
                        lineHeight = 35.sp,
                        letterSpacing = (-1.2).sp
                    )
                    VoiceHighlightControls(brief.summary, brief.summarySeconds, state, captions, onToggle, onSeek, onCaptions)
                    HighlightSection("What changed", brief.whatChanged)
                    val teaching = brief.suggestion.contains("student", true) || brief.suggestion.contains("classroom", true)
                    HighlightSection(if (teaching) "Try it in class" else "Try this", brief.suggestion)
                    var showWhy by rememberSaveable(brief.item.deliveryKey) { mutableStateOf(false) }
                    Row(
                        Modifier.heightIn(min = 48.dp).testTag("voice.highlight.why")
                            .clickable(role = Role.Button) { showWhy = !showWhy },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(16.dp), tint = colors.primary)
                        Text("Why this highlight?", color = colors.primary, fontSize = 13.sp)
                    }
                    AnimatedVisibility(showWhy) {
                        Column(
                            Modifier.fillMaxWidth().padding(bottom = 14.dp)
                                .background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp)
                        ) {
                            Text(brief.why, color = colors.onSurface, fontSize = 14.sp, lineHeight = 20.sp)
                            Text(
                                "Voice highlight settings",
                                Modifier.clickable(role = Role.Button, onClick = onSettings).padding(vertical = 12.dp),
                                color = colors.primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.onBackground.copy(.1f))
            FlowRow(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    Modifier.heightIn(min = 48.dp).testTag("voice.highlight.source")
                        .clickable(role = Role.Button, onClick = onSource),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("View source", color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(17.dp), tint = colors.primary)
                }
                Row(
                    Modifier.clip(CircleShape).background(colors.primary).heightIn(min = 48.dp)
                        .testTag("voice.highlight.ask").clickable(role = Role.Button, onClick = onAsk)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(18.dp), tint = colors.onPrimary)
                    Text("Ask in chat", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colors.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun Attribution(brief: VoiceHighlightBrief) {
    val item = brief.item
    val label = remember(item.source, item.publishedDate) {
        val date = runCatching {
            LocalDate.parse(item.publishedDate).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
        }.getOrNull()
        listOfNotNull(item.source.removePrefix("www."), date).joinToString("  ·  ")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            brief.topic.uppercase(),
            Modifier.widthIn(max = 165.dp),
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text("   ·   $label", fontSize = 11.sp, lineHeight = 16.sp)
    }
}

@Composable
private fun HighlightSection(title: String, content: String) {
    if (content.isBlank()) return
    Text(
        title,
        Modifier.padding(top = 17.dp, bottom = 4.dp).semantics { heading() },
        fontWeight = FontWeight.Bold,
        fontSize = 17.sp,
        letterSpacing = (-.4).sp
    )
    Text(content, fontSize = 15.sp, lineHeight = 22.sp)
}

/** Source links never cause unsolicited image requests or expose the reader's IP or interests. */
@Composable
private fun HighlightArtwork(brief: VoiceHighlightBrief) {
    val frame = Modifier.fillMaxWidth().aspectRatio(1.98f)
    val topic = remember(brief.topic, brief.title) { "${brief.topic} ${brief.title}".lowercase() }
    if (listOf("unreal engine", "willow", "vegetation", "foliage", "forest").any(topic::contains)) {
        Image(
            painterResource(R.drawable.voice_highlight_willow),
            contentDescription = null,
            modifier = frame,
            contentScale = ContentScale.Crop
        )
        return
    }
    val colors = MaterialTheme.colorScheme
    val subject = when {
        brief.item.kind == "deal" || brief.item.kind == "opening" -> Icons.Rounded.Storefront
        brief.item.kind == "game" || "nba" in topic || "nhl" in topic -> Icons.Rounded.SportsBasketball
        "3d" in topic || "blender" in topic -> Icons.Rounded.ViewInAr
        "ai" in topic || "gpu" in topic || "android" in topic -> Icons.Rounded.DeveloperBoard
        else -> Icons.Rounded.GraphicEq
    }
    Box(frame.clipToBounds(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val fill = Brush.radialGradient(
                listOf(colors.secondaryContainer, colors.primaryContainer, colors.surface),
                radius = size.width * .65f
            )
            drawRect(fill)
            repeat(26) { line ->
                val offset = line * size.height / 24f
                val origin = Offset(center.x - offset * .24f, center.y + offset * .3f)
                drawCircle(
                    colors.primary.copy(alpha = .32f - line * .01f),
                    size.height * .3f + offset,
                    origin,
                    style = Stroke(.9.dp.toPx())
                )
            }
        }
        Icon(subject, null, Modifier.size(68.dp), tint = colors.primary)
    }
}
