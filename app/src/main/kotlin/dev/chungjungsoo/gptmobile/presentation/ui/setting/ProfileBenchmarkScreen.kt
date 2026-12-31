package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.audit.AppAuditOptions
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueueState
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRating
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkConfigKey
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkRating
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSuite
import dev.chungjungsoo.gptmobile.data.benchmark.qualifiedPairs
import dev.chungjungsoo.gptmobile.data.benchmark.supportsCurrentSuiteRetry
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDropdownMenu as DropdownMenu
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet as ModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileBenchmarkScreen(
    onBack: () -> Unit,
    onUsage: () -> Unit,
    viewModel: ProfileBenchmarkViewModel = hiltViewModel(),
    embedded: Boolean = false,
    onOpenAuditConnection: ((String) -> Unit)? = null,
    onOpenAuditGatewayProfile: ((String) -> Unit)? = null
) {
    val debugMode by viewModel.debugMode.collectAsStateWithLifecycle()
    if (!debugMode && !embedded) {
        DebugDisabledPage(onBack)
        return
    }
    val exporting by viewModel.exporting.collectAsStateWithLifecycle()
    val exportNotice by viewModel.exportNotice.collectAsStateWithLifecycle()
    val exportError by viewModel.exportError.collectAsStateWithLifecycle()
    val retainedExport by viewModel.retainedExport.collectAsStateWithLifecycle()
    val instantReplay by viewModel.instantReplay.collectAsStateWithLifecycle()
    var confirmInstantProfile by rememberSaveable { mutableStateOf<String?>(null) }
    var detailedExport by rememberSaveable { mutableStateOf(false) }
    var privateProfileExport by rememberSaveable { mutableStateOf(false) }
    var confirmPrivateProfileExport by rememberSaveable { mutableStateOf(false) }
    var confirmRetainedPrivateId by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingExportDestination by rememberSaveable { mutableStateOf(false) }
    var retainedArtifactId by rememberSaveable { mutableStateOf<String?>(null) }
    var auditExportBatchId by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        choosingExportDestination = false
        if (uri != null) viewModel.exportBenchmarks(uri, detailedExport, retainedArtifactId, auditExportBatchId, privateProfileExport) else viewModel.exportDestinationCanceled()
        retainedArtifactId = null
        auditExportBatchId = null
    }
    val launchExport: (Boolean, BenchmarkExportArtifact?, String?, Boolean) -> Unit = { detailed, retained, auditId, includePrivate ->
        if (!viewModel.exporting.value && !choosingExportDestination) {
            detailedExport = detailed
            privateProfileExport = includePrivate
            retainedArtifactId = retained?.id
            auditExportBatchId = auditId
            choosingExportDestination = true
            val fileName = retained?.fileName ?: "${if (auditId != null) {
                "app-audit"
            } else if (includePrivate) {
                "benchmark-private"
            } else if (detailed) {
                "benchmark-debug"
            } else {
                "benchmarks"
            }}-${System.currentTimeMillis()}.json"
            if (!launchBenchmarkExportDestination(fileName, { exportLauncher.launch(it) }, viewModel::exportDestinationFailed)) {
                choosingExportDestination = false
                retainedArtifactId = null
                auditExportBatchId = null
            }
        }
    }
    val requestExport: (Boolean, BenchmarkExportArtifact?) -> Unit = { detailed, retained -> launchExport(detailed, retained, null, false) }
    val requestAuditExport: (String) -> Unit = { id -> launchExport(false, null, id, false) }
    if (confirmPrivateProfileExport) {
        AlertDialog(
            onDismissRequest = {
                confirmPrivateProfileExport = false
                confirmRetainedPrivateId = null
            },
            title = { Text("Export private profile details?") },
            text = { Text("This file includes configured endpoint hosts and paths and profile instructions. Save it somewhere private.") },
            confirmButton = {
                TextButton(onClick = {
                    val retainedId = confirmRetainedPrivateId
                    confirmPrivateProfileExport = false
                    confirmRetainedPrivateId = null
                    if (retainedId == null) {
                        launchExport(true, null, null, true)
                    } else {
                        retainedExport?.takeIf { it.id == retainedId }?.let { launchExport(it.detailed, it, null, true) }
                    }
                }) { Text("Choose destination") }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirmPrivateProfileExport = false
                    confirmRetainedPrivateId = null
                }) { Text("Cancel") }
            }
        )
    }
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val profile by viewModel.selected.collectAsStateWithLifecycle()
    val selectedReasoningPreference by viewModel.selectedReasoningPreference.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val legacyReport by viewModel.legacyReport.collectAsStateWithLifecycle()
    val batches by viewModel.batches.collectAsStateWithLifecycle()
    val session by viewModel.benchmarkSession.collectAsStateWithLifecycle()
    val auditModelCandidates by viewModel.auditModelCandidates.collectAsStateWithLifecycle()
    val auditTargetNames by viewModel.auditTargetNames.collectAsStateWithLifecycle()
    val auditLabelWarning by viewModel.auditLabelWarning.collectAsStateWithLifecycle()
    val gatewayCheck by viewModel.gatewayCheck.collectAsStateWithLifecycle()
    gatewayCheck?.let { inspection ->
        AlertDialog(
            onDismissRequest = viewModel::dismissAuditGatewayCheck,
            title = { Text("Gateway readiness") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(inspection.entry.label, style = MaterialTheme.typography.titleSmall)
                    if (inspection.active) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(appAuditReason(inspection))
                    inspection.result?.let { result ->
                        Text("${appAuditOutcomeLabel(result.outcome)} · ${benchmarkResultDate(result.finishedAtEpochMs)}", style = MaterialTheme.typography.bodySmall)
                        result.observation.gatewayReadiness?.let { readiness ->
                            fun state(value: Boolean?) = when (value) {
                                true -> "Ready"
                                false -> "Blocked"
                                null -> "Not verified"
                            }
                            Text("Engineering service · ${state(readiness.engineeringReady)}\nHost GitHub connection · ${state(readiness.hostGitHubConfigured)}\nSaved model · ${state(readiness.selectedModelReady)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("This check uses the audit's exact saved connection. Earlier audit results remain unchanged. If its configuration changed, start a new audit.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = viewModel::dismissAuditGatewayCheck) { Text(if (inspection.active) "Cancel check" else "Done") } }
        )
    }
    var allowAuditNetworkReads by rememberSaveable { mutableStateOf(false) }
    var auditProfileIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selectedAuditId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedGitHubAuditId by rememberSaveable { mutableStateOf<String?>(null) }
    selectedGitHubAuditId?.let { batchId ->
        GitHubAiAuditResults(
            batch = batches.singleOrNull { it.id == batchId && it.mode == BenchmarkMode.GITHUB_INTEGRATION },
            runs = history,
            onDismiss = { selectedGitHubAuditId = null }
        )
    }
    var cancellationRequestedFor by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(session) {
        if (session == null) cancellationRequestedFor = null
    }
    val auditBatches = remember(batches) { batches.filter { it.mode == BenchmarkMode.APP_AUDIT }.sortedByDescending { it.createdAt } }
    val selectedAudit = auditBatches.firstOrNull { it.id == selectedAuditId } ?: auditBatches.firstOrNull { it.id == session } ?: auditBatches.firstOrNull()
    val requestCancel: () -> Unit = {
        cancellationRequestedFor = session
        viewModel.cancel()
    }
    val retests by viewModel.retests.collectAsStateWithLifecycle()
    val scoreboardRuns by viewModel.scoreboardRuns.collectAsStateWithLifecycle()
    val localEnvironment by viewModel.localEnvironment.collectAsStateWithLifecycle()
    val pairedComparison by viewModel.pairedComparison.collectAsStateWithLifecycle()
    val delegationSettings by viewModel.delegationSettings.collectAsStateWithLifecycle()
    val snapshot by viewModel.scoreSnapshot.collectAsStateWithLifecycle()
    val resultPresentations by viewModel.resultPresentations.collectAsStateWithLifecycle()
    val backendComparisons by viewModel.backendComparisons.collectAsStateWithLifecycle()
    val health by dev.chungjungsoo.gptmobile.data.agent.LocalToolHealth.state.collectAsStateWithLifecycle()
    val delegates by viewModel.delegates.collectAsStateWithLifecycle()
    val benchmarkReviewers by viewModel.benchmarkReviewers.collectAsStateWithLifecycle()
    val benchmarkReviewer by viewModel.benchmarkReviewer.collectAsStateWithLifecycle()
    val selectedDelegates by viewModel.selectedDelegates.collectAsStateWithLifecycle()
    val benchmarkCandidates by viewModel.benchmarkCandidates.collectAsStateWithLifecycle()
    val selectedBenchmarks by viewModel.selectedBenchmarks.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val setupInspection by viewModel.setupInspection.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val storageWarning by viewModel.storageWarning.collectAsStateWithLifecycle()
    val ready by viewModel.ready.collectAsStateWithLifecycle()
    val activeRequests by viewModel.activeRequests.collectAsStateWithLifecycle()
    val everyday by viewModel.everyday.collectAsStateWithLifecycle()
    val everydayTools by viewModel.everydayTools.collectAsStateWithLifecycle()
    val days by viewModel.days.collectAsStateWithLifecycle()
    val rangeLabel = if (days == 0) "stored history" else "$days days"
    var tab by rememberSaveable { mutableIntStateOf(STANDARD_BENCHMARK_TAB) }
    var mode by rememberSaveable { mutableStateOf(BenchmarkMode.QUICK) }
    var executionPolicy by rememberSaveable { mutableStateOf(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1) }
    var delegationBoard by rememberSaveable { mutableStateOf(false) }
    var delegationMode by rememberSaveable { mutableStateOf(BenchmarkMode.QUICK) }
    var performanceOrder by rememberSaveable { mutableStateOf(PerformanceOrder.LATENCY) }
    var detailKey by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var benchmarkOptionsExpanded by rememberSaveable { mutableStateOf(false) }
    var showToolHealth by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(debugMode) { if (!debugMode && tab == 7) tab = 6 }
    val selected = profile
    val configurationIssue = selected?.let { dev.chungjungsoo.gptmobile.data.benchmark.benchmarkProfileConfigurationIssue(it) }
    val selectedEligible = selected != null && configurationIssue == null
    val local = selected?.compatibleType == ClientType.LITERT_LM
    val cpuExperimentEligible = selectedBenchmarks.isNotEmpty() && selectedBenchmarks.all { it.compatibleType == ClientType.LITERT_LM }
    androidx.compose.runtime.LaunchedEffect(mode, tab, local, cpuExperimentEligible) {
        if (mode in setOf(BenchmarkMode.CPU_EXPERIMENT, BenchmarkMode.PERFORMANCE) && tab == 0 && !cpuExperimentEligible) mode = BenchmarkMode.QUICK
    }
    confirmInstantProfile?.let { uid ->
        AlertDialog(
            onDismissRequest = { confirmInstantProfile = null },
            title = { Text("Run Instant comparison?") },
            text = { Text("Run two matched pairs of single-worker and dual-worker requests with the selected model. Uses a fictional source fixture, not live search. Provider usage is billed normally. No profile settings change.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmInstantProfile = null
                    viewModel.startInstantReplay(uid)
                }) { Text("Run comparison") }
            },
            dismissButton = { TextButton(onClick = { confirmInstantProfile = null }) { Text("Cancel") } }
        )
    }
    val tint = benchmarkTint(local)
    val profileHistory = remember(history, selected?.uid) { benchmarkHistoryForSelection(history, selected?.uid) }
    val standardHistory = remember(profileHistory) { profileHistory.filter { it.mode == BenchmarkMode.STANDARD }.sortedByDescending { it.startedAt } }
    val matching = remember(profileHistory, selected, mode, localEnvironment, executionPolicy) {
        val key = selected?.let { benchmarkConfigKey(it, localEnvironment, executionPolicy) }
        profileHistory.filter { it.configKey == key && it.mode == mode && it.executionPolicy == executionPolicy && it.suiteVersion == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry.VERSION && it.finished && !it.canceled && it.stoppedReason == null }.sortedByDescending { it.startedAt }.take(5)
    }
    val policyRunIds = remember(history, executionPolicy) { history.filter { it.executionPolicy == executionPolicy }.map { it.id }.toSet() }
    val activeRetest = retests.filter { it.current.profileUid == selected?.uid && it.current.revision == selected?.let { profile -> benchmarkConfigKey(profile, localEnvironment, executionPolicy) } && it.current.cohort.startsWith(mode.name + "|") && it.current.sourceRunIds.all { id -> id in policyRunIds } }
        .maxByOrNull { retest -> history.firstOrNull { it.id == retest.current.sourceRunIds.firstOrNull() }?.startedAt ?: 0 }
    val activeScore = snapshot?.rows?.filter { it.profileUid == selected?.uid && it.revision == selected?.let { profile -> benchmarkConfigKey(profile, localEnvironment, executionPolicy) } && it.cohort.startsWith(mode.name + "|") && it.sourceRunIds.all { id -> id in policyRunIds } }?.maxByOrNull { row -> history.filter { it.id in row.sourceRunIds }.maxOfOrNull { it.startedAt } ?: 0 }
        ?: activeRetest?.current
    val previousScore = activeRetest?.previous
    val rating = remember(matching, local, activeScore) {
        val dimensions = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkScoreDimensions(activeScore, local)
        benchmarkRating(history.filter { it.id in activeScore?.sourceRunIds.orEmpty() }, local).copy(score = activeScore?.overall?.roundToInt(), medianFirstTextMs = activeScore?.firstTextMs?.toLong(), medianSpeed = activeScore?.speed, estimatedSpeed = false, dimensions = dimensions, measuredWeight = dimensions.filter { it.score != null }.sumOf { it.weight })
    }
    val latestScoreboard = scoreboardRuns.filter {
        it.kind == dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardKind.MODEL && it.plan == mode && it.provider == selected?.compatibleType?.name && it.model == selected?.model?.trim()?.let { model -> if (selected.compatibleType == ClientType.OPENROUTER) model.removeSuffix(":batch") else model }
    }.maxByOrNull { it.startedAt }?.let(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboard::evaluate)
    val previousScoreboard = latestScoreboard?.let { previousScoreboardEntry(it.submission, scoreboardRuns) }
    val detail = everyday.firstOrNull { it.key == detailKey }
    Scaffold(topBar = {
        if (!embedded) {
            TopAppBar(title = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_5b2189dfc0)) }, navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            }, actions = {
                IconButton(onClick = onUsage) { Icon(Icons.Rounded.BarChart, "Usage") }
            })
        }
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                BenchmarkPanel("Benchmark") {
                    MetricLine("Profiles", profiles.size.toString())
                    MetricLine("Completed tests", history.count { it.finished && !it.canceled && it.stoppedReason == null }.toString())
                    if (tab != 3) TextButton(onClick = { tab = 3 }) { Text("Compare recent results") }
                }
            }
            item { BenchmarkNavigation(tab, debugMode) { tab = it } }
            if (tab != 2 && tab != 5 && tab != 6 && tab != APP_AUDIT_TAB && tab != ENGINEERING_BENCHMARK_TAB && !(tab == 4 && delegationBoard)) item { BenchmarkProfilePicker(profiles, selected, progress == null, viewModel::select) }
            if (storageWarning != null && storageWarning != error) {
                item { Text(storageWarning.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            if (error != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(error.orEmpty(), color = MaterialTheme.colorScheme.onErrorContainer)
                            TextButton(onClick = viewModel::dismissError) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_a2bd204e93)) }
                        }
                    }
                }
            }
            if (configurationIssue != null && tab != STANDARD_BENCHMARK_TAB) {
                item { Text(configurationIssue, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            exportError?.let { message ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
                            TextButton(onClick = viewModel::dismissExportError) { Text("Dismiss") }
                        }
                    }
                }
            }
            exportNotice?.let { notice -> item { Text(notice, color = MaterialTheme.colorScheme.primary) } }
            retainedExport?.takeUnless { exporting }?.let { retained ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            when (retained.content) {
                                BenchmarkExportContent.APP_AUDIT -> "A retained app audit export is available to save."
                                BenchmarkExportContent.INSTANT_REPLAY -> "A retained Instant comparison is available to save."
                                else -> "A retained benchmark export is available to save."
                            },
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(retained.fileName, style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = {
                                if (retained.includesPrivateProfileDetails) {
                                    confirmRetainedPrivateId = retained.id
                                    confirmPrivateProfileExport = true
                                } else {
                                    requestExport(retained.detailed, retained)
                                }
                            },
                            enabled = !choosingExportDestination && (!retained.includesPrivateProfileDetails || debugMode)
                        ) { Text(if (retained.includesPrivateProfileDetails) "Save retained private export" else "Save retained export") }
                    }
                }
            }
            progress?.takeUnless { tab == APP_AUDIT_TAB && selectedAudit?.id == session && selectedAudit?.audit != null }?.let { current ->
                item {
                    BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_73d63d9b5c, current.profileName)) {
                        if (current.total > 0) {
                            LinearProgressIndicator(progress = { (current.completed.toFloat() / current.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = tint)
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ad2d56e844, current.completed, current.total, current.testName))
                        } else {
                            Text(current.testName)
                        }
                        OutlinedButton(onClick = requestCancel, enabled = session == null || cancellationRequestedFor != session) {
                            Icon(Icons.Rounded.Stop, null)
                            Text(if (session != null && cancellationRequestedFor == session) "Stopping…" else "Stop all")
                        }
                    }
                }
            }
            if (tab == 0 || tab == 3 || tab == STANDARD_BENCHMARK_TAB) {
                items(
                    if (tab == STANDARD_BENCHMARK_TAB) {
                        batches.filter { it.mode == BenchmarkMode.STANDARD && it.items.any { item -> item.profile.uid == selected?.uid } }.take(1)
                    } else if (tab == 0) {
                        batches.take(1)
                    } else {
                        batches.take(100)
                    },
                    key = { "queue.${it.id}" }
                ) { batch ->
                    if (batch.mode == BenchmarkMode.APP_AUDIT) {
                        AppAuditResultCard(
                            batch = batch,
                            active = session == batch.id,
                            cancellationRequested = cancellationRequestedFor == batch.id,
                            exportEnabled = ready && !exporting && !choosingExportDestination,
                            resumeEnabled = ready && session == null,
                            onCancel = requestCancel,
                            onResume = {
                                cancellationRequestedFor = null
                                viewModel.resumeRemaining(batch.id)
                            },
                            onExport = { requestAuditExport(batch.id) },
                            onDetails = {
                                selectedAuditId = batch.id
                                tab = APP_AUDIT_TAB
                            }
                        )
                    } else {
                        BenchmarkQueueCard(
                            batch,
                            session == batch.id,
                            viewModel::skipProfile,
                            requestCancel,
                            onResume = { viewModel.resumeRemaining(batch.id) },
                            onRetry = { viewModel.retryFailed(batch.id) },
                            onRunCurrentSuite = { viewModel.runFailedWithCurrentSuite(batch.id) },
                            onRunWithProfileSettings = { viewModel.retryFailed(batch.id, BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) },
                            onResults = {
                                mode = batch.mode
                                tab = if (batch.mode == BenchmarkMode.STANDARD) STANDARD_BENCHMARK_RESULTS_TAB else 5
                            },
                            runs = history,
                            onExport = { requestExport(false, null) }
                        )
                    }
                }
            }
            if (tab == 4) {
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_261dd55b4b), Icons.Rounded.PlayArrow, !delegationBoard, { delegationBoard = false })
                        BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e4891d078f), Icons.Rounded.BarChart, delegationBoard, { delegationBoard = true })
                    }
                }
            }
            if (tab == STANDARD_BENCHMARK_TAB) {
                item(key = "standard_execution_policy") {
                    BenchmarkPolicyPicker(executionPolicy, enabled = session == null && progress == null) { executionPolicy = it }
                }
                item(key = "five_level_effort_comparison") {
                    val reasoningPreference = selectedReasoningPreference?.takeIf { it.first == selected?.uid }?.second
                    val comparison = remember(history, selected?.uid) {
                        val latest = history.filter { it.profileUid == selected?.uid && it.effortTrial != null }.maxByOrNull { it.startedAt }?.effortTrial?.comparisonId
                        dev.chungjungsoo.gptmobile.data.benchmark.benchmarkEffortComparisons(history.filter { it.effortTrial?.comparisonId == latest && latest != null }).firstOrNull()
                    }
                    BenchmarkEffortComparisonCard(
                        comparison,
                        enabled = reasoningPreference != null && selectedEligible && ready && session == null && progress == null && setupInspection?.checking != true,
                        profileUid = selected?.uid,
                        reasoningPreference = reasoningPreference,
                        onRun = { reasoningSelection, repeats ->
                            reasoningPreference?.let { preference -> selected?.uid?.let { uid -> viewModel.startEffortComparison(reasoningSelection, repeats, preference, uid) } }
                        }
                    )
                }
                if (debugMode) {
                    item(key = "instant_worker_comparison") {
                        SettingsPanel("Instant worker comparison") {
                            Text("Compare model-stage delivery with a matched fictional source fixture. This does not measure live search or screen rendering.", style = MaterialTheme.typography.bodySmall)
                            val supported = selected?.let { dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.supportsProfile(it) } == true
                            Button(
                                onClick = { confirmInstantProfile = selected?.uid },
                                enabled = supported && selectedEligible && ready && session == null && progress == null && setupInspection?.checking != true && !exporting
                            ) { Text("Compare single and dual workers") }
                            instantReplay?.let { report ->
                                Text("${report.samples.size}/${report.plannedTrials} trials observed · ${report.model}", style = MaterialTheme.typography.labelSmall)
                                val pairs = report.qualifiedPairs()
                                Text("${pairs.size}/${report.plannedTrials / 2} qualified pairs", style = MaterialTheme.typography.bodySmall)
                                dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantVariant.entries.forEach { variant ->
                                    val rows = report.samples.filter { it.variant == variant }
                                    val paired = pairs.map { if (variant == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkInstantVariant.SINGLE) it.first else it.second }
                                    val observed = paired.mapNotNull { it.firstVisibleModelTextMs }.sorted()
                                    val median = if (observed.isEmpty()) null else (observed[(observed.size - 1) / 2] / 2.0 + observed[observed.size / 2] / 2.0).roundToInt()
                                    val measuredTotals = rows.mapNotNull { it.usage?.totalTokens }
                                    val tokenLabel = if (measuredTotals.isNotEmpty() && measuredTotals.size == rows.size) {
                                        "${measuredTotals.sumOf { it.toLong() }} measured tokens"
                                    } else {
                                        "Token totals incomplete (${measuredTotals.size}/${rows.size})"
                                    }
                                    Text("${variant.name.lowercase().replaceFirstChar { it.uppercase() }} · ${rows.count { it.outcome == "COMPLETED" }}/${rows.size} complete · ${median?.let { "$it ms paired median" } ?: "No qualified pair"}")
                                    Text("Fixture marker and citation: ${rows.count { it.fixtureMarkerAndCitationMatched == true }}/${rows.size} · ${rows.sumOf { it.physicalRequestIds.size }} observed requests", style = MaterialTheme.typography.bodySmall)
                                    Text(tokenLabel, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            retainedExport?.takeIf { it.content == BenchmarkExportContent.INSTANT_REPLAY }?.let { artifact ->
                                TextButton(onClick = { requestExport(false, artifact) }, enabled = !exporting && !choosingExportDestination) { Text("Save comparison JSON") }
                            }
                        }
                    }
                }
                item(key = "standard_profile_benchmark") {
                    val policyHistory = standardHistory.filter { it.executionPolicy == executionPolicy }
                    val currentKey = selected?.let { benchmarkConfigKey(it, localEnvironment, executionPolicy) }
                    val lastRun = policyHistory.firstOrNull()
                    val originalBatch = lastRun?.batchId?.let { id -> batches.singleOrNull { it.id == id } }
                    val setup = setupInspection?.takeIf { it.profileUid == selected?.uid && it.configKey == currentKey && it.policy == executionPolicy }
                    val plan = remember(currentKey, executionPolicy, policyHistory) { benchmarkPlanPreview(currentKey, executionPolicy, policyHistory) }
                    UnifiedProfileBenchmarkPanel(
                        run = lastRun,
                        previous = lastRun?.let { current -> policyHistory.drop(1).firstOrNull { benchmarkRepeatComparisonIssue(current, it) == null } },
                        enabled = selectedEligible && ready && session == null && progress == null && setupInspection?.checking != true,
                        onRun = { viewModel.start(BenchmarkMode.STANDARD, executionPolicy = executionPolicy) },
                        onExport = { requestExport(false, null) },
                        exportEnabled = ready && !exporting && !choosingExportDestination,
                        currentConfigKey = currentKey,
                        configurationIssue = configurationIssue,
                        plan = plan,
                        setup = setup,
                        onCheckSetup = { viewModel.checkBenchmarkSetup(executionPolicy) },
                        setupEnabled = selected != null && ready && session == null && progress == null && setupInspection?.checking != true,
                        repeatHistory = policyHistory,
                        onRepeat = lastRun?.let { run -> { viewModel.repeatStandardBenchmark(run.id) } },
                        onMatchedMode = lastRun?.takeIf { it.executionPolicy in setOf(BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1, BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) }?.let { run -> { viewModel.repeatStandardBenchmark(run.id, matchedMode = true) } },
                        onQuickRetest = lastRun?.let { run -> { viewModel.repeatStandardBenchmark(run.id, quickRetest = true) } },
                        onReasoningTrial = lastRun?.let { run -> { viewModel.repeatStandardBenchmark(run.id, reasoningTrial = true) } },
                        reasoningTrialIssue = lastRun?.let { run ->
                            benchmarkRepeatPlanIssue(run, originalBatch, run.configKey)
                                ?: selected?.let { profile -> dev.chungjungsoo.gptmobile.data.benchmark.benchmarkReasoningRepeatProfileIssue(originalBatch?.items?.singleOrNull { it.runId == run.id }?.profile, profile, localEnvironment) }
                                ?: if (selected == null) "Select the original profile." else null
                        },
                        onRetestBlocked = lastRun?.let { run -> { viewModel.retestBlockedWorkloads(run.id) } },
                        repeatIssue = lastRun?.let { benchmarkRepeatPlanIssue(it, originalBatch, currentKey) },
                        onRepair = lastRun?.takeIf { run ->
                            originalBatch?.let { batch ->
                                batch.supportsCurrentSuiteRetry() && batch.items.singleOrNull { it.runId == run.id }?.state in setOf(BenchmarkQueueState.FAILED, BenchmarkQueueState.BLOCKED, BenchmarkQueueState.INTERRUPTED)
                            } == true
                        }?.let { run -> { viewModel.repairStandardBenchmark(run.id) } }
                    )
                }
            } else if (tab == STANDARD_BENCHMARK_RESULTS_TAB) {
                if (standardHistory.isEmpty()) {
                    item {
                        Text("Run a Standard benchmark to see category scores and coverage.")
                        TextButton(onClick = { tab = STANDARD_BENCHMARK_TAB }) { Text("Open benchmark") }
                    }
                }
                items(standardHistory.take(30), key = { "standard.result.${it.id}" }) { run ->
                    UnifiedProfileBenchmarkPanel(
                        run = run,
                        previous = standardHistory.firstOrNull { it.startedAt < run.startedAt && it.configKey == run.configKey && it.executionPolicy == run.executionPolicy },
                        onExport = { requestExport(false, null) },
                        exportEnabled = ready && !exporting && !choosingExportDestination,
                        repeatHistory = standardHistory,
                        enabled = selectedEligible && ready && session == null && progress == null && setupInspection?.checking != true,
                        onRetestBlocked = { viewModel.retestBlockedWorkloads(run.id) }
                    )
                }
            } else if (tab == ENGINEERING_BENCHMARK_TAB) {
                item(key = "engineering_comparison_workspace") {
                    BenchmarkEngineeringWorkspace(viewModel, profiles, history, session != null || progress != null, ready) { requestExport(false, null) }
                }
            } else if (tab == APP_AUDIT_TAB) {
                auditLabelWarning?.let { warning -> item { Text(warning, style = MaterialTheme.typography.bodySmall) } }
                item(key = "app_audit_controls") {
                    AppAuditControls(
                        ready = ready,
                        busy = session != null || progress != null,
                        allowNetworkReads = allowAuditNetworkReads,
                        onAllowNetworkReads = { allowAuditNetworkReads = it },
                        modelProfiles = auditModelCandidates,
                        selectedProfileIds = auditProfileIds,
                        onToggleProfile = { id -> auditProfileIds = if (id in auditProfileIds) auditProfileIds - id else auditProfileIds + id },
                        onStart = { mode ->
                            if (viewModel.startAppAudit(AppAuditOptions(allowNetworkReads = allowAuditNetworkReads, selectedProfileIds = auditProfileIds, mode = mode))) {
                                selectedAuditId = null
                                cancellationRequestedFor = null
                            }
                        }
                    )
                }
                item(key = "github_ai_audit_controls") {
                    GitHubAiProfileAuditControls(
                        profiles = auditModelCandidates,
                        ready = ready,
                        busy = session != null || progress != null,
                        qualification = { GitHubQualificationPanel(it, viewModel) },
                        onStart = { profileUid, allActions, strictDeterministic ->
                            if (viewModel.startGitHubToolAudit(profileUid, allActions, strictDeterministic)) cancellationRequestedFor = null
                        }
                    )
                }
                val githubProfileRuns = batches.filter { it.mode == BenchmarkMode.GITHUB_INTEGRATION }.sortedByDescending { it.createdAt }.take(5)
                if (githubProfileRuns.isNotEmpty()) {
                    item(key = "github_ai_audit_saved_header") {
                        Text("Saved GitHub AI tool audits", style = MaterialTheme.typography.titleMedium)
                    }
                    items(githubProfileRuns, key = { "github.ai.audit." + it.id }) { batch ->
                        BenchmarkQueueCard(
                            batch,
                            session == batch.id,
                            viewModel::skipProfile,
                            requestCancel,
                            onResume = { viewModel.resumeRemaining(batch.id) },
                            onRetry = { viewModel.retryFailed(batch.id) },
                            onRunCurrentSuite = { viewModel.runFailedWithCurrentSuite(batch.id) },
                            onRunWithProfileSettings = { viewModel.retryFailed(batch.id, BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) },
                            onResults = {
                                selectedGitHubAuditId = batch.id
                            },
                            runs = history,
                            onExport = { requestExport(false, null) }
                        )
                    }
                }
                if (selectedAudit == null) {
                    item { Text("No app audit has been recorded. Run an audit to see its accepted plan, measured coverage and category results.") }
                } else {
                    if (auditBatches.size > 1) {
                        item {
                            val index = auditBatches.indexOf(selectedAudit)
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Saved audit ${index + 1} of ${auditBatches.size}", style = MaterialTheme.typography.labelMedium)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { selectedAuditId = auditBatches[index - 1].id }, enabled = index > 0) { Text("Newer audit") }
                                    TextButton(onClick = { selectedAuditId = auditBatches[index + 1].id }, enabled = index < auditBatches.lastIndex) { Text("Older audit") }
                                }
                            }
                        }
                    }
                    item(key = "audit.${selectedAudit.id}.result") {
                        AppAuditResultCard(
                            batch = selectedAudit,
                            active = session == selectedAudit.id,
                            cancellationRequested = cancellationRequestedFor == selectedAudit.id,
                            exportEnabled = ready && !exporting && !choosingExportDestination,
                            resumeEnabled = ready && session == null,
                            onCancel = requestCancel,
                            onResume = {
                                cancellationRequestedFor = null
                                viewModel.resumeRemaining(selectedAudit.id)
                            },
                            onExport = { requestAuditExport(selectedAudit.id) }
                        )
                    }
                    appAuditEvidenceContent(
                        selectedAudit,
                        auditTargetNames,
                        onOpenAuditConnection,
                        onPrepareModelBenchmark = if (ready && session == null && progress == null) {
                            { entry ->
                                viewModel.prepareAuditModelBenchmark(selectedAudit.id, entry) {
                                    mode = BenchmarkMode.QUICK
                                    tab = 0
                                }
                            }
                        } else {
                            null
                        },
                        onOpenGatewaySettings = onOpenAuditGatewayProfile?.let { open -> { entry -> viewModel.openAuditGatewaySettings(entry, open) } },
                        onCheckGateway = if (ready && session == null) viewModel::checkAuditGateway else null
                    )
                }
            } else if (tab == 6) {
                item {
                    SettingsPanel("Export benchmark data") {
                        Text("Save every stored run, sample, score table and local runtime qualification. Includes all profiles and dates, regardless of the current filters.")
                        Button(onClick = { requestExport(false, null) }, enabled = !exporting && !choosingExportDestination && ready) {
                            Text(
                                if (exporting) {
                                    "Exporting…"
                                } else if (choosingExportDestination) {
                                    "Choose a destination…"
                                } else {
                                    "Export all benchmark data"
                                }
                            )
                        }
                        TextButton(onClick = { tab = APP_AUDIT_TAB }) { Text("Choose an app audit to export its evidence") }
                    }
                }
            } else if (tab == 7 && debugMode) {
                item {
                    SettingsPanel("Model diagnostic benchmark") {
                        Text("Runs the selected model's full benchmark suite and records per-test memory, thermal and battery samples alongside timings, tokens, tool results and score dimensions. Provider usage is billed normally.")
                        Button(onClick = viewModel::startDebugBenchmark, enabled = selectedEligible && ready && progress == null) { Text("Run full model diagnostics") }
                        TextButton(onClick = { requestExport(true, null) }, enabled = !exporting && !choosingExportDestination && ready) { Text("Export diagnostic data & score breakdown") }
                        TextButton(onClick = { confirmPrivateProfileExport = true }, enabled = !exporting && !choosingExportDestination && ready) { Text("Export private diagnostics") }
                    }
                }
                items(history.filter { it.diagnosticMode }, key = { "debug.${it.id}" }) { run ->
                    SettingsPanel(run.profileName) {
                        val currentRow = snapshot?.rows?.firstOrNull { run.id in it.sourceRunIds }
                        val result = benchmarkRating(listOf(run), run.local).copy(
                            score = currentRow?.overall?.roundToInt(),
                            dimensions = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkScoreDimensions(currentRow, run.local)
                        )
                        Text("${result.grade} · ${run.samples.size} trials · ${run.resources.size} resource samples")
                        result.dimensions.forEach { dimension -> Text("${dimension.label}: ${dimension.score?.let { "%.1f".format(it) } ?: "Not measured"} · weight ${dimension.weight}", style = MaterialTheme.typography.bodySmall) }
                        run.samples.forEach { sample -> Text("${sample.label}: ${sample.outcome} · ${sample.durationMs} ms · ${sample.outputTokens} tokens · first text ${sample.firstTextMs ?: "—"} ms", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            } else if (tab == 2) {
                item { BenchmarkScoreboardPanel(dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardKind.MODEL, onRun = { tab = 0 }) }
                item { BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_fee0cd4cdb), Icons.Rounded.BarChart, onClick = { tab = 1 }) }
            } else if (tab == 4 && delegationBoard) {
                item { BenchmarkScoreboardPanel(dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardKind.DELEGATION, onRun = { delegationBoard = false }) }
            } else if (tab == 5) {
                benchmarkResultsContent(
                    mode = mode,
                    enabled = progress == null,
                    profiles = profiles,
                    results = resultPresentations,
                    scoreRows = snapshot?.rows.orEmpty(),
                    retests = retests,
                    backendComparisons = backendComparisons,
                    onMode = { mode = it },
                    onRun = { tab = 0 }
                )
            } else if (tab == 3) {
                item { RecentBenchmarkComparison(profileHistory) }
                item { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e8466c66e4, profileHistory.size), style = MaterialTheme.typography.titleLarge) }
                item { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_34e19fef52), style = MaterialTheme.typography.bodySmall) }
                if (profileHistory.isEmpty()) item { BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_0a995dffa4)) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_133bb74c5a)) } }
                items(profileHistory, key = { it.id }) { run ->
                    BenchmarkHistoryCard(run, selected?.let { profile -> run.executionPolicy?.let { run.configKey == benchmarkConfigKey(profile, localEnvironment, it) } } == true, progress == null, { deleteId = run.id }, snapshot?.rows?.firstOrNull { it.sourceRunIds == listOf(run.id) })
                }
                legacyReport?.let { report ->
                    item {
                        BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_3e4530108b)) {
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_79142200ad), style = MaterialTheme.typography.labelSmall)
                            Text(report, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else if (selected == null) {
                item { BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_8a75f92384)) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e992833393)) } }
            } else {
                if (tab == 1) {
                    item {
                        Column {
                            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_6aa7be6fc4), style = MaterialTheme.typography.labelMedium)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(7 to "7 days", 30 to "30 days", 0 to "Stored history").forEach { (value, label) ->
                                    FilterChip(days == value, { viewModel.selectRange(value) }, label = { Text(label) })
                                }
                            }
                        }
                    }
                }
                when (tab) {
                    4 -> {
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_6e4feb616c)) {
                                BenchmarkPlanPicker(delegationMode, progress == null) { delegationMode = it }
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e530b5e7b1), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_99d46c7b5b), style = MaterialTheme.typography.bodySmall)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(pairedComparison, { viewModel.pairedComparison.value = it }, enabled = progress == null)
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_f8f62607ba))
                                }
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e566b8dcfa, selected.name), fontWeight = FontWeight.SemiBold)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_1558a85651), style = MaterialTheme.typography.labelLarge)
                                BenchmarkProfilePicker(benchmarkReviewers, benchmarkReviewer, progress == null, viewModel::selectBenchmarkReviewer)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_b68c419c0c), style = MaterialTheme.typography.bodySmall)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e3e1c36cae), style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e909b897a8), Icons.Rounded.SelectAll, onClick = viewModel::selectAllDelegates, enabled = progress == null)
                                    BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_d0f86d2093), Icons.Rounded.Deselect, onClick = viewModel::clearDelegates, enabled = progress == null)
                                }
                                delegates.forEach { helper ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(selectedDelegates.any { it.uid == helper.uid }, { viewModel.toggleDelegate(helper) }, enabled = progress == null)
                                        Column(Modifier.weight(1f)) {
                                            Text(helper.name, fontWeight = FontWeight.SemiBold)
                                            Text("${helper.compatibleType.name} · ${helper.model}", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                if (delegates.isEmpty()) Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_44433acfbb))
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ed08a01807, if (delegationMode == BenchmarkMode.QUICK) 5 else 50), style = MaterialTheme.typography.bodySmall)
                                Button(onClick = { viewModel.startDelegationBatch(delegationMode) }, enabled = selectedEligible && ready && progress == null && benchmarkReviewer != null && selectedDelegates.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_2cf971db8e, delegationMode.label, selectedDelegates.size), Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        val latestDelegation = scoreboardRuns.filter { it.kind == dev.chungjungsoo.gptmobile.data.benchmark.ScoreboardKind.DELEGATION && it.plan == delegationMode && it.primaryProvider == selected.compatibleType.name && it.primaryModel == selected.model.trim() }
                            .sortedByDescending { it.startedAt }.distinctBy { it.identity }
                        items(latestDelegation) { data ->
                            dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboard.evaluate(data)?.let { entry ->
                                ScoreboardScores(entry, previousScoreboardEntry(data, scoreboardRuns), "Latest retest · ${data.model}")
                            }
                        }
                        item { BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_dfd7a4833e), Icons.Rounded.BarChart, onClick = { delegationBoard = true }, modifier = Modifier.fillMaxWidth()) }
                    }

                    0 -> {
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_4b446a5e52)) {
                                BenchmarkPlanPicker(mode, progress == null, includeDiagnostics = true, includeCpuExperiment = cpuExperimentEligible, includePerformance = cpuExperimentEligible) { mode = it }
                                BenchmarkPolicyPicker(executionPolicy, progress == null) { executionPolicy = it }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_cc97ecc157), style = MaterialTheme.typography.titleSmall)
                                        Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_c73d7a91dd), style = MaterialTheme.typography.bodySmall)
                                    }
                                    SettingsHelpIcon(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e4dc79b946))
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_7de7a0624a, selectedBenchmarks.size, benchmarkCandidates.size), style = MaterialTheme.typography.labelLarge)
                                    Box {
                                        IconButton(onClick = { benchmarkOptionsExpanded = true }, enabled = progress == null) {
                                            Icon(Icons.Rounded.Tune, "Choose benchmark models", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        DropdownMenu(
                                            expanded = benchmarkOptionsExpanded,
                                            onDismissRequest = { benchmarkOptionsExpanded = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_3a311ebe92)) },
                                                leadingIcon = { Icon(Icons.Rounded.SelectAll, null) },
                                                onClick = { viewModel.selectAllBenchmarks() }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_71f2343818)) },
                                                leadingIcon = { Icon(Icons.Rounded.Deselect, null) },
                                                onClick = { viewModel.clearBenchmarks() }
                                            )
                                            benchmarkCandidates.forEach { candidate ->
                                                val checked = selectedBenchmarks.any { it.uid == candidate.uid }
                                                DropdownMenuItem(
                                                    text = {
                                                        Column {
                                                            Text(candidate.name)
                                                            Text(candidate.model, style = MaterialTheme.typography.labelSmall)
                                                        }
                                                    },
                                                    leadingIcon = {
                                                        Checkbox(
                                                            checked = checked,
                                                            onCheckedChange = null
                                                        )
                                                    },
                                                    onClick = { viewModel.toggleBenchmarkProfile(candidate) }
                                                )
                                            }
                                        }
                                    }
                                }
                                selectedBenchmarks.forEachIndexed { index, chosen ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("${index + 1}. ${chosen.name}", Modifier.weight(1f))
                                        TextButton(onClick = { viewModel.moveSelectedProfile(chosen.uid, -1) }, enabled = session == null && index > 0) { Text("Up") }
                                        TextButton(onClick = { viewModel.moveSelectedProfile(chosen.uid, 1) }, enabled = session == null && index < selectedBenchmarks.lastIndex) { Text("Down") }
                                    }
                                }
                                Button(
                                    onClick = { viewModel.startStandardBatch(mode, executionPolicy) },
                                    enabled = ready && progress == null && selectedBenchmarks.isNotEmpty(),
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(containerColor = tint, contentColor = if (tint.luminance() > .5f) Color.Black else Color.White)
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Text(
                                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_eb0993963c, mode.label, selectedBenchmarks.size * benchmarkSuite(mode).size),
                                        Modifier.padding(start = 8.dp)
                                    )
                                }
                                BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_c8624a55ae, (selected.name).toString()), Icons.Rounded.PlayArrow, onClick = { viewModel.start(mode, executionPolicy = executionPolicy) }, enabled = selectedEligible && ready && progress == null, modifier = Modifier.fillMaxWidth())
                                if (activeRequests && progress == null) Text("The queue will wait for current work and yield between trials to interactive requests.", style = MaterialTheme.typography.labelSmall)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_f0a6512884), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (latestScoreboard != null) item { ScoreboardScores(latestScoreboard, previousScoreboard, "Latest run · retest changes") }
                        item { BenchmarkScoreCard(rating, local, activeScore?.sourceRunIds?.size ?: 0, mode) }
                        activeScore?.let { score -> item { Text("Latest attempt: ${score.latestAttemptStatus.lowercase()} · availability ${score.availability?.let { "%.0f%%".format(it) } ?: "unknown"} · ${listOfNotNull(score.backend, score.accelerator).joinToString(" / ")}") } }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_37c194cbad)) {
                                IntelligenceResults(activeScore?.intelligence, mode == BenchmarkMode.QUICK, previousScore?.intelligence)
                            }
                        }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_daa66a9629)) {
                                BenchmarkCoverage(profileHistory.firstOrNull { it.mode == mode && it.suiteVersion == dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry.VERSION }, mode)
                            }
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BenchmarkTile("First response", formatLatency(rating.medianFirstTextMs), "median first text", Modifier.weight(1f), tint)
                                BenchmarkTile("Generation speed", rating.medianSpeed?.let { "${if (rating.estimatedSpeed) "≈ " else ""}%.1f".format(it) } ?: "—", "reference units / second", Modifier.weight(1f), tint)
                            }
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BenchmarkTile("Delivery completion", activeScore?.reliability?.let { "${it.roundToInt()}%" } ?: "—", "Dispatched attempts", Modifier.weight(1f), tint)
                                BenchmarkTile(
                                    "Tool success",
                                    when {
                                        "tools" in activeScore?.unsupportedCategories.orEmpty() && rating.toolSuccessPercent == null -> "Unsupported"
                                        else -> percent(rating.toolSuccessPercent)
                                    },
                                    "Validated fixture calls",
                                    Modifier.weight(1f),
                                    tint
                                )
                            }
                        }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_74a5983a25)) {
                                if (previousScore != null) Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_13124fb6a2), style = MaterialTheme.typography.bodySmall)
                                rating.dimensions.forEach { dimension ->
                                    BenchmarkRatingBar(dimension.label, dimension.score, missing = benchmarkMissingScoreLabel(activeScore, dimension.label), previous = dev.chungjungsoo.gptmobile.data.benchmark.benchmarkScoreDimensions(previousScore, local).firstOrNull { it.label == dimension.label }?.score)
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_40cd6a3958, dimension.weight, dimension.detail), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_6be7d01034)) {
                                MetricLine("p95 first response", formatLatency(rating.p95FirstTextMs))
                                MetricLine("Median request time", formatLatency(rating.medianDurationMs))
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_58e16095e8, dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry.VERSION), style = MaterialTheme.typography.bodySmall)
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e732ed457a), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        item { BenchmarkAction(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_11e7db4864), Icons.Rounded.Memory, showToolHealth, { showToolHealth = !showToolHealth }, modifier = Modifier.fillMaxWidth()) }
                        if (showToolHealth) {
                            item {
                                BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ac3a6cc1cb)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(health.lastStatus, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                        SettingsHelpIcon(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_4371adca9b))
                                    }
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_d37369ab2c, health.contextTokens, health.evidenceBytes), style = MaterialTheme.typography.bodySmall)
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ebf52ca1cc, health.selected.joinToString().ifBlank { androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_f2953d2931) }), style = MaterialTheme.typography.bodySmall)
                                    if (health.omitted.isNotEmpty()) Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ae1775c87f, health.omitted.joinToString()), style = MaterialTheme.typography.bodySmall)
                                    val unknown = androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.unknown)
                                    Text(
                                        androidx.compose.ui.res.stringResource(
                                            dev.chungjungsoo.gptmobile.R.string.v0950_text_60c722e402,
                                            health.retainedBytes?.toString() ?: unknown,
                                            health.admittedBytes?.toString() ?: unknown,
                                            health.supportingEvidence
                                        ),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_1673713f9a, health.lastTool, health.lastError ?: androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_768ac4641b), health.dispatched, health.compacted), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    1 -> {
                        val rows = everyday.filter { it.profileUid == selected.uid && it.metrics.model == selected.model && it.metrics.provider == selected.compatibleType.name }
                        val toolMetrics = everydayTools.firstOrNull { it.profileUid == selected.uid && it.model == selected.model && it.provider == selected.compatibleType.name }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_73d69870d1, rangeLabel)) {
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_fe2c58ddfb), style = MaterialTheme.typography.bodySmall)
                                MetricLine("Tool success", percent(toolMetrics?.successPercent))
                                MetricLine("Tool completions / failures", "${toolMetrics?.completed ?: 0} / ${toolMetrics?.failed ?: 0}")
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_3382a238f9), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (rows.isEmpty()) item { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_6bc7e7d523)) }
                        items(rows, key = { it.key }) { row -> EverydayPerformanceCard(row, local) { detailKey = row.key } }
                        item {
                            BenchmarkPanel(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_316e1aa774)) {
                                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_0964400565), style = MaterialTheme.typography.bodySmall)
                                PerformanceScatter(rows) { detailKey = it }
                            }
                        }
                    }
                }
            }
        }
    }
    if (detail != null) ModalBottomSheet(onDismissRequest = { detailKey = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { ProfilePerformanceDetails(detail) }
    if (deleteId != null) {
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_2fc0a25a06)) },
            text = { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_76488c74ee)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteId?.let(viewModel::delete)
                    deleteId = null
                }) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_b26de372b4)) }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_c0774c1850)) } }
        )
    }
}

