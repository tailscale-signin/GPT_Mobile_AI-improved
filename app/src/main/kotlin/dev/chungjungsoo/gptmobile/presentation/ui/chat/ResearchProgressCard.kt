package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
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
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchExcerpt
import dev.chungjungsoo.gptmobile.data.research.readableWorkCount
import dev.chungjungsoo.gptmobile.presentation.common.appBaseBackground
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchFigures
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchPanel
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchPill
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchSheet
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTone
import dev.chungjungsoo.gptmobile.presentation.ui.research.readablePublicationType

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
    val container = MaterialTheme.colorScheme.surfaceContainerLow
    val found = remember(snapshot.sources) { snapshot.sources.distinctBy { it.equivalenceGroup.ifBlank { it.id } }.size }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = container, contentColor = MaterialTheme.colorScheme.onSurface),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
                    contentAlignment = androidx.compose.ui.Alignment.Center
                ) {
                    androidx.compose.material3.Icon(
                        if (active || paused) androidx.compose.material.icons.Icons.Rounded.Search else androidx.compose.material.icons.Icons.Rounded.Description,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            paused -> "Research paused"
                            collecting -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_reading_sources)
                            writing -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_writing_answer)
                            complete -> androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_research_complete)
                            else -> "Partial research report"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (complete && readable < snapshot.targetSources) Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_limited_coverage), style = MaterialTheme.typography.bodySmall)
                }
                if (active && !paused) androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            ResearchLiveProgress(snapshot.rootWorkId.ifBlank { latest.turnId }, readable, snapshot.targetSources, active, paused, snapshot.sources)
            if (!active && !paused && found > 0) ResearchFigures(listOf("$found" to "found", "$readable" to "read", "${counts.reviewedClaims}" to "claims checked"))
            if (debugMode) Text(counts.summary, style = MaterialTheme.typography.bodySmall)
            if (collecting) ResearchFindingPreview(snapshot, container.compositeOver(appBaseBackground()))
            if (debugMode) ResearchProfileStatisticsPanel(profileStatistics, profileNames)
            if (!active && !complete && (writerFailure != null || deliveryReceipt?.retryEligible == true)) {
                Text("The report is not finished. Your sources are saved.", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                // The general advice repeats the line above, so only a specific cause is added.
                researchFailureAction(writerFailure)?.takeUnless { it == RESEARCH_GENERAL_ACTION }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (!active && onOpenReport != null) {
                androidx.compose.material3.Button(onClick = onOpenReport, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Open report") }
            }
            // Actions that change the run come first. Views of the saved evidence follow.
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!active && onContinue != null) OutlinedButton(onClick = onContinue) { Text("Continue research") }
                if (!active && !complete && onRecovery != null) {
                    if (writerFailure != null || deliveryReceipt?.retryEligible == true) OutlinedButton(onClick = { onRecovery("Retry writing") }) { Text("Retry writing") }
                    if (onContinue == null && (!snapshot.complete || readable < snapshot.targetSources)) OutlinedButton(onClick = { onRecovery("Continue research") }) { Text("Continue research") }
                }
                if (collecting && !paused) {
                    OutlinedButton(onClick = { finishing = true }) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Stop, contentDescription = null)
                        Text("Finish now", modifier = Modifier.padding(start = 6.dp))
                    }
                }
                if (active && !paused && onPause != null) OutlinedButton(onClick = onPause) { Text("Pause") }
                if (paused && onResume != null) OutlinedButton(onClick = onResume) { Text("Resume") }
                val cancel = onStop ?: cancelWriting
                if ((active || paused) && cancel != null) OutlinedButton(onClick = cancel) { Text("Stop") }
                if (active && !paused && onBackground != null && snapshot.rootWorkId.isNotBlank()) {
                    androidx.compose.material3.TextButton(onClick = onBackground) { Text("Run in background") }
                }
            }
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.TextButton(onClick = { expanded = true }) {
                        androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(androidx.compose.ui.res.stringResource(dev.chungjungsoo.gptmobile.R.string.audit_sources), modifier = Modifier.padding(start = 6.dp))
                    }
                    androidx.compose.material3.TextButton(onClick = { showWorkflow = true }) { Text("Workflow") }
                }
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
            if (detailTab in 1..2) item { OutlinedTextField(filter, { filter = it.take(200) }, label = { Text("Search sources and captured evidence") }, singleLine = true, shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) }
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
                    }.sortedByDescending { it.readable }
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
                        ResearchPanel {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(ResearchExcerpt.title(source.title), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    listOfNotNull(
                                        source.publicationYear?.toString(),
                                        source.publicationType.takeUnless { it.isBlank() || it == "unknown" }?.let(::readablePublicationType),
                                        source.host.removePrefix("www.").takeIf(String::isNotBlank)
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ResearchPill(source.status, if (source.readable) ResearchTone.GOOD else ResearchTone.NEUTRAL)
                                    if (source.isRetracted == true) ResearchPill("Retraction reported", ResearchTone.ERROR)
                                    if (source.isPreprint == true) ResearchPill("Preprint, not peer reviewed", ResearchTone.WARNING)
                                }
                                if (detailTab == 2) {
                                    session.snapshot.claims.filter { dev.chungjungsoo.gptmobile.data.research.researchClaimMatchesCapture(it, source) }.forEach { claim ->
                                        Text("${claim.verdict}: ${claim.text}", style = MaterialTheme.typography.bodyMedium)
                                        Text("“${claim.quote}”", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (!claim.exactQuoteVerified) Text("This quotation was not matched to the saved text.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                                        if (claim.counterEvidence.isNotBlank()) Text("Counterevidence · ${claim.counterEvidence}", style = MaterialTheme.typography.bodySmall)
                                        if (dev.chungjungsoo.gptmobile.data.research.researchIndependentReviewStatus(claim) == dev.chungjungsoo.gptmobile.data.research.ResearchVerificationState.VERIFIED) {
                                            Text("Independently reviewed", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        }
                                        if (debugMode) Text(claim.locator, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (source.passage.isNotBlank()) {
                                    // A short readable opening first. The full capture stays one tap away.
                                    val excerpt = remember(source.id, source.contentFingerprint) { ResearchExcerpt.of(source.passage, 280) }
                                    var visibleChars by remember(source.id, source.contentFingerprint) { mutableIntStateOf(0) }
                                    if (visibleChars == 0) {
                                        if (excerpt != null) Text(excerpt, style = MaterialTheme.typography.bodyMedium)
                                    } else {
                                        Text(source.passage.take(visibleChars), style = MaterialTheme.typography.bodyMedium)
                                    }
                                    if (source.passage.length > visibleChars) {
                                        androidx.compose.material3.TextButton(onClick = { visibleChars += 1800 }) { Text(if (visibleChars == 0) "Read the saved text" else "Read more") }
                                    }
                                }
                                if (debugMode) {
                                    Text("Captured version: ${dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(source).take(16)} · ${source.retrievalQuality.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.labelSmall)
                                    if (source.paperId.isNotBlank()) Text("${source.doi.ifBlank { source.paperId }} · ${source.reviewStatus} · ${source.engines.distinct().size} providers · ${source.providerReceipts.size} receipts · ${source.contentLicense ?: "license not supplied"}", style = MaterialTheme.typography.labelSmall)
                                    if (source.originId.isNotBlank()) Text("Related content: ${source.originId}", style = MaterialTheme.typography.labelSmall)
                                    if (source.retrievedAt > 0) Text("Retrieved: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(source.retrievedAt))}", style = MaterialTheme.typography.labelSmall)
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
