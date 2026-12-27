package dev.chungjungsoo.gptmobile.presentation.ui.setting

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryEligibility
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedback
import dev.chungjungsoo.gptmobile.data.workspace.AssistFormat
import dev.chungjungsoo.gptmobile.data.workspace.AssistHabit
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistPatternEvent
import dev.chungjungsoo.gptmobile.data.workspace.AssistPersonalizationPolicy
import dev.chungjungsoo.gptmobile.data.workspace.AssistQuestion
import dev.chungjungsoo.gptmobile.data.workspace.AssistStyle
import dev.chungjungsoo.gptmobile.data.workspace.AssistStyleSuggestion
import dev.chungjungsoo.gptmobile.data.workspace.assistRoutineActive
import dev.chungjungsoo.gptmobile.data.workspace.permitsAssist
import dev.chungjungsoo.gptmobile.data.workspace.personalInterests
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

private enum class PersonalPage(val label: String, val icon: ImageVector) {
    INTERESTS("Interests", Icons.Rounded.Favorite),
    STYLES("Question style", Icons.Rounded.ChatBubbleOutline),
    PREDICT("Predict my next reply", Icons.Rounded.AutoAwesome),
    HABITS("Habits & routines", Icons.Rounded.Schedule),
    PROJECTS("Project continuity", Icons.Rounded.Folder)
}

private fun FactVaultSnapshot.styles(scope: String) = facts.filter {
    it.scope == scope &&
        AssistPersonalizationPolicy.style(it) != null &&
        MemoryEligibility.accepts(it, settings, 0, 0, true, true, System.currentTimeMillis())
}

