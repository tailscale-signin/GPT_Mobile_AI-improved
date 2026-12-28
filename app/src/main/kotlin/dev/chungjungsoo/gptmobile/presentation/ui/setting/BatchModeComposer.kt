package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import dev.chungjungsoo.gptmobile.data.openrouter.BatchDraftInfo
import dev.chungjungsoo.gptmobile.data.openrouter.BatchExecution
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeReview
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_DRAFT_ROWS
import dev.chungjungsoo.gptmobile.data.openrouter.MAX_BATCH_JOBS
import dev.chungjungsoo.gptmobile.data.openrouter.batchModeModels
import dev.chungjungsoo.gptmobile.data.openrouter.batchPriceLifetimeMs
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptRow
import dev.chungjungsoo.gptmobile.data.openrouter.batchPromptText
import dev.chungjungsoo.gptmobile.data.openrouter.batchReadIntent
import dev.chungjungsoo.gptmobile.data.openrouter.editedBatchSources
import dev.chungjungsoo.gptmobile.data.openrouter.executionBlock
import dev.chungjungsoo.gptmobile.data.openrouter.finished
import dev.chungjungsoo.gptmobile.data.openrouter.missingBatchVariants
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterWorkspaceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class BatchUndo(val text: String, val info: BatchDraftInfo, val replacement: String, val rowSources: Map<String, String>)
private class BatchRequestPreview(val text: String, val planner: Boolean)

@Composable
internal fun batchDraftReady(revision: String, restore: suspend (String) -> Boolean): Boolean {
    var attempt by remember(revision) { mutableStateOf(0) }
    var loaded by remember(revision, attempt) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(revision, attempt) { loaded = restore(revision) }
    when (loaded) {
        null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        false -> Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Couldn’t open the saved batch", style = MaterialTheme.typography.titleLarge)
            Text("Your saved data is unchanged. Try again or go back to leave Batch Mode.")
            Button(onClick = { attempt++ }, modifier = Modifier.testTag("batch_retry_restore")) { Text("Try again") }
        }
        true -> return true
    }
    return false
}