@Composable
private fun BenchmarkProfilePicker(profiles: List<PlatformV2>, selected: PlatformV2?, enabled: Boolean, onSelect: (PlatformV2) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Card(onClick = { expanded = true }, enabled = enabled && profiles.isNotEmpty(), shape = RoundedCornerShape(20.dp)) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val local = selected?.compatibleType == ClientType.LITERT_LM
                Icon(if (local) Icons.Rounded.Memory else Icons.Rounded.Cloud, null, tint = benchmarkTint(local), modifier = Modifier.size(28.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(selected?.name ?: androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_cbd1b31ddb), style = MaterialTheme.typography.titleMedium)
                    Text(selected?.model.orEmpty(), style = MaterialTheme.typography.bodySmall)
                    if (selected != null) Text(if (local) androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_60b2d0e1b3, (selected.accelerator?.uppercase() ?: "AUTO").toString()) else androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_64c4d479f0, (selected.compatibleType.name).toString()), style = MaterialTheme.typography.labelSmall, color = benchmarkTint(local))
                }
                Icon(Icons.Rounded.ExpandMore, "Choose AI profile")
            }
        }
        DropdownMenu(expanded, { expanded = false }) {
            profiles.forEach { item ->
                val local = item.compatibleType == ClientType.LITERT_LM
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(item.name)
                            Text(item.model, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    leadingIcon = { Icon(if (local) Icons.Rounded.Memory else Icons.Rounded.Cloud, if (local) "Local" else "Remote", tint = benchmarkTint(local)) },
                    onClick = {
                        onSelect(item)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun BenchmarkScoreCard(rating: BenchmarkRating, local: Boolean, runs: Int, mode: BenchmarkMode) {
    val tint = benchmarkTint(local)
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = .1f))) {
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { (rating.score ?: 0) / 100f }, modifier = Modifier.fillMaxSize(), color = tint, strokeWidth = 7.dp, trackColor = tint.copy(alpha = .15f))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(rating.score?.toString() ?: "—", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = tint)
                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_3dbf43865a), style = MaterialTheme.typography.labelSmall)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BenchmarkTypeBadge(local)
                Text(if (rating.score == null) "Provisional · Unranked" else rating.grade, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_4ee0073c2e, mode.label, runs, rating.measuredWeight), style = MaterialTheme.typography.bodySmall)
                Text(
                    if (rating.score == null) {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_5be5ffe1ef)
                    } else if (runs < 3) {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_8cc532c4e8)
                    } else {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ba6b18fb94, (rating.sampleCount).toString())
                    },
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun BenchmarkTile(title: String, value: String, subtitle: String, modifier: Modifier, tint: Color) {
    Card(modifier, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.headlineSmall, color = tint)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EverydayPerformanceCard(row: ProfilePerformance, local: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BenchmarkTypeBadge(local)
            Text(row.name, style = MaterialTheme.typography.titleMedium)
            Text(row.metrics.model, style = MaterialTheme.typography.bodySmall)
            MetricLine("Median / p95 request", "${formatLatency(row.metrics.medianLatencyMs)} / ${formatLatency(row.metrics.p95LatencyMs)}")
            MetricLine("First text", formatLatency(row.metrics.medianFirstTokenMs))
            MetricLine("Reported output / request second", row.metrics.outputTokensPerSecond?.let { "%.1f tok/s".format(it) } ?: "Not reported")
            MetricLine("Completion success", percent(row.successPercent))
            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_657bdeb07c, row.metrics.requests), style = MaterialTheme.typography.labelSmall, color = benchmarkTint(local))
        }
    }
}

