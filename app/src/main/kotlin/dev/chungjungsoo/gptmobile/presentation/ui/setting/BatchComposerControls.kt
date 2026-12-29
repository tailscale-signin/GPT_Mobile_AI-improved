package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class BatchWorkspaceTab(val title: String, val tag: String) {
    CREATE("Create", "batch_create"),
    RUNS("Jobs", "batch_jobs"),
    RESULTS("Results", "batch_results")
}

@Composable
internal fun BatchWorkspaceTabs(current: BatchWorkspaceTab, active: Int, enabled: Boolean = true, open: (BatchWorkspaceTab) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(BatchWorkspaceTab.CREATE, BatchWorkspaceTab.RUNS).forEach { item ->
            val selected = item == current || item == BatchWorkspaceTab.RUNS && current == BatchWorkspaceTab.RESULTS
            val label = if (item == BatchWorkspaceTab.RUNS && active > 0) "Jobs · $active" else item.title
            Tab(
                selected = selected,
                enabled = enabled,
                onClick = { if (!selected) open(item) },
                modifier = Modifier.weight(1f).testTag(item.tag)
            ) {
                Text(
                    label,
                    Modifier.padding(vertical = 14.dp),
                    color = when {
                        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
                        selected -> scheme.primary
                        else -> scheme.onSurfaceVariant
                    },
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                )
                HorizontalDivider(thickness = if (selected) 3.dp else 1.dp, color = if (selected) batchAccent() else scheme.outlineVariant)
            }
        }
        if (current != BatchWorkspaceTab.CREATE) {
            val filtered = current == BatchWorkspaceTab.RESULTS
            IconToggleButton(
                checked = filtered,
                enabled = enabled,
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = scheme.secondaryContainer,
                    checkedContentColor = scheme.onSecondaryContainer
                ),
                onCheckedChange = { open(if (it) BatchWorkspaceTab.RESULTS else BatchWorkspaceTab.RUNS) },
                modifier = Modifier.size(48.dp).testTag("batch_results").semantics {
                    stateDescription = if (filtered) "Only jobs with results" else "All jobs"
                }
            ) {
                Icon(Icons.Rounded.FilterList, "Filter jobs with results")
            }
        }
    }
}

@Composable
internal fun BatchNameDialog(initial: String, close: () -> Unit, save: (String) -> Unit) {
    var name by remember(initial) { mutableStateOf(initial) }
    FadingAlertDialog(
        onDismissRequest = close,
        title = { Text("Name this run") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 80) name = it },
                label = { Text("Run name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("batch_name")
            )
        },
        confirmButton = { TextButton(onClick = { save(name.trim()) }, enabled = name.isNotBlank()) { Text("Save name") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}

@Composable
internal fun BatchPromptLine(index: Int, row: String, issue: String?, enabled: Boolean, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(16.dp))
            .background(if (issue == null) scheme.surfaceContainerLow else scheme.errorContainer.copy(alpha = .35f))
            .testTag("batch_prompt_${index + 1}")
            .clickable(enabled = enabled, onClickLabel = "Edit prompt ${index + 1}", onClick = open)
            .heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text((index + 1).toString().padStart(2, '0'), color = batchAccent(), fontWeight = FontWeight.Bold)
        Column(Modifier.weight(1f)) {
            Text(
                batchPromptText(row).ifBlank { "Blank line · skipped" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = scheme.onSurface
            )
            if (issue != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Rounded.WarningAmber, null, Modifier.size(16.dp), tint = scheme.error)
                    Text(issue, style = MaterialTheme.typography.labelMedium, color = scheme.error)
                }
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant)
    }
}

internal class BatchOffers(val standard: BatchModeModel?, val discounted: BatchModeModel?, val unchecked: Boolean = false) {
    fun forRoute(route: BatchExecution): BatchModeModel? = if (route == BatchExecution.PRIVATE) standard else discounted
}

/** Compare exactly the two catalog variants of one model. Free offers are a distinct variant. */
internal fun matchingBatchOffers(modelId: String?, standard: List<BatchModeModel>, discounted: List<BatchModeModel>): BatchOffers {
    val base = modelId?.removeSuffix(":batch") ?: return BatchOffers(null, null)
    return BatchOffers(standard.singleOrNull { it.id == base }, discounted.singleOrNull { it.id == "$base:batch" })
}

private fun BigDecimal.displayCost(): String = "USD " + setScale(6, RoundingMode.UP).stripTrailingZeros().toPlainString()

