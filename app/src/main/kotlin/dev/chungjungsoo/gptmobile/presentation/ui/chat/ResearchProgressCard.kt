package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.research.ResearchSession
import dev.chungjungsoo.gptmobile.data.research.readableWorkCount
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchSheet

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ResearchProgressCard(
    sessions: List<ResearchSession>,
    activeRunIds: Set<String>,
    stop: (String) -> Unit,
    writerFailure: String? = null,
    onRecovery: ((String) -> Unit)? = null,
    deliveryReceipt: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt? = null,
    cancelWriting: (() -> Unit)? = null,
    deliveryRevisionText: String? = null,
    profileStatistics: List<dev.chungjungsoo.gptmobile.data.research.ResearchProfileStatistics> = emptyList(),
    profileNames: Map<String, String> = emptyMap(),
    deliveryComplete: Boolean? = null,
    debugMode: Boolean = false,
    onPause: (() -> Unit)? = null,
    onResume: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null,
    paused: Boolean = false,
    onBackground: (() -> Unit)? = null,
    onOpenReport: (() -> Unit)? = null,
    onContinue: (() -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    var showWorkflow by remember { mutableStateOf(false) }
    val activeSessions = sessions.filter { it.runId in activeRunIds && !it.snapshot.complete }
    val latest = (activeSessions.ifEmpty { sessions }).maxByOrNull { it.snapshot.updatedAt } ?: return
    val snapshot = remember(sessions, latest) {
        latest.snapshot.copy(sources = sessions.flatMap { it.snapshot.sources }, claims = sessions.flatMap { it.snapshot.claims })
    }
    var finishing by remember(latest.turnId) { mutableStateOf(false) }
    val collecting = activeSessions.any { session -> session.snapshot.phase.lowercase().let { phase -> !phase.contains("report") && !phase.contains("writing") && !phase.contains("summary") && !phase.contains("handoff") && phase !in setOf("complete", "completed", "ready") } }
    val writing = activeRunIds.isNotEmpty() && !collecting
    val active = collecting || writing
    val displayedValidity = deliveryReceipt?.displayValidityFor(deliveryRevisionText)
    val readable = remember(snapshot.sources) { snapshot.sources.readableWorkCount() }
    val counts = remember(snapshot) { researchProgressCounts(snapshot) }
    val complete = deliveryComplete ?: (displayedValidity == dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.ACCEPTED)
    val container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.8f)
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = container)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            paused -> "Research paused"
                            collecting -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_reading_sources)
                            writing -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_writing_answer)
                            complete -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_research_complete)
                            else -> "Research evidence retained"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (complete && readable < snapshot.targetSources) Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_limited_coverage), style = MaterialTheme.typography.bodySmall)
                }
                if (active && !paused) androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            ResearchLiveProgress(snapshot.rootWorkId.ifBlank { latest.turnId }, readable, snapshot.targetSources, active, paused, snapshot.sources)
            if (debugMode) Text(counts.summary, style = MaterialTheme.typography.bodySmall)
            if (collecting) ResearchFindingPreview(snapshot, container.compositeOver(appBaseBackground()))
            if (debugMode) ResearchProfileStatisticsPanel(profileStatistics, profileNames)
            dev.chungjungsoo.gptmobile.presentation.common.DetailsSection {
                val checked = counts.reviewedClaims
                val independent = counts.independentClaims
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("$readable readable ${if (readable == 1) "source" else "sources"}", style = MaterialTheme.typography.labelMedium)
                    remember(snapshot.sources) { researchTextProgress(snapshot.sources) }?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                    Text("$checked ${if (checked == 1) "claim" else "claims"} checked against passages", style = MaterialTheme.typography.labelMedium)
                    Text("$independent independently reviewed", style = MaterialTheme.typography.labelMedium)
                    Text(
                        when (displayedValidity) {
                            dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.ACCEPTED -> "Report accepted"
                            dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.EVIDENCE_ONLY -> "Evidence only · report not accepted"
                            dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.REJECTED -> "Report needs correction"
                            dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.INCOMPLETE -> "Report incomplete"
                            null -> when {
                                writing -> "Report writing"
                                deliveryReceipt != null -> "Current report not checked"
                                else -> "Report not yet accepted"
                            }
                        },
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            if (!active && !complete && (writerFailure != null || deliveryReceipt?.retryEligible == true)) {
                Text("Evidence retained · writing needs attention", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                researchFailureAction(writerFailure)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!active && onOpenReport != null) androidx.compose.material3.Button(onClick = onOpenReport) { Text("Open report") }
                if (!active && onContinue != null) OutlinedButton(onClick = onContinue) { Text("Continue research") }
                if (active && !paused && onBackground != null && snapshot.rootWorkId.isNotBlank()) {
                    androidx.compose.material3.TextButton(onClick = onBackground) { Text("Run in background") }
                }
                androidx.compose.material3.FilledTonalButton(onClick = { expanded = true }) {
                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Description, contentDescription = null)
                    Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_sources), modifier = Modifier.padding(start = 6.dp))
                }
                val cancel = onStop ?: cancelWriting
                if ((active || paused) && cancel != null) OutlinedButton(onClick = cancel) { Text("Stop") }
                androidx.compose.material3.TextButton(onClick = { showWorkflow = true }) { Text("Workflow") }
                if (collecting && !paused) {
                    OutlinedButton(onClick = { finishing = true }) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Stop, contentDescription = null)
                        Text("Finish now", modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (active && !paused && onPause != null) OutlinedButton(onClick = onPause) { Text("Pause") }
                if (paused && onResume != null) OutlinedButton(onClick = onResume) { Text("Resume") }
                if (!active && !complete && onRecovery != null) {
                    if (writerFailure != null || deliveryReceipt?.retryEligible == true) OutlinedButton(onClick = { onRecovery("Retry writing") }) { Text("Retry writing") }
                    if (onContinue == null && (!snapshot.complete || readable < snapshot.targetSources)) OutlinedButton(onClick = { onRecovery("Continue research") }) { Text("Continue research") }
                }
            }
        }
    }
    if (finishing && collecting && !paused) {
        ResearchFinishConfirmation(readable, { finishing = false }) {
            finishing = false
            activeSessions.forEach { stop(it.runId) }
        }
    }
    if (expanded) ResearchEvidenceDetails(sessions, debugMode) { expanded = false }
    if (showWorkflow) ResearchEvidenceDetails(sessions, debugMode, initialTab = 3) { showWorkflow = false }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ResearchEvidenceDetails(sessions: List<ResearchSession>, debugMode: Boolean, initialTab: Int = 1, onDismiss: () -> Unit) {
    var detailTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    var filter by remember { mutableStateOf("") }
    val uri = LocalUriHandler.current
    ResearchSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("Research", style = MaterialTheme.typography.titleLarge) }
            item {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Plan", "Sources", "Insights", "Status").forEachIndexed { index, label ->
                        androidx.compose.material3.FilterChip(selected = detailTab == index, onClick = { detailTab = index }, label = { Text(label) })
                    }
                }
            }
            if (detailTab in 1..2) item { OutlinedTextField(filter, { filter = it.take(200) }, label = { Text("Search sources and captured evidence") }, modifier = Modifier.fillMaxWidth()) }
            if (sessions.isEmpty()) item { Text("No research activity is available for this attempt.") }
            sessions.sortedByDescending { it.snapshot.updatedAt }.forEach { session ->
                item(key = session.runId) {
                    Text(if (detailTab == 0) session.snapshot.task else session.snapshot.task.take(200), style = MaterialTheme.typography.titleMedium)
                    Text("${session.snapshot.phase} · ${session.snapshot.searches} searches · ${session.snapshot.attempts} page attempts", style = MaterialTheme.typography.bodySmall)
                    if (detailTab == 0) {
                        Text("Source goal: ${session.snapshot.targetSources}. Source discovery and evidence coverage are assessed separately.", style = MaterialTheme.typography.bodySmall)
                        session.snapshot.questionPlan.forEach { question ->
                            Text(question.text, style = MaterialTheme.typography.bodyMedium)
                            if (question.evidenceNeeded.isNotBlank()) Text(question.evidenceNeeded, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (detailTab == 2) {
                        val overview = remember(session.snapshot) { researchEvidenceOverview(session.snapshot) }
                        Text("Evidence overview", style = MaterialTheme.typography.titleSmall)
                        Text("${overview.distinctWorks} distinct evidence groups · ${overview.duplicateCaptures} duplicate captures · ${overview.unread} unread", style = MaterialTheme.typography.bodySmall)
                        Text("${overview.supportedFindings} supported findings · ${overview.contradictedFindings} contradicted findings", style = MaterialTheme.typography.bodySmall)
                        if (overview.totalQuestions > 0) {
                            Text("${overview.coveredQuestions} of ${overview.totalQuestions} questions covered", style = MaterialTheme.typography.labelMedium)
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { overview.coveredQuestions.toFloat() / overview.totalQuestions },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    if (detailTab == 3) {
                        session.snapshot.modelEvents.forEach { event ->
                            val stage = when (event.stage) {
                                "PLAN" -> "Planning questions"
                                "FIND_GAPS" -> "Checking evidence gaps"
                                "EXTRACT" -> "Extracting claims"
                                "REVIEW" -> "Reviewing captured passages"
                                else -> "Research stage"
                            }
                            Text("$stage · ${event.outcome.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (debugMode) session.snapshot.notes.filterNot { it.startsWith("Policy:") }.distinct().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                if (detailTab in 1..2) {
                    val matches = session.snapshot.sources.filter { source ->
                        (filter.isBlank() || (source.title + " " + source.passage + " " + source.url).contains(filter, ignoreCase = true)) &&
                            (detailTab == 1 || session.snapshot.claims.any { dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture(it, source) })
                    }
                    if (matches.isEmpty()) {
                        item {
                            Text(
                                when {
                                    filter.isNotBlank() -> "No matches for this search."
                                    detailTab == 1 -> "No sources were captured for this attempt."
                                    else -> "No findings are linked to the captured sources."
                                }
                            )
                        }
                    }
                    items(
                        matches,
                        key = { session.runId + it.id + dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(it) }
                    ) { source ->
                        OutlinedCard {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(source.title, style = MaterialTheme.typography.titleSmall)
                                Text(source.url, style = MaterialTheme.typography.bodySmall)
                                Text(source.status + if (source.originId.isNotBlank()) " · Related content: ${source.originId}" else "", style = MaterialTheme.typography.labelSmall)
                                Text("Captured version: ${dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(source).take(16)} · ${source.retrievalQuality.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.labelSmall)
                                if (source.paperId.isNotBlank()) {
                                    Text("${source.doi.ifBlank { source.paperId }} · ${source.reviewStatus} · ${source.engines.distinct().size} providers", style = MaterialTheme.typography.bodySmall)
                                    if (source.isRetracted == true) Text("Retraction reported · check the article notice", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                                    if (source.isPreprint == true) Text("Preprint · peer review is not established", style = MaterialTheme.typography.bodySmall)
                                    Text("${source.publicationType} · ${source.contentLicense ?: "License not supplied"}", style = MaterialTheme.typography.bodySmall)
                                    if (debugMode) Text("Version: ${source.versionId.take(100)} · ${source.providerReceipts.size} receipts", style = MaterialTheme.typography.labelSmall)
                                }
                                if (source.publishedAt.isNotBlank()) Text("Published: ${source.publishedAt}", style = MaterialTheme.typography.bodySmall)
                                Text(if (source.retrievedAt > 0) "Retrieved: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.retrievedAt))}" else "Capture time unavailable", style = MaterialTheme.typography.bodySmall)
                                if (detailTab == 2) {
                                    session.snapshot.claims.filter { dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture(it, source) }.forEach { claim ->
                                        Text("${claim.verdict}: ${claim.text}", style = MaterialTheme.typography.bodyMedium)
                                        if (claim.counterEvidence.isNotBlank()) Text("Counterevidence · ${claim.counterEvidence}", style = MaterialTheme.typography.bodySmall)
                                        if (claim.locator.isNotBlank()) Text(claim.locator, style = MaterialTheme.typography.labelSmall)
                                        Text(claim.quote, style = MaterialTheme.typography.bodySmall)
                                        Text("Exact quote: ${claim.exactQuoteVerified} · ${if (dev.chungjungsoo.gptmobile.data.research.researchIndependentReviewStatus(claim) == dev.chungjungsoo.gptmobile.data.research.ResearchVerificationState.VERIFIED) "Distinct model passage review" else "Independent review not established"}", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (source.passage.isNotBlank()) {
                                    var visibleChars by remember(source.id, source.contentFingerprint) { mutableIntStateOf(1800) }
                                    Text(source.passage.take(visibleChars), style = MaterialTheme.typography.bodySmall)
                                    if (source.passage.length > visibleChars) {
                                        OutlinedButton(onClick = { visibleChars += 1800 }) { Text("Read more of the captured passage") }
                                    }
                                }
                                OutlinedButton(onClick = { runCatching { if (java.net.URI(source.url).scheme?.lowercase() in setOf("http", "https")) uri.openUri(source.url) } }) { Text("Open source") }
                            }
                        }
                    }
                }
            }
        }
    }
}
