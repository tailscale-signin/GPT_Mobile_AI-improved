package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioRoute

internal fun StudioForm.supportsQuickModel(model: StudioModel): Boolean {
    val count = if (parent != null && references.isEmpty()) 1 else references.size
    return operation in model.operations && count in model.minReferences..model.maxReferences
}

/** Discovery is opt-in per destination. Browsing a route never commits a different provider. */
@Composable
internal fun StudioQuickModels(
    form: StudioForm,
    privateMode: Boolean,
    models: List<StudioModel>,
    loading: Boolean,
    error: String?,
    onLoad: (StudioRoute?) -> Unit,
    onChange: (StudioForm) -> Unit
) {
    var browsing by remember(privateMode) { mutableStateOf(if (privateMode) StudioRoute.DEVICE else form.route) }
    val destinations = if (privateMode) listOf(StudioRoute.DEVICE) else StudioRoute.entries
    val choices = remember(browsing, models, form.operation, form.references.size, form.parent) {
        models.filter { it.route == browsing && form.supportsQuickModel(it) }.distinctBy { it.key }
    }
    val colours = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().testTag("studio.quick.models")) {
        if (!privateMode) {
            item {
                ModelRow(
                    "Auto",
                    "Paired Gateway or device",
                    Icons.Rounded.AutoAwesome,
                    form.route == null,
                    Modifier.testTag("studio.quick.auto").selectable(form.route == null, role = Role.RadioButton) {
                        if (form.route != null) onLoad(null)
                        onChange(if (form.route == null) form else form.changeModel(null))
                    }
                )
            }
        }
        destinations.forEach { route ->
            val open = browsing == route
            val icon = when (route) {
                StudioRoute.DEVICE -> Icons.Outlined.PhoneAndroid
                StudioRoute.GATEWAY -> Icons.Outlined.Computer
                else -> Icons.Outlined.Cloud
            }
            item(key = route.name) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("studio.quick.route.${route.name}")
                        .clickable(role = Role.Button) {
                            browsing = route
                            onLoad(route)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(icon, null, Modifier.size(20.dp), tint = colours.onSurfaceVariant)
                    Text(route.title, Modifier.weight(1f), color = if (open) colours.primary else colours.onSurface)
                    Icon(
                        if (open) Icons.Rounded.Refresh else Icons.Rounded.ExpandMore,
                        if (open) "Refresh models" else null,
                        Modifier.size(19.dp),
                        tint = colours.onSurfaceVariant
                    )
                }
            }
            if (open) {
                if (!privateMode && route == StudioRoute.FREE) item { FreeImageSettings { onLoad(route) } }
                when {
                    loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    error != null || choices.isEmpty() -> item {
                        Text(
                            error ?: "No models support this request. Check the model setup or references.",
                            Modifier.padding(start = 12.dp, bottom = 9.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colours.onSurfaceVariant
                        )
                    }
                    else -> items(choices, key = { it.key }) { model ->
                        val selected = model.key == form.key || (form.key == null && form.route == route && model == choices.first())
                        val hint = when (model.route) {
                            StudioRoute.HORDE -> "Public worker · Text only"
                            StudioRoute.DEVICE -> "On this device"
                            StudioRoute.GATEWAY -> "Paired Windows PC"
                            else -> listOf(model.provider, model.price).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Cloud" }
                        }
                        ModelRow(
                            model.label,
                            hint,
                            icon,
                            selected,
                            Modifier.selectable(selected, role = Role.RadioButton) {
                                onChange(if (selected) form.copy(key = model.key) else form.changeModel(route, model.key))
                            }.padding(start = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelRow(name: String, hint: String, icon: ImageVector, selected: Boolean, modifier: Modifier) {
    val colours = MaterialTheme.colorScheme
    val tint = if (selected) colours.primary else colours.onSurface
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, null, Modifier.size(19.dp), tint = tint)
        Column(Modifier.weight(1f)) {
            Text(name, color = tint, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(hint, color = colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = tint)
    }
}
