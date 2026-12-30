package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.ui.studio.FreeImageSettings
import dev.chungjungsoo.gptmobile.presentation.ui.studio.title
import dev.chungjungsoo.gptmobile.studio.StudioDefaults
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class StudioKind(val entry: SettingsSearchEntry, val description: String, val icon: ImageVector) {
    IMAGE(imageStudioEntry, "Create and edit images", Icons.Rounded.Image),
    MESH(meshStudioEntry, "Build models from images or text", Icons.Rounded.ViewInAr);

    fun enabled(settings: StudioDefaults) = if (this == IMAGE) settings.imageEnabled else settings.meshEnabled

    fun toggle(settings: StudioDefaults, enabled: Boolean) =
        if (this == IMAGE) settings.copy(imageEnabled = enabled) else settings.copy(meshEnabled = enabled)

    fun summary(settings: StudioDefaults) = when (this) {
        IMAGE -> with(settings.image) {
            listOf(route?.title ?: "Auto", quality.name.lowercase().replaceFirstChar { it.titlecase() }, if (custom) "$width×$height" else ratio.ifBlank { "Auto size" }).joinToString(" · ")
        }
        MESH -> {
            val detail = settings.meshModelId ?: "${settings.mesh.faces} faces"
            "${meshRouteLabel(settings.meshRoute)} · $detail · GLB"
        }
    }
}

internal fun meshRouteLabel(route: String) = when (route) {
    "TRIPO" -> "Tripo"
    "OPENROUTER" -> "OpenRouter"
    else -> "Gateway"
}

internal fun studioPlugins(defaults: StudioDefaults, query: String, filter: ToolkitFilter): List<StudioKind> =
    StudioKind.entries.filter {
        filter != ToolkitFilter.MCP &&
            (filter != ToolkitFilter.ENABLED || it.enabled(defaults)) &&
            (query.isBlank() || SettingsSearchRegistry.search(query, listOf(it.entry)).isNotEmpty())
    }

@Composable
internal fun StudioDestinations(
    defaults: StudioDefaults,
    entries: List<StudioKind> = StudioKind.entries,
    onOpen: (StudioKind) -> Unit
) {
    entries.filter { it.enabled(defaults) }.forEach { kind ->
        StudioControl(
            kind,
            kind.entry.title,
            kind.summary(defaults),
            Modifier.testTag("studio.defaults.${kind.entry.key}").clickable(role = Role.Button) { onOpen(kind) }
        ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

internal fun linkMatches(settings: StudioDefaults, query: String, filter: ToolkitFilter): Boolean =
    filter != ToolkitFilter.MCP &&
        (filter != ToolkitFilter.ENABLED || settings.linkEnabled) &&
        (query.isBlank() || SettingsSearchRegistry.search(query, listOf(linkEntry)).isNotEmpty())

@Composable
internal fun StudioPluginGroup(
    defaults: StudioDefaults,
    entries: List<StudioKind>,
    showTripo: Boolean,
    tripoEnabled: Boolean,
    onTripo: (Boolean) -> Unit,
    onConfigureTripo: () -> Unit,
    onOpen: (StudioKind) -> Unit,
    showLink: Boolean = false
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var writing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    if (entries.isNotEmpty()) {
        StudioHeading("Studios")
        Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column {
                entries.forEachIndexed { index, kind ->
                    if (index > 0) HorizontalDivider()
                    val checked = kind.enabled(defaults)
                    val available = defaults.isLoaded && !writing
                    StudioControl(
                        kind,
                        kind.entry.title,
                        kind.description,
                        Modifier.testTag("studio.switch.${kind.entry.key}").toggleable(checked, available, role = Role.Switch) { next ->
                            if (writing) return@toggleable
                            writing = true
                            failed = false
                            scope.launch {
                                try {
                                    StudioPreferences.update(context) { kind.toggle(it, next) }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    failed = true
                                } finally {
                                    writing = false
                                }
                            }
                        }
                    ) { Switch(checked, onCheckedChange = null, enabled = available) }
                }
            }
        }
        if (StudioKind.IMAGE in entries && defaults.imageEnabled) FreeImageSettings()
        StudioHint("Switching a studio off blocks new jobs and hides its settings. Saved work and defaults stay intact.")
    }
    if (showLink) {
        StudioHeading("Unreal Engine")
        Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column {
                val available = defaults.isLoaded && !writing
                StudioControl(
                    StudioKind.MESH,
                    linkEntry.title,
                    "Review GLBs on a paired Windows PC",
                    Modifier.testTag("studio.switch.link").toggleable(defaults.linkEnabled, available, role = Role.Switch) { next ->
                        if (writing) return@toggleable
                        writing = true
                        failed = false
                        scope.launch {
                            try {
                                StudioPreferences.update(context) { it.copy(linkEnabled = next) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                writing = false
                            }
                        }
                    },
                    Icons.Rounded.Computer
                ) { Switch(defaults.linkEnabled, onCheckedChange = null, enabled = available) }
                if (defaults.linkEnabled) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                        StudioHint(if (!defaults.meshEnabled) "Enable 3D Studio first." else "Open your UE 5.9 project with Unreal MCP and Nexus Link enabled. Pair Windows Gateway, open a model in 3D Studio and tap Send to Unreal. Each import needs approval in the editor.")
                    }
                }
            }
        }
    }
    if (failed) Text("Could not save this change. Try again.", color = MaterialTheme.colorScheme.error)
    if (showTripo) {
        StudioHeading("Optional connection")
        Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column {
                StudioControl(
                    StudioKind.MESH,
                    tripoEntry.title,
                    "Paid cloud provider for 3D Studio",
                    Modifier.testTag("studio.switch.tripo").toggleable(tripoEnabled, role = Role.Switch, onValueChange = onTripo),
                    Icons.Rounded.Layers
                ) { Switch(tripoEnabled, onCheckedChange = null) }
                TextButton(onClick = onConfigureTripo, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Configure Tripo") }
            }
        }
        if (tripoEnabled && !defaults.meshEnabled) StudioHint("Enable 3D Studio to use your Tripo connection.")
    }
    if (entries.any { it.enabled(defaults) }) {
        StudioHeading("Studio settings")
        Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column { StudioDestinations(defaults, entries, onOpen) }
        }
    }
}

@Composable
private fun StudioControl(kind: StudioKind, title: String, detail: String, modifier: Modifier, icon: ImageVector = kind.icon, action: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(46.dp).background(colors.primaryContainer, RoundedCornerShape(15.dp)).padding(11.dp), tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            PluginStage(if (title == imageStudioEntry.title) "BETA" else "ALPHA")
            StudioHint(detail)
        }
        action()
    }
}

@Composable
internal fun StudioHeading(label: String) {
    Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
}

@Composable
internal fun StudioHint(label: String) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun PluginStage(stage: String) {
    val colors = MaterialTheme.colorScheme
    Text(
        stage,
        modifier = Modifier.background(colors.primaryContainer, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
        color = colors.onPrimaryContainer
    )
}
