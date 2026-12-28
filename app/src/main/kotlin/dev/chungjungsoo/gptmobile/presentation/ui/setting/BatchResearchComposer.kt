package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.openrouter.BatchResearchPlan
import dev.chungjungsoo.gptmobile.presentation.viewmodel.OpenRouterSettingsViewModel

/** A pending plan lives only on the destination entry until the encrypted account draft is unlocked. */
@Composable
internal fun ReceiveResearchPlan(
    vm: OpenRouterSettingsViewModel,
    revision: String,
    current: String,
    enabled: Boolean,
    installed: () -> Unit
) {
    val transfer = currentBatchTransfer() ?: return
    val plan = transfer.researchPlan ?: return
    if (!enabled) return
    val fits = remember(plan) { runCatching { plan.prompts() }.isSuccess }
    val dismiss = { transfer.researchPlan = null }
    fun stage() {
        if (transfer.researchPlan === plan && vm.stageResearch(plan, current, revision)) {
            dismiss()
            installed()
        }
    }
    if (fits && current.isBlank()) {
        LaunchedEffect(plan, revision, current) { stage() }
    } else {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (fits) "Replace the current draft?" else "Shorten the research objective") },
            text = {
                Text(
                    if (fits) {
                        "The plan has ${plan.tasks.size} tasks. Replacing this draft will remove its current prompts."
                    } else {
                        "The full set of tasks needs more than 65,536 characters. Return to the plan and shorten the question or split the tasks."
                    }
                )
            },
            confirmButton = {
                if (fits) TextButton(onClick = ::stage, modifier = Modifier.testTag("batch_replace_research")) { Text("Use research plan") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(if (fits) "Keep draft" else "Close") } }
        )
    }
}

@Composable
internal fun BatchAutoLabel(plan: BatchResearchPlan?, search: Boolean, clear: () -> Unit) {
    if (plan != null) {
        Text(
            "Research · ${batchEffort(plan.level).title} · ${plan.tasks.size} tasks",
            style = MaterialTheme.typography.titleMedium
        )
        TextButton(onClick = clear, modifier = Modifier.testTag("batch_clear_research")) { Text("Clear research draft") }
    }
    Text(
        if (search) {
            "Tools · Auto. Review starts public searches and page reads using your allowed tools. Search providers see the queries. The updated price includes source text."
        } else {
            "Tools · Auto. Each prompt runs separately, without chat history."
        },
        modifier = Modifier.testTag("batch_tools_auto"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall
    )
}
