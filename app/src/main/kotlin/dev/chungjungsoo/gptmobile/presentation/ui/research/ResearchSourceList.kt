package dev.chungjungsoo.gptmobile.presentation.ui.research

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchExcerpt
import dev.chungjungsoo.gptmobile.data.research.feature.ArticleCoverage
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationJob
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage
import dev.chungjungsoo.gptmobile.data.research.feature.MessageEvidenceBinding
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchStudyReview
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchWork
import dev.chungjungsoo.gptmobile.data.research.feature.StudyReviewArtifact
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One study as a reader sees it. Several captures of the same study share a row. */
internal data class ResearchSourceRow(
    val binding: MessageEvidenceBinding,
    val title: String,
    val details: String,
    val finding: String?,
    val status: String,
    val tone: ResearchTone,
    val coverage: ArticleCoverage,
    val cited: Boolean,
    val examined: Boolean,
    val attention: Boolean
)

internal fun ArticleCoverage.isRead() = this == ArticleCoverage.FULL_TEXT_CAPTURED || this == ArticleCoverage.FULL_ARTICLE_EXAMINED
internal fun ArticleCoverage.isPartlyRead() = this == ArticleCoverage.PARTIAL_TEXT || this == ArticleCoverage.ABSTRACT_ONLY

internal fun List<ResearchSourceRow>.coverage() = ResearchCoverage(
    read = count { it.coverage.isRead() },
    partial = count { it.coverage.isPartlyRead() },
    unread = count { !it.coverage.isRead() && !it.coverage.isPartlyRead() }
)

/** Cited studies first, then the ones that were examined or read. Discovery order breaks ties. */
internal fun researchSourceRows(
    bindings: List<MessageEvidenceBinding>,
    works: List<ResearchWork>,
    reviewFor: (MessageEvidenceBinding) -> ResearchStudyReview?,
    jobFor: (MessageEvidenceBinding) -> ExaminationJob?,
    saveProblem: (MessageEvidenceBinding) -> String?
): List<ResearchSourceRow> {
    val byWork = works.associateBy { it.workId }
    return bindings.groupBy { it.workId to it.authority }.values.map { captures ->
        val snapshots = captures.associateWith { runCatching { Json.parseToJsonElement(it.snapshotJson) as? JsonObject }.getOrNull() }
        fun text(binding: MessageEvidenceBinding, key: String) = (snapshots[binding]?.get(key) as? JsonPrimitive)?.content.orEmpty()
        fun coverage(binding: MessageEvidenceBinding) = ArticleCoverage.entries.firstOrNull { it.name == text(binding, "coverage") } ?: ArticleCoverage.METADATA_ONLY
        fun depth(value: ArticleCoverage) = when {
            value.isRead() -> 3
            value == ArticleCoverage.PARTIAL_TEXT -> 2
            value == ArticleCoverage.ABSTRACT_ONLY -> 1
            else -> 0
        }
        val cited = captures.filterNot { it.citationKey.startsWith("collection:") }
        // A citation names the exact capture it used. Never replace it with a longer one.
        val binding = cited.ifEmpty { captures }.maxBy { depth(coverage(it)) }
        val work = byWork[binding.workId]
        val review = reviewFor(binding)
        val job = jobFor(binding)
        val finding = review?.let { runCatching { Json.decodeFromString<StudyReviewArtifact>(it.artifactJson).conclusion }.getOrNull() }
        val covered = coverage(binding)
        val problem = saveProblem(binding)
        val (status, tone) = when {
            work?.retracted == true -> "Retraction reported" to ResearchTone.ERROR
            job != null && job.stage in ExaminationLifecycle.active -> "Examining now" to ResearchTone.GOOD
            review?.overallScore != null -> "AI appraisal ${review.overallScore} / 100" to ResearchTone.GOOD
            review != null -> "Examined, not scored" to ResearchTone.GOOD
            job?.stage == ExaminationStage.FAILED -> "Examination failed" to ResearchTone.WARNING
            job?.stage == ExaminationStage.PAUSED -> "Examination paused" to ResearchTone.WARNING
            problem != null -> problem to ResearchTone.WARNING
            covered.isRead() -> "Read in full" to ResearchTone.GOOD
            covered == ArticleCoverage.PARTIAL_TEXT -> "Partly read" to ResearchTone.NEUTRAL
            covered == ArticleCoverage.ABSTRACT_ONLY -> "Abstract only" to ResearchTone.NEUTRAL
            else -> "Not read" to ResearchTone.NEUTRAL
        }
        ResearchSourceRow(
            binding = binding,
            title = ResearchExcerpt.title(work?.title ?: text(binding, "title")).ifBlank { "Untitled source" },
            details = listOfNotNull(
                work?.publicationYear?.toString(),
                work?.publicationType?.takeUnless { it.isBlank() || it == "unknown" }?.let(::readablePublicationType),
                "Preprint".takeIf { work?.preprint == true && work.publicationType.contains("preprint", true).not() }
            ).joinToString(" · "),
            finding = finding,
            status = status,
            tone = tone,
            coverage = covered,
            cited = cited.isNotEmpty(),
            examined = review != null,
            attention = tone == ResearchTone.WARNING || tone == ResearchTone.ERROR
        )
    }.sortedWith(
        compareByDescending<ResearchSourceRow> { it.cited }.thenByDescending { it.examined }
            .thenByDescending { it.coverage.isRead() }.thenByDescending { it.coverage.isPartlyRead() }
    )
}

