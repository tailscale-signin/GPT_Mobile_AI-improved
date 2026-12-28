package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterTab
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
internal fun batchAccent(): Color = MaterialTheme.colorScheme.primary

@Composable
internal fun BatchPanel(
    modifier: Modifier = Modifier,
    hero: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(21.dp)
    val scheme = MaterialTheme.colorScheme
    val fill = scheme.surfaceContainer
    val start = if (hero) lerp(fill, scheme.primary, 0.12f) else fill
    Column(
        modifier.fillMaxWidth().clip(shape).background(Brush.linearGradient(listOf(start, fill)))
            .border(1.dp, if (hero) batchAccent().copy(alpha = 0.28f) else scheme.onSurface.copy(alpha = 0.12f), shape)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        content = content
    )
}

@Composable
internal fun BatchAppTitle() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(Icons.Rounded.Layers, null, Modifier.size(26.dp), tint = batchAccent())
        Text("Batch Mode", maxLines = 1, fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis)
    }
}

/** Small vector scene for the run header, tinted from the active profile. */
@Composable
private fun BatchAlleyArt() {
    val scheme = MaterialTheme.colorScheme
    val edge = scheme.primary
    val wall = lerp(scheme.surface, edge, 0.32f)
    val near = lerp(scheme.surface, scheme.onSurface, 0.07f)
    val lamp = if (scheme.surface.luminance() < 0.35f) Color(0xFFFFCE86) else scheme.tertiary
    Canvas(Modifier.size(width = 115.dp, height = 84.dp).clip(RoundedCornerShape(12.dp))) {
        val sx = size.width / 140f
        val sy = size.height / 100f
        fun p(x: Int, y: Int) = Offset(x * sx, y * sy)
        fun panel(color: Color, vertices: List<Offset>) {
            val path = Path()
            path.moveTo(vertices.first().x, vertices.first().y)
            for (i in 1 until vertices.size) path.lineTo(vertices[i].x, vertices[i].y)
            path.close()
            drawPath(path, color)
        }
        drawRect(Brush.radialGradient(listOf(edge.copy(alpha = 0.78f), scheme.surface), p(94, 57), 86 * sx))
        for (i in 0..3) {
            val x = 75 + i * 10
            val y = 27 + (i * 13) % 24
            drawRect(wall, p(x, y), Size(11 * sx, (76 - y) * sy))
            drawLine(edge, p(x + 3, y + 6), p(x + 3, y + 9), sx)
        }
        panel(near, listOf(p(0, 98), p(91, 70), p(140, 85), p(140, 100), p(0, 100)))
        panel(wall, listOf(p(7, 25), p(58, 7), p(58, 90), p(7, 97)))
        panel(near, listOf(p(58, 7), p(83, 24), p(83, 74), p(58, 90)))
        panel(wall, listOf(p(104, 28), p(140, 8), p(140, 91), p(104, 74)))
        panel(near, listOf(p(111, 35), p(140, 24), p(140, 90), p(111, 76)))
        drawLine(edge, p(7, 25), p(58, 7), 2 * sx)
        drawLine(edge, p(58, 7), p(83, 24), 2 * sx)
        drawLine(edge, p(104, 28), p(140, 8), sx)
        for (x in listOf(30, 39, 46, 65, 72, 116, 123, 130)) {
            val y = if (x > 100) {
                40 - (x - 116) / 3
            } else if (x < 58) {
                31 - (x - 30) / 3
            } else {
                26 + (x - 65) / 2
            }
            val color = if (x == 39 || x == 65 || x == 72 || x == 123) lamp else edge.copy(alpha = 0.55f)
            drawRect(color, p(x, y), Size(4 * sx, 11 * sy))
            drawLine(near, p(x, y + 5), p(x + 4, y + 5), sy)
        }
        panel(near, listOf(p(22, 60), p(47, 54), p(47, 92), p(22, 96)))
        for (i in 0..8) drawLine(wall, p(23, 62 + i * 4), p(46, 56 + i * 4), sy)
        drawLine(edge, p(19, 59), p(49, 52), 2 * sy)
        drawLine(edge, p(54, 11), p(54, 90), 2 * sx)
        drawLine(edge, p(52, 16), p(71, 6), 2 * sx)
        drawLine(edge, p(71, 6), p(73, 17), 2 * sx)
        for (i in 0..1) {
            val cable = Path()
            cable.moveTo(78 * sx, (31 + i * 6) * sy)
            cable.quadraticTo(91 * sx, (44 + i * 6) * sy, 118 * sx, (19 + i * 8) * sy)
            drawPath(cable, near, style = Stroke(sx))
        }
        drawRect(wall, p(6, 76), Size(25 * sx, 20 * sy))
        drawLine(edge, p(6, 76), p(31, 76), sy)
        for (i in 0..8) {
            val x = 90 - 2 * i
            drawLine(if (i % 3 == 0) lamp else wall, p(x, 75 + 3 * i), p(x + 4 + i, 75 + 3 * i), sy)
        }
        drawRect(Brush.horizontalGradient(listOf(scheme.surface, Color.Transparent), endX = 42 * sx))
    }
}

