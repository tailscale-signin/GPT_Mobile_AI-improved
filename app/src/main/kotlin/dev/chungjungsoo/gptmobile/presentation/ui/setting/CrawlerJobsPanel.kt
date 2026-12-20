package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.crawl.CrawlJob
import dev.chungjungsoo.gptmobile.data.crawl.CrawlStore
import dev.chungjungsoo.gptmobile.data.crawl.MultiCrawlerTool
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@HiltViewModel
class CrawlerJobsViewModel @Inject constructor(@ApplicationContext context: Context, private val resolver: AgentToolResolver, private val archive: ResearchArchiveRepository, private val connections: dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository, private val vault: dev.chungjungsoo.gptmobile.data.security.SecretVault) : ViewModel() {
    // Context.filesDir may create/check directories. Resolve it only on IO,
    // including when the first collector opens this settings panel.
    private val store by lazy { CrawlStore.forDirectory(context.filesDir) }
    val jobs = flow { emitAll(store.jobs) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val busy = MutableStateFlow<Set<String>>(emptySet())
    val message = MutableStateFlow("")
    val companions = MutableStateFlow<List<dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection>>(emptyList())
    val readyKeys = MutableStateFlow<Set<String>>(emptySet())
    internal val sourcePage = MutableStateFlow<CrawlerSourcePage?>(null)
    private val sourceSelection = java.util.concurrent.atomic.AtomicLong()

    internal fun sources(job: CrawlJob, offset: Int = 0) {
        val selection = sourceSelection.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val saved = requireNotNull(store.read(job.id)) { "This crawler job is no longer available" }
                check(saved.scope == job.scope) { "Crawler evidence scope changed" }
                val start = offset.coerceIn(0, saved.pageIds.size)
                val pages = saved.pageIds.drop(start).take(10).mapNotNull { id ->
                    store.page(saved.scope, id)?.let { page ->
                        CrawlerSourcePreview(
                            page.title.ifBlank { page.url },
                            page.finalUrl,
                            page.sourceId,
                            page.retrievedAt,
                            page.truncated,
                            page.analysis?.findings.orEmpty().take(32).map { CrawlerSourcePassage(it.passage, it.verification, it.publishedAt, it.claim, it.kind) },
                            page.content.take(1200),
                            page.engine,
                            page.analysis?.contentHash ?: dev.chungjungsoo.gptmobile.data.crawl.crawlHash(page.content),
                            page.analysis?.method,
                            page.analysis?.findings?.firstOrNull()?.model,
                            page.analysis?.findings?.firstOrNull()?.profileUid,
                            crawlerComparisonPreviews(
                                page.analysis?.comparisons.orEmpty().asSequence().map { comparison ->
                                    CrawlerComparisonPreview(
                                        comparison.relation,
                                        comparison.verification,
                                        CrawlerComparisonSourcePreview(comparison.leftSourceId, comparison.leftUrl, comparison.leftContentHash, comparison.leftPassage),
                                        CrawlerComparisonSourcePreview(comparison.rightSourceId, comparison.rightUrl, comparison.rightContentHash, comparison.rightPassage),
                                        comparison.rationale
                                    )
                                }
                            ),
                            page.analysis?.comparisons?.size ?: 0
                        )
                    }
                }
                if (sourceSelection.get() == selection) sourcePage.value = CrawlerSourcePage(saved, start, pages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (sourceSelection.get() == selection) message.value = "Saved sources are unavailable. Refresh the crawler jobs and try again."
            }
        }
    }

