package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** The image shortcut keeps the material, lighting and playback controls in reach below the viewport. */
@Composable
internal fun InlineMeshTools(
    triangles: Int,
    mode: MeshShading,
    angle: Float,
    playing: Boolean,
    onMode: (MeshShading) -> Unit,
    onLight: (Float) -> Unit,
    onSpin: () -> Unit,
    onReset: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp)) {
        val stack = maxWidth < 254.dp * LocalDensity.current.fontScale
        val material: @Composable (MeshShading, Modifier) -> Unit = { choice, modifier ->
            val selected = choice == mode
            Box(
                modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (selected) colors.primaryContainer else Color.Transparent)
                    .testTag("mesh.shading." + choice.name)
                    .selectable(selected, role = Role.RadioButton) { onMode(choice) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    choice.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface
                )
            }
        }
        val lighting: @Composable (Modifier) -> Unit = { modifier ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.LightMode, null, Modifier.padding(end = 6.dp).size(18.dp), tint = colors.primary)
                Slider(
                    value = angle,
                    onValueChange = onLight,
                    valueRange = -180f..180f,
                    enabled = mode.lit,
                    modifier = Modifier.weight(1f).testTag("mesh.light").semantics { contentDescription = "Light angle" }
                )
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val group = Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, RoundedCornerShape(16.dp)).padding(3.dp).selectableGroup()
            if (stack) {
                Column(group) {
                    for (choice in MeshShading.entries.take(3)) material(choice, Modifier.fillMaxWidth())
                }
                lighting(Modifier.fillMaxWidth())
            } else {
                Row(group) {
                    for (choice in MeshShading.entries.take(3)) material(choice, Modifier.weight(1f))
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)
            ) {
                if (!stack) lighting(Modifier.weight(1f))
                TextButton(onClick = onSpin, modifier = Modifier.testTag("mesh.spin"), contentPadding = PaddingValues(6.dp)) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.AutoMirrored.Rounded.RotateRight, null, Modifier.size(18.dp))
                    Text(if (playing) "Pause" else "Spin", Modifier.padding(start = 4.dp))
                }
                IconButton(onClick = onReset, modifier = Modifier.testTag("mesh.reset")) {
                    Icon(Icons.Rounded.RestartAlt, "Reset view")
                }
            }
            Text(
                "Gateway  ·  " + String.format(LocalLocale.current.platformLocale, "%,d triangles", triangles),
                Modifier.padding(horizontal = 4.dp).testTag("mesh.gateway.triangles"),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant
            )
        }
    }
}