@Composable
internal fun AssistPersonalization(vm: VirtualAssistViewModel, feed: AssistFeedState, openChat: ((Int) -> Unit)? = null) {
    val model = hiltViewModel<AssistPersonalizationViewModel>()
    val snapshot by model.snapshot.collectAsStateWithLifecycle()
    val events by model.events.collectAsStateWithLifecycle()
    val predictions by model.predictions.settings.collectAsStateWithLifecycle()
    val canPredict by model.predictions.available.collectAsStateWithLifecycle(false)
    androidx.compose.runtime.LaunchedEffect(model) { model.predictions.load(forSettings = true) }
    val items by vm.items.collectAsStateWithLifecycle()
    val tasks = items.filter { it.task.routineDay > 0 }
    var page by remember { mutableStateOf<PersonalPage?>(null) }
    val style = snapshot.styles("personal").firstNotNullOfOrNull { AssistPersonalizationPolicy.style(it)?.format?.label }
    val habits = if (feed.preferences.suggestRoutines && snapshot.enabled) AssistPersonalizationPolicy.habits(events, feed.declinedPatterns, System.currentTimeMillis(), ZoneId.systemDefault()) else emptyList()
    AssistGroup("Personalization") {
        PersonalPage.entries.forEach { item ->
            val detail = when {
                item == PersonalPage.PREDICT -> when {
                    !predictions.enabled -> "Off"
                    !canPredict -> "Check Memory and learning permissions"
                    !predictions.learning -> "Learning paused"
                    else -> "On · Press Space to accept"
                }
                !snapshot.enabled -> "Connect Memory to personalize"
                item == PersonalPage.INTERESTS -> feed.preferredInterest.ifBlank { "Choose a topic to prioritize" }
                item == PersonalPage.STYLES -> style ?: "Follow the current question"
                item == PersonalPage.PROJECTS -> if (feed.preferences.projectContinuity) "Choose a project for this session" else "Off"
                tasks.isNotEmpty() -> "${tasks.size} scheduled"
                habits.isNotEmpty() -> "${habits.size} to review"
                feed.preferences.suggestRoutines -> "Waiting for a pattern"
                else -> "Suggestions off"
            }
            val color = when (item) {
                PersonalPage.INTERESTS -> MaterialTheme.colorScheme.tertiary
                PersonalPage.HABITS -> MaterialTheme.colorScheme.secondary
                else -> MaterialTheme.colorScheme.primary
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 70.dp).testTag("assist_${item.name.lowercase()}")
                    .clickable(role = Role.Button) { page = item }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(40.dp).background(color.copy(alpha = .13f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                    Icon(item.icon, null, Modifier.size(21.dp), color)
                }
                Column(Modifier.weight(1f)) {
                    Text(item.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
            }
        }
    }
    page?.let { current ->
        PersonalSheet(current.label, { page = null }) {
            if (current == PersonalPage.PREDICT) {
                ReplyPreferences(vm, model, feed, predictions, canPredict)
            } else if (!snapshot.enabled) {
                AssistNote("Allow Memory for Virtual Assist and turn on recall across chats. Saved details stay hidden while disconnected.")
                AssistMemoryLink()
                if (current == PersonalPage.HABITS) tasks.forEach { RoutineControls(model, it, null) }
            } else {
                when (current) {
                    PersonalPage.PREDICT -> Unit
                    PersonalPage.INTERESTS -> InterestPanel(vm, model, feed, snapshot)
                    PersonalPage.STYLES -> StylePanel(vm, model, feed, snapshot, events)
                    PersonalPage.HABITS -> {
                        LearningControl(vm, feed, snapshot)
                        AssistToggle("Suggest routines", "Look for tasks repeated at similar times on the same weekday in four of five weeks.", feed.preferences.suggestRoutines, feed.preferences.learning && snapshot.permitsAssist()) { value ->
                            vm.preferences { it.copy(suggestRoutines = value) }
                        }
                        tasks.forEach { item -> RoutineControls(model, item, snapshot.activeRoutine(item)) }
                        if (habits.isEmpty()) AssistNote("No new suggestions. Nothing is scheduled until you confirm a day and time.")
                        habits.forEach { HabitOffer(model, it) }
                    }
                    PersonalPage.PROJECTS -> ProjectPanel(vm, model, feed, snapshot, openChat)
                }
            }
            if (model.notice.isNotBlank()) AssistNote(model.notice)
        }
    }
}

@Composable
internal fun ReplyPersonalizationSheet(close: () -> Unit) {
    val model = hiltViewModel<AssistPersonalizationViewModel>()
    val vm = hiltViewModel<VirtualAssistViewModel>()
    val feed by vm.feed.collectAsStateWithLifecycle()
    val settings by model.predictions.settings.collectAsStateWithLifecycle()
    val available by model.predictions.available.collectAsStateWithLifecycle(false)
    PersonalSheet(PersonalPage.PREDICT.label, close) {
        ReplyPreferences(vm, model, feed, settings, available)
        if (model.notice.isNotBlank()) AssistNote(model.notice)
    }
}

@Composable
private fun ReplyPreferences(
    vm: VirtualAssistViewModel,
    model: AssistPersonalizationViewModel,
    feed: AssistFeedState,
    settings: dev.chungjungsoo.gptmobile.data.workspace.ReplyPredictionSettings,
    available: Boolean
) {
    val permissions by model.replyPermissions.collectAsStateWithLifecycle()
    if (!feed.preferences.learning && permissions.enabled) {
        AssistToggle("Learn from my questions", "Use eligible sent questions within your Memory permissions.", false) { value ->
            vm.preferences { it.copy(learning = value) }
        }
    }
    ReplyPredictionPanel(model, permissions, settings, available)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonalSheet(title: String, close: () -> Unit, body: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            body()
            TextButton(onClick = close, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        }
    }
}

@Composable
private fun LearningControl(vm: VirtualAssistViewModel, feed: AssistFeedState, facts: FactVaultSnapshot) {
    if (!facts.permitsAssist()) {
        AssistNote("Enable learning and recurring topics in Memory to review new patterns.")
        AssistMemoryLink()
    } else {
        AssistToggle("Learn from my questions", "Only accepted messages in personal chats count. Public checks have separate permissions.", feed.preferences.learning) { value ->
            vm.preferences { it.copy(learning = value) }
        }
    }
}

@Composable
private fun InterestPanel(vm: VirtualAssistViewModel, model: AssistPersonalizationViewModel, feed: AssistFeedState, facts: FactVaultSnapshot) {
    LearningControl(vm, feed, facts)
    AssistNote("Choose which approved updates to show first. This choice stays on your phone and never starts a public search.")
    val local = if (feed.preferences.learning) {
        facts.personalInterests(System.currentTimeMillis()).filter {
            it.lastSeenMillis > feed.clearedAt &&
                it.messageKeys.map { key -> key.substringBefore(':') }.distinct().size >= 3 &&
                feed.muted.none { name -> name.equals(it.label, true) }
        }.sortedByDescending { it.lastSeenMillis }.take(8)
    } else {
        emptyList()
    }
    val labels = (local.map { it.label } + feed.follows.filterNot { it.paused }.map { it.name }).distinct()
    if (labels.isEmpty()) AssistNote("No topics yet. A new suggestion needs evidence from three separate chats.")
    labels.forEach { label ->
        val evidence = local.firstOrNull { it.label == label }
        val selected = feed.preferredInterest == label
        OutlinedButton(onClick = { model.selectInterest(if (selected) "" else label) }, modifier = Modifier.fillMaxWidth()) {
            Text((if (selected) "First · " else "") + label + (evidence?.let { " · ${it.messageKeys.size} questions" } ?: " · Following"))
        }
    }
    TextButton(onClick = { model.resetFeedback() }) { Text("Reset priority and snoozes") }
}

@Composable
private fun StylePanel(vm: VirtualAssistViewModel, model: AssistPersonalizationViewModel, feed: AssistFeedState, facts: FactVaultSnapshot, events: List<AssistPatternEvent>) {
    val projects by model.projects.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf("personal") }
    val scope = selected.takeIf { name -> projects.any { "project:${it.id}" == name } } ?: "personal"
    var kind by remember { mutableStateOf(AssistQuestion.COMPARE) }
    val saved = facts.styles(scope).filter { AssistPersonalizationPolicy.style(it)?.question == kind }
    val groups = remember { AssistFormat.entries.groupBy { it.dimension } }
    var dimension by remember { mutableStateOf("format") }
    val formats = groups.getValue(dimension)
    val original = saved.firstOrNull { AssistPersonalizationPolicy.style(it)?.format?.dimension == dimension }
    var choice by remember(kind, scope, dimension, original?.id, original?.revision) {
        mutableStateOf(original?.let { AssistPersonalizationPolicy.style(it)?.format } ?: formats.first())
    }
    var phone by remember(kind, scope, choice, original?.revision) { mutableStateOf(original?.localOnly ?: true) }
    LearningControl(vm, feed, facts)
    AssistToggle("Suggest answer styles", "Review after three matching requests in two chats.", feed.preferences.learnQuestionStyles, facts.settings.learnPreferences && feed.preferences.learning && facts.permitsAssist()) { enabled ->
        vm.preferences { it.copy(learnQuestionStyles = enabled) }
    }
    if (!facts.settings.learnPreferences) AssistNote("Allow preference learning in Memory to receive suggestions.")
    if (feed.preferences.learnQuestionStyles && feed.preferences.learning) {
        AssistPersonalizationPolicy.proposals(events, feed.declinedPatterns).filterNot { suggestion ->
            facts.styles("personal").any { AssistPersonalizationPolicy.style(it) == suggestion.style }
        }.take(3).forEach { StyleOffer(model, it) }
    }
    if (projects.isNotEmpty()) {
        Text("Apply in", style = MaterialTheme.typography.titleSmall)
        AssistChoices(listOf("personal" to "Personal") + projects.map { "project:${it.id}" to it.name }, scope) { selected = it }
    }
    Text("When I ask for", style = MaterialTheme.typography.titleSmall)
    AssistChoices(AssistQuestion.entries.map { it to it.label }, kind) { kind = it }
    saved.forEach { fact ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(fact.fact.target.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { model.removeStyle(fact) }) { Text("Forget") }
        }
    }
    Text("Learn separately", style = MaterialTheme.typography.titleSmall)
    AssistChoices(groups.keys.map { key -> key to key.replaceFirstChar { it.uppercase() } }, dimension) { dimension = it }
    AssistChoices(formats.map { it to it.label }, choice) { choice = it }
    Text(choice.guidance, style = MaterialTheme.typography.titleMedium)
    AssistNote("A specific request overrides the saved style. Project preferences take priority within that project.")
    AssistToggle("Phone only", "Keep this preference off Gateway and cloud requests.", phone) { phone = it }
    Button(onClick = { model.saveStyle(AssistStyle(kind, choice), scope, phone) }, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) {
        Text("Save preference")
    }
}

