package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEventStatus
import dev.chungjungsoo.gptmobile.data.github.GitHubProgressPresentation
import dev.chungjungsoo.gptmobile.data.preview.PreviewTaskInput

internal fun publicCheckpointLine(item: AssistantTimelineItem): String? {
    val visible = item.type == AssistantTimelineItemType.NOTICE &&
        item.progressCheckpoint &&
        item.content.isNotBlank() &&
        (item.modelAuthored || item.statusSummary) &&
        item.delegationInvocationId == null &&
        item.delegationProfile == null &&
        !item.delegatedTool &&
        !item.delegationRemote &&
        item.runError == null &&
        item.profileFailure == null &&
        item.taskVerificationFailure == null &&
        item.toolSequence == null &&
        item.toolMetrics == null &&
        item.recalledFacts.isEmpty() &&
        !isContextDiagnostic(item.content) &&
        !GitHubProgressPresentation.isPresentationChrome(item.content)
    if (!visible) return null
    // Public findings are displayed without line-length disclosure. Preserve
    // distinct bodies and their final caveats.
    return item.content.trim()
}

/** Parent tasks for every ordinary chat, with the run's saved outcome above them when it needs attention. */
@Composable
internal fun UniversalChatActivityFeed(
    input: PreviewTaskInput,
    animate: Boolean,
    expanded: Boolean,
    hasError: Boolean = false,
    showOutcome: Boolean = true,
    previews: @Composable () -> Unit = { PreviewTaskFeedView(input, animate, Modifier.padding(vertical = 4.dp)) }
) {
    val presentation = taskProgressPresentation(input.runStatus, input.active, hasError, LocalTaskWaitKind.current)
    // This is a source-backed execution visualization, not model-generated facts.
    // Show it only in expanded activity to keep everyday chats uncluttered.
    val receiptSummary = if (expanded) remember(input.toolEvents) { observedToolReceiptSummary(input.toolEvents) } else null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (showOutcome && (expanded || presentation.showCollapsed)) TaskProgressHeading(presentation)
        previews()
        if (expanded && receiptSummary != null) {
            ObservedToolReceiptChart(receiptSummary)
        }
    }
}

/**
 * A typed source-owned aggregate for the universal activity feed.
 *
 * Every count comes from a retained ToolEvent. We do not inspect or display
 * model-generated prose, tool arguments, URLs or credentials. Only a bound local
 * decision receipt can project an old failure-shaped record as a user wait.
 * An execution's COMPLETED state does not establish valid results or task
 * acceptance. Last known state wins for the same stable run/call identity.
 */
internal data class ObservedToolReceiptSummary(
    val completed: Int,
    val failed: Int,
    val canceled: Int,
    val ongoing: Int,
    val unknown: Int,
    val waiting: Int = 0
) {
    val total: Int get() = completed + failed + canceled + ongoing + unknown + waiting
}

internal fun observedToolReceiptSummary(events: List<ToolEvent>): ObservedToolReceiptSummary? {
    if (events.isEmpty()) return null
    val unique = events.groupBy { event ->
        event.runId to event.callId.takeIf(String::isNotBlank).orEmpty().ifBlank { event.eventId }
    }.values.mapNotNull { group ->
        group.maxWithOrNull(
            compareBy<ToolEvent> { it.sequence }
                .thenBy { it.completedAt ?: it.startedAt ?: Long.MIN_VALUE }
        )
    }
    // A chart is useful for a genuine collection, not one or two tool calls.
    if (unique.size < 3) return null
    val completed = unique.count { it.status == ToolEventStatus.COMPLETED && !it.isError }
    val failed = unique.count { (it.status == ToolEventStatus.FAILED || it.status == ToolEventStatus.COMPLETED && it.isError) && !dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.waitingForUserChoice(it) }
    val canceled = unique.count { it.status == ToolEventStatus.CANCELED }
    val waiting = unique.count { dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.waitingForUserChoice(it) }
    val ongoing = unique.count { (it.status == ToolEventStatus.RUNNING || it.status == ToolEventStatus.PENDING) && !dev.chungjungsoo.gptmobile.data.agent.ToolResultCheckpoint.waitingForUserChoice(it) }
    return ObservedToolReceiptSummary(
        completed = completed,
        failed = failed,
        canceled = canceled,
        ongoing = ongoing,
        unknown = unique.size - completed - failed - canceled - ongoing - waiting,
        waiting = waiting
    )
}

/** A user-triggered export contains only fixed status labels and observed counts. */
internal fun toolReceiptCsv(summary: ObservedToolReceiptSummary): String =
    buildString {
        append("Execution state,Observed calls\r\n")
        listOf(
            "Completed" to summary.completed,
            "Failed" to summary.failed,
            "Canceled" to summary.canceled,
            "Pending or running" to summary.ongoing,
            "Waiting for your choice" to summary.waiting,
            "Unknown state" to summary.unknown
        ).forEach { (label, count) ->
            append(label).append(',').append(count).append("\r\n")
        }
        append("Total,").append(summary.total).append("\r\n")
    }

@Composable
private fun ObservedToolReceiptChart(summary: ObservedToolReceiptSummary) {
    val scheme = MaterialTheme.colorScheme
    val rows = listOf(
        Triple("Completed", summary.completed, scheme.primary),
        Triple("Failed", summary.failed, scheme.error),
        Triple("Canceled", summary.canceled, scheme.tertiary),
        Triple("Pending or running", summary.ongoing, scheme.secondary),
        Triple("Waiting for your choice", summary.waiting, scheme.tertiary),
        Triple("Unknown state", summary.unknown, scheme.onSurfaceVariant)
    ).filter { it.second > 0 }
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).testTag("universal_tool_receipt_chart"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Tool execution overview · ${summary.total} calls",
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }
        rows.forEach { (label, count, color) ->
            Column(
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "$label: $count of ${summary.total} observed tool calls"
                },
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                    Text(count.toString(), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
                Box(Modifier.fillMaxWidth().height(6.dp).background(scheme.surfaceVariant)) {
                    Box(
                        Modifier.fillMaxWidth(count.toFloat() / summary.total.coerceAtLeast(1))
                            .height(6.dp).background(color)
                    )
                }
            }
        }
        Text(
            "Observed tool states only; they do not verify answer accuracy or task completion.",
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant
        )
    }
}
