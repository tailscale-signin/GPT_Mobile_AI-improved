package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.openrouter.BATCH_MODE_MAX_CHARS
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeReview
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_JOBS
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.data.openrouter.batchPriceLifetimeMs
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import dev.chungjungsoo.gptmobile.data.openrouter.executionBlock
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState

private class PendingBatchDraft(val text: String, val model: BatchModeModel?, val level: Int)

@Composable
internal fun BatchModeComposer(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    hasDraft: Boolean,
    editConnection: () -> Unit,
    reviewRouting: () -> Unit
) {
    val features by vm.batchFeatures.collectAsStateWithLifecycle(initialValue = null)
    val prompts by vm.batchText.collectAsStateWithLifecycle()
    val revision = state.revision ?: return
    val execution = state.batchExecution
    val connectionBlock = remember(state.settings, execution) { executionBlock(state.settings, execution) }
    val prerequisite = when {
        features == null -> "Checking plugin settings…"
        features?.openRouterBatchProcessing != true -> "Turn on Batch Mode in Plugins & Tools to submit new jobs."
        features?.spendBudget?.enforced == true -> "Batch cannot enforce your app spending limits. Use a regular chat."
        hasDraft -> "Save or discard changes to your OpenRouter connection first."
        state.stale || state.snapshot?.expired != false -> "Validate your OpenRouter key again."
        else -> null
    }
    val blocked = prerequisite ?: connectionBlock?.message
    val models = remember(state.catalog, execution) { batchModeModels(state.catalog, execution) }
    var selectedId by rememberSaveable(revision) { mutableStateOf<String?>(null) }
    val selected = models.firstOrNull { it.id == selectedId }
    var picker by rememberSaveable(revision) { mutableStateOf(false) }
    var expired by remember(revision, state.catalogAt) { mutableStateOf(batchPriceLifetimeMs(state.catalogAt) == 0L) }
    LaunchedEffect(revision, state.catalogAt) {
        kotlinx.coroutines.delay(batchPriceLifetimeMs(state.catalogAt))
        expired = true
    }
    val needsRefresh = expired || state.catalogError || batchPriceLifetimeMs(state.catalogAt) == 0L
    var reviewing by remember(revision, execution, state.settings.revision, selected, prompts, state.catalogAt, needsRefresh, blocked) { mutableStateOf(false) }
    var jobs by rememberSaveable(revision) { mutableStateOf(false) }
    var level by rememberSaveable(revision) { mutableStateOf(2) }
    val effectiveLevel = level.coerceIn(0, if (features?.ultraIntelligenceEnabled == true) 5 else 4)
    var editor by remember(revision, prompts, state.batchLoading) { mutableStateOf<Int?>(null) }
    var overflow by remember { mutableStateOf(false) }
    var replacement by remember(revision, prompts) { mutableStateOf<PendingBatchDraft?>(null) }
    val rows = remember(prompts) { if (prompts.isEmpty()) emptyList() else prompts.lines() }
    val count = rows.count { it.isNotBlank() }
    val limit = state.settings.batchSize.coerceIn(1, 1000)
    val parts = (count + limit - 1) / limit
    val active = state.batches.count { !it.finished }
    val allowed = blocked == null && state.canSubmitBatch && selected != null && !overflow && count in 1..MAX_BATCH_DRAFT_ROWS && parts <= MAX_BATCH_JOBS
    val scroll = rememberLazyListState()
    val accent = batchAccent()
    val haptic = LocalHapticFeedback.current
    fun replace(next: String): Boolean {
        overflow = next.length > BATCH_MODE_MAX_CHARS || next.lineSequence().count { it.isNotBlank() } > MAX_BATCH_DRAFT_ROWS
        if (overflow || !vm.editBatchText(next, prompts, revision)) return false
        jobs = false
        return true
    }
    fun accept(next: PendingBatchDraft) {
        if (replace(next.text)) {
            next.model?.let { requested -> selectedId = models.singleOrNull { it.id == requested.id }?.id }
            level = batchEffort(next.level).availableWhen(features?.ultraIntelligenceEnabled == true).ordinal
        }
    }
    fun propose(next: PendingBatchDraft) {
        if (prompts.isNotBlank() && (next.text != prompts || next.model != null && next.model != selected || next.level != effectiveLevel)) {
            replacement = next
        } else {
            accept(next)
        }
    }
    val stage: (String) -> Unit = { propose(PendingBatchDraft(it, null, effectiveLevel)) }
    val options: @Composable () -> Unit = {
        BatchPanel {
            BatchExecutionSelector(execution, !state.batchLoading) { next ->
                if (next != execution) {
                    vm.selectBatchExecution(next)
                    selectedId = null
                    picker = false
                    reviewing = false
                }
            }
        }
    }
    LaunchedEffect(revision, blocked) {
        if (blocked == null && needsRefresh) vm.refreshCatalog()
    }
    if (picker && !jobs && blocked == null) {
        BatchModelPicker(models, selectedId, { picker = false }) { model ->
            selectedId = model.id
            picker = false
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            listOf("Create", if (active == 0) "Jobs" else "Jobs  ·  $active").forEachIndexed { index, label ->
                val current = jobs == (index == 1)
                Tab(
                    selected = current,
                    onClick = { jobs = index == 1 },
                    modifier = Modifier.weight(1f).testTag(if (index == 0) "batch_create" else "batch_jobs")
                ) {
                    Text(label, Modifier.padding(14.dp), color = if (current) accent else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
                    HorizontalDivider(thickness = if (current) 3.dp else 1.dp, color = if (current) accent else MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        if (state.batchLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (jobs) {
            BatchJobs(
                state,
                vm,
                effectiveLevel,
                features?.openRouterBatchProcessing == true,
                features?.ultraIntelligenceEnabled == true,
                stage = { text, model, effort, retry ->
                    if (vm.stageBatchResults(text, prompts, revision)) {
                        selectedId = if (retry) model?.id else null
                        level = effort
                        overflow = false
                        jobs = false
                    }
                },
                create = { jobs = false }
            )
        } else if (state.batchUnconfirmed) {
            Column(Modifier.padding(20.dp)) {
                Text("Check the last submission before editing your remaining prompts.")
                TextButton(onClick = { jobs = true }) { Text("Review in Jobs") }
            }
        } else if (blocked != null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                options()
                Text(blocked, Modifier.padding(top = 12.dp))
                if (prerequisite == null && connectionBlock?.reviewRouting == true) {
                    TextButton(onClick = reviewRouting, modifier = Modifier.testTag("batch_review_routing")) { Text("Review routing settings") }
                }
                TextButton(onClick = editConnection) { Text("Connection and routing") }
            }
        } else {
            // A report opened from Research must reach the picker even if the import row is off screen.
            val browseResearch = if (state.batchLoading) {
                null
            } else {
                batchResearchImportAction { text, effort ->
                    propose(PendingBatchDraft(text, null, effort?.ordinal ?: effectiveLevel))
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = scroll,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { options() }
                item {
                    BatchPanel(
                        Modifier.testTag("batch_pick_model").clickable(enabled = models.isNotEmpty() && !state.catalogLoading && !state.batchLoading) { picker = true },
                        hero = true
                    ) {
                        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("BATCH MODEL", style = MaterialTheme.typography.labelSmall, color = accent)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(selected?.title ?: "Choose model", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Rounded.ExpandMore, null)
                                }
                                Text("Text in   /   Text out", style = MaterialTheme.typography.bodySmall)
                            }
                            BatchLayerArt()
                        }
                        if (state.catalogLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (state.catalogError) Text("Couldn’t load prices. Refresh to retry.")
                        if (!needsRefresh && !state.catalogLoading && models.isEmpty()) {
                            val message = if (execution == BatchExecution.DISCOUNTED) {
                                "No discounted text models are available for this account. Check your OpenRouter provider and privacy settings or choose Private Batch."
                            } else {
                                "No priced text models are available for this account. Check your OpenRouter connection and refresh prices."
                            }
                            Text(message)
                        }
                        if (needsRefresh && !state.catalogError && !state.catalogLoading) Text("Refresh model prices before submitting.")
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Prompts", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(if (parts <= 1) "$count / $limit" else "$count · $parts jobs", color = accent)
                        IconButton(onClick = vm::refreshCatalog, enabled = !state.catalogLoading && !state.batchLoading) {
                            Icon(Icons.Rounded.Refresh, "Refresh model prices")
                        }
                    }
                    BatchPanel(Modifier.testTag("batch_prompts")) {
                        rows.take(6).forEachIndexed { index, row ->
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !state.batchLoading) { editor = index }.heightIn(min = 50.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text((index + 1).toString().padStart(2, '0'), color = accent, fontWeight = FontWeight.Bold)
                                Text(batchPromptText(row).ifBlank { "Blank line · skipped" }, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Rounded.DragIndicator, "Edit or move prompt")
                            }
                            HorizontalDivider()
                        }
                        if (rows.size > 6) TextButton(onClick = { editor = -1 }, enabled = !state.batchLoading) { Text("Edit all ${rows.size} lines") }
                        TextButton(onClick = { editor = rows.size }, enabled = !state.batchLoading) { Text("＋   Add prompt") }
                    }
                    if (!state.batchLoading) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            TextButton(onClick = { editor = -1 }) { Text("Paste list") }
                            BatchFileImport(stage)
                            if (browseResearch != null) {
                                TextButton(onClick = browseResearch, modifier = Modifier.testTag("batch_research_import")) { Text("Research") }
                            }
                        }
                    }
                }
                item {
                    if (!state.batchLoading) {
                        BatchAssist(
                            prompts,
                            effectiveLevel,
                            { level = it },
                            models,
                            selected,
                            stage,
                            { selectedId = it.id },
                            ultraEnabled = features?.ultraIntelligenceEnabled == true,
                            restore = { value, model, effort -> propose(PendingBatchDraft(value, model, effort)) }
                        )
                    }
                }
                item {
                    Text("Each prompt runs separately, without chat history.", style = MaterialTheme.typography.bodySmall)
                    state.batchNotice?.let { Text(it, color = accent) }
                }
            }
            if (parts > MAX_BATCH_JOBS) {
                TextButton(onClick = editConnection) { Text("At most 100 jobs per review. Increase your batch limit or shorten this list.") }
            }
            if (overflow || count > MAX_BATCH_DRAFT_ROWS) {
                Text("Use up to 1,000 requests and 65,536 characters. Edit the list to continue.", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
                if (overflow) TextButton(onClick = { overflow = false }) { Text("Keep original draft") }
            }
            BatchReviewAction(
                count = count,
                needsRefresh = needsRefresh,
                busy = state.catalogLoading || state.batchLoading || state.loading || state.validating || state.saving,
                canReview = allowed,
                refresh = vm::refreshCatalog,
                review = {
                    if (batchPriceLifetimeMs(state.catalogAt) == 0L) vm.refreshCatalog() else reviewing = true
                }
            )
        }
    }
    editor?.takeIf { !state.batchLoading && !state.batchUnconfirmed && it in -1..rows.size }?.let { index ->
        BatchPromptEditor(prompts, rows, index, { editor = null }) { value ->
            replace(value)
            editor = null
        }
    }
    replacement?.let { next ->
        FadingAlertDialog(
            onDismissRequest = { replacement = null },
            title = { Text("Replace this draft?") },
            text = {
                val model = next.model?.title ?: selected?.title ?: "No model selected"
                Text("${next.text.lineSequence().count { it.isNotBlank() }} prompts · $model · ${batchEffort(next.level).title}. Your current unsent list will be replaced.")
            },
            confirmButton = {
                TextButton(enabled = !state.batchLoading, onClick = {
                    accept(next)
                    replacement = null
                }) { Text("Replace draft") }
            },
            dismissButton = { TextButton(onClick = { replacement = null }) { Text("Keep draft") } }
        )
    }
    if (reviewing && allowed && !needsRefresh) {
        BatchReviewSheet(
            state.connection?.name.orEmpty(),
            prompts,
            count,
            parts,
            selected,
            execution,
            features?.responseNotifications == true,
            effectiveLevel,
            close = { reviewing = false }
        ) { alerts ->
            reviewing = false
            if (batchPriceLifetimeMs(state.catalogAt) == 0L) {
                vm.refreshCatalog()
                return@BatchReviewSheet
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            vm.submitBatch(BatchModeReview(revision, state.settings.revision, selected, parts, alerts, effectiveLevel, execution), prompts)
            if (vm.state.value.batchLoading) jobs = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchPromptEditor(
    source: String,
    rows: List<String>,
    index: Int,
    close: () -> Unit,
    commit: (String) -> Unit
) {
    val bulk = index < 0
    val new = index == rows.size
    var value by remember { mutableStateOf(if (bulk) source else batchPromptText(rows.getOrNull(index).orEmpty())) }
    var position by remember { mutableStateOf(index) }
    val candidate = if (bulk) {
        if (value == source) source else batchPastedRows(value)
    } else {
        rows.toMutableList().apply {
            if (!new) removeAt(index)
            add(position, batchPromptRow(value))
        }.joinToString("\n")
    }
    val size = candidate.lineSequence().count { it.isNotBlank() }
    val fits = candidate.length <= BATCH_MODE_MAX_CHARS && size <= MAX_BATCH_DRAFT_ROWS
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (bulk) {
                    "Edit prompt list"
                } else if (new) {
                    "Add prompt"
                } else {
                    "Edit prompt"
                },
                style = MaterialTheme.typography.titleLarge
            )
            OutlinedTextField(
                value,
                { value = it },
                Modifier.fillMaxWidth().testTag("batch_text"),
                label = { Text(stringResource(if (bulk) R.string.batch_prompt_instructions else R.string.batch_single_prompt)) },
                minLines = 3,
                maxLines = 8,
                isError = !fits,
                supportingText = { Text("$size of 1,000 requests · ${candidate.length} / 65,536 characters") }
            )
            if (!bulk && !new) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { position-- }, enabled = position > 0) { Text("Move up") }
                    TextButton(onClick = { position++ }, enabled = position < rows.lastIndex) { Text("Move down") }
                    Text("Row ${position + 1}")
                }
                TextButton(onClick = { commit(rows.filterIndexed { i, _ -> i != index }.joinToString("\n")) }) { Text("Remove prompt") }
            }
            Button(onClick = { commit(candidate) }, enabled = fits && (bulk || value.isNotBlank()), modifier = Modifier.fillMaxWidth()) {
                Text(if (bulk) "Use list" else "Save prompt")
            }
            TextButton(onClick = close) { Text("Cancel") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchReviewSheet(
    connection: String,
    prompts: String,
    count: Int,
    jobs: Int,
    model: BatchModeModel,
    execution: BatchExecution,
    notifications: Boolean,
    level: Int,
    close: () -> Unit,
    submit: (Boolean) -> Unit
) {
    var output by remember(execution) { mutableStateOf(if (execution == BatchExecution.DISCOUNTED) "1024" else "512") }
    var alerts by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        alerts = it
        denied = !it
    }
    val tokens = output.toIntOrNull()?.takeIf { it in 1..1_000_000 }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Review ${execution.title}", style = MaterialTheme.typography.headlineSmall)
            Text("$connection · $count requests · $jobs " + if (jobs == 1) "job" else "jobs")
            BatchPanel(hero = true) {
                Text(model.title, style = MaterialTheme.typography.titleLarge)
                Text("Intelligence · ${batchEffort(level).title}", color = batchAccent())
                BatchPrices(model)
                val range = remember(prompts, model, tokens) { batchCostRange(prompts, model, tokens ?: 0) }
                if (range != null) {
                    Text(stringResource(R.string.batch_cost_range, range.first, range.second), fontWeight = FontWeight.Bold)
                }
                Text(remember(prompts, model, tokens) { batchForecast(prompts, model, tokens ?: 0) }, Modifier.padding(vertical = 8.dp), color = batchAccent())
            }
            OutlinedTextField(
                output,
                { if (it.length <= 7 && it.all { digit -> digit.isDigit() }) output = it },
                label = { Text("Expected output tokens per prompt") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                supportingText = { Text("For the estimate only. Actual usage determines your bill.") },
                isError = tokens == null
            )
            if (jobs > 1) Text("Requests will be split into $jobs jobs. Submission stops on the first error. Accepted jobs stay in Jobs.")
            Text(
                if (execution == BatchExecution.PRIVATE) {
                    "Each request asks OpenRouter for zero data retention and denies provider data collection. Caching is off. To exclude Safety Retention endpoints, choose ZDR only in OpenRouter privacy settings. Results and retry history are encrypted on this device."
                } else {
                    "Only this submission relaxes the three connection privacy settings. OpenRouter account rules still apply. OpenRouter may store data for 30 days. After verifying a complete download, the app requests deletion and keeps encrypted results on this device."
                },
                style = MaterialTheme.typography.bodySmall
            )
            if (notifications) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(alerts, { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            alerts = enabled
                        }
                    })
                    Text("Notify me when jobs finish")
                }
                if (denied) Text("Allow notifications in Android settings or check Jobs manually.")
            } else {
                Text("Enable response notifications in settings for background alerts.", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { submit(notifications && alerts) }, enabled = tokens != null, modifier = Modifier.fillMaxWidth().testTag("batch_confirm")) {
                Text(if (jobs == 1) "Submit batch" else "Submit $jobs jobs")
            }
            TextButton(onClick = close) { Text("Continue editing") }
        }
    }
}