@Composable
internal fun BatchModeComposer(
    state: OpenRouterWorkspaceState,
    vm: OpenRouterSettingsViewModel,
    hasDraft: Boolean,
    editConnection: () -> Unit,
    openRuns: Boolean = false,
    reviewRouting: () -> Unit
) {
    val features by vm.batchFeatures.collectAsStateWithLifecycle(initialValue = null)
    val prompts by vm.batchText.collectAsStateWithLifecycle()
    val revision = state.revision ?: return
    val draft by vm.batchDraft.collectAsStateWithLifecycle()
    val references by vm.batchSources.collectAsStateWithLifecycle()
    if (!batchDraftReady(revision, vm::restoreBatchDraft)) return
    val research by vm.researchDraft.collectAsStateWithLifecycle()
    val progress by vm.preparingSources.collectAsStateWithLifecycle()
    val ready by vm.readyForReview.collectAsStateWithLifecycle()
    val execution = state.batchExecution
    val connectionBlock = remember(state.settings, execution) { executionBlock(state.settings, execution) }
    val prerequisite = when {
        features == null -> "Checking plugin settings…"
        features?.openRouterBatchProcessing != true -> "Turn on Batch Mode in Plugins & Tools to submit new jobs."
        features?.spendBudget?.enforced == true -> "Batch cannot enforce your app spending limits. Use a regular chat."
        research != null && features?.batchResearchEnabled() != true -> "Enable Research and Batch Mode to continue."
        research?.level == 5 && features?.ultraIntelligenceEnabled != true -> "Enable Ultra or review a new Research plan."
        hasDraft -> "Save or discard changes to your OpenRouter connection first."
        state.stale || state.snapshot?.expired != false -> "Validate your OpenRouter key again."
        else -> null
    }
    val blocked = prerequisite ?: connectionBlock?.message
    val standard = remember(state.catalog) { batchModeModels(state.catalog, BatchExecution.PRIVATE) }
    val discounted = remember(state.catalog, state.batchOffers) { batchModeModels(state.discountedCatalog, BatchExecution.DISCOUNTED) }
    val missingVariants = remember(state.catalog) { missingBatchVariants(state.catalog) }
    val checkingOffers = execution == BatchExecution.DISCOUNTED && missingVariants.isNotEmpty() && state.batchOffers == null
    val models = if (execution == BatchExecution.PRIVATE) standard else discounted
    val offers = remember(draft.modelId, standard, discounted) { matchingBatchOffers(draft.modelId, standard, discounted) }
    val selected = offers.forRoute(execution)
    val visibleModel = selected ?: offers.standard ?: offers.discounted
    val eligible = remember(offers, state.settings, state.batchOffers, state.batchOfferError, missingVariants) {
        val allowed = executionBlock(state.settings, BatchExecution.DISCOUNTED) == null
        val variant = offers.standard?.let { "${it.id}:batch" }
        BatchOffers(
            offers.standard?.takeIf { executionBlock(state.settings, BatchExecution.PRIVATE) == null },
            offers.discounted?.takeIf { allowed },
            unchecked = allowed && variant != null && variant in missingVariants && (state.batchOffers == null || state.batchOfferError)
        )
    }
    val ultra = features?.ultraIntelligenceEnabled == true
    val level = batchEffort(draft.level).availableWhen(ultra).ordinal
    val tokens = draft.outputTokens.takeIf { it in 1..1_000_000 } ?: 512
    val title = draft.name.ifBlank { "New batch" }
    fun configure(name: String = draft.name, model: String? = draft.modelId, effort: Int = level, output: Int = tokens) {
        vm.updateBatchDraft(name, model, effort, output)
    }
    var picker by rememberSaveable(revision) { mutableStateOf(false) }
    var page by rememberSaveable(revision) { mutableStateOf(if (openRuns) BatchWorkspaceTab.RUNS else BatchWorkspaceTab.CREATE) }
    var rename by remember(revision) { mutableStateOf(false) }
    var expired by remember(revision, state.catalogAt) { mutableStateOf(batchPriceLifetimeMs(state.catalogAt) == 0L) }
    LaunchedEffect(revision, state.catalogAt) {
        kotlinx.coroutines.delay(batchPriceLifetimeMs(state.catalogAt))
        expired = true
    }
    val needsRefresh = expired || state.catalogError || batchPriceLifetimeMs(state.catalogAt) == 0L
    val busy = state.catalogLoading || state.batchLoading || state.loading || state.validating || state.saving
    val rows = remember(prompts) { if (prompts.isEmpty()) emptyList() else prompts.lines() }
    val auto = remember(research, rows) { research != null || rows.any { batchReadIntent(it) != null } }
    val count = remember(rows) { rows.count { it.isNotBlank() } }
    val limit = state.settings.batchSize.coerceIn(1, if (execution == BatchExecution.PRIVATE) 100 else 1000)
    val parts = (count + limit - 1) / limit
    val runParts by vm.batchParts.collectAsStateWithLifecycle()
    val active = remember(state.batches, runParts) {
        state.batches.filterNot { it.finished }.map { runParts[it.id]?.runId ?: it.id }.distinct().size
    }
    val canSend = blocked == null && state.canSubmitBatch && selected != null && !needsRefresh
    var editor by remember(revision, prompts, state.batchLoading) { mutableStateOf<Int?>(null) }
    var overflow by remember(revision) { mutableStateOf(false) }
    var replacement by remember(revision, prompts) { mutableStateOf<PendingBatchDraft?>(null) }
    var undo by remember(revision) { mutableStateOf<BatchUndo?>(null) }
    var review by remember(revision, execution, state.settings.revision, selected, prompts, state.catalogAt, needsRefresh, blocked, level) {
        mutableStateOf<BatchRequestPreview?>(null)
    }
    var checks by remember(prompts, level) { mutableStateOf<BatchChecks?>(null) }
    LaunchedEffect(prompts, level) {
        checks = withContext(Dispatchers.Default) { checkBatch(prompts, level) }
    }
    val flags = remember(checks, prompts) { rows.indices.filter { rows[it].isNotBlank() && checks?.issueAt(it + 1) != null } }
    val canReview = canSend && !overflow && count in 1..MAX_BATCH_DRAFT_ROWS && parts <= MAX_BATCH_JOBS && checks != null
    ReceiveResearchPlan(vm, revision, prompts, !busy && !state.batchUnconfirmed && prerequisite == null && features?.batchResearchEnabled() == true) {
        page = BatchWorkspaceTab.CREATE
        undo = null
        replacement = null
        review = null
        editor = null
        overflow = false
    }
    LaunchedEffect(ready, prompts, canReview, busy, needsRefresh, page, progress == null) {
        if (page == BatchWorkspaceTab.CREATE && progress == null && ready != null && ready == prompts && !busy) {
            if (canReview) {
                vm.consumeAutoReview()
                review = BatchRequestPreview(prompts, false)
            } else if (needsRefresh && !state.catalogError) {
                vm.refreshCatalog()
            }
        }
    }
    val scroll = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    fun replace(next: String, sources: Map<String, String>, fromResults: Boolean = false): Boolean {
        overflow = next.length > BATCH_MODE_MAX_CHARS || next.lineSequence().count { it.isNotBlank() } > MAX_BATCH_DRAFT_ROWS
        if (overflow) return false
        val previous = references
        val changed = if (fromResults) {
            vm.stageBatchResults(next, prompts, revision, sources)
        } else {
            vm.editBatchText(next, prompts, revision, sources)
        }
        if (!changed) return false
        undo = BatchUndo(prompts, draft, next, previous)
        page = BatchWorkspaceTab.CREATE
        return true
    }
    fun accept(next: PendingBatchDraft, fresh: Boolean = false) {
        if (replace(next.text, next.rowSources, next.privateOnly)) {
            if (fresh) vm.selectBatchExecution(BatchExecution.PRIVATE)
            configure(
                name = if (fresh) "" else draft.name,
                model = next.model?.id ?: draft.modelId,
                effort = batchEffort(next.level).availableWhen(ultra).ordinal,
                output = if (fresh) 512 else tokens
            )
        }
    }
    fun propose(next: PendingBatchDraft) {
        if (prompts.isNotBlank() || next.privateOnly) {
            replacement = next
        } else {
            accept(next)
        }
    }
    val stage: (String) -> Unit = { propose(PendingBatchDraft(it, null, level)) }
    val options: @Composable () -> Unit = {
        BatchExecutionSelector(execution, !state.batchLoading) { next ->
            if (next != execution) {
                vm.selectBatchExecution(next)
                picker = false
                review = null
            }
        }
    }
    LaunchedEffect(revision, blocked) {
        if (blocked == null && needsRefresh) vm.refreshCatalog()
    }
    LaunchedEffect(revision, execution, state.catalogAt, busy, blocked, checkingOffers) {
        if (checkingOffers && blocked == null && !needsRefresh && !busy) vm.discoverBatchOffers()
    }
    if (picker && page == BatchWorkspaceTab.CREATE && blocked == null) {
        BatchModelPicker(models, selected?.id, { picker = false }) { model ->
            configure(model = model.id)
            picker = false
        }
        return
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BatchWorkspaceTabs(page, active, enabled = progress == null) { page = it }
        if (state.batchLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (progress != null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Preparing batch", style = MaterialTheme.typography.titleLarge)
                Text(progress.orEmpty(), Modifier.testTag("batch_auto_progress"))
                Text("No model request has been sent. You can resume from this draft.")
                TextButton(onClick = vm::cancelAcquisition, modifier = Modifier.testTag("batch_stop_research")) { Text("Stop and keep draft") }
            }
        } else if (page != BatchWorkspaceTab.CREATE) {
            BatchJobs(
                state,
                vm,
                level,
                features?.openRouterBatchProcessing,
                ultra,
                stage = { text, model, effort, retry, sources ->
                    if (!retry) {
                        page = BatchWorkspaceTab.CREATE
                        propose(PendingBatchDraft(text, model, effort, privateOnly = true))
                    } else if (replace(text, sources, fromResults = true)) {
                        configure(name = "Retry", model = model?.id, effort = effort)
                    }
                },
                create = { page = BatchWorkspaceTab.CREATE },
                resultsTab = page == BatchWorkspaceTab.RESULTS,
                hasDraft = hasDraft,
                spendingLimited = features?.spendBudget?.enforced == true,
                editConnection = editConnection
            )
        } else if (state.batchUnconfirmed) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Text("Check the last submission before editing your remaining prompts.")
                TextButton(onClick = { page = BatchWorkspaceTab.RUNS }) { Text("Review in Jobs") }
            }
        } else if (blocked != null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                options()
                Text(blocked, Modifier.padding(top = 12.dp))
                if (research != null && !busy && !state.batchUnconfirmed) {
                    TextButton(onClick = { if (vm.editBatchText("", prompts, revision)) configure(name = "") }) { Text("Clear research draft") }
                }
                if (prerequisite == null && connectionBlock?.reviewRouting == true) {
                    TextButton(onClick = reviewRouting, modifier = Modifier.testTag("batch_review_routing")) { Text("Review routing settings") }
                }
                TextButton(onClick = editConnection) { Text("Connection and routing") }
            }
        } else {
            val browseResearch = if (state.batchLoading) {
                null
            } else {
                batchResearchImportAction { text, effort, sources ->
                    propose(PendingBatchDraft(text, null, effort?.ordinal ?: level, rowSources = sources))
                }
            }
            var expanded by rememberSaveable(revision) { mutableStateOf(false) }
            val history = undo?.takeIf { it.replacement == prompts }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("batch_composer"),
                state = scroll,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    val summary = "$count " + (if (count == 1) "prompt" else "prompts") + " · $parts " + if (parts == 1) "job" else "jobs"
                    BatchRunHeader(title, summary) { if (!state.batchLoading) rename = true }
                }
                item { options() }
                if (state.batchSearchIssue != null && auto && !busy) {
                    item {
                        Text(state.batchSearchIssue.orEmpty(), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { vm.resetBatchSearch(revision) }) { Text("Reset search progress") }
                    }
                }
                item {
                    BatchModelControl(
                        visibleModel?.title ?: draft.modelId,
                        selected == null && draft.modelId != null,
                        models.isEmpty(),
                        execution,
                        busy,
                        state.catalogError,
                        needsRefresh,
                        pick = { picker = true },
                        refresh = {
                            if (execution == BatchExecution.DISCOUNTED && state.batchOfferError && !needsRefresh) {
                                vm.discoverBatchOffers(retry = true)
                            } else {
                                vm.refreshCatalog()
                            }
                        },
                        checkingOffers = checkingOffers,
                        batchOfferError = state.batchOfferError,
                        published = execution == BatchExecution.DISCOUNTED && state.batchOffers?.any { it.id == selected?.id } == true,
                        privateBatch = { vm.selectBatchExecution(BatchExecution.PRIVATE) }
                    )
                }
                item {
                    BatchAutoLabel(research, auto) {
                        if (vm.editBatchText("", prompts, revision)) {
                            undo = null
                            configure(name = "")
                        }
                    }
                }
                if (!state.batchLoading && research == null) {
                    item {
                        BatchAssist(
                            prompts,
                            level,
                            { configure(effort = it) },
                            models,
                            selected,
                            stage,
                            { configure(model = it.id) },
                            ultraEnabled = ultra,
                            restore = { value, model, effort, sources -> propose(PendingBatchDraft(value, model, effort, rowSources = sources)) },
                            rowSources = references,
                            checksFromDraft = checks,
                            expectedOutput = tokens,
                            plan = if (canSend) {
                                { request: String -> review = BatchRequestPreview(request, true) }
                            } else {
                                null
                            },
                            editFlag = { editor = it }
                        )
                    }
                }
                item {
                    FlowRow(Modifier.fillMaxWidth().testTag("batch_prompts"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Prompts", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (history != null && research == null) {
                            TextButton(
                                onClick = {
                                    if (vm.editBatchText(history.text, prompts, revision, history.rowSources)) {
                                        val old = history.info
                                        configure(old.name, old.modelId, batchEffort(old.level).availableWhen(ultra).ordinal, old.outputTokens)
                                        undo = null
                                        overflow = false
                                    }
                                },
                                enabled = !state.batchLoading,
                                modifier = Modifier.testTag("batch_undo")
                            ) { Text("Undo") }
                        }
                        if (research == null) {
                            TextButton(onClick = { editor = rows.size }, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_add_prompt")) {
                                Text("+ Add prompt")
                            }
                        }
                    }
                    if (!state.batchLoading && research == null) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                            TextButton(onClick = { editor = -1 }) { Text(if (rows.isEmpty()) "Paste list" else "Edit list") }
                            BatchFileImport(stage)
                            if (browseResearch != null) {
                                TextButton(onClick = browseResearch, modifier = Modifier.testTag("batch_research_import")) { Text("Research") }
                            }
                            if (rows.size > 4) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer" else "All ${rows.size}") }
                        }
                    }
                    if (flags.isNotEmpty() && research == null) {
                        TextButton(onClick = { editor = flags.first() }, enabled = !state.batchLoading, modifier = Modifier.testTag("batch_first_flag")) {
                            Text("${flags.size} to check · Go to prompt ${flags.first() + 1}")
                        }
                    }
                }
                items(if (expanded) rows.size else minOf(4, rows.size)) { index ->
                    BatchPromptLine(index, rows[index], checks?.issueAt(index + 1), !state.batchLoading && research == null) { editor = index }
                }
                item {
                    if (rows.size > 4 && !expanded) TextButton(onClick = { expanded = true }) { Text("View all ${rows.size} lines") }
                    state.batchNotice?.let { Text(it, color = batchAccent()) }
                }
            }
            if (parts > MAX_BATCH_JOBS) {
                TextButton(onClick = editConnection) { Text("At most 100 jobs per review. Increase your batch limit or shorten this list.") }
            }
            if (overflow || count > MAX_BATCH_DRAFT_ROWS) {
                Text("Use up to 1,000 requests and 65,536 characters.", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
                if (overflow) TextButton(onClick = { overflow = false }) { Text("Keep original draft") }
            }
            if (selected != null && count > 0 && !busy) {
                BatchCostBar(prompts, selected, tokens, eligible, needsRefresh) { configure(output = it) }
            }
            if (selected == null && models.isNotEmpty() && !needsRefresh) {
                Button(
                    onClick = { picker = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 54.dp)
                ) { Text(if (draft.modelId != null) "Choose a compatible model" else "Choose model") }
            } else {
                BatchReviewAction(count, needsRefresh, busy, canReview, vm::refreshCatalog, searchFirst = auto) {
                    when {
                        batchPriceLifetimeMs(state.catalogAt) == 0L -> vm.refreshCatalog()
                        auto -> vm.prepareBatchEvidence(prompts, level, revision)
                        else -> review = BatchRequestPreview(prompts, false)
                    }
                }
            }
        }
    }
    if (rename && !state.batchLoading) {
        BatchNameDialog(draft.name, { rename = false }) { name ->
            configure(name = name)
            rename = false
        }
    }
    editor?.takeIf { !state.batchLoading && !state.batchUnconfirmed && it in -1..rows.size }?.let { index ->
        BatchPromptEditor(
            prompts,
            rows,
            index,
            if (index in rows.indices) checks?.issueAt(index + 1) else null,
            references["row-${index + 1}"],
            { editor = null }
        ) { value, position ->
            replace(value, editedBatchSources(prompts, value, references, index, position))
            editor = null
        }
    }
    replacement?.let { next ->
        val current = remember(draft, level, prompts, references) {
            BatchPreset(title.take(80), prompts, draft.modelId, batchEffort(level), rowSources = references)
        }
        BatchDraftChoice(current, next, busy || state.batchUnconfirmed, { replacement = null }) { choice, fresh ->
            accept(choice, fresh)
            replacement = null
        }
    }
    val pending = review
    if (page == BatchWorkspaceTab.CREATE && pending != null && selected != null && (if (pending.planner) canSend else canReview)) {
        val jobs = if (pending.planner) 1 else parts
        val runName = if (pending.planner) "Plan · $title".take(80) else title
        BatchReviewSheet(
            acquisition = state.batchNotice?.takeIf { !pending.planner && " | Sources: [" in pending.text },
            connection = state.connection?.name.orEmpty(),
            name = runName,
            tokens = tokens,
            planner = pending.planner,
            firstFlag = if (pending.planner) null else flags.firstOrNull(),
            editFlag = {
                review = null
                editor = it
            },
            prompts = pending.text,
            count = if (pending.planner) 1 else count,
            jobs = jobs,
            model = selected,
            execution = execution,
            notifications = features?.responseNotifications == true,
            level = level,
            close = { review = null }
        ) { alerts ->
            review = null
            if (batchPriceLifetimeMs(state.catalogAt) == 0L) {
                vm.refreshCatalog()
                return@BatchReviewSheet
            }
            val request = BatchModeReview(
                revision,
                state.settings.revision,
                selected,
                jobs,
                alerts,
                level,
                execution,
                name = runName,
                outputTokens = tokens,
                planner = pending.planner
            )
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            vm.submitBatch(request, pending.text)
            if (vm.state.value.batchLoading) {
                if (!pending.planner) undo = null
                page = BatchWorkspaceTab.RUNS
            }
        }
    }
}

