package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.model.SpeculativeDecodingMode
import dev.chungjungsoo.gptmobile.data.readiness.runtimeReadinessPresentation

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalRuntimeSettingsCard(viewModel: LocalRuntimeSettingsViewModel, section: String = "engine", onOpenDiagnostics: (() -> Unit)? = null) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val backend by viewModel.backend.collectAsStateWithLifecycle()
    val active by viewModel.active.collectAsStateWithLifecycle()
    val hardware by viewModel.hardware.collectAsStateWithLifecycle()
    val qnnAvailable by viewModel.qnnAvailable.collectAsStateWithLifecycle()
    val npuStatus by viewModel.npuStatus.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val comparison by viewModel.comparisonProgress.collectAsStateWithLifecycle()
    val comparisonError by viewModel.comparisonError.collectAsStateWithLifecycle()
    val trials by viewModel.runtimeTrials.collectAsStateWithLifecycle()
    val qualifications by viewModel.qualifications.collectAsStateWithLifecycle()
    val optimization by viewModel.optimizationPreview.collectAsStateWithLifecycle()
    var selectedProfile by remember { mutableStateOf<String?>(null) }
    var sustained by remember { mutableStateOf(false) }
    var compareProcessors by remember { mutableStateOf(false) }
    var optimizationWorkload by rememberSaveable { mutableStateOf(dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload.BALANCED) }
    var expanded by remember { mutableStateOf(false) }
    var threads by remember(settings.localCpuThreads) { mutableStateOf(settings.localCpuThreads.toFloat()) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (section == "memory") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Prepare the selected local model", Modifier.weight(1f))
                    Switch(settings.readiness.prepareSelectedLocalModel, viewModel::prepareSelectedLocalModel)
                }
                Text("Prepares one selected model while typing when memory and temperature permit. Active conversations take priority.", style = MaterialTheme.typography.bodySmall)
            }
            if (section == "engine") {
                Text("Engine and processor", style = MaterialTheme.typography.titleLarge)
                Text("${viewModel.soc} · ${viewModel.cores} CPU cores · ${viewModel.ramGb} GB RAM", style = MaterialTheme.typography.bodyMedium)
                val readiness = runtimeReadinessPresentation(
                    hasLoadedModel = active.engineSpec != null,
                    engine = active.backend?.displayName,
                    requestedProcessor = active.engineSpec?.accelerator,
                    requestedContext = active.engineSpec?.maxTokens,
                    lifecycle = active.lifecycle,
                    engineHealth = active.engineHealth,
                    loadOutcome = active.engineLoadReceipt?.outcome,
                    observedProcessor = active.engineLoadReceipt?.actualBackend,
                    processorAcknowledged = active.engineLoadReceipt?.nativeAcknowledgedFields?.contains("actualBackend") == true
                )
                Text(readiness.status, color = MaterialTheme.colorScheme.primary)
                active.engineSpec?.modelPath?.substringAfterLast('/')?.takeIf(String::isNotBlank)?.let { Text("Model file: $it", style = MaterialTheme.typography.bodySmall) }
                readiness.configured?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                readiness.observed?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                active.fallbackReason?.let { Text("Fallback: $it", style = MaterialTheme.typography.bodySmall) }
                Text("Configured is your selected setup. Loaded is a prepared engine. Measured speed and reliability appear in Diagnostics.", style = MaterialTheme.typography.bodySmall)
                onOpenDiagnostics?.let { open -> TextButton(onClick = open) { Text("Optimize for this phone") } }
                Text("The model package determines its engine. Choose a supported processor in the model profile; changing a global label cannot convert a model.", style = MaterialTheme.typography.bodySmall)
                Text(npuStatus, style = MaterialTheme.typography.bodySmall)
                if (dev.chungjungsoo.gptmobile.BuildConfig.GENIEX_ENABLED) Text("GenieX preview · Import a validated .localmodel bundle. Chat only; device qualification pending.", style = MaterialTheme.typography.bodySmall)
                Text("LiteRT-LM ${dev.chungjungsoo.gptmobile.BuildConfig.LITERT_LM_VERSION} · QAIRT ${dev.chungjungsoo.gptmobile.BuildConfig.QAIRT_VERSION}", style = MaterialTheme.typography.labelSmall)
                Text("CPU/GPU use compatible LiteRT-LM packages. NPU requires the exact SoC model build. Choose the accelerator and context in each AI profile.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Execution policy", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon("Profile preserves your explicit accelerator choice. Other policies select only from locally qualified evidence for the same artifact, firmware, runtime and workload. A quick measurement alone does not qualify a plan.")
                }
                Text("Automatic retains the selected profile until matching qualification exists. Speed, reliability and battery choices need verified device evidence; battery also needs energy measurements.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.entries.forEach { policy ->
                        val matching = qualifications.filter { result ->
                            result.plan.id in active.decision?.candidateIds.orEmpty() &&
                                result.status == dev.chungjungsoo.gptmobile.data.localruntime.QualificationStatus.QUALIFIED &&
                                result.hasBackendEvidence &&
                                result.qualityEquivalent &&
                                result.plan.artifactDigest == active.decision?.selected?.artifactDigest &&
                                result.plan.contextTokens == active.engineSpec?.maxTokens
                        }
                        val available = when (policy) {
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.PROFILE,
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.AUTO -> true
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.SPEED -> matching.any { it.sustainedMedianDecodeTokensPerSecond?.let { value -> value.isFinite() && value > 0 } == true }
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.BATTERY -> matching.any { it.energyPerToken?.let { value -> value.isFinite() && value > 0 } == true }
                            else -> matching.isNotEmpty()
                        }
                        val label = when (policy) {
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.AUTO -> "Automatic"
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.SPEED -> "Maximum speed"
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.BATTERY -> "Battery saver"
                            dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionPolicy.PROFILE -> "Custom"
                            else -> "Prefer reliability"
                        }
                        FilterChip(settings.localExecutionPolicy == policy, onClick = { viewModel.updateTuning(policy = policy) }, label = { Text(label) }, enabled = !busy && available)
                    }
                }
            }
            if (section == "diagnostics") {
                Text(if (active.processIsolated) "Inference process: separate" else "Inference process: in-app fallback", style = MaterialTheme.typography.bodySmall)
                Text("State: ${active.lifecycle.lowercase()} · MTP requested: ${active.requestedMtp ?: "model default"} · MTP active: ${active.effectiveMtp ?: "not reported"}", style = MaterialTheme.typography.bodySmall)
                active.loadProgress?.let { progress ->
                    val label = when (progress.stage) {
                        "LOADING_WEIGHTS" -> "Loading weights"
                        "ALLOCATING_CONTEXT" -> "Allocating context"
                        "PREPARING_TEMPLATE" -> "Preparing prompt template"
                        else -> "Native model initialization"
                    }
                    Text(label + (progress.loadFraction?.let { " · ${(it * 100).toInt()}%" } ?: ""), style = MaterialTheme.typography.bodySmall)
                }
                active.allocationObservation?.let { allocation -> Text("Observed native context: ${allocation.contextTokens} tokens · batch ${allocation.batchTokens}/${allocation.microBatchTokens}", style = MaterialTheme.typography.bodySmall) }
                active.decision?.let {
                    Text("${if (it.profilePreserved) "Profile preserved" else "Qualified alternative selected"} · evidence ${it.qualification.name.lowercase()} · language backend ${it.actualLanguageBackend ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
                    Text("${it.reason} · request ${it.requestCompleted?.let { completed -> if (completed) "completed" else "interrupted" } ?: "not yet completed"}", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Optimize for this phone", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon("Measures native prefill and decode separately, first visible answer, failures, and heat. Quick comparison is bounded to six minutes. Sustained mode adds three continuous 15-minute blocks per candidate, with a bounded 50-minute budget per candidate plus setup. Keep this screen open to start the foreground run. Native counts cover the last segment. Requested MTP is not proof of activation.")
                }
                Text("1. Choose the local profile and comparison scope", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload.entries.forEach { workload ->
                        FilterChip(optimizationWorkload == workload, onClick = {
                            optimizationWorkload = workload
                            viewModel.clearOptimizationPreview()
                        }, label = { Text(workload.label) }, enabled = comparison == null && !busy)
                    }
                }
                Text(optimizationWorkload.description, style = MaterialTheme.typography.bodySmall)
                if (optimizationWorkload in setOf(dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload.LONG_REPLIES, dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload.BALANCED) && !sustained) {
                    Text("This objective needs sustained measurements. You can enable the sustained comparison below or review compatible saved results.", style = MaterialTheme.typography.bodySmall)
                }
                val localProfiles = profiles.filter { it.enabled && it.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    localProfiles.forEach { profile ->
                        FilterChip((selectedProfile ?: localProfiles.firstOrNull()?.uid) == profile.uid, onClick = {
                            selectedProfile = profile.uid
                            viewModel.clearOptimizationPreview()
                        }, label = { Text(profile.name) }, enabled = comparison == null && !busy)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Compare compatible processors", Modifier.weight(1f))
                    Switch(compareProcessors, {
                        compareProcessors = it
                        viewModel.clearOptimizationPreview()
                    }, enabled = comparison == null && !busy)
                }
                Text(if (compareProcessors) "Setup will list compatible processor candidates for review." else "Uses only the profile’s selected processor. Saved choices and automatic fallback settings stay unchanged.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sustained comparison (about 50 minutes per candidate)", Modifier.weight(1f))
                    Switch(sustained, {
                        sustained = it
                        viewModel.clearOptimizationPreview()
                    }, enabled = comparison == null && !busy)
                }
                if (comparison == null) {
                    TextButton(onClick = { (selectedProfile ?: localProfiles.firstOrNull()?.uid)?.let { viewModel.prepareOptimization(it, sustained, compareProcessors, optimizationWorkload) } }, enabled = !busy && localProfiles.isNotEmpty()) { Text("Check comparison setup") }
                } else {
                    Text("${comparison!!.label} · ${comparison!!.completed} completed", style = MaterialTheme.typography.bodySmall)
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = viewModel::stopComparison) { Text("Stop comparison") }
                }
                PhoneOptimizationPanel(optimization, hardware, trials, qualifications, comparison == null && !busy, viewModel::startOptimization, viewModel::refresh)
                comparisonError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (trials.isNotEmpty()) {
                    val recent = trials.filterNot { it.warmup }.take(8)
                    if (recent.any { it.key.backend == "npu" && it.completed && it.npuDriverDigest == null }) {
                        Text("NPU requested · Native execution is unverified. These timings describe the response only.", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text("Requested", Modifier.weight(1.3f), style = MaterialTheme.typography.labelSmall)
                        Text("Decode /s", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                        Text("Prefill /s", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                        Text("First ms", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    }
                    recent.forEach { trial ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "${trial.key.backend.uppercase()} ${if (trial.key.speculativeDecoding == true) "MTP?" else ""}${if (!trial.finished) {
                                    " running"
                                } else if (!trial.completed) {
                                    " failed"
                                } else {
                                    ""
                                }}",
                                Modifier.weight(1.3f),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(trial.nativeMetrics?.decodeTokensPerSecond?.let { "%.1f".format(it) } ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(trial.nativeMetrics?.prefillTokensPerSecond?.let { "%.1f".format(it) } ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(trial.firstVisibleAnswerMs?.toString() ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("${trials.count { it.finished && !it.completed }} failed · ${trials.count { it.historical }} historical · ${qualifications.count { it.hasBackendEvidence && it.qualityEquivalent && it.status == dev.chungjungsoo.gptmobile.data.localruntime.QualificationStatus.QUALIFIED }} qualified plans", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = viewModel::clearRuntimeEvidence, enabled = comparison == null && !busy) { Text("Clear runtime evidence") }
                }
            }
            if (section == "performance") {
                Text("GPU/NPU experiments", style = MaterialTheme.typography.titleMedium)
                dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionMode.entries.filter { it != dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionMode.SINGLE }.forEach { mode ->
                    Text("${mode.name.lowercase().replace('_', ' ')}: ${dev.chungjungsoo.gptmobile.data.localruntime.LocalExecutionExperiments.unavailableReason(mode)}", style = MaterialTheme.typography.bodySmall)
                }
                Text("CPU threads: ${if (threads.toInt() == 0) "Automatic" else threads.toInt().toString()}")
                Slider(value = threads.coerceIn(0f, viewModel.cores.toFloat()), onValueChange = { threads = it }, onValueChangeFinished = { viewModel.updateTuning(threads = threads.toInt()) }, valueRange = 0f..viewModel.cores.toFloat(), steps = (viewModel.cores - 1).coerceAtLeast(0), enabled = !busy, modifier = Modifier.semantics { contentDescription = "CPU threads; zero uses runtime defaults" })
                Text("Automatic uses the runtime default. More threads can increase heat without improving token speed.", style = MaterialTheme.typography.bodySmall)
                var ggufAdvanced by remember { mutableStateOf(false) }
                TextButton(onClick = { ggufAdvanced = !ggufAdvanced }) { Text(if (ggufAdvanced) "Hide GGUF tuning" else "Advanced GGUF tuning") }
                if (ggufAdvanced) {
                    Text("Prompt batch", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(64, 128, 256).forEach { value -> FilterChip(settings.ggufBatchTokens == value, { viewModel.updateTuning(ggufBatch = value) }, enabled = !busy, label = { Text("$value tokens") }) }
                    }
                    Text("Physical microbatch", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(64, 128, 256).filter { it <= settings.ggufBatchTokens }.forEach { value -> FilterChip(minOf(settings.ggufMicroBatchTokens, settings.ggufBatchTokens) == value, { viewModel.updateTuning(ggufMicroBatch = value) }, enabled = !busy, label = { Text("$value tokens") }) }
                    }
                    Text("Prompt-processing threads", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 1, 2, 4, 8).filter { it <= viewModel.cores }.forEach { value -> FilterChip(settings.ggufPromptThreads == value, { viewModel.updateTuning(ggufPromptThreads = value) }, enabled = !busy, label = { Text(if (value == 0) "Auto" else "$value") }) }
                    }
                    Text("Changes apply on the next load. Smaller batches can reduce memory and cancellation delay; compare measured prompt and decode speed on your device.", style = MaterialTheme.typography.bodySmall)
                }
                Text("Speculative decoding", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpeculativeDecodingMode.entries.forEach { option ->
                        FilterChip(
                            selected = settings.localSpeculativeDecoding == option,
                            onClick = { viewModel.updateTuning(speculative = option) },
                            label = { Text(option.label) },
                            enabled = !busy
                        )
                    }
                }
                Text("Model default follows the package's settings. On enables speculative decoding only for packages that declare draft or MTP support; other packages use ordinary decoding. Compare speed and answer quality in Benchmarks.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Native performance counters", Modifier.weight(1f))
                    Switch(settings.localNativeMetrics, { viewModel.updateTuning(nativeMetrics = it) }, enabled = !busy, modifier = Modifier.semantics { contentDescription = "Native performance counters" })
                }
                Text("Measure prefill and decode separately on this device. Counters cover the last inference segment and may add measurement overhead.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Cache compiled models", Modifier.weight(1f))
                    Switch(settings.localModelCache, { viewModel.updateTuning(cache = it) }, enabled = !busy, modifier = Modifier.semantics { contentDescription = "Cache compiled models" })
                }
                if (qnnAvailable) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Automatic QNN fallback", Modifier.weight(1f))
                        Switch(settings.qnnAutomaticFallback, { viewModel.updateTuning(fallback = it) }, enabled = !busy, modifier = Modifier.semantics { contentDescription = "Automatic QNN fallback" })
                    }
                }
            }
            if (section == "memory") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Memory reserve: ${settings.localMemoryReserveMb} MB", Modifier.weight(1f))
                    dev.chungjungsoo.gptmobile.presentation.common.SettingsHelpIcon(
                        "The model's estimated memory usage is added to this system memory reserve. " +
                            "Larger values protect free memory but can prevent model loading; they do not increase model capacity. " +
                            "The default is 768 MB."
                    )
                }
                var reserve by remember(settings.localMemoryReserveMb) { mutableStateOf(settings.localMemoryReserveMb.toFloat()) }
                Slider(reserve, { reserve = it }, valueRange = 256f..4096f, onValueChangeFinished = { viewModel.setMemoryReserve(reserve.toInt()) }, enabled = !busy)
                if (settings.localMemoryReserveMb >= 2048) {
                    Text(
                        "This large reserve may prevent both chat and benchmarks before the local engine loads, even if several GB of RAM appear free.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (settings.localMemoryReserveMb != 768) {
                    TextButton(onClick = { viewModel.setMemoryReserve(768) }, enabled = !busy) {
                        Text("Use recommended 768 MB")
                    }
                }
                Text("Release model after idle", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 5, 10, 30, 0).forEach { minutes -> FilterChip(settings.localIdleMinutes == minutes, onClick = { viewModel.updateTuning(idle = minutes) }, label = { Text(if (minutes == 0) "Keep warm" else "$minutes min") }, enabled = !busy) }
                }
                Text(hardware.summary(), style = MaterialTheme.typography.bodySmall)
                hardware.thermalHeadroom?.let { headroom ->
                    Text("10-second thermal forecast: ${(headroom * 100).toInt()}% of the severe-throttling threshold", style = MaterialTheme.typography.bodySmall)
                }
                Text("New work pauses under severe heat or insufficient memory. Optional helpers wait for stable headroom; your sampling and context settings stay explicit.", style = MaterialTheme.typography.bodySmall)
                FlowRow {
                    TextButton(onClick = viewModel::refresh) { Text("Refresh hardware") }
                    TextButton(onClick = { viewModel.releaseIdleMemory() }, enabled = !busy) { Text("Release idle memory") }
                    TextButton(onClick = { viewModel.updateTuning(idle = 10) }, enabled = !busy) { Text("Reset memory timeout") }
                }
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
