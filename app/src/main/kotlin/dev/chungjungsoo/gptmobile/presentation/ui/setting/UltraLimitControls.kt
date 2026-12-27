package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import kotlin.math.roundToInt

@Composable
internal fun UltraLimitControls(
    config: ModelDelegationSettings,
    enabled: Boolean,
    onChange: ((ModelDelegationSettings) -> ModelDelegationSettings) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        LimitLine("Parallel specialists") {
            Row(
                Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    enabled = enabled && config.maxConcurrentDelegates > 1,
                    onClick = { onChange { it.copy(maxConcurrentDelegates = (it.maxConcurrentDelegates - 1).coerceIn(1, 4)) } }
                ) { Icon(Icons.Rounded.Remove, "Decrease parallel specialists") }
                Text(
                    config.maxConcurrentDelegates.toString(),
                    Modifier.padding(horizontal = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium
                )
                IconButton(
                    enabled = enabled && config.maxConcurrentDelegates < 4,
                    onClick = { onChange { it.copy(maxConcurrentDelegates = (it.maxConcurrentDelegates + 1).coerceIn(1, 4)) } }
                ) { Icon(Icons.Rounded.Add, "Increase parallel specialists") }
            }
        }
        NumberSetting("Preparation time", config.preparationTimeoutSeconds, 30..3600, 30, enabled, stringResource(R.string.v0950_text_9ca1ae9b7d), LimitUnit.SECONDS) { value ->
            onChange { it.copy(preparationTimeoutSeconds = value) }
        }
        val calls = if (config.maxLocalModelCalls == 1) "1 call" else "${config.maxLocalModelCalls} calls"
        UltraSectionRow(
            title = "More limits",
            summary = "$calls · ${config.maxOutputTokens} tokens per generation",
            expanded = expanded,
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("delegation_advanced")
        )
        val teamCalls = if (config.reviewerEnabled) 3 else 2
        if (config.enabled && (config.effectiveLocalModelCalls() < teamCalls || config.maxOutputTokens < 128)) {
            Text(
                "Profile teams need at least $teamCalls calls and 128 output tokens per call. Check Calls and tokens.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (expanded) {
            LimitGroup("Search and pages") {
                UltraNumberRow("Search queries", config.maxSearchQueries, 1..20, 1, enabled) { value -> onChange { it.copy(maxSearchQueries = value) } }
                UltraNumberRow("Results per search engine", config.searchResultsPerEngine, 1..10, 1, enabled) { value -> onChange { it.copy(searchResultsPerEngine = value) } }
                UltraNumberRow("Pages to read", config.maxPages, 0..32, 1, enabled) { value -> onChange { it.copy(maxPages = value) } }
                UltraNumberRow("Crawl depth", config.crawlDepth, 0..8, 1, enabled) { value -> onChange { it.copy(crawlDepth = value) } }
                UltraNumberRow("Parallel page requests", config.pageFetchConcurrency, 1..16, 1, enabled) { value -> onChange { it.copy(pageFetchConcurrency = value) } }
                UltraNumberRow("Characters per page", config.maxPageCharacters, 1000..96000, 1000, enabled) { value -> onChange { it.copy(maxPageCharacters = value) } }
            }
            LimitGroup("Calls and tokens") {
                UltraNumberRow("Specialist calls per turn", config.maxLocalModelCalls, 1..48, 1, enabled, stringResource(R.string.v0950_text_da8ff75cb9)) { value -> onChange { it.copy(maxLocalModelCalls = value) } }
                UltraNumberRow("Research requests per turn", config.maxCallsPerTurn, 1..16, 1, enabled) { value -> onChange { it.copy(maxCallsPerTurn = value) } }
                UltraNumberRow("Output tokens per call", config.maxOutputTokens, 64..4096, 64, enabled, stringResource(R.string.v0950_text_bf4ee490da)) { value -> onChange { it.copy(maxOutputTokens = value) } }
                UltraNumberRow("Brief tokens", config.handoffTokens, 128..8192, 128, enabled, stringResource(R.string.v0950_text_be21cb5e04)) { value -> onChange { it.copy(handoffTokens = value) } }
                UltraNumberRow("Input characters per step", config.maxInputCharacters, 1000..64000, 500, enabled, "Limits delegated tasks and research excerpts. The token limit also applies to specialist prompts.") { value -> onChange { it.copy(maxInputCharacters = value) } }
                NumberSetting(
                    "Input tokens per specialist",
                    config.maxInputTokensPerDelegate,
                    1000..12000,
                    500,
                    enabled,
                    "Includes the prompt and tool definitions.",
                    LimitUnit.COUNT,
                    impact = { next ->
                        when {
                            next < config.retryChunkSizeTokens -> "Chunk and retry sizes will also drop to $next tokens."
                            next < config.chunkSizeTokens -> "Chunk size will also drop to $next tokens."
                            else -> null
                        }
                    }
                ) { value -> onChange { it.copy(maxInputTokensPerDelegate = value) } }
                // Use the same dependent ceilings as normalized() so entered values survive a save.
                val chunkLimit = config.maxInputTokensPerDelegate.coerceIn(1000, 12000)
                NumberSetting(
                    "Tokens per chunk",
                    config.chunkSizeTokens,
                    1000..chunkLimit,
                    500,
                    enabled,
                    "Limited by input tokens per specialist.",
                    LimitUnit.COUNT,
                    impact = { next -> if (next < config.retryChunkSizeTokens) "Retry size will also drop to $next tokens." else null }
                ) { value -> onChange { it.copy(chunkSizeTokens = value) } }
                UltraNumberRow("Tokens per retry chunk", config.retryChunkSizeTokens, 500..config.chunkSizeTokens.coerceIn(1000, chunkLimit), 250, enabled, "A retry can use at most the current chunk size.") { value -> onChange { it.copy(retryChunkSizeTokens = value) } }
                UltraNumberRow("Tool result threshold in characters", config.compactionThresholdCharacters, 256..48000, 256, enabled, "When tool result compression is on, smaller results pass through unchanged. Profile teams skip this compression.") { value -> onChange { it.copy(compactionThresholdCharacters = value) } }
            }
            LimitGroup("Timeouts") {
                NumberSetting("Research timeout", config.timeoutSeconds, 5..300, 5, enabled, "Limits individual research steps. Preparation time covers the whole turn, including review.", LimitUnit.SECONDS) { value -> onChange { it.copy(timeoutSeconds = value) } }
                NumberSetting("First response", config.timeToFirstTokenTimeoutSeconds, 5..90, 5, enabled, stringResource(R.string.v0950_text_b57abf784e), LimitUnit.SECONDS) { value -> onChange { it.copy(timeToFirstTokenTimeoutSeconds = value) } }
                NumberSetting("Idle time", config.idleTokenTimeoutSeconds, 5..90, 5, enabled, stringResource(R.string.v0950_text_f47f1e86b9), LimitUnit.SECONDS) { value -> onChange { it.copy(idleTokenTimeoutSeconds = value) } }
                NumberSetting("Runtime per specialist", config.maxDelegateRuntimeSeconds, 30..120, 5, enabled, stringResource(R.string.v0950_text_94f050b3fc), LimitUnit.SECONDS) { value -> onChange { it.copy(maxDelegateRuntimeSeconds = value) } }
            }
            LimitGroup("Retries and battery") {
                UltraNumberRow("Retries per specialist", config.localRetryLimit, 0..10, 1, enabled, "Retries share the preparation deadline. Profile teams skip retries, and some failures stop immediately.") { value -> onChange { it.copy(localRetryLimit = value) } }
                UltraNumberRow("Discarded local tokens per turn", config.maxWastedLocalTokensPerTurn, 1000..64000, 1000, enabled, stringResource(R.string.v0950_text_6f05522f67)) { value -> onChange { it.copy(maxWastedLocalTokensPerTurn = value) } }
                NumberSetting("Low battery threshold", config.lowBatteryThresholdPercent, 0..50, 1, enabled, "Pause intensive local research at or below this level.", LimitUnit.PERCENT) { value -> onChange { it.copy(lowBatteryThresholdPercent = value) } }
            }
        }
    }
}