/** `review-article; Review; Journal Article` is one kind of publication, not three. */
internal fun readablePublicationType(value: String): String = value.split(';', ',').map { it.trim().replace('-', ' ').replace('_', ' ') }
    .firstOrNull(String::isNotEmpty).orEmpty().lowercase().replaceFirstChar(Char::uppercase)

/** The whole source list of an answer in one place, under the answer. */
@Composable
internal fun ResearchSourcesPanel(rows: List<ResearchSourceRow>, failedSaves: Int, compact: Boolean, onOpen: (ResearchSourceRow) -> Unit) {
    if (rows.isEmpty()) return
    var all by rememberSaveable { mutableStateOf(false) }
    val cited = rows.count { it.cited }
    val examined = rows.count { it.examined }
    ResearchPanel(Modifier.padding(top = 20.dp).testTag("research_source_panel")) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.LibraryBooks, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text("Research sources", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOfNotNull("${rows.size} found", "$cited cited".takeIf { cited > 0 }, "$examined examined".takeIf { examined > 0 }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            ResearchCoverageBar(rows.coverage(), Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
            if (failedSaves > 0) {
                Text(
                    if (failedSaves == 1) "1 source is not saved yet. The app will try again." else "$failedSaves sources are not saved yet. The app will try again.",
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            val shown = rows.distinctBy { it.title.lowercase() }.take(if (compact) 3 else 4)
            shown.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 60.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                SourceRow(index + 1, row, showFinding = false) { onOpen(row) }
            }
            if (rows.size > shown.size) {
                TextButton(onClick = { all = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 48.dp)) { Text("Show all ${rows.size} sources") }
            }
        }
    }
    if (all) ResearchSourcesScreen(rows, { all = false }, onOpen)
}

@Composable
private fun SourceRow(number: Int, row: ResearchSourceRow, showFinding: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open source details", onClick = onOpen).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(30.dp).background(if (row.cited) colors.primaryContainer else colors.surfaceContainerHighest, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.labelMedium, color = if (row.cited) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleSmall, maxLines = if (showFinding) 4 else 2, overflow = TextOverflow.Ellipsis)
            if (row.details.isNotBlank()) Text(row.details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showFinding && row.finding != null) Text(row.finding, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Text(if (row.cited) "Cited · ${row.status}" else row.status, style = MaterialTheme.typography.labelMedium, color = researchToneColor(row.tone))
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.align(Alignment.CenterVertically).size(20.dp), tint = colors.onSurfaceVariant)
    }
}

private enum class SourceFilter(val label: String, val matches: (ResearchSourceRow) -> Boolean) {
    ALL("All", { true }),
    CITED("Cited", { it.cited }),
    READ("Read", { it.coverage.isRead() || it.coverage.isPartlyRead() }),
    EXAMINED("Examined", { it.examined }),
    ATTENTION("Needs attention", { it.attention }),
    UNREAD("Not read", { !it.coverage.isRead() && !it.coverage.isPartlyRead() })
}

@Composable
private fun ResearchSourcesScreen(rows: List<ResearchSourceRow>, onDismiss: () -> Unit, onOpen: (ResearchSourceRow) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SourceFilter.ALL) }
    val matches = remember(rows, query, filter) {
        rows.withIndex().filter { (_, row) -> filter.matches(row) && (query.isBlank() || (row.title + " " + row.details).contains(query.trim(), true)) }
    }
    FadingDialog(fullScreenScene = true, onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ResearchTheme {
            Scaffold(
                modifier = Modifier.fillMaxSize().testTag("research_sources_all"),
                topBar = {
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to answer") }
                        Text("${rows.size} sources", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    }
                }
            ) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(key = "tools") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ResearchCoverageBar(rows.coverage())
                            OutlinedTextField(
                                query,
                                { query = it.take(200) },
                                Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = RoundedCornerShape(18.dp),
                                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                                label = { Text("Search titles") }
                            )
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SourceFilter.entries.forEach { option ->
                                    val count = rows.count(option.matches)
                                    if (count > 0) FilterChip(selected = filter == option, onClick = { filter = option }, label = { Text("${option.label} $count") })
                                }
                            }
                        }
                    }
                    if (matches.isEmpty()) item(key = "empty") { Text("No sources match. Clear the search or choose another filter.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(matches, key = { (_, row) -> "${row.binding.workId}:${row.binding.authority}" }) { (index, row) ->
                        ResearchPanel {
                            SourceRow(index + 1, row, showFinding = true) { onOpen(row) }
                        }
                    }
                }
            }
        }
    }
}
