package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.model.WebPhotoMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.model.WebSourcePreset
import dev.chungjungsoo.gptmobile.data.model.deviceLimitReasons
import dev.chungjungsoo.gptmobile.presentation.common.DetailsSection
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import java.math.BigDecimal
import java.time.Instant
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WebSearchEditor(
    initial: WebSearchOptions,
    saved: List<WebSourcePreset>,
    destination: String,
    draft: String?,
    dismiss: () -> Unit,
    reset: (() -> Unit)? = null,
    busy: Boolean = false,
    previewLevel: IntelligenceEffort? = null,
    mergedResults: Int = 100,
    apply: (WebSearchOptions, List<WebSourcePreset>) -> Unit
) {
    // Keep draft keywords out of saved instance state and profile preferences.
    var options by remember { mutableStateOf(initial) }
    var presets by remember { mutableStateOf(saved) }
    var cost by remember { mutableStateOf(initial.maxCostMicrousd?.let { BigDecimal.valueOf(it, 6).stripTrailingZeros().toPlainString() }.orEmpty()) }
    var editQuery by remember { mutableStateOf(initial.query.isNotBlank()) }
    val searchable = options.mode == WebSearchMode.AUTO || options.mode == WebSearchMode.SEARCH
    val review = draft != null && searchable && editQuery
    val edited = options.copy(
        query = if (review) options.query else "",
        maxCostMicrousd = parseWebCost(cost),
        photoMode = if (!searchable && options.photoMode == WebPhotoMode.PHOTOS) WebPhotoMode.AUTO else options.photoMode
    ).normalized()
    val error = when {
        review && edited.query.isEmpty() -> "Enter public keywords or turn off keyword review."
        cost.isNotBlank() && edited.maxCostMicrousd == null -> "Enter a USD amount with up to six decimal places."
        else -> edited.validationError()
    }
    FadingAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (draft == null) "Profile web defaults" else "Web for this message") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(destination, style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WebSearchMode.entries.forEach { mode ->
                        FilterChip(options.mode == mode, { options = options.copy(mode = mode) }, { Text(mode.title) })
                    }
                }
                Text(
                    when (options.mode) {
                        WebSearchMode.AUTO -> "Search when useful, within your permissions."
                        WebSearchMode.SEARCH -> "Request a search using approved engines."
                        WebSearchMode.LINKS_ONLY -> "Read only web links included in the message. Search is off."
                        WebSearchMode.OFF -> "Skip web searches and page reads."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (searchable) {
                    Text("Free photo search", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WebPhotoMode.entries.filter { draft != null || it != WebPhotoMode.PHOTOS }.forEach { mode ->
                            FilterChip(options.photoMode == mode, { options = options.copy(photoMode = mode) }, { Text(mode.title) })
                        }
                    }
                    Text(
                        when (options.photoMode) {
                            WebPhotoMode.AUTO -> "Show galleries for requests such as “Show me pictures of France”."
                            WebPhotoMode.PHOTOS -> "Use this topic to find pictures with free public sources. No API key or paid fallback."
                            WebPhotoMode.OFF -> "Skip photo galleries."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (draft != null && searchable) {
                    WebToggle("Review public keywords", editQuery) {
                        editQuery = it
                        if (it && options.query.isBlank()) options = options.copy(query = publicQuerySuggestion(draft))
                    }
                    if (editQuery) {
                        WebField("Search keywords", options.query) { options = options.copy(query = it) }
                        TextButton(onClick = { options = options.copy(query = publicQuerySuggestion(options.query)) }) { Text("Remove likely private details") }
                        val reviewHint = if (options.photoMode == WebPhotoMode.PHOTOS) {
                            "Only the approved keywords go to photo search. This search does not call a chat model."
                        } else {
                            "Check names, paths and account details before applying. For a regular web answer, your chat model receives your full message."
                        }
                        Text(reviewHint, style = MaterialTheme.typography.bodySmall)
                    }
                    if (options.avoidEngines.isNotEmpty()) {
                        Text("Skipping ${options.avoidEngines.joinToString()}")
                        TextButton(onClick = { options = options.copy(avoidEngines = emptyList()) }) { Text("Allow previous engines") }
                    }
                }
                if (error == null) WebLimitNotice(edited, draft, previewLevel, mergedResults)
                DetailsSection("Language and region") {
                    val device = LocalLocale.current.platformLocale.toLanguageTag()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("", device, "en-CA", "fr-CA", "pt-PT", "pt-BR").distinct().forEach { tag ->
                            val label = when (tag) {
                                "" -> "Default"
                                device -> "Device ($device)"
                                else -> tag
                            }
                            FilterChip(options.languageTag == tag, { options = options.copy(languageTag = tag) }, { Text(label) })
                        }
                    }
                    WebField("Language tag", options.languageTag) { options = options.copy(languageTag = it) }
                    Text("DuckDuckGo and Brave use this preference on Android. Other providers may ignore it.", style = MaterialTheme.typography.bodySmall)
                }
                DetailsSection("Sites and saved lists") {
                    WebSitesEditor(options, presets, draft == null, { options = it }, { presets = it })
                }
                DetailsSection("Publication dates") {
                    Text("Inclusive dates in YYYY-MM-DD format. Leave either end blank for no limit.", style = MaterialTheme.typography.bodySmall)
                    if (draft != null && searchable) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for ((days, label) in listOf(1 to "Today", 7 to "7 days", 30 to "30 days", 90 to "90 days", 0 to "Any date")) {
                                val window = options.recentDates(days, Instant.now())
                                FilterChip(
                                    selected = window != null && options == window,
                                    onClick = { options.recentDates(days, Instant.now())?.let { options = it } },
                                    label = { Text(label) },
                                    enabled = window != null
                                )
                            }
                        }
                        Text("Ranges include today in your selected time zone and exclude undated results. You can adjust both below.", style = MaterialTheme.typography.bodySmall)
                    }
                    WebField("Start date", options.startDate) { options = options.copy(startDate = it) }
                    WebField("End date", options.endDate) { options = options.copy(endDate = it) }
                    WebField("Time zone", options.zoneId) { options = options.copy(zoneId = it) }
                    WebToggle("Include undated results", options.includeUndated) { options = options.copy(includeUndated = it) }
                }
                DetailsSection("Data, battery and Gateway cost") {
                    Text("Limit web requests when using these settings", style = MaterialTheme.typography.bodySmall)
                    WebToggle("Mobile data", options.narrowMobile) { options = options.copy(narrowMobile = it) }
                    WebToggle("Metered Wi-Fi", options.narrowMetered) { options = options.copy(narrowMetered = it) }
                    WebToggle("Battery saver", options.narrowBattery) { options = options.copy(narrowBattery = it) }
                    WebField("Gateway limit (USD)", cost) { cost = it }
                    Text("Leave blank to use Gateway defaults. This limit covers managed web requests only.", style = MaterialTheme.typography.bodySmall)
                }
                if (reset != null) TextButton(onClick = reset, enabled = !busy) { Text("Use profile defaults") }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = error == null && !busy,
                onClick = { apply(if (draft == null) edited.forProfile() else edited, presets) }
            ) { Text(if (draft == null) "Save profile" else "Apply once") }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebSitesEditor(
    options: WebSearchOptions,
    presets: List<WebSourcePreset>,
    canSave: Boolean,
    change: (WebSearchOptions) -> Unit,
    changePresets: (List<WebSourcePreset>) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var sites by remember { mutableStateOf((options.includeDomains + options.excludeDomains).joinToString(", ")) }
    var exclude by remember { mutableStateOf(options.excludeDomains.isNotEmpty()) }
    val domains = sites.split(',', ' ', '\n', '\t').filter { it.isNotBlank() }
    val selection = WebSourcePreset(name.trim(), domains, exclude)
    val normalized = selection.applyTo(WebSearchOptions()).normalized()
    val previous = presets.filterNot { it.name.equals(selection.name, ignoreCase = true) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (WebSourcePreset.examples + presets).forEach { preset ->
            FilterChip(
                selected = preset.domains == domains && exclude == preset.exclude,
                onClick = {
                    sites = preset.domains.joinToString(", ")
                    exclude = preset.exclude
                    name = if (preset in presets) preset.name else ""
                    change(preset.applyTo(options))
                },
                label = { Text(preset.name) }
            )
        }
    }
    WebField("Sites, separated by commas", sites) {
        sites = it
        change(selection.copy(domains = it.split(',', ' ', '\n', '\t').filter { part -> part.isNotBlank() }).applyTo(options))
    }
    WebToggle("Exclude listed sites", exclude) {
        exclude = it
        change(selection.copy(exclude = it).applyTo(options))
    }
    TextButton(onClick = {
        sites = ""
        name = ""
        change(options.copy(includeDomains = emptyList(), excludeDomains = emptyList()))
    }) { Text("Clear site filter") }
    if (canSave) {
        WebField("List name", name) { name = it.take(40) }
        val replace = previous.size < presets.size
        TextButton(
            onClick = { changePresets(previous + selection.copy(domains = normalized.includeDomains + normalized.excludeDomains)) },
            enabled = selection.name.isNotBlank() && domains.isNotEmpty() && previous.size < 20 && normalized.validationError() == null
        ) { Text(if (replace) "Replace list" else "Add list") }
        if (replace) TextButton(onClick = { changePresets(previous) }) { Text("Remove list") }
        Text("You can keep 20 lists. Save the profile to keep changes.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun WebLimitNotice(options: WebSearchOptions, draft: String?, level: IntelligenceEffort?, mergedResults: Int) {
    if (options.mode == WebSearchMode.OFF) return
    val context = LocalContext.current
    val reasons by produceState(emptyList<String>(), context, options.narrowMobile, options.narrowMetered, options.narrowBattery) {
        if (options.narrowMobile || options.narrowMetered || options.narrowBattery) {
            while (true) {
                value = options.deviceLimitReasons(context)
                delay(3_000)
            }
        } else {
            value = emptyList()
        }
    }
    if (reasons.isNotEmpty()) {
        Text("Reduced usage · ${reasons.joinToString()}", style = MaterialTheme.typography.bodySmall)
    }
    if (draft == null && reasons.isNotEmpty()) {
        Text("Up to 4 page reads and 2 workers. Android also limits search to 4 attempts and 12 results.", style = MaterialTheme.typography.bodySmall)
    }
    if (level == null || draft == null) return
    val conserving = reasons.isNotEmpty()
    val limits = remember(options, draft, level, mergedResults, conserving) {
        options.messageLimits(draft, level, mergedResults, conserving)
    }
    if (options.photoMode == WebPhotoMode.PHOTOS) {
        val topics = remember(draft, options.query, level, conserving) {
            if (options.query.isNotBlank()) {
                dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan.approved(options.query)
            } else {
                dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan.topics(draft, level, explicit = true, conserve = conserving)
            }
        }
        val summary = when {
            limits.searches == 0 -> "This message excludes web searches."
            !options.includeUndated -> "Allow undated results for photo search."
            topics.isEmpty() -> "Enter a short, public subject to find photos."
            else -> {
                val count = minOf(limits.results, if (topics.singleOrNull()?.single == true) 1 else 4 * topics.size)
                "Up to $count " + (if (count == 1) "photo" else "photos") + " · " + topics.take(count).joinToString(" · ") { it.title }
            }
        }
        Text(summary, style = MaterialTheme.typography.bodySmall)
        return
    }
    if (limits.providedLinks == 0) {
        Text("Add a link that matches your site filters before sending.", color = MaterialTheme.colorScheme.primary)
    } else if (limits.searches == 0 && limits.pages == 0) {
        Text("This message excludes web search and page reads.", style = MaterialTheme.typography.bodySmall)
    } else {
        DetailsSection("Search limits · ${level.title}") {
            val discovery = if (limits.searches == 0) {
                "Search is off"
            } else {
                "${limits.searches} attempts · ${limits.results} results per search"
            }
            Text("Android · $discovery", style = MaterialTheme.typography.bodyMedium)
            if (limits.pages > 0) {
                Text("Page reads · ${limits.pages} total · ${limits.parallelReads} at once", style = MaterialTheme.typography.bodySmall)
                Text("If using a managed Gateway crawl · ${limits.gatewayPages} pages · depth ${limits.gatewayDepth}", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Search results only. Page reads are off.", style = MaterialTheme.typography.bodySmall)
            }
            Text("These are upper limits. Permissions, host support and available time can reduce them.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun WebToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun WebField(label: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) })
}