@Composable
private fun LimitGroup(title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    UltraSectionRow(title, "", open, { open = !open })
    if (open) Column(Modifier.padding(start = 12.dp)) { content() }
}

@Composable
private fun LimitLine(label: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit) {
    val line = modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(line.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            trailing()
        }
    } else {
        Row(line, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            trailing()
        }
    }
}

private enum class LimitUnit(val field: String) {
    COUNT("Value"),
    SECONDS("Seconds"),
    PERCENT("Percent");

    fun display(value: Int): String = when (this) {
        COUNT -> value.toString()
        PERCENT -> "$value%"
        SECONDS -> when {
            value < 60 -> "$value s"
            value % 60 == 0 -> "${value / 60} min"
            else -> "${value / 60} min ${value % 60} s"
        }
    }
}

@Composable
internal fun UltraNumberRow(label: String, value: Int, range: IntRange, step: Int, enabled: Boolean, hint: String? = null, save: (Int) -> Unit) {
    NumberSetting(label, value, range, step, enabled, hint, LimitUnit.COUNT, save = save)
}

@Composable
private fun NumberSetting(label: String, value: Int, range: IntRange, step: Int, enabled: Boolean, hint: String?, unit: LimitUnit, impact: ((Int) -> String?)? = null, save: (Int) -> Unit) {
    // Typed and dragged values share one draft. Only the slider rounds to a step.
    var draft by rememberSaveable(label, value, range) { mutableStateOf<String?>(null) }
    val colors = MaterialTheme.colorScheme
    LimitLine(label, Modifier.clickable(enabled = enabled, role = Role.Button) { draft = value.toString() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(unit.display(value), style = MaterialTheme.typography.titleSmall, color = if (enabled) colors.primary else colors.onSurfaceVariant)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
    val input = draft ?: return
    val valid = input.toIntOrNull()?.takeIf { it in range }
    FadingAlertDialog(
        onDismissRequest = { draft = null },
        // Keep the editor width stable as the field, helper text and slider remeasure.
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(0.91f),
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().testTag("ultra_number_input"),
                    label = { Text(unit.field) },
                    supportingText = { Text(if (valid == null) "Enter a whole number from ${range.first} to ${range.last}" else "${range.first}–${range.last}") },
                    isError = valid == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = enabled,
                    singleLine = true
                )
                val span = range.last - range.first
                if (span == 1) {
                    // A slider with only two positions is continuous in Material, so offer both values directly.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        range.forEach { option ->
                            TextButton(enabled = enabled && option != valid, onClick = { draft = option.toString() }) {
                                Text(unit.display(option))
                            }
                        }
                    }
                } else if (span > 1) {
                    val current = valid ?: value.coerceIn(range)
                    Slider(
                        value = current.toFloat(),
                        onValueChange = { position -> draft = position.roundToInt().coerceIn(range).toString() },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        // Native ticks keep keys and accessibility actions in sync. Spread partial steps
                        // evenly so custom chunk ceilings remain reachable in both directions.
                        steps = maxOf(1, (span - 1) / step),
                        enabled = enabled,
                        modifier = Modifier.semantics {
                            contentDescription = label
                            stateDescription = unit.display(current)
                        }
                    )
                }
                val change = if (valid != null && valid != value) impact?.invoke(valid) else null
                if (change != null) {
                    Text(
                        change,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary
                    )
                } else {
                    hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && valid != null && valid != value,
                modifier = Modifier.testTag("ultra_number_set"),
                onClick = {
                    if (valid != null && valid != value && enabled) {
                        save(valid)
                        draft = null
                    }
                }
            ) { Text(stringResource(R.string.v0950_set_b6f6f)) }
        },
        dismissButton = {
            TextButton(onClick = { draft = null }, modifier = Modifier.testTag("ultra_number_cancel")) {
                Text(stringResource(R.string.v0950_cancel_19766))
            }
        }
    )
}
