package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.chungjungsoo.gptmobile.data.openrouter.BatchRun
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun BatchJobSummary(run: BatchRun, enabled: Boolean, openChat: () -> Unit, tools: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val complete = run.completedForChat
    val active = run.active.isNotEmpty()
    val started = run.info?.created ?: run.first.createdAt * 1000L
    val action = if (complete) {
        Modifier.testTag("batch_open_run").clickable(enabled = enabled, onClickLabel = "Open in chat", onClick = openChat)
    } else {
        Modifier
    }
    val model = run.first.model?.removeSuffix(":batch")
    val name = run.info?.name?.takeUnless { it.isBlank() || it == "New batch" }
    val route = if (run.first.privateBatch) "Private Batch · This device" else "Discounted Batch · OpenRouter"
    Column(
        Modifier.fillMaxWidth().then(action).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                name ?: model ?: "Batch",
                Modifier.weight(1f),
                color = colors.onSurface,
                style = type.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (complete) Icon(Icons.Rounded.ChevronRight, "Open in Chats", tint = colors.primary)
        }
        if (name != null && model != null && model != name) Text(model, style = type.bodySmall, color = colors.onSurfaceVariant)
        Text(route, style = type.bodyMedium, color = colors.onSurfaceVariant)
        if (complete) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), tint = colors.primary)
                Text("Completed", color = colors.primary, fontWeight = FontWeight.SemiBold)
                if (run.completed > 0) Text("· ${run.completed} " + if (run.completed == 1) "result" else "results", color = colors.onSurface)
            }
            if (started > 0) {
                val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(started))
                Text(date, style = type.bodySmall, color = colors.onSurfaceVariant)
            }
        } else if (active) {
            BatchRunningProgress(run, started)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.WarningAmber, null, Modifier.size(20.dp), tint = colors.error)
                Text("Needs review", color = colors.error, fontWeight = FontWeight.SemiBold)
            }
        }
        if (!complete) {
            val issues = listOfNotNull(
                "${run.completed} complete".takeUnless { active },
                "${run.failed} failed".takeIf { run.failed > 0 },
                "${run.unsent} not sent".takeIf { run.unsent > 0 },
                "${run.uncertain} check usage".takeIf { run.uncertain > 0 },
                "${run.missing} jobs unavailable".takeIf { run.missing > 0 }
            )
            if (issues.isNotEmpty()) Text(issues.joinToString(" · "), color = colors.onSurface)
            if (run.reviewable.isNotEmpty()) {
                OutlinedButton(onClick = tools, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("batch_review_available")) {
                    Text("Review available results")
                }
            }
        }
    }
}

@Composable
private fun BatchRunningProgress(run: BatchRun, started: Long) {
    val status = when {
        run.active.any { it.status == "pausing" } -> "Pausing"
        run.active.any { it.status == "paused" } -> "Paused"
        run.active.any { it.status == "waiting" } -> "Waiting for rate limit"
        run.active.any { it.status == "validating" } -> "Validating"
        run.active.any { it.status == "finalizing" } -> "Finalizing"
        run.active.any { it.status == "cancelling" } -> "Cancelling"
        else -> "Running"
    }
    val fraction = if (run.total > 0) (run.processed.toFloat() / run.total).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(fraction, tween(300), label = "Job progress")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Rounded.Schedule, null, Modifier.size(20.dp), tint = batchAccent())
        Text(status, Modifier.weight(1f), color = batchAccent(), fontWeight = FontWeight.SemiBold)
        if (run.total > 0) Text("${(fraction * 100).roundToInt()}%", fontWeight = FontWeight.Bold)
    }
    val bar = Modifier.fillMaxWidth().height(7.dp).testTag("batch_run_progress")
    if (run.total > 0) {
        LinearProgressIndicator(progress = { progress }, modifier = bar)
        Text("${run.processed} of ${run.total} processed", style = MaterialTheme.typography.bodyMedium)
    } else {
        LinearProgressIndicator(modifier = bar)
    }
    if (started <= 0L) return
    val owner = LocalLifecycleOwner.current
    var now by remember(started) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(owner, started) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                now = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }
    val seconds = ((now - started) / 1000L).coerceAtLeast(0)
    val speed = if (seconds > 0 && status == "Running") run.processed.toDouble() / seconds else 0.0
    val remaining = if (speed > 0 && run.total > run.processed && run.missing == 0) {
        batchDuration(((run.total - run.processed) / speed).toLong())
    } else {
        "—"
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val rate = if (speed <= 0) {
            "—"
        } else if (speed < 0.1) {
            "%.1f/min".format(speed * 60)
        } else {
            "%.1f/s".format(speed)
        }
        for ((label, value) in listOf("Elapsed" to batchDuration(seconds), "Est. left" to remaining, "Speed" to rate)) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

private fun batchDuration(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%02d:%02d".format(seconds / 60, seconds % 60)
