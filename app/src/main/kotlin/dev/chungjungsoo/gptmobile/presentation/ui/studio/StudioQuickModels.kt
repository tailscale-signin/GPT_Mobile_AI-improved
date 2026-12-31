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
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioModel
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPreferences
import dev.chungjungsoo.gptmobile.studio.StudioRoute
import dev.chungjungsoo.gptmobile.studio.cloudImageChoice
import dev.chungjungsoo.gptmobile.studio.estimateImageCharges
import dev.chungjungsoo.gptmobile.studio.imageResolutionLabel
import dev.chungjungsoo.gptmobile.studio.needsEndpointVerification
import dev.chungjungsoo.gptmobile.studio.observedImagePerformance
import dev.chungjungsoo.gptmobile.studio.pickerIdentity
import dev.chungjungsoo.gptmobile.studio.recommendImageModel
import dev.chungjungsoo.gptmobile.studio.renderResolution
import dev.chungjungsoo.gptmobile.studio.routerModelId
import dev.chungjungsoo.gptmobile.studio.sortByObservedCost
import dev.chungjungsoo.gptmobile.studio.sortByObservedSpeed
import dev.chungjungsoo.gptmobile.studio.sortByRequestedImagePrice
import dev.chungjungsoo.gptmobile.studio.sortImagePicker
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal fun StudioForm.supportsQuickModel(model: StudioModel): Boolean {
    val count = if (parent != null && references.isEmpty()) 1 else references.size
    val minimum = maxOf(model.minReferences, if (operation == StudioOperation.CREATE) 0 else 1)
    return operation in model.operations &&
        count in minimum..model.maxReferences &&
        !requiresUnsupportedMask(model)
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
    onLookup: ((String) -> Unit)? = null,
    history: List<StudioJob> = emptyList(),
    onDiscoverCloud: (() -> Unit)? = null,
    onChange: (StudioForm) -> Unit
) {
    var browsing by remember(privateMode) { mutableStateOf(if (privateMode) StudioRoute.DEVICE else form.route) }
    var allCloud by remember(privateMode) { mutableStateOf(false) }
    var suggestCloud by remember(privateMode) { mutableStateOf(false) }
    var estimateLimit by remember(privateMode) { mutableStateOf("0") }
    var query by remember { mutableStateOf("") }
    var sort by remember(privateMode) { mutableStateOf("Recommended") }
    var favouritesOnly by remember(privateMode) { mutableStateOf(false) }
    val defaults = StudioPreferences.observe()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var refreshedOnOpen by remember(privateMode) { mutableStateOf(false) }
    LaunchedEffect(privateMode, defaults.isLoaded, defaults.autoRefreshImageCloud, loading, onDiscoverCloud != null) {
        if (!privateMode && defaults.isLoaded && defaults.autoRefreshImageCloud && !loading && !refreshedOnOpen && onDiscoverCloud != null) {
            refreshedOnOpen = true
            onDiscoverCloud()
        }
    }
    val favourites = if (privateMode) emptyList() else defaults.imageFavourites
    val recent = if (privateMode) emptyList() else defaults.recentImageModels
    var compatibleOnly by remember(privateMode) { mutableStateOf(true) }
    val destinations = if (privateMode) listOf(StudioRoute.DEVICE) else StudioRoute.entries.filter { it.inImageStudio }
    val performance = remember(history, models, form, privateMode) {
        if (privateMode) {
            emptyMap()
        } else {
            observedImagePerformance(
                history, models, form.operation, form.quality,
                if (form.custom) "${form.width}x${form.height}" else form.resolution,
                ratio = if (form.custom) "" else form.ratio,
                referenceCount = if (form.parent != null && form.references.isEmpty()) 1 else form.references.size,
                outputCount = form.count,
                steps = form.steps.toIntOrNull(),
                guidance = form.guidance.toFloatOrNull(),
                hasParent = form.parent != null,
                hasMask = form.mask != null
            )
        }
    }
    val choices = remember(browsing, allCloud, models, form, query, sort, compatibleOnly, favouritesOnly, favourites, recent, performance) {
        val found = models.filter {
            (if (allCloud) it.route in listOf(StudioRoute.OPENROUTER, StudioRoute.GEMINI) else it.route == browsing) &&
                (!compatibleOnly || form.supportsQuickModel(it) && form.incompatibleSettings(it).isEmpty() && form.dimensionProblem(it) == null || it.needsEndpointVerification) &&
                (!favouritesOnly || it.pickerIdentity in favourites) &&
                (query.isBlank() || listOf(it.label, it.id, it.provider).any { value -> value.contains(query.trim(), ignoreCase = true) })
        }.distinctBy { it.key }
        when (sort) {
            "Observed speed" -> found.sortByObservedSpeed(performance)
            "Observed cost" -> found.sortByObservedCost(performance)
            "Image price" -> found.sortByRequestedImagePrice(if (form.custom) "${form.width}x${form.height}" else form.resolution, form.quality)
            else -> found.sortImagePicker(sort, recent)
        }
    }
    val recommendation = remember(browsing, allCloud, models, form, performance) {
        models.filter {
            (if (allCloud) it.route in listOf(StudioRoute.OPENROUTER, StudioRoute.GEMINI) else it.route == browsing) &&
                form.supportsQuickModel(it) &&
                form.incompatibleSettings(it).isEmpty() &&
                form.dimensionProblem(it) == null
        }.recommendImageModel(form.quality, performance)
    }
    val colours = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().testTag("studio.quick.models")) {
        if (!privateMode) {
            item {
                ModelRow(
                    "Auto",
                    "On this device",
                    Icons.Rounded.AutoAwesome,
                    form.route == null,
                    Modifier.testTag("studio.quick.auto").selectable(form.route == null, role = Role.RadioButton) {
                        if (form.route != null) onLoad(null)
                        onChange(if (form.route == null) form else form.switchRenderer(null))
                    }
                )
            }
        }
        if (!privateMode && onDiscoverCloud != null) {
            item {
                TextButton(enabled = !loading, onClick = {
                    allCloud = true
                    browsing = StudioRoute.OPENROUTER
                    refreshedOnOpen = true
                    onDiscoverCloud()
                }) { Text(if (allCloud) "Refresh cloud models" else "Browse connected cloud models") }
                TextButton(enabled = defaults.isLoaded, onClick = {
                    scope.launch {
                        StudioPreferences.update(context) { it.copy(autoRefreshImageCloud = !it.autoRefreshImageCloud) }
                    }
                }) { Text(if (defaults.autoRefreshImageCloud) "Auto-refresh cloud catalog: On" else "Auto-refresh cloud catalog: Off") }
            }
        }
        if (!privateMode && allCloud && defaults.isLoaded && onDiscoverCloud != null) {
            item(key = "cloud-suggestion") {
                TextButton(onClick = { suggestCloud = !suggestCloud }) {
                    Text(if (suggestCloud) "Close Cloud Auto" else "Cloud Auto · suggest a model")
                }
                if (suggestCloud) {
                    if (!defaults.freeOnly) {
                        OutlinedTextField(
                            value = estimateLimit,
                            onValueChange = { estimateLimit = it.take(15) },
                            label = { Text("Estimate limit in USD · 0 for free only") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text("One request for ${form.count} image(s). Estimates do not cap provider billing.", style = MaterialTheme.typography.bodySmall)
                    val choice = remember(models, form, performance, estimateLimit, defaults.freeOnly) {
                        models.filter {
                            form.supportsQuickModel(it) && form.incompatibleSettings(it).isEmpty() && form.dimensionProblem(it) == null
                        }.cloudImageChoice(
                            if (defaults.freeOnly) "0" else estimateLimit,
                            form.count,
                            maxOf(form.references.size, if (form.parent == null) 0 else 1),
                            if (form.custom) "${form.width}x${form.height}" else form.resolution,
                            form.quality,
                            performance,
                            defaults.freeOnly,
                            privateMode
                        )
                    }
                    if (loading) {
                        Text("Checking connected models…")
                    } else if (choice == null) {
                        Text("No verified match. Check the limit or verify more endpoints below.")
                    } else {
                        Text(choice.model.label, style = MaterialTheme.typography.titleSmall)
                        Text(form.chargeSummary(choice.model))
                        Text(choice.reason, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { onChange(form.copy(route = choice.model.route, key = choice.model.key)) }) {
                            Text(if (form.key == null) "Select for review" else "Replace selected model for review")
                        }
                    }
                }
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
                            allCloud = false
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
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search models") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("studio.quick.search")
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = {
                            val modes = if (privateMode) {
                                listOf("Recommended", "Name A–Z", "Resolution", "Streaming")
                            } else {
                                listOf("Recommended", "Name A–Z", "Image price", "Resolution", "Streaming", "Observed speed", "Observed cost", "Recent")
                            }
                            sort = modes[(modes.indexOf(sort) + 1) % modes.size]
                        }) {
                            Text(sort)
                        }
                        TextButton(onClick = { compatibleOnly = !compatibleOnly }) {
                            Text(if (compatibleOnly) "Compatible" else "All models")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("${choices.size} ${if (allCloud) "cloud " else ""}models", style = MaterialTheme.typography.bodySmall)
                        if (!privateMode) {
                            TextButton(onClick = { favouritesOnly = !favouritesOnly }) {
                                Text(if (favouritesOnly) "Favourites only" else "Show favourites")
                            }
                        }
                    }
                    if (route == StudioRoute.OPENROUTER &&
                        !privateMode &&
                        onLookup != null &&
                        routerModelId.matches(query.trim())
                    ) {
                        TextButton(enabled = !loading, onClick = { onLookup(query.trim()) }) {
                            Text("Verify model ID")
                        }
                    }
                    if (sort == "Observed speed") {
                        Text(
                            "Median duration · comparable completed jobs · 3 or more samples",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (sort == "Observed cost") {
                        Text(
                            "Median recorded charge · 3 or more comparable receipts · not a future quote",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (sort == "Image price") {
                        Text(
                            "Known output rate for selected resolution · unknown rates last",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (!privateMode &&
                    route == StudioRoute.OPENROUTER &&
                    !loading &&
                    recommendation != null &&
                    query.isBlank() &&
                    !favouritesOnly
                ) {
                    item {
                        val suggested = recommendation
                        ModelRow(
                            "Suggested · ${suggested.label}",
                            "Based on capabilities and available observations · select to pin",
                            Icons.Rounded.AutoAwesome,
                            form.key == suggested.key,
                            Modifier.testTag("studio.quick.recommendation").clickable(role = Role.Button) {
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    StudioPreferences.update(context) {
                                        it.copy(recentImageModels = (listOf(suggested.pickerIdentity) + it.recentImageModels).distinct().take(32))
                                    }
                                }
                                onChange(form.copy(route = suggested.route, key = suggested.key))
                            }
                        )
                    }
                }
                when {
                    loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    choices.isEmpty() -> item {
                        Text(
                            error ?: if (query.isNotBlank()) "No matching models." else "No models found. Check the model setup or references.",
                            Modifier.padding(start = 12.dp, bottom = 9.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colours.onSurfaceVariant
                        )
                    }
                    else -> {
                        if (error != null) item { Text(error, style = MaterialTheme.typography.bodySmall, color = colours.onSurfaceVariant) }
                        items(choices, key = { it.key }) { model ->
                            val compatible = form.supportsQuickModel(model) && model.unavailableReason.isBlank()
                            val verify = !privateMode && onLookup != null && model.needsEndpointVerification
                            val firstCompatible = form.select(form.available(models, privateMode))
                            val selected = compatible &&
                                (model.key == form.key || form.key == null && form.route == model.route && model == firstCompatible)
                            val hint = when (model.route) {
                                StudioRoute.HORDE -> "Public worker · Text only"
                                StudioRoute.DEVICE -> "On this device"
                                StudioRoute.GATEWAY -> "Paired Windows PC"
                                else -> listOf(model.provider, model.price).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Cloud" }
                            }
                            ModelRow(
                                model.label,
                                listOf(
                                    if (allCloud) model.route.title else "",
                                    hint,
                                    performance[model.key]?.let { "Median " + (it.medianMillis / 1000.0) + "s · " + it.samples + " jobs" }.orEmpty(),
                                    performance[model.key]?.medianCostUsd?.let {
                                        "Observed median US$" + java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
                                    }.orEmpty(),
                                    model.estimateImageCharges(form.count, 0, model.renderResolution(if (form.custom) "${form.width}x${form.height}" else form.resolution, form.quality)).outputUsd?.let {
                                        "Output from US$" + it.stripTrailingZeros().toPlainString() + " · other charges may apply"
                                    }.orEmpty(),
                                    model.imageResolutionLabel?.let { "Up to " + it }.orEmpty(),
                                    if (model.supportsStream) "Live previews" else "",
                                    if (compatible && !verify) form.dimensionProblem(model).orEmpty() else "",
                                    if (compatible && !verify) form.incompatibleSettings(model).joinToString().let { if (it.isBlank()) "" else "Review settings · $it" } else "",
                                    model.unavailableReason.ifBlank {
                                        if (compatible) model.operations.joinToString(" · ") { it.title } else "Does not support this request"
                                    }
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                if (allCloud) Icons.Outlined.Cloud else icon,
                                selected,
                                Modifier.selectable(selected, enabled = compatible || verify, role = Role.RadioButton) {
                                    if (verify) {
                                        query = model.id
                                        onLookup?.invoke(model.id)
                                        return@selectable
                                    }
                                    if (!privateMode) {
                                        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                            StudioPreferences.update(context) {
                                                it.copy(recentImageModels = (listOf(model.pickerIdentity) + it.recentImageModels).distinct().take(32))
                                            }
                                        }
                                    }
                                    onChange(form.switchRenderer(model.route, model.key))
                                }.padding(start = 12.dp),
                                favourite = if (privateMode) null else model.pickerIdentity in favourites,
                                onFavourite = {
                                    if (!privateMode) {
                                        scope.launch {
                                            StudioPreferences.update(context) {
                                                val id = model.pickerIdentity
                                                val updated = if (id in it.imageFavourites) {
                                                    it.imageFavourites - id
                                                } else {
                                                    (listOf(id) + it.imageFavourites).take(64)
                                                }
                                                it.copy(imageFavourites = updated)
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelRow(
    name: String,
    hint: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier,
    favourite: Boolean? = null,
    onFavourite: () -> Unit = {}
) {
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
            Text(hint, color = colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (favourite != null) {
            IconButton(onClick = onFavourite) {
                Icon(
                    if (favourite) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                    if (favourite) "Remove favourite" else "Add favourite",
                    tint = if (favourite) colours.primary else colours.onSurfaceVariant
                )
            }
        }
        if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = tint)
    }
}
