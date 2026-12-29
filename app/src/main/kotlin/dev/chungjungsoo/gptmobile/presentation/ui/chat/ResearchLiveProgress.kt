package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchLiveActivity
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchWorkerActivity
import dev.chungjungsoo.gptmobile.data.research.ResearchWorkerRole
import dev.chungjungsoo.gptmobile.data.research.researchDisplayHost
import java.util.Locale
import kotlinx.coroutines.delay

internal val ResearchWorkerRole.label: String
    get() = when (this) {
        ResearchWorkerRole.SEARCH -> "Finding sources"
        ResearchWorkerRole.READER -> "Web reader"
        ResearchWorkerRole.PAPER_READER -> "Paper reader"
        ResearchWorkerRole.PLANNER -> "Planner"
        ResearchWorkerRole.ANALYST -> "Analyst"
        ResearchWorkerRole.REVIEWER -> "Fact-checker"
        ResearchWorkerRole.WRITER -> "Report writer"
    }

internal fun researchTimeDetail(acceptedAt: Long, deadline: Long, now: Long): String {
    val limit = (deadline - acceptedAt).coerceAtLeast(0L) / 1000L
    val elapsed = ((now - acceptedAt) / 1000L).coerceIn(0L, limit)
    return String.format(Locale.ROOT, "%d:%02d / %d min", elapsed / 60L, elapsed % 60L, limit / 60L)
}

@Composable
internal fun ResearchClock(policy: ResearchIntelligencePolicy) {
    val clock by produceState(System.currentTimeMillis(), policy.acceptedAtMillis, policy.deadlineAtMillis) {
        while (value < policy.deadlineAtMillis) {
            delay(1000)
            value = System.currentTimeMillis()
        }
    }
    Text(
        researchTimeDetail(policy.acceptedAtMillis, policy.deadlineAtMillis, clock),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ResearchWorkerTile(worker: ResearchWorkerActivity, modifier: Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(worker.role.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            if (worker.host.isNotBlank()) Text(worker.host, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Coverage is the count of distinct captured works. Reaching the target is never a completion signal. */
@Composable
internal fun ResearchLiveProgress(
    root: String,
    readable: Int,
    target: Int,
    active: Boolean,
    paused: Boolean,
    sources: List<ResearchSource>,
    policy: ResearchIntelligencePolicy? = null,
    adaptive: Boolean = false
) {
    Column(Modifier.fillMaxWidth().testTag("research_live_progress"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    target <= 0 -> "$readable sources read"
                    adaptive -> "$readable read · $target suggested"
                    else -> "$readable of $target read"
                },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium
            )
            if (active && policy?.enabled == true) ResearchClock(policy)
        }
        if (target > 0) {
            LinearProgressIndicator(
                progress = { (readable.toFloat() / target).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().testTag("research_source_progress")
            )
        }
        if (active && !paused && root.isNotBlank()) {
            val activity = remember(root) { ResearchLiveActivity.observe(root) }
            val workers by activity.collectAsStateWithLifecycle(initialValue = emptyList())
            var expanded by rememberSaveable(root) { mutableStateOf(false) }
            if (workers.isNotEmpty()) {
                val summary = if (workers.size == 1) "1 active worker" else "${workers.size} active workers"
                if (workers.size > 2) {
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer workers" else "$summary · Show all") }
                } else {
                    Text(summary, style = MaterialTheme.typography.labelMedium)
                }
                val visible = if (expanded) workers else workers.take(2)
                visible.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { worker -> ResearchWorkerTile(worker, Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (active && sources.isNotEmpty()) {
            val recent = remember(sources) {
                sources.asSequence().filter { it.readable }.sortedByDescending { it.retrievedAt }
                    .map { researchDisplayHost(it.url) }.filter { it.isNotBlank() }.distinct().take(2).toList()
            }
            if (recent.isNotEmpty()) {
                Text(
                    "Read recently · " + recent.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