@Composable
private fun StyleOffer(model: AssistPersonalizationViewModel, offer: AssistStyleSuggestion) {
    PersonalCard("${offer.style.question.label} · ${offer.style.format.label}") {
        Text(offer.style.format.guidance)
        AssistNote("${offer.sources.size} requests across ${offer.sources.distinctBy { it.chat }.size} chats. Save this preference on the phone for personal questions.")
        SourceDates(offer.sources)
        Button(onClick = { model.saveStyle(offer.style, "personal", true, offer.sources) }, enabled = !model.busy) { Text("Use this style") }
        TextButton(onClick = { model.dismiss(offer.style.key) }) { Text("Dismiss suggestion") }
    }
}

@Composable
private fun SourceDates(events: List<AssistPatternEvent>) {
    var show by remember(events) { mutableStateOf(false) }
    TextButton(onClick = { show = !show }) { Text(if (show) "Hide evidence" else "View evidence") }
    if (show) {
        val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
        events.sortedByDescending { it.at }.take(8).forEach {
            AssistNote("${formatter.format(Instant.ofEpochMilli(it.at))} · Chat ${it.chat} · Message ${it.message}")
        }
    }
}

@Composable
private fun ProjectPanel(vm: VirtualAssistViewModel, model: AssistPersonalizationViewModel, feed: AssistFeedState, facts: FactVaultSnapshot, openChat: ((Int) -> Unit)?) {
    val projects by model.projects.collectAsStateWithLifecycle()
    AssistToggle("Resume an active project", "Only show approved details from your selection in this session.", feed.preferences.projectContinuity) { enabled ->
        if (!enabled) model.selectProject(null)
        vm.preferences { it.copy(projectContinuity = enabled) }
    }
    if (!feed.preferences.projectContinuity) return
    if (projects.isEmpty()) {
        AssistNote("Create a project and link a conversation in Memory to start.")
        AssistMemoryLink()
    } else {
        AssistChoices(projects.map { it.id to it.name }, model.activeProject.orEmpty()) { model.selectProject(it) }
        val selected = projects.firstOrNull { it.id == model.activeProject } ?: return
        ProjectCard(model, selected.name, selected.id, facts, openChat)
    }
}