@Composable
internal fun BatchRunHeader(name: String, subtitle: String, choosing: Boolean = false, onClick: (() -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (scheme.surface.luminance() < 0.35f) Color.White else scheme.onSurface
    val action = if (onClick == null) {
        Modifier
    } else {
        Modifier.testTag(if (choosing) "batch_choose_run" else "batch_rename").clickable(
            onClickLabel = if (choosing) "Choose run" else "Name this run",
            onClick = onClick
        )
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(listOf(lerp(scheme.surface, scheme.primary, 0.11f), scheme.surface)))
            .then(action).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    name.ifBlank { "New batch" },
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleLarge,
                    color = ink,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (onClick != null) Icon(if (choosing) Icons.Rounded.ChevronRight else Icons.Rounded.Edit, null, Modifier.size(18.dp), tint = scheme.primary)
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ink)
        }
        BatchAlleyArt()
    }
}

@Composable
internal fun BatchConnectionChip(state: OpenRouterWorkspaceState, edit: () -> Unit) {
    TextButton(onClick = edit, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_connection")) {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp)).background(batchAccent().copy(alpha = 0.09f)).padding(9.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.CheckCircle, "Verified", Modifier.size(15.dp), tint = batchAccent())
            Text(state.connection?.name ?: "OpenRouter", Modifier.widthIn(max = 104.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.Tune, "Connection settings", Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun BatchConnectionPanel(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    manage: () -> Unit,
    profile: (String) -> Unit,
    open: (OpenRouterTab) -> Unit
) {
    var all by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableStateOf(false) }
    val profiles = remember(state.profiles) { state.profiles.sortedByDescending { it.isFavorite } }
    val accent = batchAccent()
    val draft = state.draft
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            BatchPanel(hero = true) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(66.dp).background(Brush.radialGradient(listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.05f))), CircleShape).border(1.dp, accent, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.VerifiedUser, null, Modifier.size(36.dp), tint = accent)
                    }
                    Column {
                        Text(if (state.stale) "Check connection" else "Connected", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        state.snapshot?.let { Text("Verified at " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.fetchedAt)), style = MaterialTheme.typography.bodySmall) }
                        TextButton(onClick = { open(OpenRouterTab.SETUP) }) { Text("Manage connection  →") }
                    }
                }
            }
        }
        item {
            if (state.saveError) Text("Couldn’t save. Check your connection and try again.", color = MaterialTheme.colorScheme.error)
            if (state.saved) Text("Changes saved", color = accent)
            Text("Batch settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        item {
            BatchPanel {
                Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Layers, null, tint = accent)
                    Text("Background queue", Modifier.weight(1f))
                    Switch(draft.batchingEnabled, { enabled -> vm.updateDraft { it.copy(batchingEnabled = enabled) } }, enabled = !state.saving)
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { limit = !limit }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Tune, null, tint = accent)
                    Text("Batch limit", Modifier.weight(1f))
                    Text(draft.batchSize.toString())
                    Icon(Icons.Rounded.ChevronRight, "Change batch limit")
                }
                AnimatedVisibility(visible = limit) {
                    Slider(draft.batchSize.toFloat(), { v -> vm.updateDraft { it.copy(batchSize = v.roundToInt()) } }, enabled = !state.saving, valueRange = 1f..100f, steps = 98)
                }
            }
        }
        item {
            Text("Linked profiles  ·  ${profiles.size}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        item {
            BatchPanel {
                (if (all) profiles else profiles.take(2)).forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable { profile(item.uid) }.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(36.dp).background(if (item.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                            Text(item.name.take(1).uppercase(), fontWeight = FontWeight.Bold, color = if (item.isFavorite) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondary)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(item.model, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        if (item.isFavorite) Icon(Icons.Rounded.Star, "Favourite", tint = accent)
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                    HorizontalDivider()
                }
                if (profiles.size > 2) TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "View all ${profiles.size} profiles  →") }
                if (all || profiles.size <= 2) TextButton(onClick = manage) { Text("Manage profiles") }
            }
        }
        item {
            BatchPanel {
                for (tab in listOf(OpenRouterTab.ROUTING, OpenRouterTab.ACCOUNT)) {
                    val routing = tab == OpenRouterTab.ROUTING
                    Row(Modifier.fillMaxWidth().clickable { open(tab) }.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (routing) Icons.Rounded.Route else Icons.Rounded.Wallet, null, tint = accent)
                        Text(if (routing) "Routing" else "Account", Modifier.weight(1f))
                        Icon(Icons.Rounded.ChevronRight, null)
                    }
                    if (routing) HorizontalDivider()
                }
            }
        }
    }
}
