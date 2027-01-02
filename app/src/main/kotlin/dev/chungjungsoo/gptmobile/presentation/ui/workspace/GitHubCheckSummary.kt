package dev.chungjungsoo.gptmobile.presentation.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCheckConclusion
import dev.chungjungsoo.gptmobile.data.agent.tool.EngineeringCiVerdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

@Composable
internal fun GitHubRequiredChecks(receipt: String?) {
    if (receipt == null) {
        Text("Waiting for required checks", style = MaterialTheme.typography.bodySmall)
        return
    }
    // An earlier task's green checks must disappear immediately when the selection changes.
    key(receipt) {
        var snapshot by remember { mutableStateOf<GitHubReviewChecks?>(null) }
        var loading by remember { mutableStateOf(true) }
        LaunchedEffect(receipt) {
            snapshot = withContext(Dispatchers.Default) { GitHubReviewChecks.required(receipt) }
            loading = false
        }
        if (loading) {
            Text("Reading required checks…", style = MaterialTheme.typography.bodySmall)
        } else {
            CheckSummary("Recorded required checks", snapshot, stale = false)
        }
    }
}

@Composable
internal fun GitHubBranchChecks(sha: String, checks: JsonObject, stale: Boolean) {
    val snapshot = remember(sha, checks) { GitHubReviewChecks.observed(sha, checks) }
    if (snapshot == null) {
        SelectionContainer { Text(sha, style = MaterialTheme.typography.bodySmall) }
        if (stale) {
            Text("The branch moved. Inspect it again before using these results.")
            return
        }
    }
    CheckSummary("Observed checks", snapshot, stale)
}

private const val PAGE_SIZE = 5

@Composable
private fun CheckSummary(title: String, report: GitHubReviewChecks?, stale: Boolean) {
    if (report == null) {
        Text("Checks unavailable. Refresh to inspect this revision.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val rows = report.rows
    val passed = rows.count { it.verdict == EngineeringCiVerdict.PASSED }
    val waiting = rows.count { it.verdict == EngineeringCiVerdict.PENDING }
    val attention = rows.size - passed - waiting
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.4f
    val amber = if (dark) Color(0xFFFFCE70) else Color(0xFF805000)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(report.sha, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        if (stale) {
            Text("The branch moved. Inspect it again before using these results.", color = amber)
        }
        report.guidance?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (rows.isEmpty()) return@Column
        Text("$passed passed · $waiting waiting · $attention need attention", style = MaterialTheme.typography.labelLarge)
        var start by remember(report) { mutableIntStateOf(0) }
        val end = minOf(start + PAGE_SIZE, rows.size)
        for (row in rows.subList(start, end)) {
            val attempt = row.attempt
            val status = when (row.verdict) {
                EngineeringCiVerdict.PENDING -> if (attempt == null) "Unconfirmed" else "Waiting"
                EngineeringCiVerdict.PASSED -> if (stale) "Passed earlier" else "✓ Passed"
                EngineeringCiVerdict.FAILED -> when (attempt?.conclusion) {
                    EngineeringCheckConclusion.CANCELLED -> "Cancelled"
                    EngineeringCheckConclusion.TIMED_OUT -> "Timed out"
                    else -> "Failed"
                }
                EngineeringCiVerdict.BLOCKED -> if (attempt?.conclusion == EngineeringCheckConclusion.SKIPPED) "Skipped" else "Blocked"
            }
            val tint = when {
                stale -> colors.onSurfaceVariant
                row.verdict != EngineeringCiVerdict.PASSED -> amber
                dark -> Color(0xFF7DE1AA)
                else -> Color(0xFF11683A)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.name, style = MaterialTheme.typography.bodyMedium)
                    val identifiers = listOfNotNull(
                        row.appId?.let { "App $it" },
                        attempt?.runId?.let { if (attempt.source == "status") "Status #$it" else "Check #$it" }
                    )
                    if (identifiers.isNotEmpty()) {
                        Text(identifiers.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                Text(status, color = tint, style = MaterialTheme.typography.labelLarge)
            }
        }
        if (rows.size > PAGE_SIZE) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = start > 0, onClick = { start -= PAGE_SIZE }) { Text("Previous") }
                Text("${start + 1}–$end of ${rows.size}", style = MaterialTheme.typography.labelMedium)
                TextButton(enabled = end < rows.size, onClick = { start = end }) { Text("Next") }
            }
        }
    }
}
