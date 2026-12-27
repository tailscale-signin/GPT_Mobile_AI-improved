package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSlider
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSliderLabels
import dev.chungjungsoo.gptmobile.presentation.ui.chat.LocalUltraEnabled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class BatchTool(val title: String) {
    TEMPLATE("Smart template"),
    PLANNER("Plan with AI"),
    LIBRARY("Batch library"),
    CHECKS("Check prompts")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchAssist(
    text: String,
    level: Int,
    setLevel: (Int) -> Unit,
    models: List<BatchModeModel>,
    selected: BatchModeModel?,
    change: (String) -> Unit,
    choose: (BatchModeModel) -> Unit,
    ultraEnabled: Boolean = LocalUltraEnabled.current,
    restore: (String, BatchModeModel?, Int) -> Unit = { value, _, _ -> change(value) }
) {
    val effort = batchEffort(level).availableWhen(ultraEnabled)
    val select: (IntelligenceEffort) -> Unit = { setLevel(it.availableWhen(ultraEnabled).ordinal) }
    LaunchedEffect(effort, level) { if (effort.ordinal != level) setLevel(effort.ordinal) }
    var tool by remember { mutableStateOf<BatchTool?>(null) }
    var template by remember { mutableStateOf<BatchPreset?>(null) }
    var checks by remember(text, effort) { mutableStateOf<BatchChecks?>(null) }
    LaunchedEffect(text, effort) {
        delay(160)
        checks = withContext(Dispatchers.Default) { checkBatch(text, effort.ordinal) }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({
                template = null
                tool = BatchTool.TEMPLATE
            }, Modifier.testTag("batch_template")) { Text("Templates") }
            TextButton({ tool = BatchTool.PLANNER }, Modifier.testTag("batch_ai")) { Text("AI plan") }
            TextButton({ tool = BatchTool.LIBRARY }, Modifier.testTag("batch_library")) { Text("Library") }
        }
        CompositionLocalProvider(LocalUltraEnabled provides ultraEnabled) {
            IntelligenceSlider(effort, select, Modifier.testTag("batch_intelligence"))
            IntelligenceSliderLabels(effort, MaterialTheme.colorScheme.surface, true, true, "batch_level_", select, compact = true)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(effort.batchGuidance, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            val c = checks
            if (c != null && c.count > 0) {
                val flagged = c.duplicates.size + c.similar.size + c.dependent.size + c.placeholders.size + c.unclear.size
                TextButton({ tool = BatchTool.CHECKS }, Modifier.testTag("batch_checks")) {
                    Text(if (flagged == 0) "Check list" else "$flagged flags")
                }
            }
        }
    }
    val open = tool ?: return
    val close = {
        tool = null
        template = null
    }
    val apply: (String) -> Unit = { next ->
        val saved = template
        if (saved == null) {
            change(next)
        } else {
            restore(next, models.singleOrNull { it.id == saved.modelId }, saved.effort.availableWhen(ultraEnabled).ordinal)
        }
        close()
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(open.title, style = MaterialTheme.typography.headlineSmall)
            when (open) {
                BatchTool.PLANNER -> BatchPlanEditor(effort, apply)
                BatchTool.TEMPLATE -> BatchTemplateEditor(
                    template,
                    template?.effort?.availableWhen(ultraEnabled) ?: effort,
                    models.singleOrNull { it.id == template?.modelId } ?: selected,
                    apply
                )
                BatchTool.LIBRARY -> BatchLibrary(text, effort, selected, models, ultraEnabled) { item, model ->
                    if (item.instruction == null) {
                        restore(item.text, model, item.effort.availableWhen(ultraEnabled).ordinal)
                        close()
                    } else {
                        template = item
                        tool = BatchTool.TEMPLATE
                    }
                }
                BatchTool.CHECKS -> checks?.let { c ->
                    BatchCheckList(text, c, effort, models, selected, apply, {
                        choose(it)
                        close()
                    }) { suggestion ->
                        template = BatchPreset("Suggested", "", selected?.id, effort, suggestion)
                        tool = BatchTool.TEMPLATE
                    }
                }
            }
            TextButton(close, Modifier.fillMaxWidth()) { Text("Close") }
        }
    }
}

@Composable
private fun BatchPlanEditor(effort: IntelligenceEffort, apply: (String) -> Unit) {
    var goal by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("4") }
    Text("Review one billable planner request first. When it finishes, open its result and choose Use as prompts. Review the generated list before submitting it separately.")
    OutlinedTextField(
        goal,
        { goal = it },
        Modifier.fillMaxWidth().testTag("batch_goal"),
        label = { Text("What should the batch achieve?") },
        minLines = 3,
        maxLines = 6,
        isError = goal.length > 8192
    )
    OutlinedTextField(count, { count = it }, Modifier.fillMaxWidth(), label = { Text("Number of prompts (1–100)") }, singleLine = true)
    val plan = batchPlannerRequest(goal, count.toIntOrNull() ?: 0, effort.ordinal)
    Text(effort.title + " · " + effort.batchGuidance, style = MaterialTheme.typography.bodySmall)
    Button({ plan?.let(apply) }, Modifier.fillMaxWidth().testTag("batch_prepare_plan"), enabled = plan != null) {
        Text("Replace draft with planner request")
    }
}