@Composable
private fun BenchmarkHistoryCard(run: BenchmarkRun, current: Boolean, canDelete: Boolean, onDelete: () -> Unit, acceptedScore: dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreRow? = null) {
    var expanded by rememberSaveable(run.id) { mutableStateOf(false) }
    val portable = remember(run) { dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboard.fromRun(run)?.let(dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkScoreboard::evaluate) }
    val score = acceptedScore?.takeIf { it.verified }?.overall?.takeIf { it.isFinite() }
    Card(onClick = { expanded = !expanded }, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BenchmarkTypeBadge(run.local)
                Text(
                    if (run.canceled) {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ad27889799)
                    } else if (run.stoppedReason != null) {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_f4a4aa0438)
                    } else if (!run.finished) {
                        androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_ec8913fc87)
                    } else {
                        score?.let { benchmarkMetricText(it, "/ 100", 1) } ?: "Provisional · Unranked"
                    },
                    color = benchmarkTint(run.local),
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text("${run.mode.label}${run.delegationPlan?.let { " · ${it.label}" }.orEmpty()} · ${benchmarkDate(run.startedAt)}", style = MaterialTheme.typography.titleSmall)
            Text("Request policy: ${run.executionPolicy?.label ?: "Unknown (historical)"} · overall ${score?.let { benchmarkMetricText(it, "/ 100", 1) } ?: "not available"}", style = MaterialTheme.typography.labelSmall)
            if (portable != null) Text("Historical portable capability score: ${benchmarkMetricText(portable.score, "/ 100", 1)} · its retained scoreboard policy", style = MaterialTheme.typography.labelSmall)
            Text(run.model, style = MaterialTheme.typography.bodySmall)
            Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_be0ee8da37, run.samples.count { it.outcome == BenchmarkOutcome.PASSED }, run.samples.size, dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSuiteForRun(run).size, if (current) androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_c328dc1cfc) else androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_41e72c8d79)), style = MaterialTheme.typography.labelSmall)
            run.stoppedReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Text(if (expanded) androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_5bb12f0764) else androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_2994ed039e), style = MaterialTheme.typography.labelLarge, color = benchmarkTint(run.local))
            if (expanded) {
                MetricLine("Device", run.device)
                if (run.local) {
                    MetricLine("Actual runtime", listOfNotNull(run.backend, run.accelerator).joinToString(" · ").ifBlank { "Not observed" })
                    MetricLine("Engine loaded before run", if (run.engineWasLoaded) "Yes; may be another model" else "No")
                }
                MetricLine("Peak sampled client memory", run.peakClientPssKb?.let { "${it / 1024} MiB PSS" } ?: "Not sampled")
                MetricLine("Thermal before / after", "${thermalLabel(run.thermalBefore)} / ${thermalLabel(run.thermalAfter)}")
                MetricLine("Battery before / after", "${run.batteryBefore?.let { "$it%" } ?: "—"} / ${run.batteryAfter?.let { "$it%" } ?: "—"}")
                Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_305682051e), style = MaterialTheme.typography.labelSmall)
                run.samples.forEach { sample ->
                    HorizontalDivider()
                    Text(sample.label, fontWeight = FontWeight.SemiBold)
                    Text(sample.outcome.name.lowercase().replace('_', ' '), color = if (sample.outcome in setOf(BenchmarkOutcome.ERROR, BenchmarkOutcome.FAILED, BenchmarkOutcome.TIMED_OUT)) MaterialTheme.colorScheme.error else benchmarkTint(run.local), style = MaterialTheme.typography.labelLarge)
                    MetricLine("Duration / first text", "${formatLatency(sample.durationMs)} / ${formatLatency(sample.firstTextMs)}")
                    if (sample.reconnectAttempts > 0) MetricLine("Connection retries", sample.reconnectAttempts.toString())
                    if (sample.intelligenceAnswers.isNotEmpty()) {
                        val retained = dev.chungjungsoo.gptmobile.data.benchmark.IntelligenceBenchmark.gradeRetained(sample, if (run.suiteVersion >= 7) 3 else 2)
                        val answers = retained?.answers ?: sample.intelligenceAnswers
                        MetricLine("Reasoning accuracy", "${answers.values.count { it }}/${answers.size} correct")
                        MetricLine("Raw JSON compliance / parseable", "${retained?.formatCompliant ?: sample.intelligenceFormatCompliant ?: "unknown"} / ${retained?.parseable ?: sample.intelligenceParseable ?: "unknown"}")
                        retained?.correction?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    MetricLine("Output tokens · cumulative request", "${if (sample.estimatedTokens) "≈ " else ""}${sample.outputTokens}")
                    MetricLine("Input token source", "${sample.inputTokenSource} · ${sample.inputTokenConfidence}")
                    MetricLine("Output token source", "${sample.outputTokenSource} · ${sample.outputTokenConfidence}")
                    if (sample.phaseElapsedMs.isNotEmpty()) MetricLine("Observed phases", sample.phaseElapsedMs.entries.joinToString { "${it.key.replace('_', ' ')} ${it.value} ms" })
                    sample.admissionWaitMs?.let { MetricLine("Resource wait", "$it ms") }
                    sample.cleanupDurationMs?.let { MetricLine("Cleanup", "$it ms · ${sample.cleanupReceipt ?: "unknown"}") }
                    sample.nativeIdentity?.let { identity ->
                        MetricLine("Worker / measurement lease", "${identity.workerGenerationId ?: "unknown"} / ${identity.measurementLeaseId ?: "unknown"}")
                        MetricLine("Observed offload / configured layers", "${identity.actualOffloadLayers ?: "unknown"} / ${identity.configuredOffloadLayers ?: "unknown"}")
                        MetricLine("Engine / driver identity", "${identity.engineInstanceId ?: "unknown"} / ${identity.driverIdentity ?: "unknown"}")
                    }
                    MetricLine("Longest text pause", formatLatency(sample.longestGapMs))
                    sample.pairedComparison?.let { pair ->
                        MetricLine("Supported fixture facts · primary / delegated", "${pair.primaryOnlyFacts}/${pair.requiredFacts} · ${pair.delegatedFacts}/${pair.requiredFacts}")
                        MetricLine("Wall time · primary / delegated", "${pair.primaryOnlyMillis} / ${pair.delegatedMillis} ms")
                        MetricLine("All accounted tokens · primary / delegated", "${pair.primaryOnlyTokens} / ${pair.delegatedTokens} · ${pair.tokenProvenance}")
                        Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_015b1ee190, pair.taskClass, pair.rubricVersion, pair.order, pair.warmState, pair.cost))
                    }
                    sample.nativeMetrics?.takeIf { it.isValid }?.let { native ->
                        MetricLine("Native decode / prefill tok/s · last segment", String.format(java.util.Locale.US, "%.1f / %.1f", native.decodeTokensPerSecond, native.prefillTokensPerSecond))
                        Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_0aa4f852ac, native.decodeTokens, native.prefillTokens), style = MaterialTheme.typography.bodySmall)
                    }
                    if (sample.category == "tools") MetricLine("Successful fixture calls", "${sample.successfulToolCalls} / ${sample.toolCalls}")
                    (sample.timingExclusionReason ?: sample.error)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (sample.preview.isNotEmpty()) Text(sample.preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onDelete, enabled = canDelete) { Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_4733f5d14b), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun BenchmarkPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun BenchmarkTypeBadge(local: Boolean) {
    val tint = benchmarkTint(local)
    Surface(color = tint.copy(alpha = .12f), shape = RoundedCornerShape(10.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(if (local) Icons.Rounded.Memory else Icons.Rounded.Cloud, null, tint = tint, modifier = Modifier.size(16.dp))
            Text(if (local) androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_e4f82851f6) else androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.v0950_text_aa956cb103), color = tint, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun benchmarkTint(local: Boolean): Color {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    return if (local) {
        if (dark) Color(0xFF72DACA) else Color(0xFF006B60)
    } else {
        if (dark) Color(0xFFD2BBFF) else Color(0xFF6942B7)
    }
}

private fun percent(value: Double?): String = value?.let { "%.0f%%".format(it) } ?: "—"
private fun benchmarkDate(time: Long): String = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))
private fun thermalLabel(status: Int?): String = when (status) {
    0 -> "Normal"
    1 -> "Light"
    2 -> "Moderate"
    3 -> "Severe"
    4 -> "Critical"
    5 -> "Emergency"
    6 -> "Shutdown"
    else -> "—"
}

