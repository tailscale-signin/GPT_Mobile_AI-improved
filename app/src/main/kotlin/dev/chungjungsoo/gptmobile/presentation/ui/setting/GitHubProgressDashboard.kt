package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressArchitecture
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressBenchmark
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressCi
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressHistory
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPullRequest
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryProgressSnapshot
import dev.chungjungsoo.gptmobile.data.github.githubElapsedTime
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** The report renders observed records only; it neither runs tests nor authorizes repository actions. */
@Composable
internal fun GitHubProgressDashboard(
    history: GitHubProgressHistory?,
    refreshing: Boolean,
    error: String?,
    scopeKey: String,
    onRefresh: () -> Unit,
    open: (String) -> Unit,
    sourceUrl: (String, String) -> String?,
    compareUrl: (String, String) -> String? = { _, _ -> null },
    now: Long = System.currentTimeMillis()
) {
    val current = history?.latest
    Column(Modifier.fillMaxWidth().testTag("github_progress_dashboard"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GitHubProgressHeader(current, refreshing, error, now, onRefresh, open)
        if (current == null) return@Column
        val snapshots = history
        val architecture = current.architecture
        val previous = snapshots.previous
        val priorArchitecture = previous?.takeIf { GitHubProgressHistory.comparableArchitecture(it, current) }?.architecture
        val initial = snapshots.initial
        val advanced = snapshots.advancedRequirements()
        val comparable = priorArchitecture != null && architecture != null
        if (architecture != null) {
            GitHubProgressMetrics(
                listOf(
                    GitHubProgressMetric("Implementation identified", githubProgressPercentage(architecture.identified, architecture.total), percentageDelta(architecture, priorArchitecture)),
                    GitHubProgressMetric("Requirements identified", githubProgressRatio(architecture.identified, architecture.total)),
                    GitHubProgressMetric("Partially implemented", githubProgressRatio(architecture.partial, architecture.total)),
                    GitHubProgressMetric("Missing implementation", githubProgressRatio(architecture.missing, architecture.total)),
                    GitHubProgressMetric("Newly advanced", if (comparable) "+${githubProgressNumber(advanced.size)}" else "First observation", if (comparable) "Since previous snapshot" else "A second comparable snapshot will show changes"),
                    GitHubProgressMetric("Host evidence records", githubProgressNumber(architecture.hostEvidenceCount), githubProgressDelta(architecture.hostEvidenceCount, priorArchitecture?.hostEvidenceCount, "records since previous")),
                    GitHubProgressMetric("Requirements linked to evidence", githubProgressPercentage(architecture.evidenceLinked, architecture.total), githubProgressRatio(architecture.evidenceLinked, architecture.total)),
                    GitHubProgressMetric("End-to-end qualification", githubProgressPercentage(architecture.qualificationPassed, architecture.qualificationTotal), "${githubProgressRatio(architecture.qualificationPassed, architecture.qualificationTotal)} recorded passes")
                )
            )
            GitHubProgressNote("Implementation labels and qualification passes are reported by the committed architecture ledger.")
            GitHubProgressSourceLink("Architecture ledger · ${current.headSha.take(8)}", sourceUrl(architecture.ledgerPath, current.headSha), open)
        } else {
            GitHubProgressNote("Architecture progress is not available at this revision. Repository and CI observations remain available below.")
        }

        GitHubProgressSection(scopeKey, "statistics", "Progress statistics") {
            GitHubProgressNote("First observed is the first saved snapshot for this report. Previous is the last comparable observed source revision. Missing observations remain unavailable.")
            initial?.let { GitHubProgressValueRow("First observed", progressDate(it.checkedAt)) }
            previous?.let { GitHubProgressValueRow("Previous snapshot", progressDate(it.checkedAt)) }
            GitHubProgressComparison(progressStatistics(initial, previous, current))
        }

        GitHubProgressSection(scopeKey, "requirements", "Newly advanced requirements", if (comparable) "+${advanced.size}" else null) {
            when {
                !comparable -> GitHubProgressNote("A previous architecture snapshot is needed to identify newly advanced requirements.")
                advanced.isEmpty() -> GitHubProgressNote("No additional requirements advanced to implementation identified between these snapshots.")
                else -> advanced.forEach { requirement ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(requirement.id, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(requirement.criterion, style = MaterialTheme.typography.bodyMedium)
                        requirement.scope?.takeIf(String::isNotBlank)?.let { GitHubProgressNote(it) }
                        GitHubProgressNote("${githubProgressNumber(requirement.evidenceCount)} linked evidence records")
                    }
                }
            }
        }

        GitHubProgressSection(scopeKey, "changes", "Additional improvements", if (current.commits.isNotEmpty()) "${current.commits.size} commits" else null) {
            val commitNotes = current.notes.filter { it.startsWith("Commit list:") }
            if (commitNotes.isEmpty()) GitHubProgressNote("Loaded commit summaries at the inspected revision.") else commitNotes.forEach { GitHubProgressNote(it) }
            current.notes.filter { it.startsWith("Commit changes") }.forEach { GitHubProgressNote(it) }
            if (current.commits.isEmpty()) GitHubProgressNote("No new commit summaries are available.")
            current.commits.forEach { commit ->
                GitHubProgressSourceLink("${commit.sha.take(8)} · ${commit.title}", commit.url, open)
            }
            if (previous != null && previous.headSha != current.headSha) {
                GitHubProgressSourceLink("Compare ${previous.headSha.take(8)} → ${current.headSha.take(8)}", compareUrl(previous.headSha, current.headSha), open)
            }
        }

        GitHubProgressSection(scopeKey, "performance", "Performance evidence", current.benchmarks.size.takeIf { it > 0 }?.let { "$it reports" }) {
            current.notes.filter { it.startsWith("Performance receipt:") }.forEach { GitHubProgressNote(it) }
            if (current.benchmarks.isEmpty()) GitHubProgressNote("No measured performance report was available for this observation.")
            current.benchmarks.forEach { benchmark -> GitHubProgressBenchmarkCard(benchmark, current.headSha, sourceUrl, open) }
            GitHubProgressNote("These are committed measurements from the displayed environments and revisions. Refreshing this report does not rerun benchmarks.")
        }

        GitHubProgressSection(scopeKey, "architecture", "Complete architecture progress", architecture?.categories?.size?.let { "$it categories" }) {
            if (architecture == null) {
                GitHubProgressNote("No architecture categories are available.")
            } else {
                GitHubProgressMetrics(categoryDistribution(architecture))
                architecture.categories.forEach { category ->
                    val prior = priorArchitecture?.categories?.firstOrNull { it.id == category.id }
                    val delta = githubProgressDelta(category.identified, prior?.identified, "identified since previous")
                    GitHubProgressBar(
                        category.name,
                        category.identified,
                        category.total,
                        "${githubProgressNumber(category.partial)} partial · ${githubProgressNumber(category.missing)} missing" + (delta?.let { " · $it" } ?: ""),
                        "github_progress_category_${category.id}"
                    )
                }
            }
        }

        GitHubProgressSection(scopeKey, "ci", "Current CI status", current.ci?.let { "${it.total} observed" }) {
            current.notes.filter { it.startsWith("Current-head workflow") }.forEach { GitHubProgressNote(it) }
            GitHubProgressCiContent(current.ci, current.headSha, open)
        }

        GitHubProgressSection(scopeKey, "evidence", "Evidence integrity") {
            if (architecture == null) {
                GitHubProgressNote("Evidence integrity records are not available.")
            } else {
                GitHubProgressMetrics(
                    listOf(
                        GitHubProgressMetric("Declared source-bound records", githubProgressRatio(architecture.sourceBoundRecords, architecture.hostEvidenceCount)),
                        GitHubProgressMetric("Records with execution receipts", githubProgressNumber(architecture.receiptRecords), githubProgressPercentage(architecture.receiptRecords, architecture.hostEvidenceCount)),
                        GitHubProgressMetric("Requirements without linked evidence", githubProgressNumber(architecture.total - architecture.evidenceLinked)),
                        GitHubProgressMetric("Architecture components", githubProgressNumber(architecture.components), githubProgressDelta(architecture.components, priorArchitecture?.components))
                    )
                )
                GitHubProgressNote("Declared source bindings and receipt counts come from the ledger. This status refresh does not independently execute tests or verify every receipt against its recorded input files.")
            }
        }

        GitHubProgressSection(scopeKey, "qualification", "Mandatory qualification scenarios", architecture?.let { githubProgressRatio(it.qualificationPassed, it.qualificationTotal) }) {
            if (architecture == null || architecture.scenarios.isEmpty()) {
                GitHubProgressNote("No mandatory qualification inventory is available.")
            } else {
                GitHubProgressBar("Recorded qualification", architecture.qualificationPassed, architecture.qualificationTotal)
                architecture.scenarios.sortedBy { it.status == "PASSED" }.forEach { scenario ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(scenario.name, style = MaterialTheme.typography.titleSmall)
                        GitHubStatusBadge(
                            if (scenario.status == "PASSED") {
                                "Recorded pass"
                            } else if (scenario.status == "PENDING") {
                                "Outstanding"
                            } else {
                                progressStatus(scenario.status)
                            },
                            if (scenario.status == "PASSED") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        scenario.receipt?.let { receipt ->
                            GitHubProgressNote("Tested revision ${receipt.revision.take(12)}${receipt.environment?.let { " · $it" }.orEmpty()}")
                            GitHubProgressSourceLink("Qualification receipt", sourceUrl(receipt.path, current.headSha), open)
                        }
                    }
                }
            }
        }

        GitHubProgressSection(scopeKey, "scorecard", "Overall completion scorecard") {
            GitHubProgressBar("Architecture requirements recorded", architecture?.total, architecture?.total, "Inventory coverage; design quality is not independently assessed.")
            GitHubProgressBar("At least partial implementation", architecture?.let { it.total - it.missing }, architecture?.total)
            GitHubProgressBar("Implementation identified", architecture?.identified, architecture?.total)
            GitHubProgressBar("Requirements linked to evidence", architecture?.evidenceLinked, architecture?.total)
            GitHubProgressBar("End-to-end qualification", architecture?.qualificationPassed, architecture?.qualificationTotal)
            val ci = current.ci?.takeIf { it.complete && it.headSha.equals(current.headSha, true) }
            GitHubProgressBar("Current CI workflows passed", ci?.passed, ci?.total, if (current.ci?.complete == false) "CI inventory is incomplete; no complete percentage is calculated." else "Observed workflows at the inspected revision; this is not merge approval.")
            GitHubProgressValueRow("Merged", progressBoolean(current.pullRequest?.merged))
            GitHubProgressValueRow("Release publication", progressStatus(current.publicationStatus))
        }

        GitHubProgressSection(scopeKey, "repository", "Repository statistics") {
            GitHubProgressComparison(repositoryStatistics(initial, previous, current))
            current.pullRequest?.let { GitHubProgressSourceLink("Open pull request #${it.number}", it.url, open) }
            if (previous != null && previous.headSha != current.headSha) GitHubProgressSourceLink("Compare observed revisions", compareUrl(previous.headSha, current.headSha), open)
        }

        GitHubProgressSection(scopeKey, "total", "Progress since first observation") {
            val baseline = initial?.takeIf { GitHubProgressHistory.comparableArchitecture(it, current) }?.architecture
            GitHubProgressMetrics(
                listOf(
                    GitHubProgressMetric("Net requirements advanced", githubProgressDelta(architecture?.identified, baseline?.identified, "")?.trim() ?: "Not available"),
                    GitHubProgressMetric("Host evidence growth", progressGrowth(architecture?.hostEvidenceCount, baseline?.hostEvidenceCount)),
                    GitHubProgressMetric("Additional PR commits", longDelta(current.pullRequest?.commits, initial?.takeIf { sameProgressSelection(it, current) }?.pullRequest?.commits) ?: "Not available"),
                    GitHubProgressMetric("Partial requirements remaining", githubProgressNumber(architecture?.partial))
                )
            )
            if (architecture != null && architecture.total > 0) {
                val target = kotlin.math.ceil(architecture.total * .9).toInt()
                GitHubProgressNote(if (architecture.identified < target) "${githubProgressNumber(target - architecture.identified)} more requirements need to advance to reach 90% implementation identification." else "At least 90% of requirements have implementation identified in the ledger.")
            }
            GitHubProgressNote("The baseline begins when this report was first observed on this connection. It does not imply the start of the project or the original investigation.")
        }

        if (current.notes.isNotEmpty()) {
            GitHubProgressSection(scopeKey, "sources", "Sources and observation limits", "${current.notes.size} notes") {
                current.notes.forEach { GitHubProgressNote(it) }
            }
        }
    }
}

@Composable
private fun GitHubProgressHeader(snapshot: GitHubRepositoryProgressSnapshot?, refreshing: Boolean, error: String?, now: Long, onRefresh: () -> Unit, open: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .24f), border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .16f)), modifier = Modifier.fillMaxWidth().testTag("github_progress_header")) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("LATEST PROGRESS", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                GitHubStatusBadge(
                    when {
                        refreshing -> "Refreshing"
                        snapshot == null -> "Unavailable"
                        error != null || now - snapshot.checkedAt > 120_000 -> "Saved"
                        else -> "Checked"
                    }
                )
                IconButton(onClick = onRefresh, enabled = !refreshing) { Icon(Icons.Rounded.Refresh, "Refresh progress report", Modifier.size(20.dp)) }
            }
            Text(snapshot?.architecture?.generation ?: "Repository progress", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (snapshot == null) {
                GitHubProgressNote(error ?: if (refreshing) "Reading the selected repository and its latest progress records." else "Refresh to read progress for this repository.")
            } else {
                Text(snapshot.repository, style = MaterialTheme.typography.titleSmall)
                GitHubProgressNote("${snapshot.ref} · ${snapshot.headSha.take(12)}")
                snapshot.pullRequest?.let { pull ->
                    Text("#${pull.number} · ${pull.title}", style = MaterialTheme.typography.bodyMedium)
                    GitHubProgressValueRow("Pull request", pullStatus(pull))
                    GitHubProgressValueRow("Mergeable", progressBoolean(pull.mergeable))
                    GitHubProgressSourceLink("View pull request", pull.url, open)
                }
                GitHubProgressNote("Checked ${githubElapsedTime(snapshot.checkedAt, now)} ago · ${progressDate(snapshot.checkedAt)}")
                snapshot.elapsedMs?.takeIf { it >= 0 }?.let { GitHubProgressNote("Report fetched in ${progressDuration(it)}") }
                snapshot.notes.filter { note ->
                    !note.startsWith("Commit list:") &&
                        (
                            note.contains("could not", true) ||
                                note.contains("unavailable", true) ||
                                note.contains("failed validation", true) ||
                                note.contains("no readable", true) ||
                                note.startsWith("No open pull request") ||
                                note.startsWith("Showing the latest open pull request")
                            )
                }.forEach { GitHubProgressNote(it) }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun GitHubProgressBenchmarkCard(benchmark: GitHubProgressBenchmark, inspectedHead: String, sourceUrl: (String, String) -> String?, open: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(benchmark.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            GitHubProgressValueRow("Recorded result", progressStatus(benchmark.status))
            GitHubProgressValueRow("Tested revision", benchmark.sourceRevision.take(12).ifBlank { "Not available" })
            GitHubProgressValueRow("Environment", benchmark.environment.ifBlank { "Not available" })
            benchmark.scope?.takeIf(String::isNotBlank)?.let { GitHubProgressNote(it) }
            benchmark.metrics.forEach { metric -> GitHubProgressValueRow(metric.label, listOf(metric.value, metric.unit).filter(String::isNotBlank).joinToString(" ")) }
            if (benchmark.inputRevisions.isNotEmpty()) GitHubProgressNote("Recorded input revisions: ${benchmark.inputRevisions.joinToString { it.take(12) }}")
            benchmark.limitations.forEach { GitHubProgressNote(it) }
            GitHubProgressSourceLink("Open performance receipt", sourceUrl(benchmark.receiptPath, inspectedHead), open)
        }
    }
}

@Composable
private fun GitHubProgressCiContent(ci: GitHubProgressCi?, inspectedHead: String, open: (String) -> Unit) {
    if (ci == null || !ci.headSha.equals(inspectedHead, true)) {
        GitHubProgressNote("CI observations for this revision are not available.")
        return
    }
    GitHubProgressNote("GitHub Actions at ${ci.headSha.take(12)} · ${if (ci.complete) "complete observed inventory" else "partial inventory"}")
    GitHubProgressMetrics(
        listOf(
            GitHubProgressMetric("Successful", githubProgressNumber(ci.passed)),
            GitHubProgressMetric("Running", githubProgressNumber(ci.running)),
            GitHubProgressMetric("Pending", githubProgressNumber(ci.pending)),
            GitHubProgressMetric("Queued", githubProgressNumber(ci.queued)),
            GitHubProgressMetric("Failed", githubProgressNumber(ci.failed)),
            GitHubProgressMetric("Skipped / neutral", githubProgressNumber(ci.skipped)),
            GitHubProgressMetric("Cancelled", githubProgressNumber(ci.cancelled)),
            GitHubProgressMetric("Unknown", githubProgressNumber(ci.unknown))
        )
    )
    if (!ci.complete) GitHubProgressNote("${githubProgressNumber(ci.loadedRunCount)} run records loaded of ${githubProgressNumber(ci.reportedRunTotal)} reported. Missing records are not passes.")
    if (ci.workflows.isEmpty()) GitHubProgressNote("No workflow runs were observed for this revision.")
    ci.workflows.forEach { workflow ->
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            GitHubProgressValueRow(workflow.title, progressStatus(workflow.status))
            GitHubProgressNote("${workflow.event.ifBlank { "Event not available" }}${workflow.attempt?.let { " · attempt $it" }.orEmpty()}")
            GitHubProgressSourceLink("Open workflow run", workflow.url, open)
        }
    }
}

