package dev.chungjungsoo.gptmobile.presentation.ui.mesh

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chungjungsoo.gptmobile.studio.mesh.MeshOptions

private val detailTargets = listOf(3000, 20000, 50000, 100000)
private val tile = RoundedCornerShape(13.dp)

@Composable
internal fun MeshQuickPanel(
    options: MeshOptions,
    privateMode: Boolean,
    photoCount: Int,
    onChange: (MeshOptions) -> Unit,
    onDone: () -> Unit,
    tripoAvailable: Boolean = false,
    onReview: (MeshReview) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(23.dp),
        color = colors.primary.copy(alpha = .055f).compositeOver(colors.surface),
        border = BorderStroke(1.dp, colors.outlineVariant),
        contentColor = colors.onSurface,
        shadowElevation = 8.dp
    ) {
        BoxWithConstraints {
            val large = maxWidth / LocalDensity.current.fontScale < 260.dp
            val compact = maxHeight < 365.dp
            Column(Modifier.fillMaxWidth().padding(horizontal = if (maxWidth < 330.dp) 12.dp else 15.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.ViewInAr, null, tint = colors.primary)
                    Text(
                        "3D settings",
                        Modifier.weight(1f).padding(start = 9.dp),
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onDone, Modifier.testTag("mesh.quick.done")) {
                        Text("Done", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clip(tile).background(colors.primary.copy(alpha = .09f))
                            .testTag("mesh.quick.review").clickable(role = Role.Button) { onReview(MeshReview.STUDIO) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(if (privateMode) "Open 3D library" else "Open 3D Studio", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                when {
                                    privateMode -> "On-device viewing only"
                                    photoCount == 0 -> "Text to GLB"
                                    photoCount == 1 -> "1 photo to GLB"
                                    else -> "$photoCount photos to GLB"
                                },
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.primary)
                    }
                    if (!privateMode) {
                        Row(Modifier.padding(top = 12.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Target faces", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text("${options.faces / 1000}K", color = colors.primary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        }
                        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            detailTargets.forEachIndexed { index, faces ->
                                val selected = options.faces == faces
                                Column(
                                    Modifier.weight(1f).testTag("mesh.quick.faces.$faces")
                                        .selectable(selected, role = Role.RadioButton) { onChange(options.copy(faces = faces)) }
                                        .semantics { contentDescription = "$faces target faces" },
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth().heightIn(max = if (compact) 52.dp else 82.dp).aspectRatio(1f)
                                            .clip(tile).background(Brush.linearGradient(listOf(Color(0xFF183740), Color(0xFF0A1624))))
                                            .then(if (selected) Modifier.border(2.dp, colors.primary, tile) else Modifier)
                                    ) {
                                        MeshDetailGlyph(index, Modifier.matchParentSize())
                                        if (selected) {
                                            Icon(
                                                Icons.Rounded.Check,
                                                null,
                                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp).background(colors.primary, CircleShape).padding(2.dp),
                                                tint = colors.onPrimary
                                            )
                                        }
                                    }
                                    Text("${faces / 1000}K", Modifier.padding(vertical = 4.dp), fontSize = if (large) 11.sp else 13.sp, fontWeight = FontWeight.SemiBold, color = if (selected) colors.primary else colors.onSurfaceVariant)
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)
                        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
                            SettingLabel("Texture size", "Gateway", Modifier.weight(1f))
                            if (!large) TexturePicks(options, onChange)
                        }
                        if (large) TexturePicks(options, onChange)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 50.dp).testTag("mesh.quick.pbr")
                                .toggleable(options.pbr, role = Role.Switch) { onChange(options.copy(pbr = it)) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingLabel("PBR materials", if (tripoAvailable) "OpenRouter · Tripo" else "OpenRouter", Modifier.weight(1f))
                            Switch(options.pbr, onCheckedChange = null)
                        }
                        HorizontalDivider(Modifier.padding(vertical = 7.dp), color = colors.outlineVariant)
                        Text("Choose a connection", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        if (large) {
                            ConnectionChoice(MeshReview.GATEWAY, Modifier.fillMaxWidth(), onReview)
                            ConnectionChoice(MeshReview.OPENROUTER, Modifier.fillMaxWidth(), onReview)
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ConnectionChoice(MeshReview.GATEWAY, Modifier.weight(1f), onReview)
                                ConnectionChoice(MeshReview.OPENROUTER, Modifier.weight(1f), onReview)
                            }
                        }
                        if (tripoAvailable) ConnectionChoice(MeshReview.TRIPO, Modifier.fillMaxWidth(), onReview)
                    }
                }
            }
        }
    }
}

@Composable
private fun TexturePicks(options: MeshOptions, onChange: (MeshOptions) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.clip(tile).background(colors.surfaceContainerHigh).selectableGroup().padding(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (size in listOf(512, 1024, 2048)) {
            val selected = size == options.texture
            Box(
                Modifier.widthIn(min = 44.dp).heightIn(min = 37.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (selected) colors.primary else Color.Transparent).testTag("mesh.quick.texture.$size")
                    .selectable(selected, role = Role.RadioButton) { onChange(options.copy(texture = size)) }
                    .semantics { contentDescription = "$size pixel texture" }.padding(horizontal = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(if (size == 512) "512" else "${size / 1024}K", color = if (selected) colors.onPrimary else colors.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ConnectionChoice(target: MeshReview, modifier: Modifier, onReview: (MeshReview) -> Unit) {
    val (tag, title, caption) = when (target) {
        MeshReview.GATEWAY -> Triple("mesh.quick.gateway", "Gateway", "Local PC")
        MeshReview.OPENROUTER -> Triple("mesh.quick.cloud", "OpenRouter", "Paid cloud")
        MeshReview.TRIPO -> Triple("mesh.quick.tripo", "Tripo", "Remote profile · Paid cloud · H3.5")
        MeshReview.STUDIO -> return
    }
    Row(
        modifier.padding(top = 6.dp).clip(tile).border(1.dp, MaterialTheme.colorScheme.outlineVariant, tile)
            .testTag(tag).clickable(role = Role.Button) { onReview(target) }
            .padding(vertical = 9.dp, horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (target == MeshReview.GATEWAY) Icons.Rounded.Computer else Icons.Rounded.Cloud, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        SettingLabel(title, caption, Modifier.weight(1f))
    }
}

@Composable
private fun SettingLabel(title: String, caption: String, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