internal fun measuredBenchmarkHistory(history: List<BenchmarkRun>): List<BenchmarkRun> =
    history.mapNotNull { run ->
        if (!run.finished || run.canceled || run.stoppedReason != null || run.targetedRetestOfRunId != null) return@mapNotNull null
        val trials = run.samples.filterNot { it.warmup }
        if (trials.isEmpty()) return@mapNotNull null
        if (trials.size == run.samples.size) run else run.copy(samples = trials)
    }.sortedByDescending { it.startedAt }

@Composable
private fun RecentBenchmarkComparison(history: List<BenchmarkRun>) {
    val complete = remember(history) { measuredBenchmarkHistory(history) }
    val modes = complete.map { it.mode }.distinct()
    if (modes.isEmpty()) return
    var chosen by rememberSaveable { mutableStateOf("") }
    val mode = modes.firstOrNull { it.name == chosen } ?: modes.first()
    val latest = complete.first { it.mode == mode }
    val baselines = remember(complete, latest) { complete.filter { comparableBenchmark(latest, it) } }
    var baselineId by rememberSaveable(latest.id) { mutableStateOf<String?>(null) }
    val previous = baselines.firstOrNull { it.id == baselineId } ?: baselines.firstOrNull()
    val matched = remember(latest, previous) {
        if (previous == null) {
            latest.samples.indices.filter { latest.samples[it].outcome == BenchmarkOutcome.PASSED }
        } else {
            matchedBenchmarkTrials(latest.samples, previous.samples)
        }
    }
    BenchmarkPanel("Compare completed tests") {
        if (modes.size > 1) {
            SettingsTabs(modes.map { it.label }, modes.indexOf(mode)) { chosen = modes[it].name }
        }
        Text(latest.model, style = MaterialTheme.typography.titleMedium)
        if (previous != null) {
            if (baselines.size > 1) {
                var expanded by remember(latest.id) { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { expanded = true }) {
                        Text("Compare with ${benchmarkDate(previous.startedAt)}")
                        Icon(Icons.Rounded.ExpandMore, null)
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        baselines.forEach { candidate ->
                            DropdownMenuItem(
                                text = {
                                    val count = candidate.samples.count { it.outcome == BenchmarkOutcome.PASSED }
                                    Text("${benchmarkDate(candidate.startedAt)} · $count/${candidate.samples.size} passed")
                                },
                                onClick = {
                                    baselineId = candidate.id
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }
            val passChange = latest.samples.count { it.outcome == BenchmarkOutcome.PASSED } - previous.samples.count { it.outcome == BenchmarkOutcome.PASSED }
            MetricLine("Change in tests passed", if (passChange > 0) "+$passChange" else passChange.toString())
            val differences = matched.mapNotNull { i ->
                val now = latest.samples[i].durationMs
                val before = previous.samples[i].durationMs
                if (now > 0 && before > 0) now - before else null
            }
            if (differences.isEmpty()) {
                Text("No shared successful trials with measured times.", style = MaterialTheme.typography.bodySmall)
            } else {
                val delta = differences.average().toLong()
                val change = when {
                    delta < 0 -> "${-delta} ms faster"
                    delta > 0 -> "$delta ms slower"
                    else -> "Unchanged"
                }
                MetricLine("Mean duration change", change)
                Text("Based on ${differences.size} of ${latest.samples.size} trials.", style = MaterialTheme.typography.bodySmall)
            }
        }
        listOfNotNull(latest, previous).forEachIndexed { index, run ->
            val passed = run.samples.filter { it.outcome == BenchmarkOutcome.PASSED }
            Text("${if (index == 0) "Latest" else "Baseline"} · ${benchmarkDate(run.startedAt)}", color = MaterialTheme.colorScheme.primary)
            androidx.compose.material3.LinearProgressIndicator(
                progress = { passed.size.toFloat() / run.samples.size },
                modifier = Modifier.fillMaxWidth()
            )
            MetricLine("Passed", "${passed.size} / ${run.samples.size}")
            val first = matched.mapNotNull { i ->
                val value = run.samples[i].firstTextMs
                value?.takeIf { it >= 0 && (previous == null || (previous.samples[i].firstTextMs ?: -1L) >= 0 && (latest.samples[i].firstTextMs ?: -1L) >= 0) }
            }
            val durations = matched.mapNotNull { i ->
                run.samples[i].durationMs.takeIf { it > 0 && (previous == null || previous.samples[i].durationMs > 0 && latest.samples[i].durationMs > 0) }
            }
            MetricLine("Average first text", formatLatency(first.takeIf { it.isNotEmpty() }?.average()?.toLong()))
            MetricLine("Average duration", formatLatency(durations.takeIf { it.isNotEmpty() }?.average()?.toLong()))
            MetricLine("Connection retries", run.samples.sumOf { it.reconnectAttempts.toLong() }.toString())
        }
        Text(
            if (previous == null) {
                "Repeat this configuration to compare results. Warm-ups and targeted retests are excluded."
            } else {
                "Times use successful trials measured in both tests. Warm-ups and targeted retests are excluded."
            },
            style = MaterialTheme.typography.bodySmall
        )
    }
}

internal fun comparableBenchmark(latest: BenchmarkRun, earlier: BenchmarkRun): Boolean =
    earlier.id != latest.id &&
        earlier.startedAt < latest.startedAt &&
        earlier.profileUid == latest.profileUid &&
        earlier.provider == latest.provider &&
        earlier.model == latest.model &&
        earlier.mode == latest.mode &&
        latest.configKey.isNotBlank() &&
        earlier.configKey == latest.configKey &&
        earlier.executionPolicy == latest.executionPolicy &&
        earlier.measurementVersion == latest.measurementVersion &&
        earlier.measurementPolicy == latest.measurementPolicy &&
        earlier.networkPolicy == latest.networkPolicy &&
        earlier.powerPolicy == latest.powerPolicy &&
        earlier.fixtureContextTokens == latest.fixtureContextTokens &&
        earlier.outputBudgetPolicy == latest.outputBudgetPolicy &&
        earlier.setupMode == latest.setupMode &&
        earlier.diagnosticMode == latest.diagnosticMode &&
        earlier.device == latest.device &&
        earlier.suiteVersion == latest.suiteVersion &&
        earlier.fixtureManifestHash == latest.fixtureManifestHash &&
        earlier.loadRegime == latest.loadRegime &&
        earlier.cacheRegime == latest.cacheRegime &&
        earlier.local == latest.local &&
        earlier.backend == latest.backend &&
        earlier.accelerator == latest.accelerator &&
        earlier.samples.size == latest.samples.size &&
        latest.samples.indices.all { index ->
            val current = latest.samples[index]
            val old = earlier.samples[index]
            current.testId.isNotBlank() &&
                current.testId == old.testId &&
                current.workload == old.workload &&
                current.requestedReasoningEffort == old.requestedReasoningEffort &&
                current.requestedOutputTokens == old.requestedOutputTokens &&
                current.warmup == old.warmup
        }

internal fun matchedBenchmarkTrials(current: List<BenchmarkSample>, previous: List<BenchmarkSample>): List<Int> =
    current.indices.filter { index ->
        val sample = current[index]
        val old = previous.getOrNull(index)
        old != null &&
            sample.testId.isNotBlank() &&
            sample.testId == old.testId &&
            sample.outcome == BenchmarkOutcome.PASSED &&
            old.outcome == BenchmarkOutcome.PASSED
    }