@Composable
private fun ProjectCard(model: AssistPersonalizationViewModel, name: String, id: String, facts: FactVaultSnapshot, openChat: ((Int) -> Unit)?) {
    val records = AssistPersonalizationPolicy.projectFacts(facts, id, System.currentTimeMillis())
    PersonalCard("$name · Active project") {
        if (records.isEmpty()) AssistNote("No approved project notes yet.")
        records.forEach { fact ->
            Text(fact.fact.target.name, style = MaterialTheme.typography.bodyMedium)
            AssistNote((fact.meaning?.kind ?: fact.memoryType).replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() } + " · Revision ${fact.revision}")
        }
        if (openChat != null) Button(onClick = { model.resume(id, openChat) }, enabled = !model.busy) { Text("Resume project") }
        TextButton(onClick = { model.selectProject(null) }) { Text("Leave project") }
    }
}

@Composable
private fun PersonalCard(title: String, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

private fun prettyMinute(value: Int): String =
    LocalTime.ofSecondOfDay(value.coerceIn(0, 1439) * 60L).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

@Composable
private fun RoutineTime(day: String, minute: Int, set: (Int) -> Unit) {
    val context = LocalContext.current
    OutlinedButton(onClick = {
        TimePickerDialog(context, { _, hour, min -> set(hour * 60 + min) }, minute / 60, minute % 60, android.text.format.DateFormat.is24HourFormat(context)).show()
    }) { Text("$day · ${prettyMinute(minute)} · Change time") }
    AssistNote("${ZoneId.systemDefault().id} · Home only. No public search, AI call or alert.")
}

@Composable
private fun HabitOffer(model: AssistPersonalizationViewModel, habit: AssistHabit) {
    var minute by remember(habit.key) { mutableStateOf(habit.minute) }
    PersonalCard("Make this a ${habit.day} routine?") {
        Text(habit.task, style = MaterialTheme.typography.titleMedium)
        AssistNote("Requested on ${habit.sources.size} of the last 5 weeks. A dash marks a skipped week.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            habit.weeks.forEachIndexed { index, value ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("W${index + 1}", style = MaterialTheme.typography.labelSmall)
                    Text(value?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "—", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        SourceDates(habit.sources)
        RoutineTime(habit.day, minute) { minute = it }
        RoutinePreview(habit.task)
        Button(onClick = { model.schedule(habit, minute) }, enabled = !model.busy) { Text("Schedule weekly brief") }
        TextButton(onClick = { model.dismiss(habit.key) }) { Text("Dismiss suggestion") }
    }
}

private fun FactVaultSnapshot.activeRoutine(item: AssistItem): VaultFact? =
    facts.singleOrNull { it.id == item.task.routineMemoryId && assistRoutineActive(it.id) }

@Composable
private fun RoutinePreview(name: String, delivered: Boolean = false) {
    var open by remember(name, delivered) { mutableStateOf(false) }
    if (delivered) {
        Text("Your checklist is ready", fontWeight = FontWeight.Bold)
    } else {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide preview" else "Preview checklist") }
    }
    if (!delivered && !open) return
    val steps = when {
        name.startsWith("Prepare a material demo") -> listOf("Set a fixed camera and light.", "Compare two roughness values.", "Show the full material.")
        name.startsWith("Prepare a lesson plan") -> listOf("Set a learning objective.", "Gather examples.", "Pick a short exercise.")
        name.startsWith("Review project progress") -> listOf("List completed work.", "Identify blockers.", "Choose the next milestone.")
        name.startsWith("Review release checks") -> listOf("Confirm the build.", "Review test results.", "Update the release notes.")
        name.startsWith("Plan the week") -> listOf("Check fixed commitments.", "Choose three priorities.", "Set aside time for each one.")
        name.startsWith("Prepare a workout") -> listOf("Choose a session.", "Check your equipment.", "Set aside time to cool down.")
        name.startsWith("Prepare a meal plan") -> listOf("Check what’s on hand.", "Plan the meals.", "List missing ingredients.")
        else -> listOf("Review the last result.", "Check today’s constraints.", "Choose the next step.")
    }
    steps.forEachIndexed { index, text -> Text("${index + 1}. $text") }
}

@Composable
private fun RoutineControls(model: AssistPersonalizationViewModel, item: AssistItem, record: VaultFact?) {
    val task = item.task
    var minute by remember(item.id, task.routineMinute) { mutableStateOf(task.routineMinute) }
    PersonalCard(record?.fact?.target?.name ?: "Routine paused · Review Memory") {
        if (record != null) {
            RoutinePreview(record.fact.target.name, task.unread)
            if (task.unread) {
                Row {
                    TextButton(onClick = { model.done(item) }) { Text("Done") }
                    if (!task.paused && !task.snoozed) TextButton(onClick = { model.snooze(item) }) { Text("Snooze") }
                }
            }
            val day = DayOfWeek.of(task.routineDay.coerceIn(1, 7)).getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0])
            RoutineTime(day, minute) { minute = it }
            if (task.paused || minute != task.routineMinute) {
                Button(onClick = { model.reschedule(item, minute) }) { Text(if (task.paused) "Resume" else "Update time") }
            }
        }
        TextButton(onClick = { model.stop(item) }) { Text("Stop routine") }
    }
}

@Composable
internal fun AssistPatternReview() {
    val vm = hiltViewModel<VirtualAssistViewModel>()
    val model = hiltViewModel<AssistPersonalizationViewModel>()
    val facts by model.snapshot.collectAsStateWithLifecycle()
    if (!facts.enabled) return
    val feed by vm.feed.collectAsStateWithLifecycle()
    if (!feed.preferences.learning) return
    val events by model.events.collectAsStateWithLifecycle()
    if (feed.preferences.learnQuestionStyles) {
        AssistPersonalizationPolicy.proposals(events, feed.declinedPatterns).filterNot { offer ->
            facts.styles("personal").any { AssistPersonalizationPolicy.style(it) == offer.style }
        }.take(3).forEach { StyleOffer(model, it) }
    }
    if (feed.preferences.suggestRoutines) {
        AssistPersonalizationPolicy.habits(events, feed.declinedPatterns, System.currentTimeMillis(), ZoneId.systemDefault()).forEach { HabitOffer(model, it) }
    }
    if (model.notice.isNotBlank()) AssistNote(model.notice)
}

@Composable
internal fun AssistPersonalizedToday(vm: VirtualAssistViewModel, feed: AssistFeedState, openChat: (Int) -> Unit) {
    val model = hiltViewModel<AssistPersonalizationViewModel>()
    val facts by model.snapshot.collectAsStateWithLifecycle()
    if (!facts.enabled || !feed.preferences.showHighlights) return
    val items by vm.items.collectAsStateWithLifecycle()
    if (feed.preferences.suggestRoutines) {
        items.filter { it.task.unread && it.task.routineDay > 0 && !it.task.paused && !it.task.completed }.forEach { item ->
            facts.activeRoutine(item)?.let { RoutineControls(model, item, it) }
        }
        if (feed.preferences.learning) {
            val events by model.events.collectAsStateWithLifecycle()
            val offer = AssistPersonalizationPolicy.habits(events, feed.declinedPatterns, System.currentTimeMillis(), ZoneId.systemDefault()).firstOrNull()
            if (offer != null) {
                var shown by remember(offer.key) { mutableStateOf(false) }
                OutlinedButton(onClick = { shown = true }) { Text("Make this a ${offer.day} routine? · Review") }
                if (shown) PersonalSheet("Suggested routine", { shown = false }) { HabitOffer(model, offer) }
            }
        }
    }
    if (feed.preferences.projectContinuity) {
        val projects by model.projects.collectAsStateWithLifecycle()
        val selected = projects.firstOrNull { it.id == model.activeProject }
        if (selected != null) {
            ProjectCard(model, selected.name, selected.id, facts, openChat)
        } else if (projects.isNotEmpty()) {
            var choose by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { choose = true }) { Text("Pick up a project") }
            if (choose) {
                PersonalSheet("Project continuity", { choose = false }) {
                    projects.forEach { project ->
                        TextButton(onClick = {
                            model.selectProject(project.id)
                            choose = false
                        }) { Text(project.name) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AssistStoryFeedback(vm: VirtualAssistViewModel, item: AssistHighlight, onClose: () -> Unit) {
    val feed by vm.feed.collectAsStateWithLifecycle()
    val follow = feed.follows.firstOrNull { it.id == item.followId } ?: return
    val model = hiltViewModel<AssistPersonalizationViewModel>()
    var shown by remember(item.id) { mutableStateOf(false) }
    TextButton(onClick = { shown = true }) { Text("Tune my headlines") }
    if (shown) {
        PersonalSheet(follow.name, { shown = false }) {
            AssistNote("Feedback changes your briefing. It won’t edit your conversations or extend a public search.")
            val actions = listOf(
                if (follow.boosted) AssistFeedback.RESET to "Reset topic priority" else AssistFeedback.MORE to "More like this",
                AssistFeedback.KNOWN to "Already know this",
                AssistFeedback.SNOOZE to "Snooze for 24 hours",
                AssistFeedback.STOP to "Stop following and mute"
            )
            actions.forEach { (action, title) ->
                OutlinedButton(
                    onClick = {
                        model.feedback(item, action) {
                            shown = false
                            onClose()
                        }
                    },
                    enabled = !model.busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(title) }
            }
            if (model.notice.isNotBlank()) AssistNote(model.notice)
        }
    }
}