private fun progressStatistics(initial: GitHubRepositoryProgressSnapshot?, previous: GitHubRepositoryProgressSnapshot?, latest: GitHubRepositoryProgressSnapshot): List<GitHubProgressComparisonRow> {
    val rows = listOf<Pair<String, (GitHubRepositoryProgressSnapshot) -> Number?>>(
        "Implementation identified" to { it.architecture?.identified },
        "Partially implemented" to { it.architecture?.partial },
        "Missing implementation" to { it.architecture?.missing },
        "Host evidence records" to { it.architecture?.hostEvidenceCount },
        "Requirements linked to evidence" to { it.architecture?.evidenceLinked },
        "End-to-end scenarios passed" to { it.architecture?.qualificationPassed },
        "Architecture components" to { it.architecture?.components },
        "PR commits" to { it.pullRequest?.commits },
        "Changed files" to { it.pullRequest?.changedFiles }
    )
    return rows.map { (label, value) -> GitHubProgressComparisonRow(label, githubProgressNumber(initial?.let(value)), githubProgressNumber(previous?.let(value)), githubProgressNumber(value(latest))) }
}

private fun repositoryStatistics(initial: GitHubRepositoryProgressSnapshot?, previous: GitHubRepositoryProgressSnapshot?, latest: GitHubRepositoryProgressSnapshot): List<GitHubProgressComparisonRow> {
    val rows = listOf<Pair<String, (GitHubRepositoryProgressSnapshot) -> String>>(
        "Latest commit" to { it.headSha.take(12) },
        "PR commits" to { githubProgressNumber(it.pullRequest?.commits) },
        "Changed files" to { githubProgressNumber(it.pullRequest?.changedFiles) },
        "Lines added" to { githubProgressNumber(it.pullRequest?.additions) },
        "Lines removed" to { githubProgressNumber(it.pullRequest?.deletions) },
        "PR status" to { pullStatus(it.pullRequest) },
        "Mergeable" to { progressBoolean(it.pullRequest?.mergeable) },
        "Merged" to { progressBoolean(it.pullRequest?.merged) },
        "Published" to { progressStatus(it.publicationStatus) }
    )
    return rows.map { (label, value) -> GitHubProgressComparisonRow(label, initial?.let(value) ?: "Not available", previous?.let(value) ?: "Not available", value(latest)) }
}

