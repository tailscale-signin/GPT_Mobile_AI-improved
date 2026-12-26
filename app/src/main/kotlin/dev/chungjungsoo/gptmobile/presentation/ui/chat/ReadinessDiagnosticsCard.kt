package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticEvent
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressLatency
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressTiming
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressTimingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Response-scoped, opt-in journal data only. Expanding details never starts preparation. */
@Composable
internal fun ReadinessDiagnosticsCard(runId: String?, running: Boolean, ownershipFence: Long? = null, contentDigest: String? = null, delivery: dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt? = null, invocations: List<dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation> = emptyList()) {
    var events by remember(runId) { mutableStateOf<List<RunDiagnosticEvent>>(emptyList()) }
    LaunchedEffect(runId, running) {
        if (runId == null) return@LaunchedEffect
        val journal = RunDiagnostics.journal ?: return@LaunchedEffect
        events = try {
            withContext(Dispatchers.IO) { journal.snapshot(setOf(runId)).events }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    if (runId == null) return
    Column {
        Text("Preparation & Readiness", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (ownershipFence != null && contentDigest != null) {
            dev.chungjungsoo.gptmobile.data.diagnostics.AnswerDeliveryDiagnosis.inspect(runId, ownershipFence, contentDigest, delivery, invocations, events).lines.forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
        }
        events.firstOrNull { it.kind in setOf(RunDiagnosticKind.PREPARATION_DIRECT, RunDiagnosticKind.PREPARATION_CONTEXTUAL, RunDiagnosticKind.PREPARATION_REQUIRED) }?.let {
            Text("Plan: ${it.kind.name.removePrefix("PREPARATION_")}", style = MaterialTheme.typography.bodySmall)
        }
        events.lastOrNull { it.kind == RunDiagnosticKind.CACHE_OBSERVATION }?.let { Text("Tool cache: ${it.cacheHits ?: 0} hits · ${it.cacheMisses ?: 0} misses · ${it.staleCacheReads ?: 0} stale metadata reads", style = MaterialTheme.typography.bodySmall) }
        events.lastOrNull { it.kind == RunDiagnosticKind.RUN_TERMINAL && (ownershipFence == null || it.fence == ownershipFence) }
            ?.processHeapDuringRun?.let { usage ->
                Text(processHeapSummary(usage), style = MaterialTheme.typography.bodySmall)
            }
        val phases = events.filter { it.kind == RunDiagnosticKind.PREPARATION_PHASE }.groupBy { it.phase }
        phases.forEach { (phase, samples) ->
            Text("${phase?.name?.replace('_', ' ') ?: "Preparation"}: ${samples.sumOf { it.elapsedMillis ?: 0 }} ms · ${samples.count { it.successful == false }} unsuccessful", style = MaterialTheme.typography.bodySmall)
        }
        events.firstOrNull { it.kind == RunDiagnosticKind.FIRST_PROGRESS && it.outputOrigin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.PROGRESS_NOTICE }?.elapsedMillis?.let {
            Text("First progress published: $it ms from run execution start · draw unmeasured", style = MaterialTheme.typography.bodySmall)
        }
        val finding = TaskProgressTiming.firstFinding(events, runId)
        Text("First recorded source-backed finding: ${taskProgressTimingText(finding)}", style = MaterialTheme.typography.bodySmall)
        val criteria = TaskProgressTiming.criteria(events, runId)
        if (criteria.isEmpty()) {
            Text("Criterion progress: not observed in this capture", style = MaterialTheme.typography.bodySmall)
        } else {
            criteria.takeLast(8).forEach { progress ->
                val observation = progress.observation
                val transition = observation.previousCriterionState?.let { "${it.name} → " }.orEmpty() + observation.criterionState?.name.orEmpty()
                Text("Criterion ${observation.subjectDigest.take(8)}: $transition · ${taskProgressTimingText(progress.latency)}", style = MaterialTheme.typography.bodySmall)
            }
            if (criteria.size > 8) Text("${criteria.size - 8} earlier criterion observations remain in the diagnostic capture.", style = MaterialTheme.typography.bodySmall)
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.linkedInvocationToFirstTextMillis(events)?.let {
            Text("First model text received: $it ms from its invocation start", style = MaterialTheme.typography.bodySmall)
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.linkedInvocationToDrawMillis(events)?.let {
            Text("First model text drawn: $it ms from its matched invocation start", style = MaterialTheme.typography.bodySmall)
        }
        val answerTiming = dev.chungjungsoo.gptmobile.data.diagnostics.linkedInputToAnswerTiming(events, runId, ownershipFence)
        answerTiming.firstModelTextMillis?.let {
            Text("Input saved to first model text received: $it ms · includes preparation and search", style = MaterialTheme.typography.bodySmall)
        }
        answerTiming.firstModelDrawMillis?.let {
            Text("Input saved to first answer drawn: $it ms · measured display", style = MaterialTheme.typography.bodySmall)
        }
        answerTiming.successfulRunMillis?.let {
            Text("Input saved to successful run end: $it ms", style = MaterialTheme.typography.bodySmall)
        }
        answerTiming.failedMillis?.let {
            Text("Input saved to unsuccessful termination: $it ms · excluded from completion latency", style = MaterialTheme.typography.bodySmall)
        }
        val visible = events.firstOrNull { it.kind == RunDiagnosticKind.FIRST_VISIBLE_TEXT }
        val drawDelay = dev.chungjungsoo.gptmobile.data.diagnostics.linkedParsedToDrawMillis(events)
        if (drawDelay != null) {
            Text("First parsed answer to linked draw: $drawDelay ms · matched model invocation", style = MaterialTheme.typography.bodySmall)
        } else if (visible != null) {
            val origin = when (visible.outputOrigin) {
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR -> "App error"
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.PROGRESS_NOTICE -> "Progress notice"
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.MODEL_TEXT -> "Model text"
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT -> "App report"
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.RETAINED_CONTENT -> "Saved content"
                dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.UNKNOWN -> "Output of unverified origin"
            }
            Text("$origin drawn. Provider-to-draw latency is unmeasured without matching model invocation evidence.", style = MaterialTheme.typography.bodySmall)
        }
        val reportDrawDelay = dev.chungjungsoo.gptmobile.data.diagnostics.linkedFinalReportToDrawMillis(events)
        if (reportDrawDelay != null) {
            Text("Final app report committed to linked draw: $reportDrawDelay ms · same owned report bytes", style = MaterialTheme.typography.bodySmall)
        } else if (events.any { it.outputOrigin == dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.APPLICATION_REPORT }) {
            Text("Final app report draw timing is unmeasured without matching committed bytes and terminal ownership.", style = MaterialTheme.typography.bodySmall)
        }
        Text("Frame duration and sampled process heap peaks are reported separately in captured frame windows; overlapping runs share process measurements.", style = MaterialTheme.typography.bodySmall)
        Text("${events.count { it.kind == RunDiagnosticKind.HTTP_CALL_START }} observed HTTP attempts · ${events.count { it.kind == RunDiagnosticKind.REQUEST_BODY_END }} body writes completed · ${events.count { it.kind == RunDiagnosticKind.RESPONSE_HEADERS }} response headers", style = MaterialTheme.typography.bodySmall)
        events.lastOrNull { it.kind == RunDiagnosticKind.PROVIDER_COOLDOWN }?.let { Text("Provider cooldown observed: ${it.elapsedMillis ?: 0} ms", style = MaterialTheme.typography.bodySmall) }
    }
}

private fun taskProgressTimingText(value: TaskProgressLatency): String = when (value.state) {
    TaskProgressTimingState.UNOBSERVED -> "not observed in this capture"
    TaskProgressTimingState.CLOCK_UNAVAILABLE -> "observed; elapsed time unavailable without a matching run clock"
    TaskProgressTimingState.OBSERVED -> "${value.elapsedMillis} ms from " + if (value.anchor == RunDiagnosticKind.INPUT_PERSISTED) "retained run input" else "dispatch eligibility"
}

internal fun processHeapSummary(usage: dev.chungjungsoo.gptmobile.data.diagnostics.RunHeapUsage): String {
    fun mib(bytes: Long?) = bytes?.let { "%.1f".format(java.util.Locale.ROOT, it / 1_048_576.0) } ?: "unavailable"
    return buildString {
        append("Process heap during this run · ${usage.samples} samples")
        append("\nStart / sampled high / end in MiB")
        append("\nJava · ${mib(usage.javaStartBytes)} / ${mib(usage.javaSampledHighBytes)} / ${mib(usage.javaEndBytes)}")
        append("\nNative allocated · ${mib(usage.nativeStartBytes)} / ${mib(usage.nativeSampledHighBytes)} / ${mib(usage.nativeEndBytes)}")
        append("\nOther tasks can affect these readings.")
    }
}
