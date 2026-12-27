package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.MeshRecord
import dev.chungjungsoo.gptmobile.studio.mesh.TRIPO_CREDITS
import dev.chungjungsoo.gptmobile.studio.mesh.selectedTripoViews

@Composable
internal fun TripoPlan(form: MeshDraft, editable: Boolean, update: (MeshOptions) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val count = form.photos.size
    val mode = when (count) {
        0 -> "Text to 3D"
        1 -> "Image to 3D"
        else -> "Multi-view to 3D"
    }
    Column(
        Modifier.fillMaxWidth().background(
            Brush.linearGradient(listOf(colors.secondaryContainer, colors.surfaceContainerLow)),
            RoundedCornerShape(22.dp)
        ).padding(16.dp).testTag("tripo.plan"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("GLB   /   $TRIPO_CREDITS CREDITS", color = colors.primary, style = MaterialTheme.typography.labelMedium)
                Text(mode, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
            }
            val level = when {
                form.options.faces >= 100000 -> 3
                form.options.faces >= 20000 -> 2
                form.options.faces >= 10000 -> 1
                else -> 0
            }
            MeshDetailGlyph(level, Modifier.size(64.dp))
        }
        Text(
            when (count) {
                0 -> "Describe one object or add a front view."
                1 -> "Add another angle for a multi-view model."
                else -> "Use the same object in every view. Check each camera angle before sending."
            },
            style = MaterialTheme.typography.bodyMedium
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (preset in MeshPreset.entries) {
                FilterChip(
                    selected = form.options.faces == preset.faces,
                    onClick = { update(form.options.copy(faces = preset.faces)) },
                    label = { Text("${preset.label} · ${preset.faces / 1000}k") },
                    enabled = editable,
                    modifier = Modifier.testTag("mesh.preset." + preset.name)
                )
            }
        }
    }
}

/** This card displays the durable job. Composing or expanding it never submits a request. */
@Composable
internal fun TripoChatCard(row: MeshRecord, session: MeshSession) {
    if (row.roomId <= 0 || row.engine?.tripo != true || session.privateMode) return
    val ready = row.phase == "done" && row.file == "model.glb"
    val expanded = session.inlineModel == row.id && !session.visible
    val canAct = !session.busy && !session.visible
    TripoTheme {
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("tripo.chat"),
            color = colors.surface,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val source = when (row.refs) {
                        0 -> "Text"
                        1 -> "Image"
                        else -> "${row.refs} views"
                    }
                    TripoMark("H3.5  ·  $source  /  GLB", Modifier.weight(1f))
                    IconButton(onClick = { session.update(row, favourite = !row.favourite) }, enabled = canAct) {
                        Icon(
                            if (row.favourite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (row.favourite) "Remove from favourites" else "Add to favourites",
                            tint = colors.primary
                        )
                    }
                }
                Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (row.refs > 1) Text(row.selectedTripoViews().joinToString("  /  "), color = colors.secondary, style = MaterialTheme.typography.labelMedium)
                if (row.active) {
                    val progress = row.percent
                    if (progress == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { progress.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
                Text(
                    row.status + (row.percent?.takeIf { row.active }?.let { " · $it%" } ?: ""),
                    color = if (row.phase == "failed") colors.error else colors.primary,
                    style = MaterialTheme.typography.labelLarge
                )
                if (row.receipt.isNotBlank()) Text(row.receipt, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (row.active) Text(stringResource(R.string.studio_tripo_charge), style = MaterialTheme.typography.bodySmall)
                if (session.canResume(row) && !session.tripoAvailable) Text("Turn on Tripo 3D to resume tracking.", style = MaterialTheme.typography.bodySmall)
                session.errorFor(row)?.let { Text(it, color = colors.error) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        ready -> OutlinedButton(
                            onClick = { session.previewInChat(row) },
                            enabled = canAct,
                            modifier = Modifier.testTag("tripo.preview")
                        ) { Text(if (expanded) "Collapse" else "View in 3D") }
                        row.active -> TextButton(onClick = { session.stop(row) }, enabled = canAct && !row.pauseAfterSubmit) {
                            Text(if (row.pauseAfterSubmit) "Stopping…" else "Stop tracking")
                        }
                        session.canResume(row) && session.tripoAvailable -> Button(onClick = { session.resume(row) }, enabled = canAct) { Text(if (row.phase == "unsent") stringResource(R.string.studio_retry_unsent) else "Resume tracking") }
                    }
                    OutlinedButton(
                        onClick = { session.show(id = row.id) },
                        enabled = canAct,
                        modifier = Modifier.testTag("tripo.open")
                    ) { Text("Open 3D Studio") }
                }
                if (ready && expanded) {
                    val file = session.store?.artifact(row)
                    if (file != null) {
                        MeshViewer(file, Modifier.fillMaxWidth().testTag("tripo.viewer"), compact = true)
                        if (session.canExport(row)) MeshExport(file, session, row)
                    }
                }
            }
        }
    }
}
