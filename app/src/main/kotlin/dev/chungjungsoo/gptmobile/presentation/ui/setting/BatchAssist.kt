package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.openrouter.BatchModeModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.IntelligenceSlider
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
    restore: (String, BatchModeModel?, Int, Map<String, String>) -> Unit = { value, _, _, _ -> change(value) },
    rowSources: Map<String, String> = emptyMap(),
    checksFromDraft: BatchChecks? = null,
    expectedOutput: Int = 512,
    plan: ((String) -> Unit)? = null,
    editFlag: ((Int) -> Unit)? = null
) {
    val effort = batchEffort(level).availableWhen(ultraEnabled)
    val select: (IntelligenceEffort) -> Unit = { setLevel(it.availableWhen(ultraEnabled).ordinal) }
    LaunchedEffect(effort, level) { if (effort.ordinal != level) setLevel(effort.ordinal) }
    var tool by remember { mutableStateOf<BatchTool?>(null) }
    var template by remember { mutableStateOf<BatchPreset?>(null) }
    var analysis by remember(text, effort) { mutableStateOf<BatchChecks?>(null) }
    LaunchedEffect(text, effort, checksFromDraft) {
        if (checksFromDraft == null) {
            delay(160)
            analysis = withContext(Dispatchers.Default) { checkBatch(text, effort.ordinal) }
        }
    }
    val checks = checksFromDraft ?: analysis
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Intelligence", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text(effort.title, color = batchAccent(), fontWeight = FontWeight.Bold, modifier = Modifier.testTag("batch_effort_title"))
        }
        CompositionLocalProvider(LocalUltraEnabled provides ultraEnabled) {
            IntelligenceSlider(effort, select, Modifier.testTag("batch_intelligence"))
            BatchEffortLabels(effort, ultraEnabled, select)
        }
        val scheme = MaterialTheme.colorScheme
        Text(
            effort.batchGuidance,
            style = MaterialTheme.typography.bodySmall,
            color = if (scheme.surface.luminance() < 0.35f) Color.White else scheme.onSurface
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton({
                template = null
                tool = BatchTool.TEMPLATE
            }, Modifier.testTag("batch_template")) { Text("Templates") }
            TextButton({ tool = BatchTool.PLANNER }, Modifier.testTag("batch_ai")) { Text("AI plan") }
            TextButton({ tool = BatchTool.LIBRARY }, Modifier.testTag("batch_library")) { Text("Library") }
            val c = checks
            if (c != null && c.count > 0) {
                val flagged = remember(text, c) { text.lineSequence().withIndex().count { c.issueAt(it.index + 1) != null } }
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
        if (open == BatchTool.CHECKS) {
            restore(next, selected, effort.ordinal, cleanedBatchSources(text, next, rowSources))
        } else if (saved == null) {
            change(next)
        } else {
            restore(next, models.singleOrNull { it.id == saved.modelId }, saved.effort.availableWhen(ultraEnabled).ordinal, emptyMap())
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
                BatchTool.PLANNER -> BatchPlanEditor(effort, selected, expectedOutput, plan != null) { request ->
                    plan?.invoke(request)
                    close()
                }
                BatchTool.TEMPLATE -> BatchTemplateEditor(
                    template,
                    template?.effort?.availableWhen(ultraEnabled) ?: effort,
                    models.singleOrNull { it.id == template?.modelId } ?: selected,
                    apply
                )
                BatchTool.LIBRARY -> BatchLibrary(text, effort, selected, models, ultraEnabled, rowSources) { item, model ->
                    if (item.instruction == null) {
                        restore(item.text, model, item.effort.availableWhen(ultraEnabled).ordinal, item.rowSources)
                        close()
                    } else {
                        template = item
                        tool = BatchTool.TEMPLATE
                    }
                }
                BatchTool.CHECKS -> checks?.let { c ->
                    BatchCheckList(text, c, effort, models, selected, expectedOutput, { index ->
                        editFlag?.invoke(index)
                        close()
                    }, apply, {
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
private fun BatchPlanEditor(effort: IntelligenceEffort, selected: BatchModeModel?, expectedOutput: Int, ready: Boolean, apply: (String) -> Unit) {
    var goal by remember { mutableStateOf("") }
    var count by remember { mutableStateOf("4") }
    Text("Your list stays in the draft. Only your goal goes to the planner. Open the answer in Results and choose Use as prompts to preview the list.")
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
    if (selected == null || !ready) {
        Text("Choose a compatible model and refresh prices before planning.")
    } else if (plan != null) {
        Text("One separate, billable request · ${selected.title}", fontWeight = FontWeight.SemiBold)
        Text(batchForecast(plan, selected, expectedOutput), color = batchAccent())
    }
    Button({ plan?.let(apply) }, Modifier.fillMaxWidth().testTag("batch_prepare_plan"), enabled = plan != null && selected != null && ready) {
        Text("Review planning request")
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
        Text("Preview ${expanded?.lineSequence()?.count() ?: 0} prompts")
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
    expectedOutput: Int,
    edit: (Int) -> Unit,
    apply: (String) -> Unit,
    choose: (BatchModeModel) -> Unit,
    suggest: (String) -> Unit
) {
    Text("${checks.count} independent requests · ${text.length} characters")
    val flags = remember(text, checks) {
        text.lines().mapIndexedNotNull { index, _ -> checks.issueAt(index + 1)?.let { index to it } }
    }
    if (flags.isEmpty()) {
        Text("No prompt issues found.")
    } else {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
            items(flags, key = { it.first }) { (index, issue) ->
                TextButton(onClick = { edit(index) }, modifier = Modifier.fillMaxWidth().testTag("batch_fix_${index + 1}")) {
                    Text("Prompt ${index + 1} · $issue", modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (checks.duplicates.isNotEmpty()) {
        TextButton({ apply(cleanBatch(text, true)) }) { Text("Remove identical repeats") }
    }
    if (effort >= IntelligenceEffort.FAST && cleanBatch(text, false) != text) {
        TextButton({ apply(cleanBatch(text, false)) }) { Text("Trim whitespace and remove blank lines") }
    }
    checks.example?.let { stem ->
        TextButton({ suggest("$stem {subject}") }) { Text("Build a template from “${stem.take(24)}”") }
    }
    if (checks.groups > 1) TextButton({ apply(groupBatch(text)) }) { Text("Group by topic · ${checks.groups} groups") }
    if (effort.sliderIndex >= IntelligenceEffort.DEEP.sliderIndex) {
        val tokens = expectedOutput
        Text("Using the same $tokens expected output tokens per prompt as review.")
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

@Composable
private fun BatchEffortLabels(effort: IntelligenceEffort, ultraEnabled: Boolean, select: (IntelligenceEffort) -> Unit) {
    val levels = IntelligenceEffort.availableLevels(ultraEnabled)
    // At large font scales present the same actions as a scrollable strip.
    val large = LocalDensity.current.fontScale > 1.15f
    val strip = Modifier.fillMaxWidth().testTag("batch_effort_strip")
    Row(
        if (large) strip.horizontalScroll(rememberScrollState()) else strip,
        verticalAlignment = Alignment.CenterVertically
    ) {
        levels.forEach { level ->
            val active = level == effort
            val width = if (large) Modifier.widthIn(min = 60.dp).padding(horizontal = 6.dp) else Modifier.weight(1f)
            Box(
                width.testTag("batch_level_" + level.name.lowercase())
                    .selectable(active, role = Role.RadioButton) { select(level) }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    level.title,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) batchAccent() else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                )
            }
        }
    }
}
