package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.benchmark.BENCHMARK_EFFORT_MAX_REPEATS
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortComparison
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortObservation
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortQuality
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortReasoningSelection
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkEffortVariation
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference

@Composable
internal fun BenchmarkEffortComparisonCard(
    comparison: BenchmarkEffortComparison?,
    enabled: Boolean,
    profileUid: String?,
    reasoningPreference: ProfileReasoningPreference? = null,
    onRun: (BenchmarkEffortReasoningSelection, Int) -> Unit
) {
    var selection by remember(profileUid, reasoningPreference) { mutableStateOf(BenchmarkEffortReasoningSelection.SAVED_PROFILE) }
    var repeats by remember(profileUid) { mutableIntStateOf(1) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Compare Instant–PRO", style = MaterialTheme.typography.titleMedium)
            Text("Each paired repeat runs all five levels on the same Standard tasks. Further repeats rotate the task forms and starting effort. Choose the reasoning setting before accepting the experiment.", style = MaterialTheme.typography.bodySmall)
            reasoningPreference?.let { preference ->
                Text("Saved reasoning: ${preference.title}", style = MaterialTheme.typography.titleSmall)
                Text(preference.explanation, style = MaterialTheme.typography.bodySmall)
            } ?: run {
                Text("Reading saved reasoning setting…", style = MaterialTheme.typography.bodySmall)
            }
            BenchmarkEffortReasoningSelection.entries.forEach { option ->
                FilterChip(selected = selection == option, onClick = { selection = option }, enabled = enabled, label = { Text(option.title) })
            }
            Text(
                if (selection == BenchmarkEffortReasoningSelection.SAVED_PROFILE) {
                    "This experiment retains the displayed saved preference, including Always off. Higher app effort can still add planning and review."
                } else {
                    "This experiment explicitly allows Instant–PRO to select supported provider reasoning. Your saved profile setting stays unchanged. Provider acceptance still needs a recorded acknowledgement."
                },
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 3).forEach { count ->
                    FilterChip(selected = repeats == count, onClick = { repeats = count }, enabled = enabled, label = { Text("$count ${if (count == 1) "repeat" else "repeats"}") })
                }
            }
            FilterChip(
                selected = repeats == BENCHMARK_EFFORT_MAX_REPEATS,
                onClick = { repeats = BENCHMARK_EFFORT_MAX_REPEATS },
                enabled = enabled,
                label = { Text("30 randomized repeats per level") }
            )
            Text("${repeats * IntelligenceEffort.standardLevels.size} full profile runs, including setup for each run. Normal provider charges apply; unknown prices cannot predict the total cost. Repeated forms remain correlated task families.", style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(onClick = { onRun(selection, repeats) }, enabled = enabled) { Text("Start ${repeats * IntelligenceEffort.standardLevels.size} runs") }
            comparison?.let { result ->
                Text("${result.completePairedRepeats}/${result.plannedRepeats} paired repeats complete · ${result.observations.size} recorded runs", style = MaterialTheme.typography.titleSmall)
                Text("Accepted reasoning: ${result.reasoningSelection?.title ?: "Historical saved preference"} · ${result.acceptedReasoningPreference?.title ?: "unknown"}", style = MaterialTheme.typography.bodySmall)
                BenchmarkEffortResultGrid(result)
                Text("The custom score is a weighted rubric out of 100. Counts sum the recorded runs; queued runs do not enter result percentages. Variation uses completed runs and reports its observed n. Strict cases, individual questions and workflow delivery use separate denominators. Recovered or assisted results do not replace original grades.", style = MaterialTheme.typography.bodySmall)
                result.observations.forEach { observation ->
                    Text("${observation.effort.title}, repeat ${observation.repeatIndex + 1}/${observation.plannedRepeats}: ${observation.passed}/${observation.planned} planned cases passed · ${observation.executed} executed · ${observation.physicalRequests} requests", style = MaterialTheme.typography.bodyMedium)
                    val elapsed = observation.allInElapsedMs?.let { "${it / 1000.0}s total" } ?: "Time not fully measured"
                    val cost = observation.estimatedCostMicros?.let { "${observation.currency.orEmpty()} ${java.math.BigDecimal.valueOf(it, 6).stripTrailingZeros().toPlainString()} token-price estimate" } ?: "Token-price estimate unknown"
                    Text("$elapsed · $cost", style = MaterialTheme.typography.bodySmall)
                    val charges = observation.providerReportedCharges
                    val reported = when {
                        charges?.completeTotal != null -> "${charges.currency} ${charges.completeTotal} provider-reported total across ${charges.finalReportedRequests}/${charges.expectedPhysicalRequests} physical requests."
                        charges?.observedSubtotal != null -> "${charges.currency} ${charges.observedSubtotal} observed provider-reported subtotal across ${charges.finalReportedRequests}/${charges.expectedPhysicalRequests} physical requests; complete total unknown."
                        else -> "Provider-reported charges unknown."
                    }
                    Text("$reported Invoice evidence is not available. Token-price estimates exclude cache discounts, separate tool charges and account adjustments.", style = MaterialTheme.typography.bodySmall)
                    charges?.reportedMinusEstimate?.let { difference ->
                        Text("Reported minus estimated: ${charges.currency} $difference for the same covered requests. This describes different measurement methods; it is not an invoice discrepancy.", style = MaterialTheme.typography.labelSmall)
                    }
                    observation.quality?.takeIf { (it.questionsPlanned ?: 0) > 0 }?.let { quality ->
                        Text("Original questions: ${quality.questionsCorrect ?: "?"}/${quality.questionsGraded ?: "?"} graded; ${quality.questionsPlanned} planned. This run contains ${quality.uniqueQuestionForms ?: "?"} distinct question forms across ${quality.uniqueQuestionFamilies ?: "?"} families.", style = MaterialTheme.typography.bodySmall)
                    }
                    val setup = observation.setupElapsedMs?.let { "${it / 1000.0}s" } ?: "unknown time"
                    Text("Setup: $setup, ${observation.setupPhysicalRequests?.toString() ?: "unknown"} requests (included in total). First visible text median: ${observation.firstVisibleTextMedianMs?.let { "${it / 1000.0}s" } ?: "unknown"}, ${observation.firstVisibleTextObservedCases}/${observation.executed} executed cases observed. Cache: ${observation.cacheRegime ?: "unknown"}.", style = MaterialTheme.typography.bodySmall)
                    Text("First visible text can follow buffered planning/review; it is not native decode speed. ${if (observation.local == false) "Native device diagnostics are not applicable to this remote run." else "Native qualification requires separate observed device receipts."}", style = MaterialTheme.typography.labelSmall)
                    observation.quality?.takeIf { (it.companionObservedCases ?: 0) > 0 }?.let { quality ->
                        Text("Separate local companion: ${quality.companionPassedProjections}/${quality.companionGradedProjections} graded projected cases; ${quality.companionObservedCases} examined cases; ${quality.companionCorrectedFields} corrected fields; ${quality.companionProviderRequests} provider requests. Policies: ${quality.companionPolicies.joinToString()}. Partial field coverage and projected answers are retained in the export; these do not change the original score.", style = MaterialTheme.typography.bodySmall)
                    }
                    observation.serializedReasoningControls.takeIf { it.isNotEmpty() }?.let { Text("Sent reasoning controls: ${it.joinToString()}", style = MaterialTheme.typography.labelSmall) }
                    observation.limitations.forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
                result.limitations.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text(result.scope, style = MaterialTheme.typography.labelSmall)
                Text("Full measurements and comparison limits are included in benchmark export.", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun effortNumber(value: Double?): String = value?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "unknown"

private fun effortVariation(value: BenchmarkEffortVariation?, seconds: Boolean = false): String {
    if (value == null || value.observedRuns == 0) return "Unknown"
    val scale = if (seconds) 1000.0 else 1.0
    val unit = if (seconds) "s" else ""
    return "${effortNumber(value.median?.div(scale))}$unit median\n${effortNumber(value.minimum?.div(scale))}–${effortNumber(value.maximum?.div(scale))}$unit range; n=${value.observedRuns}\nSD ${effortNumber(value.sampleStandardDeviation?.div(scale))}$unit"
}

private fun List<BenchmarkEffortObservation>.qualityTotal(select: (BenchmarkEffortQuality) -> Int?): Int? {
    if (isEmpty()) return null
    val values = map { it.quality?.let(select) }
    return values.takeIf { it.all { value -> value != null } }?.sumOf { requireNotNull(it) }
}

@Composable
private fun BenchmarkEffortResultGrid(result: BenchmarkEffortComparison) {
    val efforts = IntelligenceEffort.standardLevels
    val levels = efforts.map { effort -> result.levels.singleOrNull { it.effort == effort } }
    val observations = efforts.map { effort -> result.observations.filter { it.effort == effort } }
    fun count(value: Int?) = value?.toString() ?: "?"

    @Composable fun metric(label: String, values: List<String>) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.width(155.dp), style = MaterialTheme.typography.labelMedium)
            values.forEach { Text(it, Modifier.width(185.dp), style = MaterialTheme.typography.bodySmall) }
        }
    }
    Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        metric("Observed metric", efforts.map { it.title })
        metric("Completed / planned runs", levels.map { "${it?.completedRuns ?: 0}/${result.plannedRepeats}" })
        metric("Custom weighted score / 100", levels.map { effortVariation(it?.customScore) })
        metric("Strict success / cases planned in recorded runs", levels.map { it?.let { row -> "${row.strictPassed}/${row.plannedCases}\n${row.executedCases} executed" } ?: "Unrecorded" })
        metric("Strict success variation (%)", levels.map { effortVariation(it?.strictSuccessPercent) })
        metric("Original correct / graded questions", observations.map { rows -> "${count(rows.qualityTotal { it.questionsCorrect })}/${count(rows.qualityTotal { it.questionsGraded })} graded\n${count(rows.qualityTotal { it.questionsPlanned })} planned observations" })
        metric("Question accuracy variation (%)", levels.map { effortVariation(it?.questionAccuracyPercent) })
        metric("Original workflow answer delivered", observations.map { rows -> "${count(rows.qualityTotal { it.originalWorkflowDelivered })}/${count(rows.qualityTotal { it.originalWorkflowObserved })} observed\n${count(rows.qualityTotal { it.workflowPlanned })} planned workflows" })
        metric("Workflow completed", observations.map { rows -> "${count(rows.qualityTotal { it.workflowCompleted })}/${count(rows.qualityTotal { it.workflowObserved })} observed workflows" })
        metric("Recovered workflow", observations.map { rows -> "${count(rows.qualityTotal { it.recoveredWorkflows })}/${count(rows.qualityTotal { it.recoveryObserved })} recovery observations" })
        metric("Assisted delivery", observations.map { rows -> "${count(rows.qualityTotal { it.assistedDeliveries })}/${rows.sumOf { it.executed }} executed cases" })
        metric("Total elapsed per run", levels.map { effortVariation(it?.allInElapsedMs, seconds = true) })
        metric("Physical requests", levels.map { it?.physicalRequests?.toString() ?: "Unrecorded" })
    }
}