    internal fun dismissSources() {
        sourceSelection.incrementAndGet()
        sourcePage.value = null
    }
    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            store.list()
            companions.value = connections.listConnections().filter(dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant::recognizes)
            val references = vault.references()
            readyKeys.value = companions.value.filter { dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.reference(it) in references }.map { it.connectionUid }.toSet()
        }
    }
    fun saveKey(connection: dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection, hex: String) {
        viewModelScope.launch {
            try {
                require(hex.matches(Regex("[a-fA-F0-9]{64,128}")) && hex.length % 2 == 0) { "Enter the grant key as 64–128 hexadecimal characters" }
                check(connections.getConnection(connection.connectionUid) == connection) { "Connection changed; reopen settings" }
                val key = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                try {
                    vault.put(dev.chungjungsoo.gptmobile.data.crawl.CrawlerCompanionGrant.reference(connection), key)
                } finally {
                    key.fill(0)
                }
                readyKeys.update { it + connection.connectionUid }
                message.value = "Companion grant key saved securely. HTTP bearer authentication remains separate."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message.value = error.message ?: "Could not save grant key"
            }
        }
    }
    fun action(job: CrawlJob, action: String) {
        if (job.id in busy.value && action !in setOf("cancel", "pause")) return
        viewModelScope.launch(Dispatchers.IO) {
            busy.update { it + job.id }
            try {
                when (if (job.gateway != null && action in setOf("pause", "cancel")) "remote" else action) {
                    "pause" -> {
                        MultiCrawlerTool.pause(store, job.id)
                        message.value = "Paused; committed evidence and pending analysis retained"
                    }
                    "cancel" -> {
                        dev.chungjungsoo.gptmobile.data.crawl.MultiCrawlerTool.cancel(store, job.id)
                        message.value = "Cancelled; committed evidence retained"
                    }
                    "delete" -> {
                        check(!MultiCrawlerTool.isRunning(job.id) && !(job.gateway != null && job.state == "RUNNING")) { "Cancel the job before deleting" }
                        store.delete(job.id)
                    }
                    "archive" -> {
                        check(job.scope.persistent) { "Temporary evidence requires an explicit copy in a regular conversation" }
                        archive.initialize()
                        val epoch = archive.dao.sequence()?.archiveEpoch ?: 0L
                        var saved = 0
                        for (id in job.pageIds) {
                            val page = store.page(job.scope, id) ?: continue
                            archive.capture(ResearchSource(page.sourceId, page.url, page.title.ifBlank { page.url }, status = if (page.truncated) "Partially read" else "Read", passage = page.content.take(8000), retrievedAt = page.retrievedAt, engines = listOf(page.engine), retrievalQuality = if (page.truncated) "PARTIAL_TEXT" else "FULL_TEXT", publicationType = "webpage"), page.content, job.scope.evidenceScope, true, job.scope.chatId, job.scope.turnId, true, epoch, ownerKind = "import", ownerId = "crawler:${job.id}")
                            saved++
                        }
                        message.value = "Saved $saved captured pages to Research evidence. Scientific appraisal remains separate."
                    }
                    else -> {
                        val parts = job.scope.turnId.split(':')
                        val tools = resolver.resolve(job.scope.profileUid, userMessage = MessageV2(id = parts.getOrNull(1)?.toIntOrNull() ?: 0, chatId = job.scope.chatId, content = "Resume the accepted crawler job", platformType = null, createdAt = parts.getOrNull(2)?.toLongOrNull() ?: 0), cachedCataloguesOnly = true)
                        val tool = requireNotNull(tools.firstOrNull { it.modelToolName == "crawler" }) { "Enable Crawlers for the original profile before resuming" }
                        val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 32, maxConcurrentTools = 2)).bind(tool.tool).execute(
                            "crawler-ui-${java.util.UUID.randomUUID()}",
                            buildJsonObject {
                                put("action", action)
                                put("jobId", job.id)
                            }
                        )
                        message.value = if (result.isError) result.content.toString().take(400) else "Crawler progress updated"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message.value = error.message ?: "Crawler action failed"
            } finally {
                busy.update { it - job.id }
                store.list()
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun CrawlerJobsPanel(viewModel: CrawlerJobsViewModel = hiltViewModel(), gatewayProfiles: Set<String>? = null) {
    val companions by viewModel.companions.collectAsStateWithLifecycle()
    val readyKeys by viewModel.readyKeys.collectAsStateWithLifecycle()
    val allJobs by viewModel.jobs.collectAsStateWithLifecycle()
    val jobs = if (gatewayProfiles == null) allJobs else allJobs.filter { it.gateway != null && it.scope.persistent && it.scope.profileUid in gatewayProfiles }
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val sourcePage by viewModel.sourcePage.collectAsStateWithLifecycle()
    var diagnostics by remember { mutableStateOf<CrawlJob?>(null) }
    var visibleJobs by remember { mutableStateOf(20) }
    LaunchedEffect(Unit) { viewModel.refresh() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (gatewayProfiles == null) companions.forEach { connection ->
            androidx.compose.runtime.key(connection.connectionUid) {
                var keyText by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
                Text("${connection.name} · ${if (connection.connectionUid in readyKeys) "Grant key saved" else "Grant key required"}", style = MaterialTheme.typography.labelLarge)
                androidx.compose.material3.OutlinedTextField(value = keyText, onValueChange = { keyText = it }, label = { Text("Companion grant key · hexadecimal") }, singleLine = true, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                TextButton(onClick = {
                    viewModel.saveKey(connection, keyText.trim())
                    keyText = ""
                }, enabled = keyText.isNotBlank()) { Text("Save grant key") }
            }
        }
        Text("Web Intelligence activity", style = MaterialTheme.typography.titleMedium)
        CrawlerMetricRow(
            listOf(
                "Saved jobs" to jobs.size.toString(),
                "Pages captured" to jobs.sumOf { it.pageIds.size }.toString(),
                "Recovered reads" to jobs.sumOf { it.recoveredReads }.toString()
            )
        )
        CrawlerMetricRow(
            listOf(
                "Reader attempts" to jobs.sumOf { it.readerAttempts }.toString(),
                "Cache hits" to jobs.sumOf { it.cacheHits }.toString(),
                "Partial sources" to jobs.sumOf { it.partialSourceIds.size }.toString()
            )
        )
        Text("Totals cover retained jobs on this device.", style = MaterialTheme.typography.bodySmall)
        Text("Saved crawl jobs", style = MaterialTheme.typography.titleMedium)
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        if (jobs.isEmpty()) Text("Ask an enabled profile to crawl seed URLs. Jobs and committed sources appear here.", style = MaterialTheme.typography.bodySmall)
        jobs.take(visibleJobs).forEach { job ->
            val remote = job.gateway
            val running = if (remote != null) job.state == "RUNNING" else MultiCrawlerTool.isRunning(job.id)
            if (remote != null && running) {
                LaunchedEffect(job.id) {
                    while (true) {
                        kotlinx.coroutines.delay(10_000)
                        viewModel.action(job, "status")
                    }
                }
            }
            val progress = job.intelligence
            val state = if (job.state == "RUNNING" && !running) "Paused after interruption" else job.state.lowercase().replaceFirstChar(Char::titlecase)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(job.hosts.joinToString().ifBlank { job.query.take(160) }, style = MaterialTheme.typography.titleSmall)
                    Text("$state · ${if (remote != null) "Gateway · ${remote.level.replace('_', ' ').uppercase()}" else if (job.intelligencePolicy.isBlank()) job.mode else crawlerStrategyLabel(progress.strategy)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (job.intelligencePolicy.isNotBlank()) Text(progress.profileName.ifBlank { "Deterministic processing" }, style = MaterialTheme.typography.bodySmall)
                    val examined = remote?.attemptedPages ?: job.visited.size
                    LinearProgressIndicator(progress = { if (job.state == "COMPLETED") 1f else (examined.toFloat() / job.maxPages.coerceAtLeast(1)).coerceIn(0f, .99f) }, modifier = Modifier.fillMaxWidth())
                    if (remote != null) {
                        CrawlerMetricRow(listOf("Unique sources" to "${remote.uniqueSources} / ${remote.maxSources}", "Web requests" to remote.physicalRequests.toString(), "Downloaded" to "${remote.downloadedBytes / 1024} KiB"))
                    }
                    CrawlerMetricRow(listOf("Pages captured" to "${job.pageIds.size} / ${job.maxPages}", "Examined" to examined.toString(), "Failures" to job.failures.size.toString()))
                    if (job.intelligencePolicy.isNotBlank()) {
                        CrawlerMetricRow(listOf("Acquisition" to "${if (running) progress.acquisitionActive else 0} / ${progress.acquisitionLimit}", "Inference" to "${if (running) progress.inferenceActive else 0} / ${progress.inferenceLimit}", "Cache hits" to progress.cacheHits.toString()))
                        CrawlerMetricRow(listOf("Relevant pages" to progress.relevantPages.toString(), "Passages checked" to progress.verifiedFindings.toString(), "Pending review" to progress.pendingReview.toString()))
                        Text("Shared request totals at this job’s last update", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        CrawlerMetricRow(listOf("Cloud spent" to crawlerUsageLabel(progress.spentCloudMicros, progress.cloudUsageKnown), "Reserved" to crawlerUsageLabel(progress.reservedCloudMicros, progress.cloudUsageKnown), "Budget" to crawlerUsd(progress.cloudBudgetMicros)))
                        if (!progress.cloudUsageKnown) Text("Usage was unresolved at the last update. A newer job may have a more recent total.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (job.notice.isNotBlank()) Text(job.notice, style = MaterialTheme.typography.bodySmall)
                    if (progress.notice.isNotBlank()) Text(progress.notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (remote != null && job.state !in setOf("COMPLETED", "CANCELLED", "PARTIAL")) TextButton(enabled = job.id !in busy, onClick = { viewModel.action(job, "status") }) { Text("Refresh") }
                        if (crawlerCanPause(job.state, running)) TextButton(onClick = { viewModel.action(job, "pause") }) { Text("Pause") }
                        if (crawlerCanResume(job.state, running) || remote != null && job.state == "INTERRUPTED") TextButton(enabled = job.id !in busy, onClick = { viewModel.action(job, "resume") }) { Text("Resume") }
                        if (job.state !in setOf("COMPLETED", "CANCELLED", "PARTIAL")) TextButton(onClick = { viewModel.action(job, "cancel") }) { Text("Cancel") }
                        if (job.pageIds.isNotEmpty()) TextButton(onClick = { viewModel.sources(job) }) { Text("View sources") }
                        TextButton(onClick = { diagnostics = job }) { Text("Diagnostics") }
                        if (job.pageIds.isNotEmpty()) TextButton(enabled = job.id !in busy, onClick = { viewModel.action(job, "archive") }) { Text("Save evidence") }
                        TextButton(enabled = job.id !in busy && !running, onClick = { viewModel.action(job, "delete") }) { Text("Delete") }
                    }
                }
            }
        }
        if (jobs.size > visibleJobs) TextButton(onClick = { visibleJobs += 20 }) { Text("Show more jobs") }
    }
    sourcePage?.takeIf { page -> jobs.any { it.id == page.job.id } }?.let { sources -> CrawlerSourceDialog(sources, onPage = { viewModel.sources(sources.job, it) }, onDismiss = viewModel::dismissSources) }
    diagnostics?.let { original -> CrawlerDiagnosticsDialog(jobs.firstOrNull { it.id == original.id } ?: original) { diagnostics = null } }
}

@Composable
private fun CrawlerMetricRow(values: List<Pair<String, String>>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        values.forEach { (label, value) ->
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
