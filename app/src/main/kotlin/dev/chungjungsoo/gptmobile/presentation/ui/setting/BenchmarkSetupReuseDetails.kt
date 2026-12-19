package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSetupMode
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkTaskEfficiency

@Composable
internal fun BenchmarkSetupReuseDetails(run: BenchmarkRun) {
    val receipt = run.readiness
    val reuse = receipt?.reuse
    if (run.setupMode != BenchmarkSetupMode.QUICK_RETEST && reuse == null) return
    Text("Quick retest · diagnostic result", style = MaterialTheme.typography.titleSmall)
    Text(
        when (reuse?.status) {
            "CANARIES_CONFIRMED" -> "Reused ${reuse.reusedCheckIds.size} setup contracts after fresh canaries. Scored cases use fresh requests; earlier answers are never reused."
            "INVALIDATED" -> "Retained setup was invalidated. Review the blocker and run Full qualification."
            null -> if (receipt?.ready == true) "Full setup was refreshed. This explicitly selected Quick retest remains diagnostic." else receipt?.setupRefreshReason ?: "Checking for recent compatible setup."
            else -> "Checking fresh canaries before reusing earlier setup evidence."
        },
        style = MaterialTheme.typography.bodySmall
    )
    if (reuse != null && !run.local) Text("The remote serving revision is unknown. This setup reuse remains provisional.", style = MaterialTheme.typography.bodySmall)
    val effort = benchmarkTaskEfficiency(run)
    Text("Completed attempts: ${effort.recordedTasks} · passed: ${effort.successfulTasks} · blocked or unattempted: ${effort.excludedUnattempted}", style = MaterialTheme.typography.bodySmall)
    Text("Preparation: ${benchmarkMetricText(effort.setupElapsedMs?.toDouble(), "ms", 0)} · scored attempts: ${benchmarkMetricText(effort.elapsedMs?.toDouble(), "ms", 0)}", style = MaterialTheme.typography.bodySmall)
    val first = run.firstCaseStartedAt?.takeIf { it >= run.startedAt }?.minus(run.startedAt)
    Text("First scored case: ${benchmarkMetricText(first?.toDouble(), "ms", 0)} after start · observed setup requests: ${effort.setupPhysicalRequests}", style = MaterialTheme.typography.bodySmall)
    Text("Comparison eligibility: Full qualification required. Earlier readiness probes do not count as fresh measurements or scored answers.", style = MaterialTheme.typography.labelSmall)
}