@Composable
private fun BatchModelControl(
    name: String?,
    unsupported: Boolean,
    empty: Boolean,
    route: BatchExecution,
    busy: Boolean,
    catalogError: Boolean,
    needsRefresh: Boolean,
    pick: () -> Unit,
    refresh: () -> Unit,
    checkingOffers: Boolean,
    batchOfferError: Boolean,
    published: Boolean,
    privateBatch: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).testTag("batch_pick_model").clickable(enabled = !empty && !busy, onClick = pick).heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Model", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                Text(
                    name ?: "Choose model",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(Icons.Rounded.ExpandMore, null, tint = batchAccent())
            }
            IconButton(onClick = refresh, enabled = !busy) { Icon(Icons.Rounded.Refresh, "Refresh model prices") }
        }
        when {
            catalogError -> Text("Couldn’t load prices. Refresh to retry.")
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            needsRefresh -> Text("Refresh model prices before submitting.")
            checkingOffers -> Text("Checking OpenRouter batch prices…")
            empty && route == BatchExecution.DISCOUNTED -> {
                Text(
                    if (batchOfferError) {
                        "Couldn’t load batch prices. Tap refresh to retry."
                    } else {
                        "No published batch prices match the text models on this connection."
                    }
                )
                TextButton(onClick = privateBatch, modifier = Modifier.testTag("batch_switch_private")) { Text("Use Private Batch") }
            }
            empty -> Text("No priced text models found. Refresh prices or check the connection.")
            route == BatchExecution.DISCOUNTED && batchOfferError -> Text("Showing account prices only. Refresh to check for more models.")
            unsupported -> Text("No offer for this model in ${route.title}. Choose a compatible model or switch back.", color = MaterialTheme.colorScheme.error)
        }
        if (published && !busy && !needsRefresh) {
            Text("Published batch prices. OpenRouter checks account eligibility when you submit.", style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchPromptEditor(
    source: String,
    rows: List<String>,
    index: Int,
    issue: String?,
    reference: String?,
    close: () -> Unit,
    commit: (String, Int?) -> Unit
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
            if (!new && !bulk && reference != null) {
                Text(
                    if (batchPromptRow(value) == rows[index]) "Source · $reference" else "Changing this prompt removes its source reference.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!new && !bulk && issue != null) {
                val match = rows.indexOf(rows[index])
                val detail = when {
                    match in 0 until index -> "Same as prompt ${match + 1}. Keep both if intentional or remove this copy."
                    issue == "Missing value" -> "Fill in the placeholder so the model has a concrete subject."
                    issue == "Needs context" -> "Paste the referenced details here. Each prompt runs independently."
                    issue == "Check length" -> "Review the length against your model’s context window."
                    else -> "Check the wording before submitting."
                }
                Text("$issue · $detail", color = MaterialTheme.colorScheme.error)
                if (match in 0 until index) {
                    Text("Prompt ${match + 1} · " + batchPromptText(rows[match]), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = close) { Text("Keep both") }
                }
            }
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
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { position-- }, enabled = position > 0) { Text("Move up") }
                    TextButton(onClick = { position++ }, enabled = position < rows.lastIndex) { Text("Move down") }
                    Text("Row ${position + 1}", Modifier.padding(vertical = 12.dp))
                }
                TextButton(onClick = { commit(rows.filterIndexed { i, _ -> i != index }.joinToString("\n"), null) }) { Text("Remove prompt") }
            }
            Button(onClick = { commit(candidate, position) }, enabled = fits && (bulk || value.isNotBlank()), modifier = Modifier.fillMaxWidth()) {
                Text(if (bulk) "Use list" else "Save prompt")
            }
            TextButton(onClick = close) { Text("Cancel") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BatchReviewSheet(
    acquisition: String?,
    connection: String,
    name: String,
    tokens: Int,
    planner: Boolean,
    firstFlag: Int?,
    editFlag: (Int) -> Unit,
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
    var alerts by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        alerts = it
        denied = !it
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (planner) "Review planning request" else "Review ${execution.title}", style = MaterialTheme.typography.headlineSmall)
            BatchRunHeader(name, "$connection · $count " + (if (count == 1) "prompt" else "prompts") + " · $jobs " + if (jobs == 1) "job" else "jobs")
            if (acquisition != null) Text(acquisition, Modifier.testTag("batch_auto_summary"), color = batchAccent())
            if (!planner && " | Sources: [" in prompts) BatchEvidenceDisclosure(prompts)
            if (planner) {
                Text("One billable ${execution.title} request. Your draft stays unchanged.")
                Text(batchPromptText(prompts), style = MaterialTheme.typography.bodySmall)
            }
            BatchPanel(hero = true) {
                Text(model.title, style = MaterialTheme.typography.titleLarge)
                Text("Intelligence · ${batchEffort(level).title}", color = batchAccent())
                BatchPrices(model)
                val range = remember(prompts, model, tokens) { batchCostRange(prompts, model, tokens) }
                if (range != null) {
                    Text(stringResource(R.string.batch_cost_range, range.first, range.second), fontWeight = FontWeight.Bold)
                }
                Text(remember(prompts, model, tokens) { batchForecast(prompts, model, tokens) }, Modifier.padding(vertical = 8.dp), color = batchAccent())
            }
            Text("$tokens expected output tokens per prompt. Actual usage determines your bill.", style = MaterialTheme.typography.bodySmall)
            if (firstFlag != null) {
                TextButton(onClick = { editFlag(firstFlag) }, modifier = Modifier.testTag("batch_review_flags")) {
                    Text("Review flagged prompts · start at ${firstFlag + 1}")
                }
            } else if (!planner) {
                Text("Prompt checks passed", color = batchAccent())
            }
            if (jobs > 1) Text("Requests will be split into $jobs jobs. Submission stops on the first error. Accepted jobs stay in Jobs.")
            Text(
                if (execution == BatchExecution.PRIVATE) {
                    "Each request asks OpenRouter for zero data retention and denies provider data collection. Caching is off. To exclude Safety Retention endpoints, choose ZDR only in OpenRouter privacy settings. Results and retry history stay encrypted only on this device until you delete them. You can keep up to $MAX_BATCH_JOBS private jobs per connection. Export important results before changing keys, clearing app data or uninstalling."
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
            Button(onClick = { submit(notifications && alerts) }, enabled = tokens in 1..1_000_000, modifier = Modifier.fillMaxWidth().testTag("batch_confirm")) {
                Text(
                    if (planner) {
                        "Submit one planning request"
                    } else if (jobs == 1) {
                        "Submit batch"
                    } else {
                        "Submit $jobs jobs"
                    }
                )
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
    searchFirst: Boolean = false,
    review: () -> Unit
) {
    Button(
        onClick = if (needsRefresh) refresh else review,
        enabled = !busy && (needsRefresh || canReview),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = batchAccent(), contentColor = MaterialTheme.colorScheme.onPrimary),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 54.dp)
            .testTag(if (needsRefresh) "batch_refresh_prices" else "batch_review")
    ) {
        val label = when {
            needsRefresh -> "Refresh model prices"
            searchFirst -> "Search and review  →"
            count == 1 -> "Review 1 prompt  →"
            else -> "Review $count prompts  →"
        }
        Text(label, fontWeight = FontWeight.Bold)
    }
}