@Composable
private fun BatchPrices(model: BatchModeModel) {
    Text(model.id, style = MaterialTheme.typography.bodySmall)
    Text("USD per million tokens · $${model.inputPrice} input · $${model.outputPrice} output", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun BatchModelPicker(models: List<BatchModeModel>, selectedId: String?, close: () -> Unit, select: (BatchModeModel) -> Unit) {
    BackHandler(onBack = close)
    var filter by rememberSaveable { mutableStateOf("") }
    val matches = remember(models, filter) {
        val query = filter.trim()
        models.filter { it.title.contains(query, true) || it.id.contains(query, true) }
            .sortedByDescending { it.id == selectedId }
    }
    val list = rememberLazyListState()
    LaunchedEffect(filter) { list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Batch models", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = close) { Text("Close") }
        }
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            label = { Text("Find a model") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("batch_model_search")
        )
        Text(
            if (matches.isEmpty()) "No matching models." else "${matches.size} of ${models.size} models · Text in and out",
            style = MaterialTheme.typography.labelLarge,
            color = batchAccent()
        )
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("batch_model_list"),
            contentPadding = PaddingValues(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(matches, key = { it.id }) { model ->
                val current = selectedId == model.id
                BatchPanel(Modifier.clickable { select(model) }, hero = current) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (current) Text("Selected", color = batchAccent(), style = MaterialTheme.typography.labelMedium)
                        Text(model.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        BatchPrices(model)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BatchReviewAction(
    count: Int,
    needsRefresh: Boolean,
    busy: Boolean,
    canReview: Boolean,
    refresh: () -> Unit,
    review: () -> Unit
) {
    Button(
        onClick = if (needsRefresh) refresh else review,
        enabled = !busy && (needsRefresh || canReview),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8EE8DD), contentColor = Color(0xFF062321)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 54.dp)
            .testTag(if (needsRefresh) "batch_refresh_prices" else "batch_review")
    ) {
        val label = when {
            needsRefresh -> "Refresh model prices"
            count == 1 -> "Review 1 prompt  →"
            else -> "Review $count prompts  →"
        }
        Text(label, fontWeight = FontWeight.Bold)
    }
}
