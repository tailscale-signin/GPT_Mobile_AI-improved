package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.minimumResearchMinutes
import dev.chungjungsoo.gptmobile.data.model.researchReadinessReason
import dev.chungjungsoo.gptmobile.data.research.ResearchOutputFormat
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.suggestResearchQuestions
import dev.chungjungsoo.gptmobile.presentation.common.FadingAlertDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingDialog
import dev.chungjungsoo.gptmobile.presentation.common.FadingModalBottomSheet
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingComfort
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchAction
import dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchTheme
import dev.chungjungsoo.gptmobile.presentation.ui.setting.ResearchIntelligenceSettingsPanel
import dev.chungjungsoo.gptmobile.presentation.ui.setting.retrievalProfileLabel
import dev.chungjungsoo.gptmobile.presentation.ui.voice.voiceMotionEnabled
import dev.chungjungsoo.gptmobile.util.PERMISSION_ACCESS_LOCAL_NETWORK

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchTemplates(onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    FadingModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState())) {
            Text("Start with a template", style = MaterialTheme.typography.headlineSmall)
            listOf(
                "Compare options" to "Compare the options for my project. Which best fits my constraints, and when would the recommendation change?",
                "Review the literature" to "What do the strongest studies agree on? Compare their methods, limitations and conflicting results.",
                "Investigate a failure" to "What could cause this problem? Rank the likely explanations and give a test for each.",
                "VR lighting example" to "Which lighting setup keeps our VR walkthrough at 90 Hz without losing moving shadows?"
            ).forEach { (name, prompt) ->
                TextButton(onClick = { onChoose(prompt) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(name, style = MaterialTheme.typography.titleSmall)
                        Text(prompt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchAdvancedOptions(
    model: ChatViewModel,
    selection: MultiSearchResearchSelection,
    features: AppFeatureSettings,
    profiles: List<PlatformV2>,
    enabled: Boolean,
    close: () -> Unit,
    extra: @Composable () -> Unit = {}
) {
    val current = selection.intelligence ?: features.researchFeature.intelligence
    var policy by remember(current) { mutableStateOf(current) }
    var valid by remember { mutableStateOf(false) }
    FadingModalBottomSheet(onDismissRequest = close) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Research options", style = MaterialTheme.typography.headlineSmall)
            Text("These settings apply to new requests in this chat. Accepted runs keep their original limits.", style = MaterialTheme.typography.bodyMedium)
            ResearchIntelligenceSettingsPanel(
                policy,
                profiles,
                enabled,
                onChange = { next ->
                    policy = if (next.defaultProfile != policy?.defaultProfile) next.copy(fallbackProfile = null) else next
                },
                onValidityChange = { valid = it }
            )
            val chosen = policy
            if (chosen != null && chosen.supported) {
                val durationValid = chosen.wallDeadlineSeconds in chosen.minimumResearchMinutes * 60..7200
                if (!durationValid) Text("Choose ${chosen.minimumResearchMinutes}–120 minutes for this review setting.", color = MaterialTheme.colorScheme.error)
                ResearchAction(
                    onClick = {
                        model.setConversationResearch(selection.copy(intelligence = chosen.explicit()))
                        close()
                    },
                    enabled = enabled && valid && durationValid && runCatching { chosen.validated() }.isSuccess
                ) { Text("Apply settings") }
            }
            extra()
        }
    }
}

@Composable
internal fun ResearchEffortPicker(model: ChatViewModel) {
    val ultra = LocalUltraEnabled.current
    FadingAlertDialog(
        onDismissRequest = model::cancelResearchEffort,
        title = { Text("Choose research depth") },
        text = {
            Text(
                if (ultra) {
                    "This older report targeted 100 sources. PRO and Ultra share that target. Ultra can read more pages in parallel."
                } else {
                    "The original depth may be Ultra. Ultra is disabled. Use PRO for this new draft or enable Ultra in settings."
                }
            )
        },
        confirmButton = {
            TextButton(onClick = { model.chooseResearchEffort(IntelligenceEffort.PRO) }) { Text("Use PRO") }
            if (ultra) TextButton(onClick = { model.chooseResearchEffort(IntelligenceEffort.ULTRA) }) { Text("Use Ultra") }
        },
        dismissButton = { TextButton(onClick = model::cancelResearchEffort) { Text("Cancel") } }
    )
}

/** Keep unchecked rows in the draft. Only selected questions cross the acceptance boundary. */
internal data class ResearchReviewDraft(
    val prompt: String,
    val rows: List<String> = suggestResearchQuestions(prompt).map { it.text },
    val excluded: Set<Int> = emptySet(),
    val format: ResearchOutputFormat = ResearchOutputFormat.FULL_REPORT,
    val open: Boolean = true
) {
    fun matchesQuestion(value: String): Boolean = value.trim() == prompt

    val selected: List<ResearchQuestion> get() = rows.mapIndexedNotNull { i, text ->
        if (i in excluded) null else ResearchQuestion("Q${i + 1}", text.trim())
    }
    val valid: Boolean get() = selected.let { questions ->
        questions.isNotEmpty() &&
            questions.all { it.text.length in 1..500 } &&
            questions.distinctBy { it.text.lowercase() }.size == questions.size
    }
}

/** Resolve the offered stop only for a new draft. An accepted run keeps its original effort. */
internal fun MultiSearchResearchSelection.availableForReview(ultraEnabled: Boolean): MultiSearchResearchSelection {
    val current = effortPreset ?: return this
    val offered = current.availableWhen(ultraEnabled)
    return if (current == offered) this else withEffortPreset(offered).copy(researchToggle = researchToggle)
}

@Composable
internal fun rememberResearchReview(chatId: Int, sensitive: Boolean) = rememberSaveable(
    chatId,
    sensitive,
    stateSaver = listSaver<ResearchReviewDraft?, String>(
        save = { draft ->
            if (sensitive || draft == null || draft.prompt.length > 12000) {
                emptyList()
            } else {
                listOf(draft.prompt, draft.format.name, draft.open.toString(), draft.excluded.joinToString(",")) + draft.rows
            }
        },
        restore = { values ->
            ResearchReviewDraft(
                prompt = values[0],
                rows = values.drop(4),
                format = ResearchOutputFormat.valueOf(values[1]),
                open = values[2].toBoolean(),
                excluded = values[3].split(",").mapNotNull { it.toIntOrNull() }.toSet()
            )
        }
    )
) { mutableStateOf<ResearchReviewDraft?>(null) }

@Composable
private fun QuestionRows(draft: ResearchReviewDraft, change: (ResearchReviewDraft) -> Unit) {
    val colors = MaterialTheme.colorScheme
    draft.rows.forEachIndexed { index, value ->
        val active = index !in draft.excluded
        val focus = remember(index) { FocusRequester() }
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                active,
                onCheckedChange = { include ->
                    change(draft.copy(excluded = if (include) draft.excluded - index else draft.excluded + index))
                },
                modifier = Modifier.testTag("research_include_$index").semantics { contentDescription = "Include question ${index + 1}" }
            )
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    if (next.length <= 500) change(draft.copy(rows = draft.rows.toMutableList().also { it[index] = next }))
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = if (active) colors.onSurface else colors.onSurfaceVariant),
                cursorBrush = SolidColor(colors.primary),
                enabled = active,
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("research_question_$index")
                    .semantics { contentDescription = "Question ${index + 1}" }.padding(vertical = 12.dp),
                decorationBox = { field ->
                    if (value.isEmpty()) Text("Enter a question", color = colors.onSurfaceVariant)
                    field()
                }
            )
            IconButton({ focus.requestFocus() }, enabled = active) { Icon(Icons.Rounded.Edit, "Edit question ${index + 1}", Modifier.size(17.dp)) }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = { change(draft.copy(rows = draft.rows + "")) },
            enabled = draft.rows.size < 12,
            modifier = Modifier.testTag("research_add_question")
        ) {
            Icon(Icons.Rounded.Add, null)
            Text("Add question")
        }
        Text("${draft.selected.size} selected", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (!draft.valid) Text("Include at least one question. Each selected question must be filled in and distinct.", color = colors.error)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ResearchPlanReview(
    draft: ResearchReviewDraft,
    change: (ResearchReviewDraft) -> Unit,
    model: ChatViewModel,
    selection: MultiSearchResearchSelection,
    features: AppFeatureSettings,
    profiles: List<PlatformV2>,
    participants: List<String>,
    canSend: Boolean,
    privateSession: Boolean,
    temporary: Boolean,
    attachmentCount: Int,
    gatewayBlocker: String?,
    onProfileSettings: (String) -> Unit,
    onSubmit: () -> Unit
) = ResearchTheme {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val policy = selection.intelligence ?: features.researchFeature.intelligence
    val choices = remember(profiles) { researchProfileChoices(profiles) }
    val active = profiles.filter { it.enabled && it.uid in participants }
    val reasons = participants.distinct().mapNotNull { uid ->
        val p = active.singleOrNull { it.uid == uid } ?: return@mapNotNull "Choose an available profile."
        researchReadinessReason(selection, features, uid, !p.disableAllTools && !p.disableRemoteTools)?.let { "${p.name} · $it" }
    }
    val routeProblem = policy?.researchRouteIssue(profiles)
    val route = policy?.let { retrievalProfileLabel(it.defaultProfile, choices) } ?: "Existing chat"
    val usesGateway = policy?.enabled == true && policy.defaultProfile.mode == RetrievalProfileMode.GATEWAY
    val context = LocalContext.current
    fun needsPermission() = usesGateway &&
        Build.VERSION.SDK_INT >= 37 &&
        ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
    var permissionMissing by remember(usesGateway, context) { mutableStateOf(needsPermission()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    // The review may probe capabilities after a grant, but only Start research can submit.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionMissing = !granted
        denied = !granted
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permissionMissing = needsPermission() }
    val checkGateway = usesGateway && !permissionMissing && reasons.isEmpty() && active.isNotEmpty() && gatewayBlocker == null && routeProblem == null
    var retry by remember { mutableIntStateOf(0) }
    var gatewayReady by remember(checkGateway, policy, active, retry) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(checkGateway, policy, active, retry) {
        if (checkGateway) gatewayReady = model.checkResearchGateway()
    }
    val gatewayIssue = when {
        permissionMissing -> "Allow local network access to check Windows Gateway. Your question stays on this device."
        gatewayBlocker != null -> gatewayBlocker
        checkGateway && gatewayReady == false -> "Windows Gateway could not be verified. Reconnect it or choose another processing route."
        else -> null
    }
    val checking = checkGateway && gatewayReady == null
    val unavailable = !canSend || !selection.researchToggle || participants.isEmpty()
    val issueCount = reasons.size + listOfNotNull(gatewayIssue, routeProblem).size
    val needsSetup = issueCount > 0 || unavailable
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val close = { change(draft.copy(open = false)) }
    val motion = voiceMotionEnabled() && !LocalReadingComfort.current.reduceDecorativeEffects
    FadingDialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        fadeMillis = if (motion) 220 else 0
    ) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 620.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to question") }
                    Text("Research plan", Modifier.weight(1f), style = type.titleMedium)
                    IconButton(onClick = { sheet = "advanced" }) { Icon(Icons.Rounded.Tune, "Plan settings") }
                }
                Column(
                    Modifier.weight(1f).widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(shape = RoundedCornerShape(10.dp), color = colors.primaryContainer) {
                        Text("Draft · No searches yet", Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = colors.primary, style = type.labelMedium)
                    }
                    Text("Questions to answer", Modifier.semantics { heading() }, style = type.headlineMedium)
                    Text("Edit the plan or remove a question before starting.", style = type.bodyMedium, color = colors.onSurfaceVariant)
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("YOUR QUESTION", Modifier.weight(1f), style = type.labelSmall, color = colors.primary)
                                TextButton(onClick = close) { Text("Edit") }
                            }
                            Text(draft.prompt, style = type.bodyMedium)
                        }
                    }
                    QuestionRows(draft, change)
                    ResearchOptionRow("Deliverable", draft.format.label, Icons.Rounded.Description, "research_output", true) { sheet = "output" }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Run settings", Modifier.weight(1f), style = type.titleMedium)
                        TextButton(onClick = { sheet = "options" }) { Text("Change") }
                    }
                    val depth = selection.effortPreset?.composerTitle()
                    val time = policy?.let { " · ${it.wallDeadlineSeconds / 60} min" }.orEmpty()
                    Text("$depth · ${selection.presetSourceTarget} sources · ${selection.scope.displayName()}$time", style = type.bodyMedium)
                    val fallback = policy?.fallbackProfile?.let { "Fallback to ${retrievalProfileLabel(it, choices)}" } ?: "No fallback"
                    val cost = policy?.takeIf { it.enabled }?.let { " · US$${it.cloudBudgetUsd()} cloud limit" }.orEmpty()
                    Text("${active.joinToString { it.name }} via $route$cost · $fallback", style = type.bodySmall, color = colors.onSurfaceVariant)
                    if (attachmentCount > 0) Text("Attached items · $attachmentCount", style = type.bodySmall)
                    if (temporary) {
                        Text("Temporary chat. Keep it open. Saving and export are unavailable.", style = type.bodySmall)
                    } else if (privateSession) {
                        Text("Private research. Library and downloads are unavailable.", style = type.bodySmall)
                    }
                    Text(
                        when {
                            checking -> "Checking Gateway availability…"
                            needsSetup -> "Review the outstanding permissions or settings."
                            else -> "Ready to start · One target across all profiles"
                        },
                        style = type.labelMedium,
                        color = if (needsSetup) colors.error else colors.secondary
                    )
                }
                ResearchAction(
                    onClick = {
                        if (needsSetup) {
                            sheet = "setup"
                        } else if (!checking && draft.valid && model.approveResearchPlan(draft.prompt, draft.selected, draft.format.label)) {
                            close()
                            onSubmit()
                        }
                    },
                    enabled = !checking && draft.valid,
                    modifier = Modifier.widthIn(max = 620.dp).padding(horizontal = 20.dp, vertical = 12.dp).testTag("research_accept_plan")
                ) {
                    Text(if (needsSetup) "Review setup (${issueCount.coerceAtLeast(1)})" else "Start research")
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = 8.dp).size(18.dp))
                }
            }
        }
        when (sheet) {
            "advanced" -> ResearchAdvancedOptions(model, selection, features, profiles, true, { sheet = null })
            "options" -> FadingModalBottomSheet(onDismissRequest = { sheet = null }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                    ResearchRunOptions(selection, features.researchFeature.intelligence, profiles, model::setConversationResearch)
                    TextButton(onClick = { sheet = null }) { Text("Back to plan") }
                }
            }
            "output" -> FadingModalBottomSheet(onDismissRequest = { sheet = null }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Text("Report format", style = type.titleLarge)
                    ResearchOutputFormat.entries.forEach { choice ->
                        TextButton(onClick = {
                            change(draft.copy(format = choice))
                            sheet = null
                        }, modifier = Modifier.fillMaxWidth().testTag("research_format_${choice.name}")) {
                            Text(choice.label)
                        }
                    }
                }
            }
            "setup" -> FadingModalBottomSheet(onDismissRequest = { sheet = null }) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Review setup", style = type.headlineSmall)
                    Text("Resolve these items before starting. Your question and plan stay in place.", style = type.bodyMedium)
                    if (active.isEmpty() || active.size != participants.size) TextButton(onClick = close) { Text("Select available profiles") }
                    gatewayIssue?.let {
                        Text(it)
                        if (permissionMissing) {
                            TextButton(
                                onClick = { permission.launch(PERMISSION_ACCESS_LOCAL_NETWORK) },
                                modifier = Modifier.testTag("research_gateway_permission")
                            ) { Text("Allow local network access") }
                            if (denied) {
                                TextButton(onClick = {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                                }) { Text("Open app settings") }
                            }
                        } else if (gatewayBlocker == null) {
                            TextButton(onClick = { retry++ }) { Text("Recheck Windows Gateway") }
                        } else {
                            TextButton(onClick = model::checkGatewayQueue) { Text("Check Gateway queue") }
                        }
                    }
                    routeProblem?.let { Text(it) }
                    if (checking) Text("Checking Gateway…")
                    reasons.distinct().forEach { Text(it, style = type.bodyMedium) }
                    ResearchPermissions(selection, features, profiles, participants, true, model::grantAcademicResearch, onProfileSettings)
                    if (selection.scope != ResearchContentScope.WEB_ONLY && reasons.isNotEmpty()) {
                        TextButton(onClick = { model.setConversationResearch(selection.copy(scope = ResearchContentScope.WEB_ONLY)) }) { Text("Use web only") }
                    }
                    if (unavailable && issueCount == 0) Text("Return to the question and check the active profiles and attachments.")
                    TextButton(onClick = { sheet = "options" }) { Text("Change route or time limit") }
                    ResearchAction({ sheet = null }, true) { Text("Back to plan") }
                }
            }
        }
    }
}
