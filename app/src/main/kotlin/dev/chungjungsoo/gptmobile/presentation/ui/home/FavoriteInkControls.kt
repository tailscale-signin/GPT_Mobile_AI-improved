package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

// Keep the RGB first so even an ellipsized name distinguishes similar custom colours.
@Composable
private fun rememberInkLabels(inks: List<FavoriteInk>): Map<Int, String> = remember(inks) {
    val counts = inks.groupingBy { it.label.lowercase() }.eachCount()
    inks.associate { ink ->
        val label = if (counts.getValue(ink.label.lowercase()) > 1) {
            val hex = (ink.color and 0xFFFFFF).toString(16).uppercase().padStart(6, '0')
            "#$hex · ${ink.label}"
        } else {
            ink.label
        }
        ink.color to label
    }
}

/** Filter the current result page, independently of the reply reader's colour isolation. */
@Composable
internal fun FavoritePaletteHeader(
    count: Int,
    page: Int?,
    inks: List<FavoriteInk>,
    filter: Int?,
    onFilter: (Int?) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    val labels = rememberInkLabels(inks)
    val active = inks.firstOrNull { it.color == filter }
    val marks = if (filter == null) inks.sumOf { it.count } else active?.count ?: 0
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.favorites), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                val info = buildList {
                    if (page != null) add("Page $page")
                    add(if (count == 1) "1 reply" else "$count replies")
                    if (marks > 0) add(if (marks == 1) "1 highlight" else "$marks highlights")
                }
                Text(info.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (filter != null && active == null) {
                // Keep Clear available while a refreshed page is still loading its colour labels.
                androidx.compose.material3.IconButton(onClick = { onFilter(null) }, modifier = Modifier.testTag("favorite_ink_menu")) {
                    Icon(Icons.Rounded.Close, "Clear colour filter")
                }
            } else if (inks.isNotEmpty()) {
                Row(
                    Modifier.clip(CircleShape).clickable(role = Role.Button) {
                        if (filter != null) onFilter(null) else expanded = !expanded
                    }.heightIn(min = 48.dp).testTag("favorite_ink_menu"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.clip(CircleShape).background(colors.primary.copy(alpha = .1f)).padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (active == null) {
                            Icon(Icons.Rounded.Palette, null, Modifier.size(18.dp))
                        } else {
                            InkDot(active.color)
                        }
                        Text(
                            active?.let { labels.getValue(it.color) } ?: "Colours",
                            Modifier.widthIn(max = 88.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        when {
                            active != null -> Icon(Icons.Rounded.Close, "Clear colour filter", Modifier.size(16.dp))
                            expanded -> Icon(Icons.Rounded.ExpandLess, "Hide colour filters", Modifier.size(16.dp))
                            else -> Icon(Icons.Rounded.ExpandMore, "Filter by highlight colour", Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        AnimatedVisibility(visible = expanded && inks.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().padding(top = 6.dp).testTag("favorite_ink_filters"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(inks, key = { it.color }) { ink ->
                    val activeFilter = ink.color == filter
                    FavoriteInkButton(ink, labels.getValue(ink.color), "Filter", showName = true, checked = activeFilter) {
                        onFilter(if (activeFilter) null else ink.color)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FavoriteInkRow(messageId: Int, inks: List<FavoriteInk>, active: FavoriteInk? = null, onIsolate: (Int) -> Unit) {
    if (inks.isEmpty()) return
    var expanded by rememberSaveable(messageId) { mutableStateOf(false) }
    val labels = rememberInkLabels(inks)
    val compactLimit = 4
    // The selected ink must remain a direct target even if it was behind “+N”.
    val ordered = if (active == null || active == inks.first()) inks else listOf(active) + (inks - active)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("favorite_inks_$messageId")) {
        // Give even the least-used custom ink its own segment when the controls are collapsed.
        Canvas(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)) {
            val step = size.width / inks.size
            val gutter = 2.dp.toPx().coerceAtMost(step * .12f)
            ordered.forEachIndexed { index, ink ->
                drawRect(
                    Color(ink.color),
                    topLeft = Offset(index * step, 0f),
                    size = Size(if (index == inks.lastIndex) step else step - gutter, size.height)
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 3.dp)) {
            (if (expanded) ordered else ordered.take(compactLimit)).forEach { ink ->
                val label = labels.getValue(ink.color)
                FavoriteInkButton(
                    ink,
                    label,
                    "Isolate",
                    showName = ink == active || expanded || inks.size <= 2 || label != ink.label,
                    checked = active?.let { it == ink }
                ) { onIsolate(ink.color) }
            }
            if (inks.size > compactLimit) {
                Row(
                    Modifier.clip(CircleShape).clickable(role = Role.Button) { expanded = !expanded }
                        .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (expanded) "Less" else "+${inks.size - compactLimit}", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    Icon(
                        if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        if (expanded) "Collapse highlight colours" else "Show all highlight colours",
                        Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun InkDot(color: Int) {
    Box(
        Modifier.size(13.dp).background(Color(color), CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .25f), CircleShape)
    )
}

@Composable
private fun FavoriteInkButton(ink: FavoriteInk, label: String, action: String, showName: Boolean, checked: Boolean? = null, onTap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val swatch = Color(ink.color)
    val quantity = if (ink.count == 1) "1 highlight" else "${ink.count} highlights"
    Box(
        Modifier.clip(CircleShape)
            .semantics {
                contentDescription = "$action $label, $quantity"
                if (checked != null) selected = checked
            }
            .clickable(role = Role.Button, onClick = onTap)
            .heightIn(min = 48.dp).widthIn(min = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.clip(CircleShape)
                .background(swatch.copy(alpha = if (checked == true) .19f else .08f))
                .border(1.dp, if (checked == true) colors.primary else swatch.copy(alpha = .29f), CircleShape)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InkDot(ink.color)
            if (showName) {
                Text(
                    label,
                    Modifier.widthIn(max = 110.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(ink.count.toString(), style = MaterialTheme.typography.labelMedium, color = colors.onSurface, fontWeight = FontWeight.Bold)
            if (checked == true) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp))
        }
    }
}
