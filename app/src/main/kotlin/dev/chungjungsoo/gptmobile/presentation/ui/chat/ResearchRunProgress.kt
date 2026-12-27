package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchLiveActivity
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchWorkerRole
import dev.chungjungsoo.gptmobile.data.research.researchDisplayHost
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet

@Composable
internal fun RunMetrics(
    readable: Int,
    target: Int,
    evidence: ResearchRunEvidence?,
    policy: ResearchIntelligencePolicy?,
    adaptive: Boolean,
    finishedAt: Long?,
    running: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val largeType = LocalDensity.current.fontScale > 1.3f
    val label = when {
        target <= 0 -> "$readable readable sources"
        adaptive -> "$readable read, $target suggested"
        else -> "$readable of $target read"
    }
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, shape).border(1.dp, colors.outlineVariant, shape).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val progress by animateFloatAsState(if (target > 0) (readable.toFloat() / target).coerceIn(0f, 1f) else 0f, label = "Distinct works")
            val phase = rememberGitHubProgressMotion(running)
            Box(
                Modifier.fillMaxWidth(.41f).aspectRatio(1f).testTag("research_run_meter").clearAndSetSemantics { contentDescription = label },
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val diameter = size.minDimension * .8f
                    val radius = diameter / 2
                    val width = diameter * .08f
                    repeat(60) {
                        rotate(it * 6f) { drawCircle(colors.outline, .8.dp.toPx(), Offset(center.x, size.height * .03f)) }
                    }
                    drawCircle(colors.outlineVariant, radius, style = Stroke(width))
                    if (progress > 0) {
                        drawArc(
                            Brush.verticalGradient(listOf(Color(0xFF9D83FF), Color(0xFF6B94FF), Color(0xFF55D4E0))),
                            -90f,
                            progress * 360f,
                            false,
                            topLeft = Offset(center.x - radius, center.y - radius),
                            size = Size(diameter, diameter),
                            style = Stroke(width, cap = StrokeCap.Round)
                        )
                    }
                    if (running) rotate(phase.value * 360f) { drawCircle(colors.primary, 2.5.dp.toPx(), Offset(center.x, size.height * .03f)) }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(readable.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                    if (!largeType) Text(if (target > 0) "of $target" else "readable", style = MaterialTheme.typography.labelMedium)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Questions covered", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Text(
                    if (evidence == null || evidence.questions.isEmpty()) "Awaiting plan" else "${evidence.covered.size} of ${evidence.questions.size}",
                    Modifier.testTag("research_run_coverage"),
                    style = MaterialTheme.typography.titleMedium
                )
                if (policy?.enabled == true) {
                    HorizontalDivider()
                    Text("Elapsed / limit", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (finishedAt == null) {
                        ResearchClock(policy)
                    } else {
                        Text(researchTimeDetail(policy.acceptedAtMillis, policy.deadlineAtMillis, finishedAt), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        Text(if (adaptive || largeType) label else "Distinct readable sources", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun RunStages(current: ResearchRunStage?, observed: Set<ResearchRunStage>) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ResearchRunStage.entries.forEach { stage ->
            val state = when (stage) {
                current -> "Current stage"
                in observed -> "Observed"
                else -> "No recorded activity"
            }
            val color = when (stage) {
                current -> colors.primary
                in observed -> colors.secondary
                else -> colors.outlineVariant
            }
            Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = "${stage.shortName} · $state" }, horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.fillMaxWidth().height(if (stage == current) 4.dp else 2.dp).background(color))
                Text(stage.shortName, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelSmall, color = if (stage == current) colors.primary else colors.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun RunTabs(selected: Int, change: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(15.dp)
    Row(Modifier.fillMaxWidth().selectableGroup().background(colors.surfaceContainer, shape).border(1.dp, colors.outlineVariant, shape).padding(4.dp)) {
        listOf("Activity", "Sources", "Plan").forEachIndexed { index, name ->
            val active = selected == index
            val cell = RoundedCornerShape(12.dp)
            Box(
                Modifier.weight(1f).clip(cell)
                    .then(if (active) Modifier.background(colors.primaryContainer).border(1.dp, colors.primary.copy(alpha = .4f), cell) else Modifier)
                    .selectable(selected = active, role = Role.Tab, onClick = { change(index) })
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(name, style = MaterialTheme.typography.labelLarge, color = if (active) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun RunNotice(message: String) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Text(message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
internal fun RunActivity(
    root: String,
    active: Boolean,
    data: ResearchRunEvidence?,
    stage: ResearchRunStage?,
    onDetails: () -> Unit,
    onSource: (ResearchSource) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val writing = stage == ResearchRunStage.WRITE || stage == ResearchRunStage.CHECK
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (!active) {
                    "Retained activity"
                } else if (writing) {
                    "Report activity"
                } else {
                    "Active work"
                },
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall
            )
            TextButton(onClick = onDetails) { Text("Details") }
        }
        if (active && root.isNotBlank()) {
            val activity = remember(root) { ResearchLiveActivity.observe(root) }
            val workers by activity.collectAsStateWithLifecycle(initialValue = emptyList())
            var expanded by remember(root) { mutableStateOf(false) }
            val visible = if (expanded) workers else workers.take(2)
            visible.forEach { worker ->
                val reader = worker.role in listOf(ResearchWorkerRole.READER, ResearchWorkerRole.PAPER_READER)
                val tint = if (reader) colors.secondary else colors.primary
                val icon = when (worker.role) {
                    ResearchWorkerRole.READER -> Icons.Rounded.Public
                    ResearchWorkerRole.SEARCH -> Icons.Rounded.Search
                    else -> Icons.Rounded.Description
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(shape = RoundedCornerShape(13.dp), color = tint.copy(alpha = .12f)) {
                        Icon(icon, null, Modifier.padding(8.dp).size(20.dp), tint = tint)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(worker.role.label, style = MaterialTheme.typography.titleSmall)
                        if (worker.host.isNotEmpty()) Text(worker.host, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.size(7.dp).background(tint, CircleShape))
                }
                HorizontalDivider()
            }
            if (workers.size > 2) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer" else "Show all ${workers.size} workers") }
            if (workers.isEmpty()) Text("No worker activity reported.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        val finding = data?.finding
        if (data != null && finding != null) {
            val index = data.sources.indexOfFirst { it === finding.second } + 1
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.primaryContainer,
                modifier = Modifier.fillMaxWidth().testTag("research_run_finding").clickable(onClickLabel = "Read supporting passage") { onSource(finding.second) }
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (active) "EARLY FINDING" else "SUPPORTED FINDING", color = colors.primary, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                    Text(finding.first.text.take(400) + "  [$index]", color = colors.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            Text("Evidence appears when a passage supports a finding.", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun RunQuestion(question: ResearchQuestion, data: ResearchRunEvidence?) {
    val covered = data?.covered?.contains(question.id) == true
    val label = when {
        covered -> "Covered"
        data?.awaitingReview?.contains(question.id) == true -> "Open · awaiting independent review"
        data?.missingMetadata?.contains(question.id) == true -> "Open · missing publication details"
        else -> "Open"
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val color = if (covered) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
        Icon(if (covered) Icons.Rounded.CheckCircle else Icons.Rounded.Search, null, tint = color)
        Column {
            Text(question.text, style = MaterialTheme.typography.bodyMedium)
            Text(label, color = color, style = MaterialTheme.typography.labelLarge)
            if (question.evidenceNeeded.isNotBlank()) Text(question.evidenceNeeded, style = MaterialTheme.typography.bodySmall)
        }
    }
    HorizontalDivider()
}

@Composable
internal fun RunSource(source: ResearchSource, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Description, null, tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(source.title.ifBlank { "Untitled source" }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            val status = when {
                source.isRetracted == true -> "Retraction reported"
                source.retrievalQuality == "ABSTRACT" -> "Abstract only"
                source.readable -> "Readable"
                else -> source.status
            }
            Text(listOf(researchDisplayHost(source.url), status).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunCapture(source: ResearchSource, finding: ResearchClaim?, close: () -> Unit) {
    val uri = LocalUriHandler.current
    val host = researchDisplayHost(source.url)
    FadingModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(source.title.ifBlank { "Source details" }, style = MaterialTheme.typography.titleMedium)
            if (host.isNotBlank()) Text(host, style = MaterialTheme.typography.labelLarge)
            if (source.isRetracted == true) Text("Retraction reported. Check the publication notice.", color = MaterialTheme.colorScheme.error)
            if (source.isPreprint == true) Text("Preprint · peer review has not been established.")
            if (finding != null) {
                Text(finding.text, style = MaterialTheme.typography.titleSmall)
                RunNotice("“${finding.quote}”")
                if (finding.locator.isNotBlank()) Text(finding.locator, style = MaterialTheme.typography.bodySmall)
                if (finding.counterEvidence.isNotBlank()) Text("Counterevidence · ${finding.counterEvidence}")
            }
            if (source.passage.isNotBlank()) {
                var length by remember(source) { mutableStateOf(1800) }
                Text(source.passage.take(length), style = MaterialTheme.typography.bodyMedium)
                if (length < source.passage.length) TextButton(onClick = { length += 1800 }) { Text("Read more") }
            } else {
                Text("No readable passage was retained.")
            }
            if (host.isNotBlank()) TextButton(onClick = { runCatching { uri.openUri(source.url) } }) { Text("Open source") }
            TextButton(onClick = close) { Text("Back to research") }
        }
    }
}
