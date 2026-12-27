package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.studio.mesh.MeshEngine
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions
import dev.chungjungsoo.gptmobile.studio.mesh.meshExtensions
import dev.chungjungsoo.gptmobile.studio.mesh.meshOps

private val seaGlass = Color(0xFF90EBDD)
private val slate = Color(0xFFBDD2DF)

internal fun MeshOptions.outputSummary(operation: String, cloud: Boolean): String {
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
internal fun MeshPlan(form: MeshDraft, engine: MeshEngine?, enabled: Boolean, onChange: (MeshOptions) -> Unit) {
    val op = form.operation
    val cloud = engine?.cloud == true
    val presets = MeshPreset.entries.mapNotNull { preset -> preset.applyTo(form, engine)?.let { preset to it } }
    val output = meshExtensions.getValue(op).uppercase()
    val source = when {
        op != "generate" -> "GLB"
        form.photos.isEmpty() -> "TEXT"
        form.photos.size == 1 -> "1 PHOTO"
        else -> "${form.photos.size} PHOTOS"
    }
    val panel = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(panel)
            .background(Brush.linearGradient(listOf(Color(0xFF123A40), Color(0xFF0A1827), Color(0xFF131D36))))
            .border(1.dp, seaGlass.copy(alpha = .24f), panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("$source  →  $output", color = seaGlass, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.3.sp, fontWeight = FontWeight.Bold)
                Text(meshOps.getValue(op), color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                val caption = if (op == "generate") {
                    if (cloud) "Target face count" else "Target faces and PC texture size"
                } else {
                    form.source?.title.orEmpty()
                }
                Text(caption, color = slate, style = MaterialTheme.typography.bodySmall)
            }
            Box(Modifier.size(70.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.matchParentSize()) {
                    val tint = seaGlass.copy(alpha = .16f)
                    for (index in 0..6) {
                        val p = size.width * index / 6
                        drawLine(tint, Offset(p, 0f), Offset(p, size.height))
                        drawLine(tint, Offset(0f, p), Offset(size.width, p))
                    }
                }
                when (op) {
                    "generate", "lod", "remesh" -> MeshDetailGlyph(
                        when {
                            form.options.faces < 10000 -> 0
                            form.options.faces < 50000 -> 1
                            form.options.faces < 100000 -> 2
                            else -> 3
                        },
                        Modifier.matchParentSize()
                    )
                    "render", "turntable" -> Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(42.dp), tint = seaGlass)
                    else -> Icon(Icons.Rounded.Layers, null, Modifier.size(42.dp), tint = seaGlass)
                }
            }
        }
        if (presets.isNotEmpty()) {
            BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                // Keep one scroll axis. A narrow row of chips can hide the selected quality.
                val stacked = maxWidth / LocalDensity.current.fontScale < 290.dp

                @Composable
                fun quality(preset: MeshPreset, target: MeshOptions, modifier: Modifier) {
                    val selected = target == form.options
                    val ink = if (selected) Color(0xFF052328) else Color.White
                    val option = modifier.clip(RoundedCornerShape(14.dp))
                        .background(if (selected) seaGlass else Color.White.copy(alpha = .10f))
                        .testTag("mesh.preset." + preset.name)
                        .selectable(selected, enabled, Role.RadioButton) { onChange(target) }
                        .heightIn(min = 52.dp).padding(8.dp)
                    val size = when (op) {
                        "generate", "lod", "remesh" -> "${target.faces / 1000}K"
                        "turntable" -> "${target.frames} frames"
                        else -> "${target.texture} px"
                    }
                    if (stacked) {
                        Row(option, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = ink)
                            Text(preset.label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Text(size, color = ink, style = MaterialTheme.typography.labelSmall)
                        }
                    } else {
                        Column(option, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(preset.label, color = ink, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Text(size, color = ink, style = MaterialTheme.typography.labelSmall)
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
            Text(form.options.outputSummary(op, cloud), Modifier.testTag("mesh.plan"), color = seaGlass, style = MaterialTheme.typography.labelLarge)
        } else if (op == "generate") {
            Text(form.options.outputSummary(op, cloud), Modifier.testTag("mesh.plan"), color = seaGlass)
        }
    }
}
