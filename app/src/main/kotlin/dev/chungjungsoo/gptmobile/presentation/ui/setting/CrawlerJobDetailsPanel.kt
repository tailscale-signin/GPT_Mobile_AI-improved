package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.crawl.CrawlJob
import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog as AlertDialog
import java.net.URI
import java.text.DateFormat
import java.util.Date
import kotlinx.serialization.json.JsonPrimitive

internal data class CrawlerSourcePassage(val text: String, val verification: String, val publishedAt: String?, val claim: String, val kind: String)
internal data class CrawlerSourcePreview(val title: String, val url: String, val sourceId: String, val retrievedAt: Long, val partial: Boolean, val passages: List<CrawlerSourcePassage>, val excerpt: String, val engine: String, val contentHash: String, val method: String?, val model: String?, val profileUid: String?, val comparisons: List<CrawlerComparisonPreview>, val comparisonCount: Int)
internal data class CrawlerSourcePage(val job: CrawlJob, val offset: Int, val sources: List<CrawlerSourcePreview>)

@Composable
internal fun CrawlerSourceDialog(page: CrawlerSourcePage, onPage: (Int) -> Unit, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Crawler sources") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${page.job.pageIds.size} captured sources. Checked passages retain support; they do not establish that every source claim is true.", style = MaterialTheme.typography.bodySmall)
                if (page.sources.size < minOf(10, page.job.pageIds.size - page.offset)) Text("Some saved source records are no longer available.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(page.sources, key = { it.sourceId }) { source ->
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val receipt = page.job.gateway?.receipts?.get(source.sourceId)
                                val same = (receipt?.get("duplicateOf") as? JsonPrimitive)?.content
                                val similar = (receipt?.get("nearDuplicateOf") as? JsonPrimitive)?.content
                                val order = page.job.pageIds.indexOf(source.sourceId) + 1
                                Text("$order. ${source.title}", style = MaterialTheme.typography.titleSmall)
                                if (receipt?.get("cacheHit") == JsonPrimitive(true)) Text("Cached capture", style = MaterialTheme.typography.labelMedium)
                                val original = page.job.pageIds.indexOfFirst { it == (same ?: similar) }
                                if (original >= 0) {
                                    val label = if (same != null) "Same content as source ${original + 1}" else "Similar version of source ${original + 1}. Check differences before citing."
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                    TextButton(onClick = { onPage(original / 10 * 10) }) { Text("View original source") }
                                }
                                if (source.comparisons.any { it.relation == "contradicts" }) {
                                    Text("Possible conflict · Compare the quoted passages", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                                }
                                Text(source.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                Text("${if (source.partial) "Partial text" else "Captured text"} · ${source.engine}", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    if (source.retrievedAt <= 0) "Retrieval time unavailable" else "Retrieved ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(source.retrievedAt))}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                if (source.passages.isEmpty()) {
                                    Text("Unverified excerpt", style = MaterialTheme.typography.labelMedium)
                                    Text(source.excerpt, style = MaterialTheme.typography.bodySmall)
                                } else {
                                    source.passages.forEach { passage ->
                                        Text(if (passage.kind == "SOURCE_OBSERVATION") "Source observation" else "Model conclusion", style = MaterialTheme.typography.labelMedium)
                                        Text(passage.verification.replace('_', ' ').lowercase().replaceFirstChar(Char::titlecase), style = MaterialTheme.typography.labelMedium)
                                        passage.publishedAt?.let { Text("Published $it", style = MaterialTheme.typography.labelSmall) }
                                        if (passage.claim.trim() != passage.text.trim()) Text(passage.claim, style = MaterialTheme.typography.bodyMedium)
                                        Text(passage.text, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                dev.chungjungsoo.gptmobile.presentation.common.DetailsSection("Source provenance") {
                                    Text("Source ${source.sourceId}", style = MaterialTheme.typography.labelSmall)
                                    Text("Content SHA-256 ${source.contentHash}", style = MaterialTheme.typography.labelSmall)
                                    source.method?.let { Text("Extraction: ${it.replace('_', ' ')}", style = MaterialTheme.typography.labelSmall) }
                                    source.model?.let { Text("Model: $it", style = MaterialTheme.typography.labelSmall) }
                                    source.profileUid?.let { Text("Profile: $it", style = MaterialTheme.typography.labelSmall) }
                                }
                                if (source.comparisons.isNotEmpty()) {
                                    dev.chungjungsoo.gptmobile.presentation.common.DetailsSection("Model comparisons · ${source.comparisonCount}") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (source.comparisonCount > source.comparisons.size) Text("Showing the first ${source.comparisons.size} of ${source.comparisonCount} saved comparisons.", style = MaterialTheme.typography.bodySmall)
                                            source.comparisons.forEach { comparison ->
                                                Text(crawlerComparisonLabel(comparison.relation), style = MaterialTheme.typography.labelMedium)
                                                Text(crawlerComparisonStatus(comparison.verification), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                CrawlerComparisonSource("First source", comparison.left)
                                                CrawlerComparisonSource("Second source", comparison.right)
                                                if (comparison.rationale.isNotBlank()) {
                                                    Text("Model rationale", style = MaterialTheme.typography.labelMedium)
                                                    Text(comparison.rationale, style = MaterialTheme.typography.bodySmall)
                                                }
                                                if (comparison.shortened) Text("Comparison details shortened for this preview.", style = MaterialTheme.typography.labelSmall)
                                                HorizontalDivider()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val canOpen = runCatching { URI(source.url).let { it.scheme in setOf("https", "http") && !it.host.isNullOrBlank() && it.userInfo == null } }.getOrDefault(false)
                        if (canOpen) TextButton(onClick = { runCatching { uriHandler.openUri(source.url) } }) { Text("Open source") }
                        HorizontalDivider()
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onPage((page.offset - 10).coerceAtLeast(0)) }, enabled = page.offset > 0) { Text("Previous") }
                    TextButton(onClick = { onPage(page.offset + 10) }, enabled = page.offset + 10 < page.job.pageIds.size) { Text("Next") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun CrawlerComparisonSource(label: String, source: CrawlerComparisonSourcePreview) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(source.passage, style = MaterialTheme.typography.bodySmall)
        Text(source.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text("Source ${source.sourceId}", style = MaterialTheme.typography.labelSmall)
        Text("Content SHA-256 ${source.contentHash}", style = MaterialTheme.typography.labelSmall)
        if (source.shortened) Text("Source details shortened for this preview.", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun CrawlerDiagnosticsDialog(job: CrawlJob, onDismiss: () -> Unit) {
    val details = buildList {
        add("State: ${job.state}")
        add("${job.frontier.size} frontier entries · ${job.inFlight.size} in flight · ${job.pendingAnalysis.size} pending analysis")
        add("Evidence scope: ${job.scope.evidenceScope}")
        add("Profile: ${job.intelligence.profileName.ifBlank { job.scope.profileUid }}")
        add("Strategy: ${crawlerStrategyLabel(job.intelligence.strategy)}")
        add(if (job.intelligence.cloudUsageKnown) "Cloud spent: ${crawlerUsd(job.intelligence.spentCloudMicros)}; reserved: ${crawlerUsd(job.intelligence.reservedCloudMicros)}" else "Cloud usage is pending reconciliation; unknown charges remain reserved.")
        add("Updated: ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(job.updatedAt))}")
        if (job.notice.isNotBlank()) add(job.notice)
        if (job.intelligence.notice.isNotBlank()) add(job.intelligence.notice)
        add("Complete reads recovered by fallback: ${job.recoveredReads}")
        add("Partial sources retained: ${job.partialSourceIds.size} · avoided incompatible reader attempts: ${job.readerHealth.values.sumOf { it.contractSkips }}")
        add("Missing or corrupt sources recorded at last reconciliation: ${job.missingSourceIds.size}")
        val now = System.currentTimeMillis()
        val openCircuits = job.readerCircuits.values.filter { maxOf(it.retryAtMillis, it.probeUntilMillis) > now }
        add("Transient reader failures: ${job.readerHealth.values.sumOf { it.transientFailures }} · circuit skips: ${job.readerHealth.values.sumOf { it.circuitSkips }} · active cooldowns/probes: ${openCircuits.size}")
        job.readerHealth.entries.take(8).forEach { (id, health) ->
            add("Reader ${id.take(24)}: ${health.complete} complete · ${health.partial} partial · ${health.failed} failed · ${health.contractRejections} incompatible contracts · ${health.policyStops} source/policy stops · ${(health.attempts - health.settledCount).coerceAtLeast(0)} unsettled")
        }
        addAll(job.intelligence.diagnostics.takeLast(30))
        addAll(job.failures.takeLast(20).map { "${it.engine}: ${it.reason} · ${it.url}" })
    }.map { DiagnosticRedactor.redact(it).take(2000) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Crawler diagnostics") },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(details) { detail -> SelectionContainer { Text(detail, style = MaterialTheme.typography.bodySmall) } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