private fun categoryDistribution(architecture: GitHubProgressArchitecture): List<GitHubProgressMetric> {
    val counts = IntArray(4)
    architecture.categories.filter { it.total > 0 }.forEach {
        val percentage = it.identified.toDouble() / it.total
        counts[
            when {
                percentage == 1.0 -> 0
                percentage >= .9 -> 1
                percentage >= .8 -> 2
                else -> 3
            }
        ]++
    }
    return listOf("100% identified", "90–99% identified", "80–89% identified", "Below 80%").mapIndexed { index, label -> GitHubProgressMetric(label, githubProgressNumber(counts[index]), "Categories") }
}

private fun percentageDelta(current: GitHubProgressArchitecture, previous: GitHubProgressArchitecture?): String? {
    if (previous == null || previous.total <= 0 || current.total <= 0) return null
    val value = (current.identified.toDouble() / current.total - previous.identified.toDouble() / previous.total) * 100
    val formatted = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(value)
    return "${if (value > 0) "+" else ""}$formatted percentage points since previous"
}

private fun progressGrowth(current: Int?, initial: Int?): String =
    if (current != null && initial != null && initial > 0) NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(current.toDouble() / initial) + "×" else "Not available"

private fun sameProgressSelection(before: GitHubRepositoryProgressSnapshot, after: GitHubRepositoryProgressSnapshot): Boolean =
    before.repository.equals(after.repository, true) &&
        before.ref == after.ref &&
        before.pullRequest?.number == after.pullRequest?.number &&
        before.pullRequest?.headRepository.equals(after.pullRequest?.headRepository, true)

