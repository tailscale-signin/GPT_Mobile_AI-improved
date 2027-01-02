package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.mesh.MESH_GEO
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.meshExtensions
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps

internal fun MeshOptions.outputSummary(operation: String, cloud: Boolean, supportsFaces: Boolean = true): String {
    if (operation == "generate" && !supportsFaces) return "Model sets face count"
    val count = if (faces % 1000 == 0) "${faces / 1000}K" else faces.toString()
    return when (operation) {
        "generate" -> if (cloud) "$count faces" else "$count faces  ·  $texture px"
        "lod", "remesh" -> "$count triangles"
        "bake" -> "$texture px"
        "render" -> "$texture px  ·  $samples samples"
        "turntable" -> "${minOf(texture, 1024)} px  ·  $samples samples  ·  $frames frames"
        else -> meshExtensions.getValue(operation).uppercase()
    }
}

@Composable
internal fun MeshPlan(
    form: MeshDraft,
    engine: MeshEngine?,
    enabled: Boolean,
    onSettings: (() -> Unit)? = null,
    onChange: (MeshOptions) -> Unit
) {
    val op = form.operation
    val colors = MaterialTheme.colorScheme
    val presets = MeshPreset.entries.mapNotNull { preset -> preset.applyTo(form, engine)?.let { preset to it } }
    val generate = op == "generate"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (generate) "Mesh detail" else meshOps.getValue(op),
                Modifier.weight(1f),
                style = if (generate) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            if (onSettings != null) {
                TextButton(onClick = onSettings, enabled = enabled, modifier = Modifier.testTag("mesh.output.settings")) {
                    Text(
                        when {
                            engine?.modelId == MESH_GEO -> "Geometry only"
                            engine?.cloud == false -> "${form.options.texture} px"
                            engine == null || engine.pbr -> if (form.options.pbr) "PBR on" else "PBR off"
                            else -> "Settings"
                        }
                    )
                    Icon(Icons.Rounded.Tune, "Output settings", Modifier.padding(start = 6.dp).size(18.dp))
                }
            }
        }
        if (!generate) Text(form.source?.title.orEmpty(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (presets.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                val stacked = maxWidth / LocalDensity.current.fontScale < 302.dp
                val showGlyph = stacked || maxWidth / LocalDensity.current.fontScale >= 348.dp

                @Composable
                fun quality(preset: MeshPreset, target: MeshOptions, modifier: Modifier) {
                    val selected = if (generate) target.faces == form.options.faces else target == form.options
                    val ink = if (selected) colors.primary else colors.onSurface
                    val shape = RoundedCornerShape(14.dp)
                    val size = when (op) {
                        "generate", "lod", "remesh" -> "${target.faces / 1000}K"
                        "turntable" -> "${target.frames} frames"
                        else -> "${target.texture} px"
                    }
                    Row(
                        modifier.clip(shape).background(if (selected) colors.primary.copy(alpha = .12f) else colors.surfaceContainer)
                            .border(1.dp, if (selected) ink else colors.outlineVariant, shape)
                            .testTag("mesh.preset." + preset.name)
                            .selectable(selected, enabled, Role.RadioButton) { onChange(target) }
                            .heightIn(min = 58.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (generate && showGlyph) MeshDetailGlyph(preset.ordinal, Modifier.size(27.dp))
                        Column(horizontalAlignment = if (showGlyph && generate) Alignment.Start else Alignment.CenterHorizontally) {
                            Text(preset.label, color = ink, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(size, color = if (selected) ink else colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (stacked) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((preset, target) in presets) quality(preset, target, Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((preset, target) in presets) quality(preset, target, Modifier.weight(1f))
                    }
                }
            }
        }
        if (onSettings == null || presets.none { it.second.faces == form.options.faces }) {
            Text(form.options.outputSummary(op, engine?.cloud == true || engine?.modelId == MESH_GEO, engine?.supportsFaces != false), Modifier.testTag("mesh.plan"), color = colors.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun MeshProviderRow(session: MeshSession, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val engine = session.engine
    val paid = session.cloudEnabled || session.tripoSelected
    val label = when {
        session.checking -> "Checking…"
        session.tripoSelected -> "Tripo · H3.5"
        engine?.cloud == true -> "OpenRouter · ${engine.modelName}"
        session.cloudEnabled -> "Choose a 3D model"
        engine != null -> engine.name
        else -> "Choose provider"
    }
    Surface(
        onClick = onClick,
        enabled = !session.busy,
        modifier = Modifier.fillMaxWidth().testTag("mesh.providers"),
        color = colors.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.heightIn(min = 54.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(if (paid || engine == null) Icons.Rounded.Cloud else Icons.Rounded.Computer, null, Modifier.size(20.dp), tint = colors.primary)
            Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            if (engine != null || paid) {
                Text(
                    if (paid) "Paid" else "Local",
                    Modifier.background(colors.primary.copy(alpha = .12f), RoundedCornerShape(10.dp)).padding(8.dp, 3.dp),
                    color = colors.primary,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Icon(Icons.Rounded.ExpandMore, "Choose processing provider")
        }
    }
}