@Composable
internal fun BatchCostBar(
    prompts: String,
    model: BatchModeModel,
    tokens: Int,
    offers: BatchOffers,
    needsRefresh: Boolean,
    save: (Int) -> Unit
) {
    var compare by remember(model, prompts, needsRefresh) { mutableStateOf(false) }
    val amount = remember(prompts, model, tokens) { batchForecastAmount(prompts, model, tokens) }
    Row(
        Modifier.fillMaxWidth().testTag("batch_compare_prices").clickable(enabled = !needsRefresh) { compare = true }
            .heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text("Estimated cost", fontWeight = FontWeight.SemiBold)
            Text("$tokens output tokens each · Compare", style = MaterialTheme.typography.bodySmall, color = batchAccent())
        }
        Text(if (needsRefresh) "Refresh" else amount?.displayCost() ?: "—", fontWeight = FontWeight.Bold)
        Icon(Icons.Rounded.ChevronRight, null)
    }
    if (compare) {
        BatchCostComparison(prompts, offers, tokens, { compare = false }) {
            save(it)
            compare = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchCostComparison(prompts: String, offers: BatchOffers, tokens: Int, close: () -> Unit, save: (Int) -> Unit) {
    var output by remember(tokens) { mutableStateOf(tokens.toString()) }
    val value = output.toIntOrNull()?.takeIf { it in 1..1_000_000 }
    val standard = remember(prompts, offers.standard, value) { offers.standard?.let { batchForecastAmount(prompts, it, value ?: 0) } }
    val discounted = remember(prompts, offers.discounted, value) { offers.discounted?.let { batchForecastAmount(prompts, it, value ?: 0) } }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Compare costs", style = MaterialTheme.typography.headlineSmall)
            Text((offers.standard ?: offers.discounted)?.title.orEmpty(), fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf(256, 512, 1024, 2048).forEach { amount ->
                    TextButton(onClick = { output = amount.toString() }) { Text(amount.toString()) }
                }
            }
            OutlinedTextField(
                output,
                { if (it.length <= 7 && it.all { digit -> digit.isDigit() }) output = it },
                label = { Text("Expected output tokens per prompt") },
                modifier = Modifier.fillMaxWidth().testTag("batch_expected_tokens"),
                singleLine = true,
                isError = value == null
            )
            if (value != null) {
                Text("Private · " + (standard?.displayCost() ?: "Unavailable"))
                val rate = discounted?.displayCost() ?: if (offers.unchecked) "Choose Discounted to check rates" else "Unavailable"
                Text("Discounted · $rate")
                if (standard != null && discounted != null) {
                    val delta = standard - discounted
                    Text(
                        when (delta.signum()) {
                            1 -> "Discounted costs about ${delta.displayCost()} less."
                            -1 -> "Private costs about ${delta.abs().displayCost()} less."
                            else -> "Both estimates are equal."
                        },
                        color = batchAccent(),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text("Both routes use the same prompts and output estimate. Rates are per million tokens. Actual usage determines your bill. This does not set a spending limit.")
            Button(onClick = { value?.let(save) }, enabled = value != null, modifier = Modifier.fillMaxWidth().testTag("batch_use_tokens")) {
                Text("Use estimate")
            }
            TextButton(onClick = close) { Text("Cancel") }
        }
    }
}

internal class PendingBatchDraft(
    val text: String,
    val model: BatchModeModel?,
    val level: Int,
    val privateOnly: Boolean = false,
    val rowSources: Map<String, String> = emptyMap()
) {
    fun fits(): Boolean = text.length <= BATCH_MODE_MAX_CHARS && text.lineSequence().count { it.isNotBlank() } in 1..MAX_BATCH_DRAFT_ROWS
}

internal fun appendBatchRows(text: String, additional: String): String = when {
    text.isBlank() -> additional
    text.endsWith('\n') -> text + additional
    else -> "$text\n$additional"
}

internal fun PendingBatchDraft.appendTo(current: BatchPreset): PendingBatchDraft {
    val combined = appendBatchRows(current.text, text)
    val offset = combined.substring(0, combined.length - text.length).count { it == '\n' }
    val shifted = rowSources.mapNotNull { (key, source) ->
        val line = key.removePrefix("row-").toIntOrNull() ?: return@mapNotNull null
        "row-${offset + line}" to source
    }.toMap()
    val retained = if (current.text.isBlank()) emptyMap() else current.rowSources
    return PendingBatchDraft(combined, null, current.effort.ordinal, privateOnly, retained + shifted)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchDraftChoice(
    current: BatchPreset,
    incoming: PendingBatchDraft,
    busy: Boolean,
    dismiss: () -> Unit,
    apply: (PendingBatchDraft, Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val shelf = rememberShelf()
    var writing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    val canChange = !busy && !writing
    val fits = incoming.fits()
    val merged = remember(current, incoming) { incoming.appendTo(current) }
    ModalBottomSheet(onDismissRequest = { if (!writing) dismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Review prompts", style = MaterialTheme.typography.headlineSmall)
            val count = incoming.text.lineSequence().count { it.isNotBlank() }
            Text("$count prompts · ${batchEffort(incoming.level).title} · ${incoming.model?.title ?: "Current model"}")
            Text(
                batchPromptText(incoming.text.take(4096)),
                Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)
            )
            if (incoming.text.length > 4096) Text("Preview shows the first 4,096 characters.")
            if (incoming.rowSources.isNotEmpty()) {
                Text("Research references · ${incoming.rowSources.size}", style = MaterialTheme.typography.bodySmall, color = batchAccent())
            }
            if (incoming.privateOnly) Text("The new submission starts in Private Batch at standard rates.")
            if (current.text.isNotBlank()) {
                Button(onClick = { apply(merged, false) }, enabled = canChange && merged.fits(), modifier = Modifier.fillMaxWidth().testTag("batch_append")) {
                    Text("Append to current draft")
                }
                if (!merged.fits()) Text("Together these prompts exceed 1,000 requests or 65,536 characters.")
                Text("New draft saves your current list in the encrypted library and starts a separate Private Batch.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = {
                        writing = true
                        failure = false
                        scope.launch {
                            try {
                                shelf.save(current)
                                apply(incoming, true)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failure = true
                            } finally {
                                writing = false
                            }
                        }
                    },
                    enabled = canChange && fits,
                    modifier = Modifier.fillMaxWidth().testTag("batch_new_draft")
                ) { Text(if (writing) "Saving…" else "New draft") }
                if (failure) Text("Couldn’t save this draft. Check storage and the 24-item library limit.", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { apply(incoming, false) }, enabled = canChange && fits, modifier = Modifier.testTag("batch_replace")) {
                    Text("Replace draft")
                }
            } else {
                Button(onClick = { apply(incoming, false) }, enabled = canChange && fits, modifier = Modifier.fillMaxWidth()) { Text("Use prompts") }
            }
            TextButton(onClick = dismiss, enabled = !writing) { Text("Cancel") }
        }
    }
}