@Composable
private fun BatchTemplateEditor(initial: BatchPreset?, effort: IntelligenceEffort, selected: BatchModeModel?, apply: (String) -> Unit) {
    var instruction by remember(initial) { mutableStateOf(initial?.instruction.orEmpty()) }
    var subjects by remember(initial) { mutableStateOf(initial?.text.orEmpty()) }
    Text("Use {subject} anywhere in the instruction or append each subject at the end.")
    OutlinedTextField(
        instruction,
        { instruction = it },
        Modifier.fillMaxWidth().testTag("batch_instruction"),
        singleLine = true,
        label = { Text("Instruction") },
        placeholder = { Text("Design a scene for {subject}") }
    )
    OutlinedTextField(
        subjects,
        { subjects = it },
        Modifier.fillMaxWidth().testTag("batch_subjects"),
        minLines = 3,
        maxLines = 6,
        label = { Text("One subject per line") }
    )
    val expanded = remember(instruction, subjects) { expandBatchTemplate(instruction, subjects) }
    if (expanded != null) {
        Text(expanded.take(240), style = MaterialTheme.typography.bodySmall, maxLines = 5)
    } else if (instruction.isNotBlank() && subjects.isNotBlank()) {
        Text("Use an instruction of up to 8,192 characters and limit the expanded list to 65,536 characters.", color = MaterialTheme.colorScheme.error)
    }
    Button({ expanded?.let(apply) }, Modifier.fillMaxWidth().testTag("batch_expand_template"), enabled = expanded != null) {
        Text("Replace draft with ${expanded?.lineSequence()?.count() ?: 0} prompts")
    }
    if (instruction.isNotBlank() && instruction.length <= 8192 && subjects.length <= 65536) {
        SaveBatchPreset(subjects, instruction, selected, effort)
    }
}

@Composable
private fun BatchCheckList(
    text: String,
    checks: BatchChecks,
    effort: IntelligenceEffort,
    models: List<BatchModeModel>,
    selected: BatchModeModel?,
    apply: (String) -> Unit,
    choose: (BatchModeModel) -> Unit,
    suggest: (String) -> Unit
) {
    Text("${checks.count} independent requests · ${text.length} characters")
    listOf(
        "Identical repeats" to checks.duplicates,
        "Similar wording" to checks.similar,
        "May depend on another request" to checks.dependent,
        "Unfilled placeholders" to checks.placeholders,
        "Check very short instructions" to checks.unclear
    ).forEach { (label, rows) ->
        if (rows.isNotEmpty()) Text("$label · rows ${rows.take(10).joinToString()}${if (rows.size > 10) " …" else ""}")
    }
    if (checks.duplicates.isNotEmpty()) {
        TextButton({ apply(cleanBatch(text, true)) }) { Text("Remove identical repeats") }
    }
    if (effort >= IntelligenceEffort.FAST && cleanBatch(text, false) != text) {
        TextButton({ apply(cleanBatch(text, false)) }) { Text("Trim whitespace and remove blank lines") }
    }
    checks.example?.let { stem ->
        TextButton({ suggest("$stem {subject}") }) { Text("Build a template from “${stem.take(24)}”") }
        if (checks.groups > 1) TextButton({ apply(groupBatch(text)) }) { Text("Group by first word · ${checks.groups} groups") }
    }
    if (effort >= IntelligenceEffort.DEEP) {
        var output by remember { mutableStateOf("512") }
        OutlinedTextField(
            output,
            { output = it },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Expected output tokens per prompt") }
        )
        val tokens = output.toIntOrNull() ?: 0
        val cheapest = remember(text, models, tokens) { bestBatchRate(text, models, tokens) }
        if (cheapest != null) {
            Text("Lowest estimated cost · ${cheapest.title}")
            Text(batchForecast(text, cheapest, tokens))
            if (selected != null && selected != cheapest) Text("Current · ${batchForecast(text, selected, tokens)}")
            Text("Based on listed token rates and roughly four input bytes per token. Actual charges vary.", style = MaterialTheme.typography.bodySmall)
            if (cheapest != selected) TextButton({ choose(cheapest) }) { Text("Select ${cheapest.title}") }
        } else {
            Text("Enter a positive token estimate and refresh model rates.")
        }
    }
}
