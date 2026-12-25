package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.NumberFormat

internal data class GitHubProgressMetric(val label: String, val value: String, val detail: String? = null)

internal data class GitHubProgressComparisonRow(val label: String, val initial: String, val previous: String, val latest: String)

@Composable
internal fun GitHubProgressMetrics(values: List<GitHubProgressMetric>) {
    values.chunked(2).forEach { pair ->
        if (pair.size == 2) {
            GitHubStatusMetricPair(
                { GitHubProgressMetricCard(pair[0], it) },
                { GitHubProgressMetricCard(pair[1], it) }
            )
        } else {
            GitHubProgressMetricCard(pair.single(), Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun GitHubProgressMetricCard(metric: GitHubProgressMetric, modifier: Modifier) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .15f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(metric.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(metric.value, style = if (metric.value.length > 12) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
            metric.detail?.let { GitHubProgressNote(it) }
        }
    }
}

@Composable
internal fun GitHubProgressSection(scopeKey: String, id: String, title: String, detail: String? = null, initiallyExpanded: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(scopeKey, id) { mutableStateOf(initiallyExpanded) }
    Column(Modifier.fillMaxWidth().testTag("github_progress_section_$id"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GitHubStatusDisclosure(title, expanded, { expanded = !expanded }, detail)
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}

@Composable
internal fun GitHubProgressComparison(rows: List<GitHubProgressComparisonRow>, initialLabel: String = "First observed") {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth.value / LocalDensity.current.fontScale < 260
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            rows.forEach { row ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                        val entries = listOf(initialLabel to row.initial, "Previous" to row.previous, "Latest" to row.latest)
                        if (stacked) {
                            entries.forEach { (label, value) -> GitHubProgressValueRow(label, value) }
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                entries.forEach { (label, value) ->
                                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        GitHubProgressNote(label)
                                        Text(value, style = MaterialTheme.typography.bodyMedium, color = if (label == "Latest") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GitHubProgressValueRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun GitHubProgressBar(label: String, numerator: Int?, denominator: Int?, detail: String? = null, tag: String? = null) {
    val valid = numerator != null && denominator != null && denominator > 0 && numerator in 0..denominator
    Column(Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GitHubProgressValueRow(label, if (valid) "${githubProgressPercentage(numerator, denominator)} · ${githubProgressNumber(numerator)}/${githubProgressNumber(denominator)}" else "Not available")
        if (valid) {
            LinearProgressIndicator(progress = { numerator.toFloat() / denominator }, modifier = Modifier.fillMaxWidth())
        }
        detail?.let { GitHubProgressNote(it) }
    }
}

@Composable
internal fun GitHubProgressSourceLink(label: String, url: String?, open: (String) -> Unit) {
    if (!url.isNullOrBlank()) {
        TextButton(onClick = { open(url) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Icon(Icons.Rounded.OpenInNew, null, Modifier.padding(start = 8.dp).size(18.dp))
        }
    }
}

@Composable
internal fun GitHubProgressNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun githubProgressNumber(value: Number?): String = value?.let { NumberFormat.getIntegerInstance().format(it) } ?: "Not available"

internal fun githubProgressPercentage(numerator: Int?, denominator: Int?): String {
    if (numerator == null || denominator == null || denominator <= 0 || numerator !in 0..denominator) return "Not available"
    return NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }.format(numerator.toDouble() / denominator)
}

internal fun githubProgressRatio(numerator: Int?, denominator: Int?): String =
    if (numerator != null && denominator != null && denominator > 0 && numerator in 0..denominator) "${githubProgressNumber(numerator)}/${githubProgressNumber(denominator)}" else "Not available"

internal fun githubProgressDelta(current: Int?, previous: Int?, suffix: String = "since previous"): String? =
    if (current != null && previous != null) {
        val change = current.toLong() - previous
        "${if (change > 0) "+" else ""}${githubProgressNumber(change)} $suffix"
    } else {
        null
    }