private fun longDelta(current: Long?, previous: Long?): String? = if (current != null && previous != null) {
    val difference = current - previous
    "${if (difference > 0) "+" else ""}${githubProgressNumber(difference)}"
} else {
    null
}

private fun pullStatus(pull: GitHubProgressPullRequest?): String = when {
    pull == null -> "Not available"
    pull.merged == true -> "Merged"
    pull.draft == true -> "Draft · ${progressStatus(pull.state)}"
    else -> progressStatus(pull.state)
}

private fun progressBoolean(value: Boolean?): String = when (value) {
    true -> "Yes"
    false -> "No"
    null -> "Not available"
}

private fun progressStatus(value: String): String = when (value.uppercase()) {
    "PASSED", "SUCCESS" -> "Passed"
    "IN_PROGRESS", "RUNNING" -> "Running"
    "NOT_VERIFIED", "UNVERIFIED" -> "Not verified"
    "NOT_RUN", "NOT_QUALIFIED", "OUTSTANDING" -> "Outstanding"
    "QUEUED" -> "Queued"
    "PENDING", "WAITING", "REQUESTED" -> "Pending"
    "FAILED", "FAILURE", "TIMED_OUT", "ACTION_REQUIRED", "STARTUP_FAILURE", "STALE" -> "Failed"
    "CANCELLED" -> "Cancelled"
    "SKIPPED" -> "Skipped"
    "NEUTRAL" -> "Neutral"
    "OPEN" -> "Open"
    "CLOSED" -> "Closed"
    "PUBLISHED" -> "Published"
    "" -> "Not available"
    else -> value.lowercase().replace('_', ' ').replaceFirstChar { it.titlecase() }
}

private fun progressDate(timestamp: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestamp))

private fun progressDuration(milliseconds: Long): String = if (milliseconds < 1000) {
    "${githubProgressNumber(milliseconds)} ms"
} else {
    NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(milliseconds / 1000.0) + " s"
}
